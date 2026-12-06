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
            var firstSpan = 0f
            val initialStop = navigation.stop
            var tracking = false
            var anchor: TimelineTarget? = null
            var owned = false
            var ended = false
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.size > 2 || tracking && pressed.size < 2) ended = true
                    if (!owned && event.changes.any { it.isConsumed }) ended = true
                    if (!ended && pressed.size == 2) {
                        val a = pressed.first().position
                        val b = pressed.last().position
                        val focus = (a + b) / 2f
                        val span = (a - b).getDistance()
                        if (!tracking) {
                            tracking = true
                            firstSpan = span
                            anchor = resolve(focus)
                        }
                        if (abs(span - firstSpan) > viewConfiguration.touchSlop) owned = anchor != null
                        if (owned && firstSpan > 0f && anchor != null) {
                            val ratio = span / firstSpan
                            preview(focus, navigation.advance(ratio, initialStop, anchor.copy(y = focus.y.toInt())))
                        }
                    }
                    if (owned) event.changes.forEach { it.consume() } else {
                        val final = awaitPointerEvent(PointerEventPass.Final)
                        if (final.changes.any { it.isConsumed && it.position != it.previousPosition }) ended = true
                    }
                } while (pressed.isNotEmpty())
            } finally {
                preview(Offset.Zero, 1f)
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
