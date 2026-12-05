package com.luma.photos.feature

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.dp
import kotlin.math.abs

private const val DISMISS_FRACTION = 0.18f
private const val MIN_DISMISS_DP = 80
private const val DIRECTION_RATIO = 1.5f

internal suspend fun PointerInputScope.photoGestures(
    frame: PhotoFrame,
    current: () -> PhotoTransform,
    update: (PhotoTransform) -> Unit,
    dismiss: () -> Unit,
    info: () -> Unit,
) {
    val threshold = maxOf(MIN_DISMISS_DP.dp.toPx(), size.height * DISMISS_FRACTION)
    awaitEachGesture {
        val down = awaitFirstDown()
        val downSwipe = DismissSwipe(down.position, current().scale == 1f, viewConfiguration.touchSlop)
        val upSwipe = DismissSwipe(-down.position, current().scale == 1f, viewConfiguration.touchSlop)
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed } || event.changes.size > 2) break
            val first = event.changes.first()
            if (event.changes.size > 1) {
                downSwipe.disable()
                upSwipe.disable()
            }
            val pressed = event.changes.any { it.pressed }
            if (pressed) {
                val focus = event.calculateCentroid(useCurrent = false)
                if (focus != Offset.Unspecified) {
                    update(frame.transform(current(), event.calculateZoom(), focus, event.calculatePan()))
                }
            }
            val downReady = downSwipe.observe(first.position, threshold)
            val upReady = upSwipe.observe(-first.position, threshold)
            if (!pressed && downReady) dismiss()
            if (!pressed && upReady) info()
            event.changes.forEach { it.consume() }
        } while (pressed)
    }
}

private class DismissSwipe(private val start: Offset, private var eligible: Boolean, private val slop: Float) {
    private var downward = false
    private var furthest = 0f

    fun disable() {
        eligible = false
    }

    fun observe(
        position: Offset,
        threshold: Float,
    ): Boolean {
        if (!eligible) return false
        val delta = position - start
        val horizontal = abs(delta.x)
        if (!downward && delta.getDistance() > slop) {
            downward = delta.y > horizontal * DIRECTION_RATIO
            eligible = downward
        }
        furthest = maxOf(furthest, delta.y)
        if (furthest - delta.y > slop || (downward && horizontal > delta.y)) disable()
        return eligible && downward && delta.y >= threshold && delta.y > horizontal * DIRECTION_RATIO
    }
}
