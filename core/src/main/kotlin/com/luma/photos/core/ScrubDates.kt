package com.luma.photos.core

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToLong

/** Closed range of local calendar days available to the current grant. */
data class ScrubDates(
    val first: LocalDate,
    val last: LocalDate,
) {
    init {
        require(first <= last)
    }

    private val span = last.toEpochDay() - first.toEpochDay()

    fun day(fraction: Float): LocalDate = first.plusDays((span * fraction.coerceIn(0f, 1f).toDouble()).roundToLong())

    fun fraction(day: LocalDate): Float =
        if (span == 0L) 0f else (day.coerceIn(first, last).toEpochDay() - first.toEpochDay()).toFloat() / span

    companion object {
        fun from(
            firstMs: Long,
            lastMs: Long,
            zone: ZoneId,
        ) = ScrubDates(
            Instant.ofEpochMilli(firstMs).atZone(zone).toLocalDate(),
            Instant.ofEpochMilli(lastMs).atZone(zone).toLocalDate(),
        )
    }
}
