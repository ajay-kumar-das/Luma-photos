package com.luma.photos.data

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import com.luma.photos.core.ProviderSnapshot
import com.luma.photos.core.TimelineLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class CatalogIntegrationTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val primary = "external_primary"
    private val card = "removable"
    private val all = CatalogAccess(AccessKind.FULL, AccessKind.FULL)
    private val limited = CatalogAccess(AccessKind.FULL, AccessKind.SELECTED)
    private val denied = CatalogAccess(AccessKind.DENIED, AccessKind.DENIED)
    private val provider = FakeCatalogProvider()
    private lateinit var database: CatalogDatabase
    private lateinit var sync: CatalogSynchronizer
    private var permissions = all
    private var selection = 0

    @Before
    fun setup() {
        database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        sync = CatalogSynchronizer(database, provider) { permissions }
    }

    @After
    fun cleanup() = database.close()

    @Test
    fun deltaDetectsInsertsUpdatesDeletesAndCrossVolumeIdCollisions() =
        runBlocking {
            provider.rows = listOf(row(primary, 1), row(primary, 2), row(card, 1))
            assertEquals(1L, provider.requireFixture(primary, 1).rowId)
            assertEquals(listOf(primary to 2L, primary to 1L, card to 1L), keys(ready()))
            provider.generation = 2
            provider.rows = listOf(row(primary, 1, 2, captured = 20), row(primary, 3, 2), row(card, 1))
            val result = ready()
            assertEquals(listOf(primary to 1L, primary to 3L, card to 1L), keys(result))
            assertEquals(2L, database.sync().checkpoint(primary, IMAGE_KIND)?.generation)
            assertTrue(provider.scans.any { it.idsOnly })
            assertTrue(provider.scans.any { it.delta?.after == 1L && it.delta.through == 2L })
            val scansBefore = provider.scans.size
            assertEquals(keys(result), keys(ready()))
            assertEquals(scansBefore, provider.scans.size)
        }

    @Test
    fun wideningSelectedVideoAccessRebuildsMembershipAndMetadataAtTheSameGeneration() =
        runBlocking {
            val first = row(primary, 1, kind = VIDEO_KIND)
            val second = row(primary, 2, kind = VIDEO_KIND)
            provider.rows = listOf(first, second, row(primary, 3))
            ready()
            permissions = limited
            provider.rows = listOf(first.copy(capturedMs = 50), row(primary, 3))
            val selected = ready()
            assertEquals(listOf(1L, 3L), keys(selected).map { it.second })
            assertNull(database.sync().checkpoint(primary, VIDEO_KIND))
            assertEquals(1L, database.sync().checkpoint(primary, IMAGE_KIND)?.generation)
            assertEquals(listOf(1L, 3L, 2L), keys(CatalogView(all, setOf(primary), "unused")).map { it.second })
            provider.rows = listOf(second, row(primary, 3))
            assertEquals(listOf(3L, 2L), keys(ready()).map { it.second })
            permissions = all
            provider.rows = listOf(first.copy(capturedMs = 25), row(primary, 3))
            val widened = ready()
            assertEquals(listOf(1L, 3L), keys(widened).map { it.second })
            val firstPage = TimelineQuery(widened).page(Direction.OLDER, null, false, 1)
            val firstRow = database.timeline().rows(firstPage).single()
            assertEquals(25L, firstRow.capturedMs)
            assertEquals(1L, database.sync().checkpoint(primary, VIDEO_KIND)?.generation)
        }

    @Test
    fun fullyDeniedRefreshRevokesCheckpointsEvenAcrossDetachedVolumes() =
        runBlocking {
            provider.rows = listOf(row(primary, 1), row(card, 1), row(primary, 2, kind = VIDEO_KIND))
            ready()
            provider.mounted = setOf(primary)
            permissions = denied
            assertEquals(Outcome.Error(Failure.DENIED), runSync())
            assertNull(database.sync().checkpoint(card, IMAGE_KIND))
            assertNull(database.sync().checkpoint(primary, VIDEO_KIND))
            assertEquals(3, keys(CatalogView(all, setOf(primary, card), "unfiltered")).size)
            provider.mounted = setOf(primary, card)
            permissions = all
            provider.rows = listOf(row(card, 1, captured = 100))
            assertEquals(listOf(card to 1L), keys(ready()))
        }

    @Test
    fun selectedCrossKindReplacementInvalidatesDisplacedFullCheckpoint() =
        runBlocking {
            provider.rows = listOf(row(primary, 1))
            ready()
            permissions = limited
            provider.rows = listOf(row(primary, 1, kind = VIDEO_KIND))
            assertEquals(listOf(primary to 1L), keys(ready()))
            assertNull(database.sync().checkpoint(primary, IMAGE_KIND))
            permissions = all
            provider.rows = listOf(row(primary, 1, captured = 100))
            val restored = ready()
            val restoredPage = TimelineQuery(restored).page(Direction.OLDER, null, false, 1)
            val restoredRow = database.timeline().rows(restoredPage).single()
            assertEquals(IMAGE_KIND, restoredRow.kind)
            assertEquals(100L, restoredRow.capturedMs)
        }

    @Test
    fun providerResetReplacesIncarnationAndCardRemovalOnlyHidesCatalogRows() =
        runBlocking {
            provider.rows = listOf(row(primary, 1), row(card, 1))
            val first = ready()
            provider.mounted = setOf(primary)
            assertEquals(listOf(primary to 1L), keys(ready()))
            assertEquals(1L, database.sync().checkpoint(card, IMAGE_KIND)?.generation)
            provider.version = "reset"
            provider.generation = 0
            provider.mounted = setOf(primary, card)
            provider.rows = listOf(row(primary, 1, 0, captured = 30).copy(incarnation = 8))
            val reset = ready()
            assertEquals(listOf(primary to 1L), keys(reset))
            val reused = database.timeline().rows(TimelineQuery(reset).page(Direction.OLDER, null, false, 1)).single()
            assertEquals("reset", reused.providerEpoch)
            assertEquals(8L, reused.incarnation)
            val former = row(primary, 1).let { first.copy(volumes = setOf(it.volume)) }
            assertEquals(1, keys(former).size)
        }

    @Test
    fun api29ReconcilesAndDoesNotTreatAProviderFailureAsDeletion() =
        runBlocking {
            provider.generation = null
            provider.rows = listOf(row(primary, 1, null), row(primary, 2, null))
            val prior = ready()
            provider.rows = listOf(row(primary, 2, null, captured = 25))
            provider.afterFirstBatch = { throw IOException("injected query failure") }
            assertEquals(Outcome.Error(Failure.RETRYABLE), runSync())
            assertEquals(listOf(2L, 1L), keys(prior).map { it.second })
            provider.afterFirstBatch = {}
            assertEquals(listOf(2L), keys(ready()).map { it.second })
            assertFalse(provider.scans.any { it.idsOnly || it.delta != null })
        }

    @Test
    fun validationAfterWritesRollsBackRowsAndCheckpointsOnPermissionRevocation() =
        runBlocking {
            provider.rows = listOf(row(primary, 1))
            val before = ready()
            provider.generation = 2
            provider.rows = listOf(row(primary, 2, 2))
            // Initial stamp, before publish, after writes. Two mounted volumes are read at each boundary.
            var snapshots = 0
            provider.onSnapshot = { if (++snapshots == 5) permissions = denied }
            assertEquals(Outcome.Error(Failure.STALE), runSync())
            assertEquals(listOf(primary to 1L), keys(before))
            assertNull(database.sync().checkpoint(primary, IMAGE_KIND))
        }

    @Test
    fun olderGenerationIsRejectedWhenProviderChangesMidScan() =
        runBlocking {
            provider.rows = listOf(row(primary, 1))
            val first = ready()
            provider.generation = 2
            provider.rows = listOf(row(primary, 2, 2))
            provider.afterFirstBatch = { provider.generation = 3 }
            assertEquals(Outcome.Error(Failure.STALE), runSync())
            assertEquals(keys(first), listOf(primary to 1L))
            assertEquals(1L, database.sync().checkpoint(primary, IMAGE_KIND)?.generation)
        }

    @Test
    fun cancellationLeavesOnlyStageAndTheNextWriterStartsFresh() =
        runBlocking {
            provider.rows = listOf(row(primary, 1))
            val first = ready()
            provider.generation = 2
            provider.rows = listOf(row(primary, 2, 2))
            val staged = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            provider.afterFirstBatch = {
                staged.complete(Unit)
                release.await()
            }
            val cancelled = async { runSync() }
            staged.await()
            val next = async { runSync() }
            cancelled.cancelAndJoin()
            assertEquals(listOf(primary to 1L), keys(first))
            assertEquals(1L, database.sync().checkpoint(primary, IMAGE_KIND)?.generation)
            release.complete(Unit)
            val result = (next.await() as Outcome.Ok).value
            assertEquals(listOf(primary to 2L), keys(result))
            assertEquals(1, provider.peakScans)
        }

    @Test
    fun groupsAndKeysetPagingHaveStableBoundariesAndQueryPlans() =
        runBlocking {
            val day = Instant.parse("2024-02-29T10:00:00Z").toEpochMilli()
            provider.rows =
                listOf(
                    row(primary, 1, captured = day), row(primary, 2, captured = day),
                    row(card, 1, captured = day), row(card, 2, captured = day - 86400_000L),
                )
            val view = ready()
            val query = TimelineQuery(view)
            val zone = ZoneId.of("America/New_York")
            val source = CatalogPagingSource(database, query, TimelineLevel.ALL_PHOTOS, zone)
            val first = source.load(PagingSource.LoadParams.Refresh(null, 2, false)) as PagingSource.LoadResult.Page
            val append = PagingSource.LoadParams.Append(checkNotNull(first.nextKey), 2, false)
            val second = source.load(append) as PagingSource.LoadResult.Page
            assertEquals(
                listOf(primary to 2L, primary to 1L, card to 1L, card to 2L),
                (first.data + second.data).map {
                    it.media.position.id.volume to it.media.position.id.rowId
                },
            )
            val prepend =
                source.load(
                    PagingSource.LoadParams.Prepend(checkNotNull(second.prevKey), 2, false),
                ) as PagingSource.LoadResult.Page
            assertEquals(first.data, prepend.data)
            for (level in listOf(TimelineLevel.YEARS, TimelineLevel.MONTHS, TimelineLevel.DAYS)) {
                val grouped =
                    CatalogPagingSource(database, query, level, zone)
                        .load(PagingSource.LoadParams.Refresh(null, 5, false)) as PagingSource.LoadResult.Page
                val expected = if (level == TimelineLevel.DAYS) listOf(3, 1) else listOf(4)
                assertEquals(expected, grouped.data.map { it.count })
                assertEquals(primary, grouped.data.first().media.position.id.volume)
                val entry = grouped.data.first()
                assertEquals(entry.count, TimelineRepository(database).count(view, checkNotNull(entry.range)))
            }
            val sql = query.edge(day, Direction.OLDER, true)
            val args = arrayOf<Any>(primary, card, day)
            val plan = SimpleSQLiteQuery("EXPLAIN QUERY PLAN ${sql.sql}", args)
            database.openHelper.readableDatabase.query(plan).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertTrue(cursor.getString(3).contains("index_media_capturedMs_volume_rowId"))
                do {
                    assertFalse(cursor.getString(3).contains("TEMP B-TREE"))
                } while (cursor.moveToNext())
            }
        }

    @Test
    fun aWriteInvalidatesThePagerAndAReusedAnchorFallsBackToNearestVisibleMedia() =
        runBlocking {
            provider.rows = listOf(row(primary, 1, captured = 100), row(primary, 2, captured = 80))
            val view = ready()
            val zone = ZoneId.of("UTC")
            val query = TimelineQuery(view)
            val first = query.page(Direction.OLDER, null, false, 1)
            val original = database.timeline().rows(first).single().item().position
            val firstGeneration = CompletableDeferred<Unit>()
            val repository = TimelineRepository(database)
            val pageFlow = repository.timeline(view, TimelineLevel.ALL_PHOTOS, zone, { original }) { true }
            val generations =
                async {
                    pageFlow.onEach { firstGeneration.complete(Unit) }.take(2).toList()
                }
            withTimeout(5000) { firstGeneration.await() }
            provider.version = "rebuilt"
            provider.generation = 2
            provider.rows = listOf(row(primary, 1, 2, captured = 500), row(primary, 2, 2, captured = 80))
            val nextView = ready()
            assertEquals(2, withTimeout(5000) { generations.await().size })
            val source = CatalogPagingSource(database, TimelineQuery(nextView), TimelineLevel.ALL_PHOTOS, zone)
            val request = PagingSource.LoadParams.Refresh(original, 10, false)
            val page = source.load(request) as PagingSource.LoadResult.Page
            assertEquals(2L, page.data.first().media.position.id.rowId)
        }

    @Test
    fun groupedRefreshReturnsTheResolvedAnchorAlongsideTheRepresentative() =
        runBlocking {
            provider.rows = listOf(row(primary, 1, captured = 100), row(primary, 2, captured = 80))
            val original = ready()
            val zone = ZoneId.of("UTC")
            val query = TimelineQuery(original)
            val anchor = database.timeline().rows(query.edge(80, Direction.OLDER, true)).single().item().position
            val request = PagingSource.LoadParams.Refresh(anchor, 10, false)
            val initial =
                CatalogPagingSource(database, query, TimelineLevel.DAYS, zone).load(request)
                    as PagingSource.LoadResult.Page
            assertEquals(1L, initial.data.single().media.position.id.rowId)
            assertEquals(anchor, initial.data.single().anchorResolution?.resolved)
            provider.generation = 2
            val replacement = row(primary, 2, 2, captured = 600).copy(incarnation = 2)
            provider.rows = listOf(replacement, row(primary, 3, 2, captured = 81))
            val refreshed =
                CatalogPagingSource(database, TimelineQuery(ready()), TimelineLevel.DAYS, zone).load(request)
                    as PagingSource.LoadResult.Page
            val entry = refreshed.data.single()
            assertEquals(2L, entry.media.position.id.rowId)
            assertEquals(anchor, entry.anchorResolution?.requested)
            assertEquals(3L, entry.anchorResolution?.resolved?.id?.rowId)
        }

    @Test
    fun identicalSnapshotSkipsUnchangedHotRows() =
        runBlocking {
            val snapshot = row(primary, 1, generation = null)
            provider.generation = null
            provider.rows = listOf(snapshot)
            val view = ready()
            database.sync().stage(listOf(snapshot))
            assertEquals(0, database.sync().updateExisting(primary, IMAGE_KIND, view.versions.getValue(primary), null))
            database.sync().stage(listOf(snapshot.copy(capturedMs = 50)))
            assertEquals(1, database.sync().updateExisting(primary, IMAGE_KIND, view.versions.getValue(primary), null))
        }

    private suspend fun ready(): CatalogView = (runSync() as Outcome.Ok).value

    private suspend fun runSync() = sync.synchronize(permissions, (++selection).toString()) { true }

    private suspend fun keys(view: CatalogView): List<Pair<String, Long>> =
        database.timeline().rows(TimelineQuery(view).page(Direction.OLDER, null, false, 20))
            .map { it.volume to it.rowId }

    private fun row(
        volume: String,
        id: Long,
        generation: Long? = 1,
        captured: Long = 10,
        kind: Int = IMAGE_KIND,
    ) = StagedRow(volume, id, kind, captured, generation, 1, 1, 100, true)

    private inner class FakeCatalogProvider : CatalogProvider {
        var rows = emptyList<StagedRow>()
        var mounted = setOf(primary, card)
        var generation: Long? = 1
        var version = "first"
        var afterFirstBatch: suspend () -> Unit = {}
        var onSnapshot: () -> Unit = {}
        val scans = mutableListOf<ProviderScan>()
        var peakScans = 0
        private var active = 0

        override suspend fun volumes() = mounted

        override suspend fun snapshot(volume: String): ProviderSnapshot {
            onSnapshot()
            return ProviderSnapshot(version, generation)
        }

        override suspend fun scan(
            scan: ProviderScan,
            consume: suspend (List<StagedRow>) -> Unit,
        ) {
            scans += scan
            active++
            peakScans = maxOf(peakScans, active)
            try {
                val found =
                    rows.filter { row ->
                        row.volume == scan.volume && row.kind == scan.kind.code &&
                            (
                                scan.delta == null || checkNotNull(row.generation) in
                                    (scan.delta.after + 1)..scan.delta.through
                            )
                    }
                if (found.isEmpty()) return
                consume(if (scan.idsOnly) found.map { it.copy(detailed = false) } else found)
                afterFirstBatch()
            } finally {
                active--
            }
        }
    }
}
