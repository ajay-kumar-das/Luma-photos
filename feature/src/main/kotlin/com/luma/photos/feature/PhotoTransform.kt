package com.luma.photos.feature

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize

internal const val MAX_ZOOM = 4f

internal data class PhotoTransform(val scale: Float = 1f, val offset: Offset = Offset.Zero)

internal class PhotoFrame(val viewport: IntSize, image: IntSize) {
    private val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
    private val fitted = Size(image.width * fit, image.height * fit)
    val center = Offset(viewport.width / 2f, viewport.height / 2f)

    fun transform(
        previous: PhotoTransform,
        factor: Float,
        focus: Offset,
        pan: Offset = Offset.Zero,
    ): PhotoTransform {
        val scale = (previous.scale * factor).coerceIn(1f, MAX_ZOOM)
        val ratio = scale / previous.scale
        val focal = focus - center
        val desired = previous.offset * ratio + focal * (1f - ratio) + pan
        val limitX = ((fitted.width * scale - viewport.width) / 2f).coerceAtLeast(0f)
        val limitY = ((fitted.height * scale - viewport.height) / 2f).coerceAtLeast(0f)
        return PhotoTransform(scale, Offset(desired.x.clamp(limitX), desired.y.clamp(limitY)))
    }
}

private fun Float.clamp(limit: Float): Float = if (limit == 0f) 0f else coerceIn(-limit, limit)
