package com.luma.photos.feature

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.abs

private const val STEP_SCALE = 1.46f
private const val HYSTERESIS = 1.24f

internal fun Modifier.timelinePinch(
    navigation: TimelineNavigation,
    resolve: (Offset) -> TimelineTarget?,
    preview: (Offset, Float) -> Unit,
): Modifier =
    pointerInput(navigation) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val gesture = PinchSequence(navigation, resolve, preview)
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    gesture.update(event, viewConfiguration.touchSlop)
                    if (gesture.owned) {
                        event.changes.forEach { it.consume() }
                    } else {
                        val final = awaitPointerEvent(PointerEventPass.Final)
                        if (final.changes.any { it.isConsumed && it.position != it.previousPosition }) gesture.end()
                    }
                } while (event.changes.any { it.pressed })
            } finally {
                preview(Offset.Zero, 1f)
            }
        }
    }

private class PinchSequence(
    val navigation: TimelineNavigation,
    val resolve: (Offset) -> TimelineTarget?,
    val preview: (Offset, Float) -> Unit,
) {
    private val initialStop = navigation.stop
    private var firstSpan: Float? = null
    private var anchor: TimelineTarget? = null
    private var ended = false
    var owned = false
        private set

    fun end() {
        ended = true
    }

    fun update(
        event: androidx.compose.ui.input.pointer.PointerEvent,
        slop: Float,
    ) {
        val pressed = event.changes.filter { it.pressed }
        if (pressed.size > 2 || firstSpan != null && pressed.size < 2) end()
        if (!owned && event.changes.any { it.isConsumed }) end()
        if (ended || pressed.size != 2) return
        val a = pressed.first().position
        val b = pressed.last().position
        val focus = (a + b) / 2f
        val span = (a - b).getDistance()
        if (firstSpan == null) {
            firstSpan = span
            anchor = resolve(focus)
        }
        val start = requireNotNull(firstSpan)
        val target = anchor ?: return
        if (abs(span - start) > slop) owned = true
        if (owned && start > 0f) {
            val focal = target.copy(y = focus.y.toInt())
            preview(focus, navigation.advance(span / start, initialStop, focal))
        }
    }
}

private fun TimelineNavigation.advance(
    raw: Float,
    initialStop: Int,
    anchor: TimelineTarget,
): Float {
    var scale = raw * Math.pow(STEP_SCALE.toDouble(), (initialStop - stop).toDouble()).toFloat()
    while (scale > HYSTERESIS && stop < LAST_STOP) {
        history.clear()
        move(stop + 1, anchor)
        scale /= STEP_SCALE
    }
    while (scale < 1f / HYSTERESIS && stop > 0) {
        history.clear()
        move(stop - 1, anchor)
        scale *= STEP_SCALE
    }
    return scale.coerceIn(1f / HYSTERESIS, HYSTERESIS)
}
