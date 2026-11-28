package com.luma.photos.core
import org.junit.Assert.assertEquals
import org.junit.Test

class ThumbnailSizeTest {
    @Test fun validBounds() {
        assertEquals(2048, ThumbnailSize(1, 2048).height)
    }

    @Test(expected = IllegalArgumentException::class)
    fun zeroWidth() {
        ThumbnailSize(0, 1)
    }

    @Test(expected = IllegalArgumentException::class)
    fun oversized() {
        ThumbnailSize(2049, 1)
    }
}
