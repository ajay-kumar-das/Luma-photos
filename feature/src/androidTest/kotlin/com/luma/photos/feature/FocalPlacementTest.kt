package com.luma.photos.feature

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FocalPlacementTest {
    @Test
    fun onlyTheBoundaryBlockingTheRequiredCorrectionAllowsOverOneRowOfError() {
        assertTrue(focalPlacementAccepted(ROW, ROW.toFloat(), atStart = false, atEnd = false))
        val outside = (ROW + 1).toFloat()
        assertFalse(focalPlacementAccepted(ROW, outside, atStart = true, atEnd = false))
        assertTrue(focalPlacementAccepted(ROW, outside, atStart = false, atEnd = true))
        assertFalse(focalPlacementAccepted(ROW, -outside, atStart = false, atEnd = true))
        assertTrue(focalPlacementAccepted(ROW, -outside, atStart = true, atEnd = false))
        assertFalse(focalPlacementAccepted(0, 0f, atStart = true, atEnd = true))
    }

    private companion object {
        const val ROW = 100
    }
}
