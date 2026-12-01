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
        isCurrent: () -> Boolean,
    ): Outcome<CatalogView> =
        writer.withLock {
            if (access.denied) return@withLock Outcome.Error(Failure.DENIED)
            try {
                val volumes = provider.volumes()
                validateAccess(access, isCurrent)
                val snapshots = volumes.associateWith { provider.snapshot(it) }
                dao.clearStage()
                val pending =
                    prepare(snapshots, access) { batch ->
                        validateAccess(access, isCurrent)
                        dao.stage(batch)
                    }
                database.withTransaction {
                    validateBoundaries(snapshots, access, isCurrent)
                    for (item in pending) publish(item, selection)
                    dao.clearStage()
                    validateBoundaries(snapshots, access, isCurrent)
                }
                Outcome.Ok(CatalogView(access, volumes, selection))
            } catch (_: SecurityException) {
                Outcome.Error(Failure.DENIED)
            } catch (_: ScanChanged) {
                Outcome.Error(Failure.STALE)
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

    private suspend fun prepare(
        snapshots: Map<String, ProviderSnapshot>,
        access: CatalogAccess,
        stage: suspend (List<StagedRow>) -> Unit,
    ): List<PendingScan> =
        buildList {
            for ((volume, snapshot) in snapshots) {
                for (kind in MediaKind.entries) {
                    val grant = access.forKind(kind)
                    if (grant == AccessKind.DENIED) continue
                    val previous = dao.checkpoint(volume, kind.code)?.snapshot()
                    val plan = requireNotNull(SyncPlan.choose(grant, previous, snapshot))
                    val delta = plan as? SyncPlan.Delta
                    if (delta != null) {
                        provider.scan(ProviderScan(volume, kind, idsOnly = true), stage)
                    }
                    if (delta == null || delta.after != delta.through) {
                        provider.scan(ProviderScan(volume, kind, delta), stage)
                    }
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
        if (!selected) dao.reconcile(item.volume, kind)
        val token = selection.takeIf { selected }
        dao.updateExisting(item.volume, kind, item.snapshot.version, token)
        dao.insertNew(item.volume, kind, item.snapshot.version, token)
        if (!selected) dao.save(Checkpoint(item.volume, kind, item.snapshot.version, item.snapshot.generation))
    }

    private suspend fun validateBoundaries(
        snapshots: Map<String, ProviderSnapshot>,
        access: CatalogAccess,
        isCurrent: () -> Boolean,
    ) {
        if (provider.volumes() != snapshots.keys) throw ScanChanged()
        for ((volume, snapshot) in snapshots) {
            if (provider.snapshot(volume) != snapshot) throw ScanChanged()
        }
        validateAccess(access, isCurrent)
    }

    private suspend fun validateAccess(
        access: CatalogAccess,
        isCurrent: () -> Boolean,
    ) {
        currentCoroutineContext().ensureActive()
        if (accessNow() != access || !isCurrent()) throw ScanChanged()
    }

    private data class PendingScan(
        val volume: String,
        val kind: MediaKind,
        val snapshot: ProviderSnapshot,
        val plan: SyncPlan,
    )

    private class ScanChanged : IOException()
}
