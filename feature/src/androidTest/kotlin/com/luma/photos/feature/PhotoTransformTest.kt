package com.luma.photos.feature

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoTransformTest {
    @Test
    fun rotatingViewportChangesWhichAxisCanPan() {
        val image = IntSize(600, 400)
        val portrait = PhotoFrame(IntSize(300, 600), image)
        val landscape = PhotoFrame(IntSize(600, 300), image)
        val drag = Offset(1000f, 1000f)
        assertEquals(Offset(150f, 0f), portrait.transform(PhotoTransform(), 2f, portrait.center, drag).offset)
        assertEquals(Offset(150f, 150f), landscape.transform(PhotoTransform(), 2f, landscape.center, drag).offset)
    }

    @Test
    fun focalPointSurvivesScaleAndTranslationUntilActualContentReachesItsEdge() {
        val viewport = IntSize(400, 400)
        val frame = PhotoFrame(viewport, viewport)
        val focus = Offset(260f, 150f)
        val pan = Offset(9f, -7f)
        val enlarged = frame.transform(PhotoTransform(), 2f, focus, pan)
        assertEquals(focus + pan, frame.center + (focus - frame.center) * enlarged.scale + enlarged.offset)
        assertEquals(PhotoTransform(), frame.transform(enlarged, 0.1f, focus))
    }

    @Test
    fun wideAndTallContentStayCenteredOnLetterboxedAxis() {
        val viewport = IntSize(400, 400)
        val pan = Offset(10000f, -10000f)
        for (factor in listOf(1f, 2f, 3f, 4f, 10f)) {
            val scale = factor.coerceAtMost(MAX_ZOOM)
            val edge = (scale - 1f) * 200f
            val wide = PhotoFrame(viewport, IntSize(8000, 200))
            val tall = PhotoFrame(viewport, IntSize(200, 8000))
            assertEquals(Offset(edge, 0f), wide.transform(PhotoTransform(), factor, wide.center, pan).offset)
            assertEquals(Offset(0f, 0f - edge), tall.transform(PhotoTransform(), factor, tall.center, pan).offset)
        }
    }
}
