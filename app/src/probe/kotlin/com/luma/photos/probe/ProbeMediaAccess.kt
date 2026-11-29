package com.luma.photos.probe

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.CancellationSignal
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.engine.NativeMediaAccessPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException

internal data class ProbeBatch(val manifestId: String, val fixtures: List<MediaRef>)

internal data class ProbeAccessSnapshot(
    val scope: AccessScope,
    val rows: Map<MediaId, FixtureRow> = emptyMap(),
) {
    fun rejects(
        requested: AccessScope,
        liveKind: AccessKind,
    ): Outcome.Error? =
        when {
            scope != requested -> Outcome.Error(Failure.STALE)
            scope.kind != AccessKind.FULL || liveKind != AccessKind.FULL -> Outcome.Error(Failure.DENIED)
            else -> null
        }

    fun expected(ref: MediaRef): FixtureRow? = rows[ref.id]?.takeIf { it.ref == ref }

    fun confirmRows(actual: List<FixtureRow>): Outcome<Unit> =
        if (actual.associateBy { it.ref.id } == rows) Outcome.Ok(Unit) else Outcome.Error(Failure.STALE)
}

internal class ProbeMediaAccess(
    private val context: Context,
    private val store: ProbeFixtureStore,
) : NativeMediaAccessPolicy {
    val permissions = ProbePhotoPermissions(Build.VERSION.SDK_INT)

    @Volatile
    private var snapshot = ProbeAccessSnapshot(AccessScope(0, AccessKind.DENIED))

    val current get() = snapshot.scope

    // The activity owns scope and batch mutations on main. Workers only read the immutable snapshot.
    fun refresh(visible: Boolean): AccessScope {
        val scope = AccessScope(current.epoch + 1, if (visible) permission() else AccessKind.DENIED)
        snapshot = ProbeAccessSnapshot(scope)
        return scope
    }

    private fun permission(): AccessKind =
        permissions.scope { permission ->
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        }

    override suspend fun scope() = current

    suspend fun prepare(scope: AccessScope): Outcome<ProbeBatch> {
        val checked = snapshot.rejects(scope, permission()) ?: withContext(Dispatchers.IO) { readBatch() }
        return when (val confirmed = snapshot.rejects(scope, permission()) ?: checked) {
            is Outcome.Error -> confirmed
            is Outcome.Ok -> {
                val (manifest, rows) = confirmed.value
                snapshot = ProbeAccessSnapshot(scope, rows.associateBy { it.ref.id })
                Outcome.Ok(ProbeBatch(manifest.id, rows.map { it.ref }))
            }
        }
    }

    suspend fun confirm(scope: AccessScope): Outcome<Unit> {
        val expected = snapshot
        val checked = expected.rejects(scope, permission()) ?: withContext(Dispatchers.IO) { readBatch() }
        return snapshot.rejects(scope, permission()) ?: when (checked) {
            is Outcome.Error -> checked
            is Outcome.Ok -> expected.confirmRows(checked.value.second)
        }
    }

    private suspend fun readBatch(): Outcome<Pair<ProbeFixtureManifest, List<FixtureRow>>> =
        fixtureAccessResult {
            val manifest = store.manifest
            val rows = manifest.fullBatch(store.rows(), store.owner, store.path)
            if (rows == null) {
                Outcome.Error(Failure.MISSING)
            } else {
                val job = currentCoroutineContext()
                val verified =
                    rows.all { row ->
                        job.ensureActive()
                        store.matchesContent(row, manifest.entries.getValue(row.name), checkActive = job::ensureActive)
                    }
                if (verified) Outcome.Ok(manifest to rows) else Outcome.Error(Failure.CORRUPT)
            }
        }

    override suspend fun authorize(
        ref: MediaRef,
        scope: AccessScope,
    ): Outcome<Unit> =
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            authorizeLive(ref, scope, null, job::ensureActive)
        }

    override fun authorizeForDecode(
        ref: MediaRef,
        scope: AccessScope,
        signal: CancellationSignal,
    ): Outcome<Unit> = authorizeLive(ref, scope, signal, signal::throwIfCanceled)

    private fun authorizeLive(
        ref: MediaRef,
        scope: AccessScope,
        signal: CancellationSignal?,
        checkActive: () -> Unit,
    ): Outcome<Unit> =
        fixtureAccessResult {
            checkActive()
            snapshot.rejects(scope, permission())?.let { return it }
            val expected = snapshot.expected(ref) ?: return Outcome.Error(Failure.STALE)
            val row = store.row(ref.id, signal = signal)
            val spec = store.manifest.entries.getValue(expected.name)
            if (row != expected || !store.matchesContent(expected, spec, signal, checkActive)) {
                return Outcome.Error(Failure.STALE)
            }
            checkActive()
            if (store.row(ref.id, signal = signal) != expected) return Outcome.Error(Failure.STALE)
            snapshot.rejects(scope, permission()) ?: Outcome.Ok(Unit)
        }
}

private inline fun <T> fixtureAccessResult(check: () -> Outcome<T>): Outcome<T> =
    try {
        check()
    } catch (_: SecurityException) {
        Outcome.Error(Failure.DENIED)
    } catch (_: IOException) {
        Outcome.Error(Failure.RETRYABLE)
    }
