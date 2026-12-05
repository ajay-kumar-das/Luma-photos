package com.luma.photos.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class TimelineTest {
    private val zone = ZoneId.of("America/New_York")
    private val timestamp = Instant.parse("2026-03-08T15:00:00Z").toEpochMilli()

    @Test
    fun dayRespectsDaylightSaving() {
        val range = requireNotNull(TimelineBuckets.range(timestamp, TimelineLevel.DAYS, zone))
        assertEquals(23L * 60 * 60 * 1000, range.endExclusiveMs - range.startMs)
    }

    @Test
    fun monthAndYearUseLocalCalendar() {
        val month = requireNotNull(TimelineBuckets.range(timestamp, TimelineLevel.MONTHS, zone))
        val year = requireNotNull(TimelineBuckets.range(timestamp, TimelineLevel.YEARS, zone))
        assertEquals(Instant.parse("2026-03-01T05:00:00Z").toEpochMilli(), month.startMs)
        assertEquals(Instant.parse("2026-01-01T05:00:00Z").toEpochMilli(), year.startMs)
        assertNull(TimelineBuckets.range(timestamp, TimelineLevel.ALL_PHOTOS, zone))
    }

    @Test
    fun viewportPreservesAnchor() {
        val id = MediaId("external_primary", 1)
        assertEquals(id, TimelineViewport(TimelineLevel.MONTHS, id, 0.5f).anchor)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidOffset() {
        TimelineViewport(TimelineLevel.DAYS, null, Float.NaN)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyRange() {
        TimelineRange(1, 1)
    }
}
