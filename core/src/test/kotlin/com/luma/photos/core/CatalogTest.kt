package com.luma.photos.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class CatalogTest {
    @Test
    fun independentMediaGrantsDoNotPromoteSelectionOrDenial() {
        val mixed = CatalogAccess(AccessKind.FULL, AccessKind.SELECTED)
        assertFalse(mixed.denied)
        assertTrue(mixed.selected)
        assertEquals(AccessKind.FULL, mixed.forKind(MediaKind.IMAGE))
        assertEquals(AccessKind.SELECTED, mixed.forKind(MediaKind.VIDEO))
        val denied = CatalogAccess(AccessKind.DENIED, AccessKind.DENIED)
        assertTrue(denied.denied)
        assertFalse(denied.selected)
        assertFalse(CatalogAccess(AccessKind.DENIED, AccessKind.FULL).denied)
        assertTrue(CatalogAccess(AccessKind.SELECTED, AccessKind.DENIED).selected)
    }

    @Test
    fun plansDependOnAccessAndAValidatedPerVolumeCheckpoint() {
        val snapshot = ProviderSnapshot("epoch", 10)
        assertNull(SyncPlan.choose(AccessKind.DENIED, snapshot, snapshot))
        assertEquals(SyncPlan.Selection, SyncPlan.choose(AccessKind.SELECTED, snapshot, snapshot))
        assertEquals(SyncPlan.Snapshot, SyncPlan.choose(AccessKind.FULL, null, snapshot))
        assertEquals(SyncPlan.Snapshot, SyncPlan.choose(AccessKind.FULL, snapshot, ProviderSnapshot("reset", 10)))
        assertEquals(SyncPlan.Snapshot, SyncPlan.choose(AccessKind.FULL, snapshot, ProviderSnapshot("epoch", 9)))
        assertEquals(SyncPlan.Snapshot, SyncPlan.choose(AccessKind.FULL, snapshot, ProviderSnapshot("epoch", null)))
        assertEquals(SyncPlan.Snapshot, SyncPlan.choose(AccessKind.FULL, ProviderSnapshot("epoch", null), snapshot))
        assertEquals(SyncPlan.Unchanged, SyncPlan.choose(AccessKind.FULL, snapshot, snapshot))
        assertEquals(SyncPlan.Delta(10, 11), SyncPlan.choose(AccessKind.FULL, snapshot, ProviderSnapshot("epoch", 11)))
    }

    @Test
    fun keysDistinguishIncarnationsWhileBucketKeysTrackLocalCalendar() {
        val id = MediaId("external_primary", 123)
        val revision = Revision("first", 1, 1, 2)
        val ref = MediaRef(id, revision, MediaIncarnation(MediaKind.IMAGE, 1))
        val summary = MediaSummary(ref, 10, MediaKind.IMAGE)
        val first = CatalogItem(summary)
        val modified = CatalogItem(summary.copy(ref = ref.copy(revision = revision.copy(generation = 2))))
        val reused = CatalogItem(summary.copy(ref = ref.copy(incarnation = MediaIncarnation(MediaKind.IMAGE, 2))))
        assertEquals(first.position, modified.position)
        assertEquals(TimelineEntry(first).stableKey, TimelineEntry(modified).stableKey)
        assertNotEquals(TimelineEntry(first).stableKey, TimelineEntry(reused).stableKey)
        assertNotEquals(
            TimelineEntry(first).stableKey,
            TimelineEntry(
                first.copy(
                    summary =
                        summary.copy(
                            ref = ref.copy(id = id.copy(volume = "card")),
                        ),
                ),
            ).stableKey,
        )
        val range = TimelineRange(0, 24)
        assertEquals(TimelineEntry(first, range, 2).stableKey, TimelineEntry(reused, range, 1).stableKey)
    }

    @Test(expected = IllegalArgumentException::class)
    fun catalogItemRejectsAnIncarnationForADifferentKind() {
        val revision = Revision("first", 1, 1, 2)
        val ref = MediaRef(MediaId("external_primary", 1), revision, MediaIncarnation(MediaKind.VIDEO, 1))
        CatalogItem(MediaSummary(ref, 10, MediaKind.IMAGE))
    }

    @Test
    fun nearestAnchorPrefersNewerOnTiesAndWorksAtLongBounds() {
        val point = TimelinePosition(MediaId("external_primary", 1), 10, "epoch", 1)
        val newer = point.copy(capturedMs = 20)
        val older = point.copy(capturedMs = 0)
        assertNull(nearestTimelinePosition(10, null, null))
        assertEquals(older, nearestTimelinePosition(10, null, older))
        assertEquals(newer, nearestTimelinePosition(10, newer, null))
        assertEquals(newer, nearestTimelinePosition(10, newer, older))
        assertEquals(older, nearestTimelinePosition(8, newer, older))
        assertEquals(older, nearestTimelinePosition(0, newer.copy(capturedMs = Long.MAX_VALUE), older))
        assertEquals(newer, nearestTimelinePosition(0, newer, older.copy(capturedMs = Long.MIN_VALUE)))
    }

    @Test
    fun fallBackDayAndLeapDayUseHalfOpenLocalRanges() {
        val ny = ZoneId.of("America/New_York")
        val fallback = checkNotNull(TimelineBuckets.range(ms("2026-11-01T05:30:00Z"), TimelineLevel.DAYS, ny))
        assertEquals(fallback, TimelineBuckets.range(ms("2026-11-01T06:30:00Z"), TimelineLevel.DAYS, ny))
        assertEquals(25 * 3600_000L, fallback.endExclusiveMs - fallback.startMs)
        assertEquals(
            fallback.endExclusiveMs,
            TimelineBuckets.range(
                fallback.endExclusiveMs,
                TimelineLevel.DAYS,
                ny,
            )?.startMs,
        )
        val kathmandu = ZoneId.of("Asia/Kathmandu")
        val leap = checkNotNull(TimelineBuckets.range(ms("2024-02-29T00:00:00Z"), TimelineLevel.MONTHS, kathmandu))
        assertEquals(ms("2024-01-31T18:15:00Z"), leap.startMs)
        assertEquals(ms("2024-02-29T18:15:00Z"), leap.endExclusiveMs)
        val year = checkNotNull(TimelineBuckets.range(ms("2024-12-31T18:15:00Z"), TimelineLevel.YEARS, kathmandu))
        assertEquals(ms("2024-12-31T18:15:00Z"), year.startMs)
        assertEquals(ms("2025-12-31T18:15:00Z"), year.endExclusiveMs)
    }

    private fun ms(value: String) = Instant.parse(value).toEpochMilli()
}
