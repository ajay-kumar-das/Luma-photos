package com.luma.photos

import android.content.Context
import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.paging.PagingData
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import java.time.ZoneId
import java.util.UUID

internal class ForegroundLibrarySession(
    private val context: Context,
    private val dependencies: LibraryDependencies,
) : LibrarySession {
    private val stateLock = Any()
    private val mutableAccess = MutableStateFlow<LibraryAccess>(LibraryAccess.Indexing)
    override val access = mutableAccess.asStateFlow()
    private var events: Channel<Unit>? = null
    private var serial = 0L
    private var published: Publication? = null

    @Volatile
    private var previews: NativeThumbnailProvider? = null

    private val authorizer =
        object : NativeMediaAccessPolicy {
            override suspend fun scope(): AccessScope =
                synchronized(stateLock) {
                    published?.access?.scope ?: AccessScope(serial, AccessKind.DENIED)
                }

            override suspend fun authorize(
                ref: MediaRef,
                scope: AccessScope,
            ): Outcome<Unit> {
                if (!stillAuthorized(scope)) return Outcome.Error(Failure.STALE)
                return dependencies.provider.authorize(ref)
            }

            override fun authorizeForDecode(
                ref: MediaRef,
                scope: AccessScope,
                signal: CancellationSignal,
            ): Outcome<Unit> {
                if (!stillAuthorized(scope)) return Outcome.Error(Failure.STALE)
                return dependencies.provider.authorize(ref, signal)
            }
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
                val budget = limits.cacheBytes.coerceAtMost(PREVIEW_CACHE_BYTES)
                previewSession.updateLimits(limits.copy(cacheBytes = budget))
            }
        try {
            monitor.start()
            monitor.setVisible(true)
            observeWhileForeground(changes, previewSession)
        } finally {
            synchronized(stateLock) {
                events = null
                invalidate()
            }
            changes.close()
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
                observeMediaChanges(context) { refresh(hide = true) }.use {
                    reconcile(previewSession)
                    while (changes.receiveCatching().isSuccess) {
                        delay(COALESCE_MS)
                        changes.tryReceive()
                        reconcile(previewSession)
                    }
                }
            } catch (_: SecurityException) {
                synchronized(stateLock) { invalidate(LibraryAccess.Failed(Failure.DENIED)) }
            }
        } while (changes.receiveCatching().isSuccess)
    }

    override fun refresh(hide: Boolean) {
        synchronized(stateLock) {
            val channel = events ?: return
            if (hide) invalidate()
            channel.trySend(Unit)
        }
    }

    private fun invalidate(state: LibraryAccess = LibraryAccess.Indexing) {
        serial++
        published = null
        mutableAccess.value = state
    }

    private suspend fun reconcile(previewSession: NativeThumbnailProvider) {
        val version =
            synchronized(stateLock) {
                invalidate()
                serial
            }
        previewSession.updateAccess(AccessScope(version, AccessKind.DENIED))
        val grants = dependencies.access.current()
        val result =
            if (grants.denied) {
                Outcome.Error(Failure.DENIED)
            } else {
                dependencies.sync.synchronize(grants, UUID.randomUUID().toString()) {
                    synchronized(stateLock) { serial == version }
                }
            }
        val scope = AccessScope(version + 1, if (grants.selected) AccessKind.SELECTED else AccessKind.FULL)
        val verified = if (dependencies.access.current() == grants) result else Outcome.Error(Failure.STALE)
        if (verified is Outcome.Ok) previewSession.updateAccess(scope)
        synchronized(stateLock) {
            if (serial != version) return
            serial++
            mutableAccess.value =
                when (verified) {
                    is Outcome.Ok ->
                        LibraryAccess.Available(scope, grants).also {
                            published = Publication(it, verified.value)
                        }
                    is Outcome.Error ->
                        if (verified.reason == Failure.DENIED) {
                            LibraryAccess.Denied
                        } else {
                            LibraryAccess.Failed(verified.reason)
                        }
                }
        }
    }

    override fun timeline(
        access: LibraryAccess.Available,
        level: TimelineLevel,
        zone: ZoneId,
        anchor: TimelinePosition?,
    ): Flow<PagingData<TimelineEntry>> {
        val view = synchronized(stateLock) { published?.takeIf { it.access == access }?.view }
        return if (view == null) {
            flowOf(PagingData.empty())
        } else {
            dependencies.timeline.timeline(view, level, zone, anchor) {
                stillAuthorized(access.scope)
            }
        }
    }

    override suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> {
        return previews?.load(request) ?: Outcome.Error(Failure.STALE)
    }

    private fun stillAuthorized(scope: AccessScope): Boolean {
        val grants = synchronized(stateLock) { published?.access?.takeIf { it.scope == scope }?.grants }
        if (grants == null || dependencies.access.current() != grants) return false
        return synchronized(stateLock) { published?.access?.scope == scope }
    }

    private data class Publication(val access: LibraryAccess.Available, val view: CatalogView)

    private companion object {
        const val COALESCE_MS = 150L
        const val PREVIEW_CACHE_BYTES = 2L * 1024 * 1024
    }
}
