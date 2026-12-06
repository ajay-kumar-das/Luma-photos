package com.luma.photos

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.swipe
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant

class LibraryResumeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun resumeWithPlatformGrantRendersPublishedJpegAndReconcilesRemovalOnNextResume() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        grantLibraryAccess(instrumentation)
        val resolver = context.contentResolver
        val instant = Instant.parse("2020-08-17T12:00:00Z")
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "luma-resume.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_TAKEN, instant.toEpochMilli())
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = checkNotNull(resolver.insert(collection, values))
        val neighbors = mutableListOf<Uri>()
        var removed = false
        try {
            publishRedJpeg(resolver, uri)
            writeCameraModel(resolver, uri)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            seedNeighbors(resolver, collection, instant, neighbors)
            val tile = generatedPhoto(uri)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                compose.onAllNodesWithContentDescription("Photo,", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(tile).assertDoesNotExist()
            compose.onNode(hasScrollAction()).performScrollToNode(tile)
            waitForRed(tile)
            viewerRoundTrip(tile)
            compose.onNode(tile).performClick()
            waitForRed("Full-screen photo")
            compose.onNodeWithText("Zoom in").performClick()
            removed = resolver.delete(uri, null, null) == 1
            assertTrue(removed)
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                compose.onAllNodesWithText("This photo is no longer available.").fetchSemanticsNodes().isNotEmpty()
            }
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                val empty = compose.onAllNodesWithText("No accessible photos or videos.").fetchSemanticsNodes()
                val photos = compose.onAllNodesWithContentDescription("Photo,", substring = true).fetchSemanticsNodes()
                (empty.isNotEmpty() || photos.isNotEmpty()) &&
                    compose.onAllNodes(tile).fetchSemanticsNodes().isEmpty()
            }
            compose.jumpToOldestDate()
            waitForRed(generatedPhoto(neighbors.first()))
        } finally {
            if (!removed) resolver.delete(uri, null, null)
            neighbors.forEach { resolver.delete(it, null, null) }
        }
    }

    @Test
    fun generatedHeicAndJpegRenderInTileAndViewer() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        grantLibraryAccess(instrumentation)
        val resolver = instrumentation.targetContext.contentResolver
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        for ((name, mime) in listOf("control.heic" to "image/heic", "control.jpg" to "image/jpeg")) {
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val uri = checkNotNull(resolver.insert(collection, values))
            try {
                instrumentation.context.assets.open(name).use { input ->
                    checkNotNull(resolver.openOutputStream(uri)).use { output -> input.copyTo(output) }
                }
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                val scenario = compose.activityRule.scenario
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                val tile = generatedPhoto(uri)
                waitForRed(tile)
                compose.onNode(tile).performClick()
                waitForRed("Full-screen photo")
                scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            } finally {
                resolver.delete(uri, null, null)
            }
        }
    }

    @Test
    fun unreadableImageStillOpensInfo() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        grantLibraryAccess(instrumentation)
        val resolver = instrumentation.targetContext.contentResolver
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "malformed.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(resolver.insert(collection, values))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write(byteArrayOf(1, 2, 3)) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val scenario = compose.activityRule.scenario
            scenario.moveToState(Lifecycle.State.CREATED)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                compose.onAllNodesWithText("Preview unavailable").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(generatedPhoto(uri)).performClick()
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                compose.onAllNodesWithText("This image could not be decoded.").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Info").performClick()
            compose.onNodeWithText("malformed.jpg").assertExists()
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    private fun seedNeighbors(
        resolver: ContentResolver,
        collection: Uri,
        date: Instant,
        owned: MutableList<Uri>,
    ) {
        for (index in -NEIGHBORS_PER_SIDE..NEIGHBORS_PER_SIDE) {
            if (index == 0) continue
            val captured = date.plus(index.toLong(), java.time.temporal.ChronoUnit.DAYS)
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "luma-neighbor-$index.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_TAKEN, captured.toEpochMilli())
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val neighbor = checkNotNull(resolver.insert(collection, values))
            owned.add(neighbor)
            publishRedJpeg(resolver, neighbor)
            resolver.update(neighbor, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
    }

    private fun viewerRoundTrip(matcher: SemanticsMatcher) {
        val scenario = compose.activityRule.scenario
        val tile = compose.onNode(matcher)
        val before = tile.fetchSemanticsNode().boundsInRoot
        tile.performClick()
        waitForRed("Full-screen photo")
        compose.onNodeWithText("Info").performClick()
        compose.onNodeWithText("Photo information").assertExists()
        scenario.recreate()
        waitForRed("Full-screen photo")
        compose.onNodeWithText("Photo information").assertDoesNotExist()
        verifyInfoGestures()
        verifyViewerGestures()
        val photo = compose.onNodeWithContentDescription("Full-screen photo")
        photo.performTouchInput {
            down(0, center)
            down(1, center + Offset(width * FINGER_GAP, 0f))
            up(1)
            moveTo(0, Offset(center.x, height * SWIPE_END))
            up(0)
        }
        photo.assertExists()
        photo.performTouchInput {
            down(center)
            moveTo(Offset(center.x, height * SWIPE_END))
            cancel()
        }
        photo.assertExists()
        photo.performTouchInput {
            down(center)
            moveTo(Offset(center.x, height * SWIPE_END))
            up()
        }
        waitForRed(matcher)
        assertEquals(before, tile.fetchSemanticsNode().boundsInRoot)
        tile.performClick()
        waitForRed("Full-screen photo")
        compose.onNodeWithText("Zoom in").performClick()
        scenario.recreate()
        waitForRed("Full-screen photo")
        compose.onNodeWithText("Reset zoom").assertIsNotEnabled()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForRed(matcher)
        assertEquals(before, tile.fetchSemanticsNode().boundsInRoot)
    }

    private fun verifyInfoGestures() {
        val photo = compose.onNodeWithContentDescription("Full-screen photo")

        fun swipeUp() =
            photo.performTouchInput {
                down(center)
                moveTo(Offset(center.x, height * (1f - SWIPE_END)))
                up()
            }
        compose.onNodeWithText("Zoom in").performClick()
        swipeUp()
        compose.onNodeWithText("Photo information").assertDoesNotExist()
        compose.onNodeWithText("Reset zoom").performClick()
        swipeUp()
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithText("Generated Camera").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("image/jpeg").assertExists()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.onNodeWithText("Photo information").assertDoesNotExist()
        photo.assertExists()
        val distance = photo.fetchSemanticsNode().boundsInRoot.height * SWIPE_END
        compose.onNodeWithText("Info").performClick()
        compose.onNodeWithText("Photo information").performTouchInput {
            swipe(center, center + Offset(0f, distance))
        }
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithText("Photo information").fetchSemanticsNodes().isEmpty()
        }
        photo.assertExists()
    }

    private fun verifyViewerGestures() {
        val photo = compose.onNodeWithContentDescription("Full-screen photo")
        val bounds = photo.fetchSemanticsNode().boundsInRoot
        val side = minOf(bounds.width, bounds.height)
        val landmark = Offset(bounds.width / 2 + side * LANDMARK_OFFSET, bounds.height / 2)

        fun greenAt(point: Offset): Boolean {
            val pixels = photo.captureToImage().toPixelMap()
            val pixel = pixels[point.x.toInt(), point.y.toInt()]
            return pixel.green > COLOR_HIGH && pixel.red < COLOR_LOW
        }
        assertTrue(greenAt(landmark))
        photo.performTouchInput {
            val gap = Offset(side * FINGER_GAP, 0f)
            down(0, landmark - gap)
            down(1, landmark + gap)
            updatePointerTo(0, landmark - gap * 2f)
            updatePointerTo(1, landmark + gap * 2f)
            move()
            up(1)
            up(0)
        }
        compose.onNodeWithText("Reset zoom").assertIsEnabled()
        assertTrue(greenAt(landmark))
        val shift = Offset(side * PAN_FRACTION, 0f)
        photo.performTouchInput {
            down(center)
            moveTo(center + shift)
            up()
        }
        assertTrue(greenAt(landmark + shift))
        compose.onNodeWithText("Reset zoom").performClick()
        assertTrue(greenAt(landmark))
        compose.onNodeWithText("Zoom in").performClick()
        compose.onNodeWithText("Zoom out").performClick()
        compose.onNodeWithText("Reset zoom").assertIsNotEnabled()
    }

    private fun waitForRed(label: String) = waitForRed(hasContentDescription(label))

    private fun waitForRed(matcher: SemanticsMatcher) {
        try {
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                val nodes = compose.onAllNodes(matcher).fetchSemanticsNodes()
                if (nodes.isEmpty()) return@waitUntil false
                val pixels = compose.onNode(matcher).captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                center.red > COLOR_HIGH && center.green < COLOR_LOW && center.blue < COLOR_LOW
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Expected generated JPEG in $matcher. " + compose.onRoot().printToString(), timeout)
        }
    }

    private companion object {
        const val NEIGHBORS_PER_SIDE = 36
        const val LANDMARK_OFFSET = 0.2f
        const val FINGER_GAP = 0.06f
        const val PAN_FRACTION = 0.12f
        const val SWIPE_END = 0.85f
        const val LOAD_TIMEOUT_MS = 30_000L
        const val COLOR_HIGH = 0.8f
        const val COLOR_LOW = 0.2f
    }
}

private fun generatedPhoto(uri: Uri): SemanticsMatcher {
    val prefix = "${MediaStore.VOLUME_EXTERNAL_PRIMARY}:${android.content.ContentUris.parseId(uri)}:"
    return SemanticsMatcher("generated JPEG") {
        it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith(prefix)
    }
}
