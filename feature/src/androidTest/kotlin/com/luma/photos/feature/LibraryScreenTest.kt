package com.luma.photos.feature

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.lifecycle.SavedStateHandle
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.CatalogItem
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.MediaSummary
import com.luma.photos.core.Outcome
import com.luma.photos.core.Revision
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.TimelineAnchorResolution
import com.luma.photos.core.TimelineBuckets
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class LibraryScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val zone = ZoneId.of("UTC")
    private val session = TestSession()

    @Test
    fun staleRenderedKeyCannotPublishTheReplacementAtTheSameIndex() {
        val original = TimelineEntry(session.item)
        val range = TimelineBuckets.range(session.item.summary.capturedMs, TimelineLevel.DAYS, zone)
        val group = TimelineEntry(session.item, range)
        assertEquals(null, group.forRenderedKey(original.stableKey))
        assertEquals(group, group.forRenderedKey(group.stableKey))
    }

    @Test
    fun timelineLevelsAreAccessibleAndRevocationRemovesDisplayedEntries() {
        val viewModel = LibraryViewModel(session, SavedStateHandle())
        var permissionRequests = 0
        compose.setContent { MaterialTheme { libraryScreen(viewModel, { permissionRequests++ }, {}, zone) } }
        compose.onNodeWithText("Library").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        compose.onNodeWithText("Allow access").performClick()
        compose.runOnIdle {
            assertEquals(1, permissionRequests)
            session.access.value = available(1, AccessKind.FULL)
        }
        compose.onNodeWithText("All Photos").assertIsSelected()
        compose.onNodeWithContentDescription("Photo,", substring = true).assertIsDisplayed()
        for (tab in listOf("Years", "Months", "Days")) {
            compose.onNodeWithText(tab).performClick().assertIsSelected()
            compose.onNodeWithContentDescription("1 item", substring = true).assertIsDisplayed()
        }
        compose.runOnIdle { session.access.value = LibraryAccess.Indexing }
        compose.onNodeWithContentDescription("1 item", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            session.entries = false
            session.access.value = available(2, AccessKind.SELECTED)
        }
        compose.onNodeWithText("Manage photo and video access").assertIsDisplayed()
        compose.onNodeWithText("No accessible photos or videos.").assertIsDisplayed()
        compose.onNodeWithContentDescription("1 item", substring = true).assertDoesNotExist()
    }

    @Test
    fun heldGutterPinchRendersAndRestoresTheNearestPhoto() {
        val saved = SavedStateHandle()
        val model = mutableStateOf(LibraryViewModel(session, saved))
        session.populateDays()
        session.access.value = available(1, AccessKind.FULL)
        compose.setContent { key(model.value) { MaterialTheme { libraryScreen(model.value, {}, {}, zone) } } }
        val photos = compose.onAllNodesWithContentDescription("Photo,", substring = true)
        val first = photos[0].fetchSemanticsNode().boundsInRoot
        val second = photos[1].fetchSemanticsNode().boundsInRoot
        val focal = Offset(second.left - (second.left - first.right) / 4, second.center.y)
        val spread = Offset(first.width / 3, 0f)
        compose.onRoot().performTouchInput {
            down(0, focal - spread)
            down(1, focal + spread)
            updatePointerTo(0, focal - spread / 2f)
            updatePointerTo(1, focal + spread / 2f)
            move()
        }
        compose.onNodeWithText("Days").assertIsSelected()
        val group = compose.onNodeWithContentDescription("Mar 14, 2024", substring = true)
        val placed = group.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(first.top, placed.top, 1f)
        compose.onRoot().performTouchInput {
            updatePointerTo(0, focal - spread / 4f)
            updatePointerTo(1, focal + spread / 4f)
            move()
            up(1)
            moveTo(0, focal - Offset(0f, first.height))
            up(0)
        }
        compose.onNodeWithText("Days").assertIsSelected()
        assertEquals(placed, group.fetchSemanticsNode().boundsInRoot)
        compose.runOnIdle { model.value = LibraryViewModel(session, saved) }
        group.assertIsDisplayed()
        assertEquals(placed, group.fetchSemanticsNode().boundsInRoot)
        assertEquals(session.photos[1].position, session.requestedAnchor)
        compose.onNodeWithText("All Photos").performClick()
        val restored = photos[0].fetchSemanticsNode()
        assertEquals(first, restored.boundsInRoot)
        compose.onNodeWithContentDescription("Photo, Mar 14, 2024").assertIsDisplayed()
    }

    @Test
    fun thirdFingerAndCancellationAbortPinchAndSingleFingerStillScrolls() {
        session.populateDays()
        val model = LibraryViewModel(session, SavedStateHandle())
        session.access.value = available(1, AccessKind.FULL)
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        val photo = compose.onAllNodesWithContentDescription("Photo,", substring = true)[0]
        photo.performTouchInput {
            val spread = Offset(width / 3f, 0f)
            down(0, center - spread)
            down(1, center + spread)
            down(2, center)
            up(2)
            updatePointerTo(0, center - spread / 3f)
            updatePointerTo(1, center + spread / 3f)
            move()
            up(1)
            up(0)
        }
        compose.onNodeWithText("All Photos").assertIsSelected()
        photo.performTouchInput {
            down(0, centerLeft)
            down(1, centerRight)
            cancel()
        }
        compose.onNodeWithText("All Photos").assertIsSelected()
        val origin = photo.fetchSemanticsNode().boundsInRoot.center
        compose.onRoot().performTouchInput { swipeUp(startY = bottom - 1f, endY = origin.y) }
        compose.onNodeWithContentDescription("Photo, Mar 15, 2024").assertDoesNotExist()
        compose.onNodeWithText("All Photos").assertIsSelected()
    }

    @Test
    fun interceptedPinchCanReverseAndReleaseBeforeAnOrdinaryScroll() {
        session.populateDays()
        val model = LibraryViewModel(session, SavedStateHandle())
        session.access.value = available(1, AccessKind.FULL)
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        val photo = compose.onNodeWithContentDescription("Photo, Mar 15, 2024")
        val before = photo.fetchSemanticsNode().boundsInRoot
        photo.performTouchInput {
            val spread = Offset(width / 3f, 0f)
            down(0, center - spread)
            down(1, center + spread)
            updatePointerTo(0, center - spread * 0.88f)
            updatePointerTo(1, center + spread * 0.88f)
            move()
            updatePointerTo(0, center - spread)
            updatePointerTo(1, center + spread)
            move()
            up(1)
            moveTo(0, topLeft)
            up(0)
        }
        compose.onNodeWithText("All Photos").assertIsSelected()
        assertEquals(before, photo.fetchSemanticsNode().boundsInRoot)
        compose.onRoot().performTouchInput { swipeUp(startY = bottom - 1f, endY = before.center.y) }
        photo.assertDoesNotExist()
    }

    @Test
    fun emptySpaceAndAppendRetryConsumePinchWithoutChangingViewport() {
        session.appendState = LoadState.Error(IllegalStateException("append"))
        session.access.value = available(1, AccessKind.FULL)
        val model = LibraryViewModel(session, SavedStateHandle())
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        val photo = compose.onNodeWithContentDescription("Photo,", substring = true)
        val before = photo.fetchSemanticsNode().boundsInRoot
        val retry =
            compose
                .onNodeWithText("Retry")
                .fetchSemanticsNode()
                .boundsInRoot.center
        val empty = Offset(before.center.x, before.bottom + before.height)
        for (point in listOf(retry, empty)) {
            pinchAt(point)
            compose.onNodeWithText("All Photos").assertIsSelected()
            assertEquals(before, photo.fetchSemanticsNode().boundsInRoot)
            compose.onNodeWithText("Retry").assertIsDisplayed()
        }
    }

    @Test
    fun unloadedRefreshHasNoFocalEntry() {
        session.entries = false
        session.refreshState = LoadState.Loading
        session.access.value = available(1, AccessKind.FULL)
        val model = LibraryViewModel(session, SavedStateHandle())
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        val loading = compose.onNodeWithText("Loading media…")
        pinchAt(loading.fetchSemanticsNode().boundsInRoot.center)
        loading.assertIsDisplayed()
        compose.onNodeWithText("All Photos").assertIsSelected()
        assertEquals(0f, model.viewportFraction())
    }

    private fun pinchAt(point: Offset) {
        compose.onRoot().performTouchInput {
            val spread = Offset(20f, 0f)
            down(0, point - spread)
            down(1, point + spread)
            updatePointerTo(0, point - spread / 2f)
            updatePointerTo(1, point + spread / 2f)
            move()
            up(1)
            moveTo(0, point - Offset(0f, 60f))
            up(0)
        }
    }

    @Test
    fun selectedAnchorSurvivesAggregationAndViewModelRecreation() {
        val saved = SavedStateHandle()
        val original = LibraryViewModel(session, saved)
        val item = session.item
        val older = item.copy(summary = item.summary.copy(capturedMs = item.summary.capturedMs - 3600_000))
        original.rememberViewport(TimelineEntry(older), 0.45f)
        original.setLevel(TimelineLevel.MONTHS)
        original.rememberViewport(
            TimelineEntry(item, TimelineBuckets.range(item.summary.capturedMs, TimelineLevel.MONTHS, zone), 2),
            0.6f,
        )
        val restored = LibraryViewModel(session, saved)
        assertEquals(TimelineLevel.MONTHS, restored.level.value)
        assertEquals(0.6f, restored.viewportFraction())
        restored.timeline(available(3, AccessKind.FULL), TimelineLevel.ALL_PHOTOS, zone)
        assertEquals(older.position, session.requestedAnchor)
    }

    @Test
    fun replacesAStaleIntraGroupAnchorBeforeZoomRoundtripAndRecreation() {
        val saved = SavedStateHandle()
        val model = LibraryViewModel(session, saved)
        val media = session.item
        val deleted = media.copy(summary = media.summary.copy(capturedMs = media.summary.capturedMs - 3_600_000))
        model.rememberViewport(TimelineEntry(deleted), 0.5f)
        model.setLevel(TimelineLevel.DAYS)
        val nearest = media.position.copy(id = media.position.id.copy(rowId = 2))
        val range = TimelineBuckets.range(media.summary.capturedMs, TimelineLevel.DAYS, zone)
        model.rememberViewport(
            TimelineEntry(media, range, 2, TimelineAnchorResolution(deleted.position, nearest)),
            0.5f,
        )
        model.setLevel(TimelineLevel.ALL_PHOTOS)
        val recreated = LibraryViewModel(session, saved)
        recreated.timeline(available(7, AccessKind.SELECTED), TimelineLevel.ALL_PHOTOS, zone)
        assertEquals(nearest, session.requestedAnchor)
        assertEquals(0.5f, recreated.viewportFraction())
    }

    private fun available(
        epoch: Long,
        kind: AccessKind,
    ) = LibraryAccess.Available(
        AccessScope(epoch, kind),
        CatalogAccess(kind, kind),
    )

    private class TestSession : LibrarySession {
        override val access = MutableStateFlow<LibraryAccess>(LibraryAccess.Denied)
        var entries = true
        var appendState: LoadState = LoadState.NotLoading(true)
        var refreshState: LoadState = LoadState.NotLoading(false)
        var photos: List<CatalogItem> = emptyList()
        var requestedAnchor: TimelinePosition? = null
        val item =
            CatalogItem(
                MediaSummary(
                    MediaRef(
                        MediaId("external_primary", 1),
                        Revision("first", 1, 1, 100),
                        MediaIncarnation(MediaKind.IMAGE, 1),
                    ),
                    Instant.parse("2024-03-15T12:00:00Z").toEpochMilli(),
                    MediaKind.IMAGE,
                ),
            )

        fun populateDays() {
            photos =
                List(80) { index ->
                    val summary = item.summary
                    item.copy(
                        summary =
                            summary.copy(
                                capturedMs = summary.capturedMs - index * 86_400_000L,
                                ref = summary.ref.copy(id = summary.ref.id.copy(rowId = index + 1L)),
                            ),
                    )
                }
        }

        override suspend fun whileVisible() = Unit

        override fun refresh(hide: Boolean) = Unit

        override suspend fun load(request: ThumbnailRequest) = Outcome.Error(Failure.MISSING)

        override fun timeline(
            access: LibraryAccess.Available,
            level: TimelineLevel,
            zone: ZoneId,
            anchor: () -> TimelinePosition?,
        ): Flow<PagingData<TimelineEntry>> {
            requestedAnchor = anchor()
            val catalog = photos.ifEmpty { listOf(item) }
            val start = catalog.indexOfFirst { it.position == requestedAnchor }.coerceAtLeast(0)
            val data =
                catalog.drop(start).filter { entries }.map { media ->
                    TimelineEntry(media, TimelineBuckets.range(media.summary.capturedMs, level, zone))
                }
            val finished = LoadState.NotLoading(endOfPaginationReached = true)
            val states = LoadStates(refreshState, finished, appendState)
            return flowOf(PagingData.from(data, sourceLoadStates = states))
        }
    }
}
