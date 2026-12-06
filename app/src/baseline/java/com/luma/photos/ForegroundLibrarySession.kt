package com.luma.photos

import android.content.Context
import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.paging.PagingData
import com.luma.photos.core.AccessScope
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.ResourceLimits
import com.luma.photos.core.ResourcePolicy
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import com.luma.photos.data.CatalogView
import com.luma.photos.data.observeMediaChanges
import com.luma.photos.engine.AndroidResourceMonitor
import com.luma.photos.engine.NativeMediaAccessPolicy
import com.luma.photos.engine.NativeThumbnailProvider
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibrarySession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.UUID

internal class ForegroundLibrarySession(
    private val context: Context,
    private val dependencies: LibraryDependencies,
) : LibrarySession {
    override val prefetchEnabled = MutableStateFlow(false)
    private val stateLock = Any()
    private val presentation = ForegroundCatalogState()
    override val access = presentation.access
    private var events: Channel<Unit>? = null
    private var eventRevision = 0L

    @Volatile
    private var previews: NativeThumbnailProvider? = null

    private val authorizer =
        object : NativeMediaAccessPolicy {
            override suspend fun scope(): AccessScope = synchronized(stateLock) { presentation.scope() }

            override suspend fun authorize(
                ref: MediaRef,
                scope: AccessScope,
            ): Outcome<Unit> {
                if (!stillAuthorized(scope, ref)) return Outcome.Error(Failure.STALE)
                return dependencies.provider.authorize(ref)
            }

            override fun authorizeForDecode(
                ref: MediaRef,
                scope: AccessScope,
                signal: CancellationSignal,
            ): Outcome<Unit> {
                if (!stillAuthorized(scope, ref)) return Outcome.Error(Failure.STALE)
                return dependencies.provider.authorize(ref, signal)
            }
        }

    private var viewingPhoto = false

    override fun photoInfo(
        ref: MediaRef,
        scope: AccessScope,
    ) = dependencies.provider.photoInfo(ref) { stillAuthorized(scope, ref) }

    override fun viewingPhoto(active: Boolean) {
        synchronized(stateLock) { viewingPhoto = active }
    }

    override suspend fun whileVisible() {
        val changes = Channel<Unit>(Channel.CONFLATED)
        synchronized(stateLock) { events = changes }
        val previewSession =
            NativeThumbnailProvider(
                context.contentResolver,
                authorizer,
                authorizer.scope(),
                ResourceLimits(0, 1, false),
            )
        previews = previewSession
        val monitor =
            AndroidResourceMonitor(context) { snapshot ->
                val limits = ResourcePolicy.evaluate(snapshot)
                previewSession.updateLimits(limits)
                prefetchEnabled.value = snapshot.visible && !snapshot.batterySaver && limits.decodePermits > 1
            }
        try {
            monitor.start()
            monitor.setVisible(true)
            observeWhileForeground(changes, previewSession)
        } finally {
            synchronized(stateLock) {
                events = null
                eventRevision++
                presentation.hide()
            }
            changes.close()
            prefetchEnabled.value = false
            previews = null
            try {
                monitor.close()
            } finally {
                previewSession.close()
            }
        }
    }

    private suspend fun observeWhileForeground(
        changes: Channel<Unit>,
        previewSession: NativeThumbnailProvider,
    ) = withContext(Dispatchers.IO) {
        do {
            try {
                observeMediaChanges(context) { change ->
                    val grants = dependencies.access.current()
                    synchronized(stateLock) {
                        if (events === changes) {
                            if (viewingPhoto) presentation.hide() else presentation.observeChange(change, grants)
                            eventRevision++
                            changes.trySend(Unit)
                        }
                    }
                }.use {
                    refreshCatalog(changes, { delay(COALESCE_MS) }) { reconcile(previewSession) }
                }
            } catch (_: SecurityException) {
                synchronized(stateLock) { presentation.hide(LibraryAccess.Failed(Failure.DENIED)) }
                previewSession.updateAccess(synchronized(stateLock) { presentation.scope() })
            }
        } while (changes.receiveCatching().isSuccess)
    }

    override fun refresh(hide: Boolean) {
        synchronized(stateLock) {
            val channel = events ?: return
            if (hide) presentation.hide()
            eventRevision++
            channel.trySend(Unit)
        }
    }

    private suspend fun reconcile(previewSession: NativeThumbnailProvider): Boolean {
        val grants = dependencies.access.current()
        val selected = if (grants.selected) UUID.randomUUID().toString() else ""
        val revision =
            synchronized(stateLock) {
                if (grants.selected && presentation.publication != null) presentation.hide()
                presentation.checkGrants(grants)
                eventRevision
            }
        previewSession.updateAccess(synchronized(stateLock) { presentation.scope() })
        val result =
            dependencies.sync.synchronize(grants, selected, onAuthority = { versions ->
                val scope =
                    synchronized(stateLock) {
                        presentation.checkAuthority(versions)
                        presentation.scope()
                    }
                previewSession.updateAccess(scope)
            }) {
                synchronized(stateLock) { eventRevision == revision }
            }
        val liveGrants = dependencies.access.current()
        val verified = if (liveGrants == grants) result else Outcome.Error(Failure.STALE)
        return when (verified) {
            is Outcome.Ok -> {
                publish(verified.value, previewSession, revision)
                false
            }
            is Outcome.Error ->
                synchronized(stateLock) {
                    presentation.checkGrants(liveGrants)
                    if (eventRevision != revision) return@synchronized false
                    when {
                        verified.reason == Failure.DENIED -> presentation.hide(LibraryAccess.Denied)
                        verified.reason != Failure.STALE || presentation.publication == null ->
                            presentation.hide(LibraryAccess.Failed(verified.reason))
                    }
                    verified.reason == Failure.STALE
                }.also {
                    previewSession.updateAccess(synchronized(stateLock) { presentation.scope() })
                }
        }
    }

    private fun publish(
        view: CatalogView,
        previews: NativeThumbnailProvider,
        revision: Long,
    ) {
        val next =
            synchronized(stateLock) {
                if (eventRevision != revision) null else presentation.prepare(view)
            }
        if (next != null) {
            previews.updateAccess(next.access.scope)
            synchronized(stateLock) {
                if (eventRevision == revision) presentation.publish(next) else presentation.hide()
            }
        }
    }

    override val dates = object : com.luma.photos.feature.LibraryDateAccess {
        override suspend fun bounds(access: LibraryAccess.Available, zone: ZoneId) =
            readDates(access) { view -> dependencies.timeline.dateBounds(view, zone) }

        override suspend fun resolve(access: LibraryAccess.Available, day: java.time.LocalDate, zone: ZoneId) =
            readDates(access) { view -> dependencies.timeline.dateAnchor(view, day, zone) }
    }

    private suspend fun <T : Any> readDates(
        access: LibraryAccess.Available,
        query: suspend (com.luma.photos.data.CatalogView) -> T?,
    ): Outcome<T> = withContext(Dispatchers.IO) {
        val publication = synchronized(stateLock) { presentation.publication?.takeIf { it.access == access } }
        if (publication == null || !stillAuthorized(access.scope)) return@withContext Outcome.Error(Failure.STALE)
        try {
            val result = query(publication.view)
            if (synchronized(stateLock) { presentation.publication !== publication } || !stillAuthorized(access.scope)) {
                Outcome.Error(Failure.STALE)
            } else {
                result?.let { Outcome.Ok(it) } ?: Outcome.Error(Failure.MISSING)
            }
        } catch (_: android.database.SQLException) {
            Outcome.Error(Failure.RETRYABLE)
        } catch (_: SecurityException) {
            Outcome.Error(Failure.DENIED)
        }
    }

    override fun timeline(
        access: LibraryAccess.Available,
        level: TimelineLevel,
        zone: ZoneId,
        anchor: () -> TimelinePosition?,
    ): Flow<PagingData<TimelineEntry>> {
        val view = synchronized(stateLock) { presentation.publication?.takeIf { it.access == access }?.view }
        return if (view == null) {
            flowOf(PagingData.empty())
        } else {
            dependencies.timeline.timeline(view, level, zone, anchor) { stillAuthorized(access.scope) }
        }
    }

    override suspend fun load(
        request: ThumbnailRequest,
        admission: DecodeAdmission,
    ): Outcome<Bitmap> {
        return previews?.load(request, admission) ?: Outcome.Error(Failure.STALE)
    }

    private fun stillAuthorized(
        scope: AccessScope,
        ref: MediaRef? = null,
    ): Boolean {
        val grants = synchronized(stateLock) { presentation.publication?.access?.takeIf { it.scope == scope }?.grants }
        val permitted = grants != null && (ref == null || grants.permitsPreview(ref))
        if (!permitted || dependencies.access.current() != grants) return false
        return synchronized(stateLock) { presentation.publication?.access?.scope == scope }
    }

    private companion object {
        const val COALESCE_MS = 150L
    }
}
