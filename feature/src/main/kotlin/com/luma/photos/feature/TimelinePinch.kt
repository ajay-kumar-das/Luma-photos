package com.luma.photos.feature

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
