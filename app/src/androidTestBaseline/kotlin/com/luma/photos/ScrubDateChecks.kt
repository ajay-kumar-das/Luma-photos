package com.luma.photos

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.SavedStateHandle
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import org.junit.Assert.assertEquals
import java.time.ZoneId

internal fun checkScrubDates(
    compose: ComposeContentTestRule,
    session: RoomTimelineTest.RoomSession,
    zone: ZoneId,
) {
    val model = LibraryViewModel(session, SavedStateHandle())
    compose.setContent { libraryScreen(model, {}, {}, zone) }
    compose.waitForDescription("Photo,")
    val initialPager = session.pagers.get()
    compose.onNodeWithText("Jump to date").performClick()
    val slider = compose.onNodeWithContentDescription("Timeline date")
    compose.waitForDescription("Timeline date")
    val before = session.reads.get()
    for (step in 1..STEPS) {
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(1f - step.toFloat() / STEPS) }
    }
    assertEquals(1, session.boundsReads.get())
    assertEquals(0, session.dateReads.get())
    assertEquals(before, session.reads.get())
    compose.onNodeWithText("Go to date").performClick()
    compose.waitUntil(TIMEOUT) {
        compose.onAllNodesWithContentDescription("Feb 5, 2020", substring = true).fetchSemanticsNodes().isNotEmpty()
    }
    assertEquals(1, session.dateReads.get())
    assertEquals(initialPager, session.pagers.get())
    val sample = "30000 rows: 8 scrub steps, 0 preview reads, 1 range, 1 date lookup, 1 pager"
    android.util.Log.i("LumaCatalogBenchmark", sample)
    compose.onNodeWithText("Jump to date").performClick()
    compose.waitForDescription("Timeline date")
    session.holdDate = true
    slider.performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
    compose.onNodeWithText("Go to date").performClick()
    compose.waitUntil(TIMEOUT) { session.dateReads.get() == 2 }
    compose.onNodeWithText("Cancel").performClick()
    compose.runOnIdle { session.access.value = LibraryAccess.Denied }
    session.dateGate.complete(Unit)
    compose.onNodeWithText("Allow access").assertIsDisplayed()
    compose.onNodeWithText("Jump to date").assertDoesNotExist()
}

private const val TIMEOUT = 30000L
private const val STEPS = 8

private fun ComposeContentTestRule.waitForDescription(label: String) {
    waitUntil(TIMEOUT) { onAllNodesWithContentDescription(label, substring = true).fetchSemanticsNodes().isNotEmpty() }
}
