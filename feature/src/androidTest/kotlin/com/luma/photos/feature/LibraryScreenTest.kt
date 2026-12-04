package com.luma.photos.feature

import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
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
    fun pinchInSelectsDaysAndRestoresItsFocalPhoto() {
        val saved = SavedStateHandle()
        val model = LibraryViewModel(session, saved)
        val first = session.item
        val second =
            first.copy(
                summary =
                    first.summary.copy(
                        ref = first.summary.ref.copy(id = first.summary.ref.id.copy(rowId = 2)),
                    ),
            )
        session.extraPhoto = second
        session.access.value = available(1, AccessKind.FULL)
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        compose.onAllNodesWithContentDescription("Photo,", substring = true)[1].performTouchInput {
            pinch(
                start0 = center - Offset(width * 0.35f, 0f),
                end0 = center - Offset(width * 0.12f, 0f),
                start1 = center + Offset(width * 0.35f, 0f),
                end1 = center + Offset(width * 0.12f, 0f),
            )
        }
        compose.onNodeWithText("Days").assertIsSelected()
        val item = session.item
        val stale = item.copy(summary = item.summary.copy(capturedMs = item.summary.capturedMs - 86_400_000))
        model.rememberViewport(TimelineEntry(stale), 0.9f, TimelineLevel.ALL_PHOTOS)
        val recreated = LibraryViewModel(session, saved)
        recreated.timeline(available(2, AccessKind.FULL), TimelineLevel.ALL_PHOTOS, zone)
        assertEquals(second.position, session.requestedAnchor)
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
        var extraPhoto: CatalogItem? = null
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
            val range = TimelineBuckets.range(item.summary.capturedMs, level, zone)
            val data =
                if (entries) {
                    listOfNotNull(
                        TimelineEntry(item, range),
                        extraPhoto?.takeIf { level == TimelineLevel.ALL_PHOTOS }?.let { TimelineEntry(it) },
                    )
                } else {
                    emptyList()
                }
            val finished = LoadState.NotLoading(endOfPaginationReached = true)
            val states = LoadStates(LoadState.NotLoading(false), finished, finished)
            return flowOf(PagingData.from(data, sourceLoadStates = states))
        }
    }
}
