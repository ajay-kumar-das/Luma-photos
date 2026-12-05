package com.luma.photos

import android.content.ContentUris
import android.content.ContentValues
import android.provider.MediaStore
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class CorruptPhotoInfoTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun indexedInfoSurvivesPixelFailureAndDisappearsOnDeletion() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val scenario = compose.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        grantLibraryAccess(instrumentation)
        val resolver = instrumentation.targetContext.contentResolver
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val values =
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "luma-broken.jpg")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(volume), values))
        var removed = false
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { it.write("generated invalid image".toByteArray()) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            scenario.moveToState(Lifecycle.State.RESUMED)
            val prefix = "$volume:${ContentUris.parseId(uri)}:"
            val tile =
                SemanticsMatcher("generated corrupt image") {
                    it.config.getOrNull(SemanticsProperties.TestTag).orEmpty().startsWith(prefix)
                }
            compose.waitUntil(TIMEOUT_MS) { compose.onAllNodes(tile).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(tile).performClick()
            waitForText("Could not open this photo.")
            compose.onNodeWithText("Info").performClick()
            waitForText("luma-broken.jpg")
            compose.onNodeWithText("image/jpeg").assertExists()
            compose.onNodeWithText("Camera model").assertDoesNotExist()
            removed = resolver.delete(uri, null, null) == 1
            check(removed)
            waitForText("This photo is no longer available.")
            compose.onNodeWithText("luma-broken.jpg").assertDoesNotExist()
        } finally {
            if (!removed) resolver.delete(uri, null, null)
        }
    }

    private fun waitForText(value: String) {
        compose.waitUntil(TIMEOUT_MS) { compose.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty() }
    }

    private companion object {
        const val TIMEOUT_MS = 30000L
    }
}
