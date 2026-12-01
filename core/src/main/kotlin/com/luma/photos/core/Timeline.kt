package com.luma.photos.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

enum class TimelineLevel { YEARS, MONTHS, DAYS, ALL_PHOTOS }

data class TimelineRange(val startMs: Long, val endExclusiveMs: Long) {
    init {
        require(startMs < endExclusiveMs)
    }
}

object TimelineBuckets {
    fun range(
        capturedMs: Long,
        level: TimelineLevel,
        zone: ZoneId,
    ): TimelineRange? {
        if (level == TimelineLevel.ALL_PHOTOS) return null
        val date = Instant.ofEpochMilli(capturedMs).atZone(zone).toLocalDate()
        val start =
            when (level) {
                TimelineLevel.YEARS -> LocalDate.of(date.year, 1, 1)
                TimelineLevel.MONTHS -> date.withDayOfMonth(1)
                else -> date
            }
        val end =
            when (level) {
                TimelineLevel.YEARS -> start.plusYears(1)
                TimelineLevel.MONTHS -> start.plusMonths(1)
                else -> start.plusDays(1)
            }
        return TimelineRange(
            start.atStartOfDay(zone).toInstant().toEpochMilli(),
            end.atStartOfDay(zone).toInstant().toEpochMilli(),
        )
    }
}

data class TimelineViewport(val level: TimelineLevel, val anchor: MediaId?, val offset: Float) {
    init {
        require(offset.isFinite() && offset in 0f..1f)
    }
}
