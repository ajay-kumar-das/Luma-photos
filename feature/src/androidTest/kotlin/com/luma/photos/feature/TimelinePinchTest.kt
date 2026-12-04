package com.luma.photos.feature

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.luma.photos.core.TimelineLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimelinePinchTest {
    @Test
    fun focalDistanceDistinguishesTileGutterAndEmptySpace() {
        val origin = IntOffset(20, 50)
        val size = IntSize(80, 70)
        assertEquals(0f, focalTileDistanceSquared(Offset(25f, 60f), origin, size), 0f)
        assertEquals(4f, focalTileDistanceSquared(Offset(102f, 60f), origin, size), 0f)
        assertEquals(25f, focalTileDistanceSquared(Offset(103f, 124f), origin, size), 0f)
        assertEquals(Float.POSITIVE_INFINITY, focalTileDistanceSquared(Offset.Unspecified, origin, size), 0f)
    }

    @Test
    fun stepsExactlyOneLevelAndClampsAtEnds() {
        assertEquals(TimelineLevel.MONTHS, timelinePinchTarget(TimelineLevel.YEARS, 3f))
        assertEquals(TimelineLevel.DAYS, timelinePinchTarget(TimelineLevel.MONTHS, 1.25f))
        assertEquals(TimelineLevel.ALL_PHOTOS, timelinePinchTarget(TimelineLevel.DAYS, 1.25f))
        assertNull(timelinePinchTarget(TimelineLevel.ALL_PHOTOS, 2f))
        assertEquals(TimelineLevel.DAYS, timelinePinchTarget(TimelineLevel.ALL_PHOTOS, 0.8f))
        assertEquals(TimelineLevel.MONTHS, timelinePinchTarget(TimelineLevel.DAYS, 0.8f))
        assertEquals(TimelineLevel.YEARS, timelinePinchTarget(TimelineLevel.MONTHS, 0.1f))
        assertNull(timelinePinchTarget(TimelineLevel.YEARS, 0.1f))
    }

    @Test
    fun ignoresJitterAndInvalidScales() {
        for (scale in listOf(0.81f, 1f, 1.24f, 0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertNull(timelinePinchTarget(TimelineLevel.DAYS, scale))
        }
    }
}
