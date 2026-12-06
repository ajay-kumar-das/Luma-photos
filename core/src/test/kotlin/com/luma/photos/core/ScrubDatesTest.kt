package com.luma.photos.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ScrubDatesTest {
    @Test
    fun fractionUsesCalendarDaysAcrossSpringForwardAndClampsAtBothEnds() {
        val start = LocalDate.parse("2024-03-09")
        val range =
            ScrubDates.from(
                Instant.parse("2024-03-10T02:00:00Z").toEpochMilli(),
                Instant.parse("2024-03-11T18:00:00Z").toEpochMilli(),
                ZoneId.of("America/New_York"),
            )
        assertEquals(start, range.day(-1f))
        assertEquals(start.plusDays(1), range.day(0.5f))
        assertEquals(start.plusDays(2), range.day(2f))
        assertEquals(0.5f, range.fraction(start.plusDays(1)), 0f)
        assertEquals(0f, ScrubDates(start, start).fraction(start), 0f)
        assertThrows(IllegalArgumentException::class.java) { ScrubDates(start.plusDays(1), start) }
    }
}
