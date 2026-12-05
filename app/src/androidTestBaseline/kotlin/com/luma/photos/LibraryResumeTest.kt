package com.luma.photos

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class LibraryResumeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun resumeWithPlatformGrantRendersPublishedJpegAndReconcilesRemovalOnNextResume() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        val permissions =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)
            } else {
                listOf(READ_EXTERNAL_STORAGE)
            }
        permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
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
            publishRedJpeg(resolver, uri, instant)
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            seedNeighbors(resolver, collection, instant, neighbors)
            val label = publishedLabel(resolver, uri)
            scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                compose.onAllNodesWithContentDescription("Photo,", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(hasScrollAction()).performScrollToIndex(NEIGHBORS_PER_SIDE)
            waitForRed(label)
            viewerRoundTrip(label)
            compose.onNodeWithContentDescription(label).performClick()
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
                    compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isEmpty()
            }
        } finally {
            if (!removed) resolver.delete(uri, null, null)
            neighbors.forEach { resolver.delete(it, null, null) }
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
            publishRedJpeg(resolver, neighbor, captured)
            resolver.update(neighbor, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
    }

    private fun viewerRoundTrip(label: String) {
        val scenario = compose.activityRule.scenario
        val tile = compose.onNodeWithContentDescription(label)
        val before = tile.fetchSemanticsNode().boundsInRoot
        tile.performClick()
        waitForRed("Full-screen photo")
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
        waitForRed(label)
        assertEquals(before, tile.fetchSemanticsNode().boundsInRoot)
        tile.performClick()
        waitForRed("Full-screen photo")
        compose.onNodeWithText("Zoom in").performClick()
        scenario.recreate()
        waitForRed("Full-screen photo")
        compose.onNodeWithText("Reset zoom").assertIsNotEnabled()
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitForRed(label)
        assertEquals(before, tile.fetchSemanticsNode().boundsInRoot)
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

    private fun waitForRed(label: String) {
        try {
            compose.waitUntil(LOAD_TIMEOUT_MS) {
                val nodes = compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes()
                if (nodes.isEmpty()) return@waitUntil false
                val pixels = compose.onNodeWithContentDescription(label).captureToImage().toPixelMap()
                val center = pixels[pixels.width / 2, pixels.height / 2]
                center.red > COLOR_HIGH && center.green < COLOR_LOW && center.blue < COLOR_LOW
            }
        } catch (timeout: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError("Expected generated JPEG in $label. " + compose.onRoot().printToString(), timeout)
        }
    }

    private fun publishedLabel(
        resolver: ContentResolver,
        uri: Uri,
    ): String {
        val columns = arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED)
        val instant =
            checkNotNull(resolver.query(uri, columns, null, null, null)).use {
                check(it.moveToFirst())
                if (it.getLong(0) > 0) Instant.ofEpochMilli(it.getLong(0)) else Instant.ofEpochSecond(it.getLong(1))
            }
        return "Photo, " +
            DateTimeFormatter
                .ofLocalizedDate(FormatStyle.MEDIUM)
                .withZone(ZoneId.systemDefault())
                .format(instant)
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
