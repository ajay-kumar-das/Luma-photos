package com.luma.photos.feature

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.luma.photos.core.TimelineLevel

private const val ZOOM_IN_THRESHOLD = 1.25f
private const val ZOOM_OUT_THRESHOLD = 0.8f

/** Thresholds are reciprocal to keep opposite steps symmetric. */
internal fun timelinePinchTarget(
    level: TimelineLevel,
    scale: Float,
): TimelineLevel? {
    if (!scale.isFinite() || scale <= 0f) return null
    val direction =
        when {
            scale >= ZOOM_IN_THRESHOLD -> 1
            scale <= ZOOM_OUT_THRESHOLD -> -1
            else -> return null
        }
    return TimelineLevel.entries.getOrNull(level.ordinal + direction)
}

/** Pixel distance to the tile rectangle: zero inside, small inside a nearby gutter. */
internal fun focalTileDistanceSquared(focal: Offset, origin: IntOffset, size: IntSize): Float {
    if (!focal.isSpecified || !focal.x.isFinite() || !focal.y.isFinite() || size.width <= 0 || size.height <= 0) {
        return Float.POSITIVE_INFINITY
    }
    val x = focal.x - origin.x
    val y = focal.y - origin.y
    val dx = x - x.coerceIn(0f, size.width.toFloat())
    val dy = y - y.coerceIn(0f, size.height.toFloat())
    return dx * dx + dy * dy
}
