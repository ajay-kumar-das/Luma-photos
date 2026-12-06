package com.luma.photos

import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.BeforeClass
import org.junit.Test
import java.time.ZoneId
import kotlin.math.roundToInt

private const val LOAD_TIMEOUT_MS = 30000L
private const val TREE_DEPTH = 10
private const val MIDPOINT = 0.5f
private const val WIDTH = 320
private const val HEIGHT = 480
private const val FONT_SCALE = 1.8f

class CompactDateTest : RoomTimelineFixture() {
    @Test
    fun compactDateControlsRemainOperable() {
        checkCompactDates(compose, session, zone)
    }

    companion object {
        private var previous: String? = null
        private var previousFont: String? = null

        private fun shell(command: String): String =
            ParcelFileDescriptor
                .AutoCloseInputStream(
                    InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command),
                ).bufferedReader()
                .use { it.readText() }

        // Resize before the Compose rule creates its Activity. Resizing a live host recreates it.
        @BeforeClass
        @JvmStatic
        fun compactWindow() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val density = context.resources.displayMetrics.density
            previousFont = shell("settings get system font_scale").trim()
            shell("settings put system font_scale $FONT_SCALE")
            previous = shell("wm size").substringAfter("Override size:", "reset").trim()
            shell("wm size ${(WIDTH * density).roundToInt()}x${(HEIGHT * density).roundToInt()}")
        }

        @AfterClass
        @JvmStatic
        fun restoreWindow() {
            previousFont?.let {
                val command = if (it == "null") "delete system font_scale" else "put system font_scale $it"
                shell("settings $command")
            }
            previous?.let { shell("wm size $it") }
        }
    }
}

private fun checkCompactDates(
    compose: ComposeContentTestRule,
    session: RoomTimelineTest.RoomSession,
    zone: ZoneId,
) {
    compose.waitUntil {
        val config =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext.resources.configuration
        config.screenWidthDp in WIDTH - 1..WIDTH + 1 &&
            config.screenHeightDp <= HEIGHT &&
            config.fontScale == FONT_SCALE
    }
    val model = LibraryViewModel(session, SavedStateHandle())
    compose.setContent { libraryScreen(model, {}, {}, zone) }
    compose.waitUntil(LOAD_TIMEOUT_MS) {
        compose.onAllNodesWithContentDescription("Photo,", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    compose.checkDateActions()
}

private fun ComposeContentTestRule.checkDateActions() {
    fun tap(label: String) = onNodeWithText(label).assertIsDisplayed().performTouchInput { click() }

    fun openDialog() {
        tap("Jump to date")
        onNodeWithText("Cancel").assertExists()
        try {
            waitUntil(LOAD_TIMEOUT_MS) {
                onAllNodesWithContentDescription("Timeline date").fetchSemanticsNodes().isNotEmpty()
            }
        } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
            throw AssertionError(onAllNodes(isRoot()).printToString(maxDepth = TREE_DEPTH), failure)
        }
    }
    openDialog()
    val slider = onNodeWithContentDescription("Timeline date")
    slider.performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.SetProgress) { it(MIDPOINT) }

    fun selected() = slider.fetchSemanticsNode().config[SemanticsProperties.StateDescription]
    val initial = selected()
    onNodeWithText("Previous day").performScrollTo()
    tap("Previous day")
    assertNotEquals(initial, selected())
    onNodeWithText("Next day").performScrollTo()
    tap("Next day")
    assertEquals(initial, selected())
    onNodeWithText("Cancel").performScrollTo()
    tap("Cancel")
    slider.assertDoesNotExist()
    openDialog()
    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
    slider.assertDoesNotExist()
    openDialog()
    onNodeWithText("Go to date").performScrollTo()
    tap("Go to date")
    waitUntil(LOAD_TIMEOUT_MS) { onAllNodesWithContentDescription("Timeline date").fetchSemanticsNodes().isEmpty() }
    onNodeWithText("Jump to date").assertIsDisplayed()
}
