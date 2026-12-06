package com.luma.photos.feature

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition

internal const val LAST_STOP = 4
internal const val WIDE_COLUMNS = 3
internal const val DENSE_COLUMNS = 5

private fun initialStop(level: TimelineLevel) = if (level == TimelineLevel.ALL_PHOTOS) LAST_STOP else level.ordinal

internal data class TimelineTarget(
    val position: TimelinePosition,
    val y: Int,
    val tileFraction: Float = 0f,
) {
    fun matches(entry: TimelineEntry): Boolean =
        entry.media.position == position ||
            entry.anchorResolution?.requested == position ||
            entry.range?.let { position.capturedMs in it.startMs until it.endExclusiveMs } == true
}

internal data class TimelineReturn(
    val stop: Int,
    val position: TimelinePosition?,
    val fraction: Float,
)

internal class TimelineNavigation(
    private val model: LibraryViewModel,
    val access: LibraryAccess.Available,
    val zone: java.time.ZoneId,
) {
    private val restored =
        when (val level = model.level.value) {
            TimelineLevel.ALL_PHOTOS -> model.photoStop
            else -> initialStop(level)
        }
    var stop by mutableIntStateOf(restored)
        private set
    var ticket by mutableIntStateOf(0)
        private set
    var target: TimelineTarget? = null
        private set
    val history = mutableStateListOf<TimelineReturn>()

    fun seek(position: TimelinePosition) {
        target = TimelineTarget(position, 0)
        model.jumpTo(position, 0f)
        ticket++
    }

    fun releaseTarget() {
        target = null
    }

    fun current(ticket: Int): Boolean = this.ticket == ticket && model.access.value == access && model.browser === this

    fun density(): Boolean {
        val next = if (stop == LAST_STOP) LAST_STOP - 1 else LAST_STOP
        move(next, model.viewportPosition?.let { TimelineTarget(it, 0) })
        return true
    }

    fun pick(level: TimelineLevel) {
        history.clear()
        move(initialStop(level), model.viewportPosition?.let { TimelineTarget(it, 0) })
    }

    fun drill(
        entry: TimelineEntry,
        top: Pair<TimelineEntry, Float>?,
    ) {
        if (stop >= TimelineLevel.ALL_PHOTOS.ordinal) return
        val position = top?.first?.media?.position ?: model.viewportPosition
        history.add(TimelineReturn(stop, position, top?.second ?: model.viewportFraction))
        move(stop + 1, TimelineTarget(entry.media.position, 0))
    }

    fun back() {
        val previous = history.removeAt(history.lastIndex)
        move(previous.stop, null)
        model.jumpTo(previous.position, previous.fraction)
    }

    fun move(
        next: Int,
        focus: TimelineTarget?,
    ) {
        if (next == stop) return
        target = focus
        if (focus != null) model.jumpTo(focus.position, 0f)
        if (next >= TimelineLevel.ALL_PHOTOS.ordinal) model.photoStop = next
        stop = next
        ticket++
        model.setLevel(TimelineLevel.entries[next.coerceAtMost(TimelineLevel.ALL_PHOTOS.ordinal)])
    }
}
