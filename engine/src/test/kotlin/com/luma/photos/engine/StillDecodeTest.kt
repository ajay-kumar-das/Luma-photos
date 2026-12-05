package com.luma.photos.engine

import com.luma.photos.core.ThumbnailSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StillDecodeTest {
    @Test
    fun oversizedPhotoFitsViewportAndPixelBudgetWithoutUpscalingSmallSources() {
        val viewport = ThumbnailSize(2048, 2048)
        val square = fittedSize(12000, 12000, viewport)
        assertTrue(square.width * square.height <= 2_097_152)
        assertEquals(square.width, square.height)
        assertEquals(ThumbnailSize(800, 400), fittedSize(8000, 4000, ThumbnailSize(800, 1200)))
        assertEquals(ThumbnailSize(1, 2048), fittedSize(1, 100000, viewport))
        assertEquals(ThumbnailSize(64, 32), fittedSize(64, 32, viewport))
    }
}
