package com.luma.photos.data

import android.database.SQLException
import android.database.sqlite.SQLiteFullException
import android.os.OperationCanceledException
import androidx.room.withTransaction
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaKind
import com.luma.photos.core.Outcome
import com.luma.photos.core.ProviderSnapshot
import com.luma.photos.core.SyncPlan
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

internal interface CatalogProvider {
    suspend fun volumes(): Set<String>

    suspend fun snapshot(volume: String): ProviderSnapshot

    suspend fun scan(
        scan: ProviderScan,
        consume: suspend (List<StagedRow>) -> Unit,
    )
}

internal data class ProviderScan(
    val volume: String,
    val kind: MediaKind,
    val delta: SyncPlan.Delta? = null,
    val idsOnly: Boolean = false,
)

class CatalogSynchronizer internal constructor(
    private val database: CatalogDatabase,
    private val provider: CatalogProvider,
    private val accessNow: () -> CatalogAccess,
) {
    constructor(database: CatalogDatabase, provider: AndroidMediaCatalog, access: AndroidCatalogAccess) :
        this(database, provider.provider, access::current)

    private val dao = database.sync()
    private val writer = Mutex()

    suspend fun synchronize(
        access: CatalogAccess,
        selection: String,
        onAuthority: (Map<String, String>) -> Unit = {},
        isCurrent: () -> Boolean,
    ): Outcome<CatalogView> =
        writer.withLock {
            try {
                validateAccess(access, isCurrent)
                revokeCheckpoints(access)
                if (access.denied) return@withLock Outcome.Error(Failure.DENIED)
                val snapshots = readSnapshots(onAuthority)
                dao.clearStage()
                val pending =
                    prepare(snapshots, access) { batch ->
                        validateAccess(access, isCurrent)
                        dao.stage(batch)
                    }
                database.withTransaction {
                    validateBoundaries(snapshots, access, onAuthority, isCurrent)
                    for (item in pending) publish(item, selection)
                    dao.clearStage()
                    validateBoundaries(snapshots, access, onAuthority, isCurrent)
                }
                Outcome.Ok(CatalogView(access, snapshots.keys, selection, snapshots.mapValues { it.value.version }))
            } catch (_: SecurityException) {
                Outcome.Error(Failure.DENIED)
            } catch (changed: ScanChanged) {
                rejectChangedScan(changed)
            } catch (_: OperationCanceledException) {
                currentCoroutineContext().ensureActive()
                Outcome.Error(Failure.RETRYABLE)
            } catch (_: IOException) {
                Outcome.Error(Failure.RETRYABLE)
            } catch (_: SQLiteFullException) {
                Outcome.Error(Failure.NO_SPACE)
            } catch (_: SQLException) {
                Outcome.Error(Failure.RETRYABLE)
            } catch (_: IllegalArgumentException) {
                Outcome.Error(Failure.RETRYABLE)
            }
        }

    private suspend fun revokeCheckpoints(access: CatalogAccess) {
        val restricted = MediaKind.entries.filter { access.forKind(it) != AccessKind.FULL }.map { it.code }
        if (restricted.isNotEmpty()) dao.invalidateCheckpoints(restricted)
    }

    private suspend fun rejectChangedScan(changed: ScanChanged): Outcome.Error =
        try {
            changed.grants?.let { revokeCheckpoints(it) }
            Outcome.Error(Failure.STALE)
        } catch (_: SQLException) {
            Outcome.Error(Failure.RETRYABLE)
        }

    private suspend fun prepare(
        snapshots: Map<String, ProviderSnapshot>,
        access: CatalogAccess,
        stage: suspend (List<StagedRow>) -> Unit,
    ): List<PendingScan> =
        buildList {
            val grantedKinds = MediaKind.entries.filter { access.forKind(it) != AccessKind.DENIED }
            for ((volume, snapshot) in snapshots) {
                for (kind in grantedKinds) {
                    val grant = access.forKind(kind)
                    val previous = dao.checkpoint(volume, kind.code)?.snapshot()
                    val plan = requireNotNull(SyncPlan.choose(grant, previous, snapshot))
                    if (plan == SyncPlan.Unchanged) continue
                    val delta = plan as? SyncPlan.Delta
                    if (delta != null) {
                        provider.scan(ProviderScan(volume, kind, idsOnly = true), stage)
                    }
                    provider.scan(ProviderScan(volume, kind, delta), stage)
                    add(PendingScan(volume, kind, snapshot, plan))
                }
            }
        }

    private suspend fun publish(
        item: PendingScan,
        selection: String,
    ) {
        val kind = item.kind.code
        val selected = item.plan == SyncPlan.Selection
        if (selected) {
            dao.invalidateDisplacedKinds(item.volume, kind)
        } else {
            dao.reconcile(item.volume, kind)
        }
        val token = selection.takeIf { selected }
        dao.updateExisting(item.volume, kind, item.snapshot.version, token)
        dao.insertNew(item.volume, kind, item.snapshot.version, token)
        if (!selected) dao.save(Checkpoint(item.volume, kind, item.snapshot.version, item.snapshot.generation))
    }

    private suspend fun readSnapshots(onAuthority: (Map<String, String>) -> Unit): Map<String, ProviderSnapshot> {
        val snapshots = provider.volumes().associateWith { provider.snapshot(it) }
        onAuthority(snapshots.mapValues { it.value.version })
        return snapshots
    }

    private suspend fun validateBoundaries(
        snapshots: Map<String, ProviderSnapshot>,
        access: CatalogAccess,
        onAuthority: (Map<String, String>) -> Unit,
        isCurrent: () -> Boolean,
    ) {
        val observed = readSnapshots(onAuthority)
        validateAccess(access, isCurrent)
        if (observed != snapshots) throw ScanChanged()
    }

    private suspend fun validateAccess(
        access: CatalogAccess,
        isCurrent: () -> Boolean,
    ) {
        currentCoroutineContext().ensureActive()
        val live = accessNow()
        if (live != access) throw ScanChanged(live)
        if (!isCurrent()) throw ScanChanged()
    }

    private data class PendingScan(
        val volume: String,
        val kind: MediaKind,
        val snapshot: ProviderSnapshot,
        val plan: SyncPlan,
    )

    private class ScanChanged(val grants: CatalogAccess? = null) : IOException()
}
