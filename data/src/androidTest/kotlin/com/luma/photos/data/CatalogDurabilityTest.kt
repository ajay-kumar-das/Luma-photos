package com.luma.photos.data

import android.util.Log
import androidx.paging.LoadState
import androidx.paging.PagingData
import androidx.paging.PagingDataEvent
import androidx.paging.PagingDataPresenter
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.MediaKind
import com.luma.photos.core.Outcome
import com.luma.photos.core.ProviderSnapshot
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId
import kotlin.system.measureNanoTime

@RunWith(AndroidJUnit4::class)
class CatalogDurabilityTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val volume = "external_primary"
    private val access = CatalogAccess(AccessKind.FULL, AccessKind.DENIED)

    @get:Rule
    val migration = MigrationTestHelper(instrumentation, CatalogDatabase::class.java)

    @Test
    fun migrationPreservesCatalogCheckpointAndStagedWork() {
        val name = "catalog-migration.db"
        try {
            migration.createDatabase(name, 1).use { old ->
                old.execSQL("INSERT INTO media VALUES ('external_primary', 5, 0, 10, 'v1', 3, 2, 1, 100, NULL, 0)")
                old.execSQL("INSERT INTO sync_checkpoint VALUES ('external_primary', 0, 'v1', 3)")
                old.execSQL("INSERT INTO scan_stage VALUES ('external_primary', 6, 0, 15, 4, 4, 1, 100, 1, 0)")
            }
            migration.runMigrationsAndValidate(name, 2, true, CatalogDatabase.migration1To2).use { migrated ->
                migrated.query("SELECT rowId, providerEpoch, generation FROM media").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(5L, it.getLong(0))
                    assertEquals("v1", it.getString(1))
                    assertEquals(3L, it.getLong(2))
                }
                migrated.query("SELECT generation FROM sync_checkpoint").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(3L, it.getLong(0))
                }
                migrated.query("SELECT rowId FROM scan_stage").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(6L, it.getLong(0))
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun migrationInvalidatesLegacyCheckpointsWhilePreservingMedia() {
        val name = "catalog-checkpoint-migration.db"
        try {
            migration.createDatabase(name, 2).use { old ->
                old.execSQL("INSERT INTO media VALUES ('external_primary', 5, 0, 10, 'v2', 3, 2, 1, 100, NULL, 0)")
                old.execSQL("INSERT INTO sync_checkpoint VALUES ('external_primary', 0, 'v2', 3)")
            }
            migration.runMigrationsAndValidate(name, 3, true, CatalogDatabase.migration2To3).use { current ->
                current.query("SELECT rowId, incarnation FROM media").use {
                    assertTrue(it.moveToFirst())
                    assertEquals(5L, it.getLong(0))
                    assertEquals(2L, it.getLong(1))
                }
                current.query("SELECT * FROM sync_checkpoint").use {
                    assertNull(if (it.moveToFirst()) it.getString(0) else null)
                }
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    @Test
    fun reopeningDiscardsInterruptedStageAndPreservesCommittedCheckpoint() =
        runBlocking {
            val name = "catalog-restart.db"
            try {
                withDatabase(name) { writer ->
                    val sync = CatalogSynchronizer(writer, SyntheticProvider(1)) { access }
                    assertTrue(sync.synchronize(access, "old") { true } is Outcome.Ok)
                    writer.sync().stage(listOf(staged(999, 0)))
                }
                withDatabase(name) { recovered ->
                    assertEquals(1L, recovered.sync().checkpoint(volume, IMAGE_KIND)?.generation)
                    val outcome =
                        CatalogSynchronizer(recovered, SyntheticProvider(2)) { access }
                            .synchronize(access, "new") { true } as Outcome.Ok
                    val query = TimelineQuery(outcome.value).page(Direction.OLDER, null, false, 10)
                    val rows = recovered.timeline().rows(query)
                    assertEquals(listOf(2L, 1L), rows.map { it.rowId })
                    assertEquals(2L, recovered.sync().checkpoint(volume, IMAGE_KIND)?.generation)
                }
            } finally {
                context.deleteDatabase(name)
            }
        }

    @Test
    fun syntheticCatalogsScaleFromThirtyToOneHundredThousand() =
        runBlocking {
            for (size in listOf(30_000, 50_000, 100_000)) measure(size)
        }

    @Test
    fun compareSyncBatchSizesAndInitialPageSizes() =
        runBlocking {
            measure(50_000, 128)
            measure(50_000, 512)
        }

    @Test
    fun sustainedPagingDropsDistantPagesAndRetainsContiguousKeys(): Unit =
        runBlocking {
            val name = "catalog-page-retention.db"
            try {
                withDatabase(name) { db ->
                    val count = 30_000
                    val provider = SyntheticProvider(count)
                    val sync = CatalogSynchronizer(db, provider) { access }
                    val view = (sync.synchronize(access, "retention") { true } as Outcome.Ok).value
                    val repository = TimelineRepository(db)
                    val zone = ZoneId.of("UTC")
                    val timeline = repository.timeline(view, TimelineLevel.ALL_PHOTOS, zone, { null }) { true }
                    val retained = retainedKeys(timeline)
                    assertTrue(retained.size in 60..300)
                    assertEquals(1L, retained.last())
                    assertTrue(retained.zipWithNext().all { (newer, older) -> newer - 1 == older })
                    Log.i(
                        "LumaCatalogBenchmark",
                        "P2_METRIC traversed=$count retained_items=${retained.size} max_size=300",
                    )
                }
            } finally {
                context.deleteDatabase(name)
            }
        }

    private suspend fun retainedKeys(timeline: Flow<PagingData<TimelineEntry>>): List<Long> =
        withTimeout(90_000) {
            val presenter =
                object : PagingDataPresenter<TimelineEntry>(coroutineContext.minusKey(Job)) {
                    override suspend fun presentPagingDataEvent(event: PagingDataEvent<TimelineEntry>) = Unit
                }
            val collection = launch { timeline.collectLatest { presenter.collectFrom(it) } }
            try {
                presenter.loadStateFlow.filterNotNull().first { it.refresh is LoadState.NotLoading }

                fun tailKey(): Long = checkNotNull(presenter.peek(presenter.size - 1)).media.position.id.rowId
                while (tailKey() > 1) {
                    val before = tailKey()
                    presenter[presenter.size - 1]
                    // The live index can move when Paging evicts earlier pages. Wait on the identity.
                    presenter.onPagesUpdatedFlow.first { tailKey() < before }
                }
                presenter.snapshot().items.map { it.media.position.id.rowId }
            } finally {
                collection.cancelAndJoin()
            }
        }

    private suspend fun measure(
        size: Int,
        batchSize: Int = 256,
    ) {
        val name = "catalog-benchmark.db"
        try {
            val timings = withDatabase(name) { db -> measureCatalog(db, size, batchSize) }
            val bytes = context.getDatabasePath(name).length()
            assertTrue(bytes > 0)
            val rowsPerSecond = size * 1_000_000_000L / timings.syncNs.coerceAtLeast(1)
            Log.i(
                "LumaCatalogBenchmark",
                "P1_METRIC count=$size batch=$batchSize sync_rows_per_second=$rowsPerSecond db_bytes=$bytes " +
                    "deep80_p95_us=${timings.deep80Us} deep120_p95_us=${timings.deep120Us} " +
                    "day60_us=${timings.day60Us} " +
                    "first_import_us=${timings.syncNs / 1000} unchanged_refresh_us=${timings.unchangedUs} " +
                    "delta_refresh_us=${timings.deltaUs}",
            )
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun measureCatalog(
        db: CatalogDatabase,
        size: Int,
        batchSize: Int,
    ): Timings {
        val provider = SyntheticProvider(size, batchSize)
        val sync = CatalogSynchronizer(db, provider) { access }
        var result: Outcome<CatalogView>
        val syncNs = measureNanoTime { result = sync.synchronize(access, "measure") { true } }
        val view = (result as Outcome.Ok).value
        assertTrue(provider.maxBatch <= batchSize)
        val query = TimelineQuery(view)
        val zone = ZoneId.of("America/New_York")
        val source = CatalogPagingSource(db, query, TimelineLevel.ALL_PHOTOS, zone)
        val anchorRow = staged(size.toLong() / 8, size)
        val anchorQuery = query.edge(anchorRow.capturedMs, Direction.OLDER, true)
        val anchor = db.timeline().rows(anchorQuery).single().item().position
        val deep80Us = deepPageP95(source, anchor, 80)
        val deep120Us = deepPageP95(source, anchor, 120)
        val grouped = CatalogPagingSource(db, query, TimelineLevel.DAYS, zone)
        val day60Us =
            measureNanoTime {
                val request = PagingSource.LoadParams.Refresh<TimelinePosition>(null, 60, false)
                val page = grouped.load(request) as PagingSource.LoadResult.Page
                assertTrue(page.data.size in 1..60)
                assertTrue(page.data.all { it.count > 0 })
            } / 1000L
        val unchangedUs =
            measureNanoTime {
                assertEquals(Outcome.Ok(view), sync.synchronize(access, "measure") { true })
            }
        provider.modifyLatest = true
        val deltaUs = measureNanoTime { assertEquals(Outcome.Ok(view), sync.synchronize(access, "measure") { true }) }
        val latest = db.timeline().rows(query.page(Direction.OLDER, null, false, 1)).single()
        assertEquals(size + 1L, latest.generation)
        db.openHelper.writableDatabase.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        return Timings(syncNs, deep80Us, deep120Us, day60Us, unchangedUs / 1000L, deltaUs / 1000L)
    }

    private suspend fun deepPageP95(
        source: CatalogPagingSource,
        anchor: TimelinePosition,
        loadSize: Int,
    ): Long {
        val request = PagingSource.LoadParams.Refresh(anchor, loadSize, false)
        assertEquals(loadSize, (source.load(request) as PagingSource.LoadResult.Page).data.size)
        return List(20) {
            measureNanoTime {
                val page = source.load(request) as PagingSource.LoadResult.Page
                assertEquals(anchor, page.data.first().media.position)
            } / 1000L
        }.sorted()[18]
    }

    private suspend fun <T> withDatabase(
        name: String,
        block: suspend (CatalogDatabase) -> T,
    ): T {
        val database = Room.databaseBuilder(context, CatalogDatabase::class.java, name).build()
        return try {
            block(database)
        } finally {
            database.close()
        }
    }

    private data class Timings(
        val syncNs: Long,
        val deep80Us: Long,
        val deep120Us: Long,
        val day60Us: Long,
        val unchangedUs: Long,
        val deltaUs: Long,
    )

    private fun staged(
        id: Long,
        count: Int,
    ) = StagedRow(
        volume, id, IMAGE_KIND, 1_700_000_000_000L + id * 60_000, id.coerceAtMost(count.toLong()), id, id, 1024, true,
    )

    private inner class SyntheticProvider(
        private val size: Int,
        private val batchSize: Int = 256,
    ) : CatalogProvider {
        var maxBatch = 0
            private set
        var modifyLatest = false

        override suspend fun volumes() = setOf(volume)

        override suspend fun snapshot(volume: String) = ProviderSnapshot("synthetic-provider", generation())

        private fun generation(): Long = size.toLong() + if (modifyLatest) 1 else 0

        override suspend fun scan(
            scan: ProviderScan,
            consume: suspend (List<StagedRow>) -> Unit,
        ) {
            if (scan.kind != MediaKind.IMAGE) return
            val first = (scan.delta?.after ?: 0) + 1
            val last = minOf(scan.delta?.through ?: size.toLong(), size.toLong())
            if (scan.delta?.after == size.toLong() && modifyLatest) {
                consume(listOf(staged(size.toLong(), size).copy(generation = generation())))
                return
            }
            var next = first
            while (next <= last) {
                val through = minOf(next + batchSize - 1, last)
                val batch = (next..through).map { staged(it, size).copy(detailed = !scan.idsOnly) }
                maxBatch = maxOf(maxBatch, batch.size)
                consume(batch)
                next = through + 1
            }
        }
    }
}
