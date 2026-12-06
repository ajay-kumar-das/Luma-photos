package com.luma.photos.feature

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.luma.photos.core.TimelineEntry
import kotlin.math.roundToInt

private const val STEP_SCALE = 1.46f
private const val HYSTERESIS = 1.24f

internal fun Modifier.timelinePinch(
    navigation: TimelineNavigation,
    resolve: (Offset) -> TimelineEntry?,
    preview: (Offset, Float) -> Unit,
): Modifier =
    pointerInput(navigation) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var previous = 0f
            var scale = 1f
            var anchor: TimelineTarget? = null
            var owned = false
            var ended = false
            try {
                do {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.size > 2 || owned && pressed.size < 2) ended = true
                    if (!ended && pressed.size == 2) {
                        val a = pressed.first().position
                        val b = pressed.last().position
                        val focus = (a + b) / 2f
                        val span = (a - b).getDistance()
                        if (!owned) {
                            owned = true
                            navigation.history.clear()
                            anchor = resolve(focus)?.let { TimelineTarget(it.media.position, focus.y.roundToInt()) }
                        }
                        if (previous > 0f && span > 0f && anchor != null) {
                            scale = navigation.advance(scale * span / previous, anchor)
                            preview(focus, scale)
                        }
                        previous = span
                    }
                    if (owned) event.changes.forEach { it.consume() }
                } while (pressed.isNotEmpty())
            } finally {
                preview(Offset.Zero, 1f)
            }
        }
    }

private fun TimelineNavigation.advance(
    raw: Float,
    anchor: TimelineTarget,
): Float {
    var scale = raw
    while (scale > HYSTERESIS && stop < LAST_STOP) {
        move(stop + 1, anchor)
        scale /= STEP_SCALE
    }
    while (scale < 1f / HYSTERESIS && stop > 0) {
        move(stop - 1, anchor)
        scale *= STEP_SCALE
    }
    return scale.coerceIn(1f / HYSTERESIS, HYSTERESIS)
}
