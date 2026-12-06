package com.luma.photos.feature

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.lifecycle.SavedStateHandle
import androidx.paging.LoadState
import androidx.paging.LoadStates
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.CatalogItem
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.MediaSummary
import com.luma.photos.core.Outcome
import com.luma.photos.core.PhotoInfo
import com.luma.photos.core.Revision
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import com.luma.photos.core.TimelineAnchorResolution
import com.luma.photos.core.TimelineBuckets
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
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
    fun openInfoCancelsOptionalReadAndForgetsIndexedFieldsOnGrantLoss() {
        val stopped = kotlinx.coroutines.CompletableDeferred<Unit>()
        val source =
            object : LibrarySession by session {
                override fun photoInfo(
                    ref: MediaRef,
                    scope: AccessScope,
                ) = kotlinx.coroutines.flow.flow {
                    val info = PhotoInfo("generated-fixture.jpg", "image/jpeg", 10, null, null, null, null)
                    emit(Outcome.Ok(info))
                    try {
                        awaitCancellation()
                    } finally {
                        stopped.complete(Unit)
                    }
                }
            }
        val model = LibraryViewModel(source, SavedStateHandle())
        session.access.value = available(1, AccessKind.SELECTED)
        model.selectPhoto(session.item.summary.ref)
        compose.setContent { libraryScreen(model, {}, {}, zone) }
        compose.onNodeWithText("Info").performClick()
        compose.onNodeWithText("generated-fixture.jpg").assertExists()
        compose.runOnIdle { session.access.value = LibraryAccess.Denied }
        compose.waitUntil { stopped.isCompleted }
        compose.onNodeWithText("generated-fixture.jpg").assertDoesNotExist()
        compose.onNodeWithText("Photo information").assertDoesNotExist()
    }

    @Test
    @OptIn(androidx.compose.ui.test.ExperimentalTestApi::class)
    fun zoomAndPanReuseOneReadUntilTheAccessScopeChanges() {
        var reads = 0
        val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val counted =
            object : LibrarySession by session {
                override suspend fun load(
                    request: ThumbnailRequest,
                    admission: DecodeAdmission,
                ): Outcome<android.graphics.Bitmap> {
                    reads++
                    return Outcome.Ok(bitmap)
                }
            }
        val model = LibraryViewModel(counted, SavedStateHandle())
        session.access.value = available(1, AccessKind.FULL)
        model.selectPhoto(session.item.summary.ref)
        lateinit var inputMode: androidx.compose.ui.input.InputModeManager
        compose.setContent {
            inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
            libraryScreen(model, {}, {}, zone)
        }
        compose.runOnIdle { inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard) }
        val zoom = compose.onNodeWithText("Zoom in")
        zoom.performSemanticsAction(SemanticsActions.RequestFocus)
        zoom.performKeyInput { pressKey(Key.Enter) }
        val photo = compose.onNodeWithContentDescription("Full-screen photo")
        photo.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "200% zoom"))
        photo.performTouchInput {
            down(center)
            moveTo(topCenter)
            up()
        }
        compose.onNodeWithText("Reset zoom").performClick()
        zoom.performClick()
        compose.runOnIdle {
            assertEquals(1, reads)
            session.access.value = LibraryAccess.Denied
        }
        photo.assertDoesNotExist()
        compose.runOnIdle { session.access.value = available(2, AccessKind.FULL) }
        compose.onNodeWithText("Reset zoom").assertIsNotEnabled()
        compose.runOnIdle { assertEquals(2, reads) }
    }

    @Test
    fun previewFailureKeepsInfoAndRetriesOnlyOnRequest() {
        var viewerReads = 0
        val bitmap = android.graphics.Bitmap.createBitmap(16, 16, android.graphics.Bitmap.Config.ARGB_8888)
        val source =
            object : LibrarySession by session {
                override suspend fun load(
                    request: ThumbnailRequest,
                    admission: DecodeAdmission,
                ): Outcome<android.graphics.Bitmap> {
                    if (request.use == com.luma.photos.core.ImageUse.TILE) return Outcome.Error(Failure.UNSUPPORTED)
                    return if (++viewerReads == 1) Outcome.Error(Failure.RETRYABLE) else Outcome.Ok(bitmap)
                }
            }
        session.access.value = available(1, AccessKind.FULL)
        val model = LibraryViewModel(source, SavedStateHandle())
        compose.setContent { libraryScreen(model, {}, {}, zone) }
        compose.onNodeWithText("Preview unavailable").performClick()
        compose.onNodeWithText("Info").performClick()
        compose.onNodeWithText("Photo information").assertExists()
        compose.onNodeWithText("Info").performClick()
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithContentDescription("Full-screen photo").assertExists()
        compose.runOnIdle { assertEquals(2, viewerReads) }
    }

    @Test
    fun viewerRevocationCancelsThePendingReadAndDropsTheImage() {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cancelled = kotlinx.coroutines.CompletableDeferred<Unit>()
        val gated =
            object : LibrarySession by session {
                override suspend fun load(
                    request: ThumbnailRequest,
                    admission: DecodeAdmission,
                ): Outcome<android.graphics.Bitmap> {
                    started.complete(Unit)
                    try {
                        awaitCancellation()
                    } finally {
                        cancelled.complete(Unit)
                    }
                }
            }
        val model = LibraryViewModel(gated, SavedStateHandle())
        session.access.value = available(1, AccessKind.FULL)
        model.selectPhoto(session.item.summary.ref)
        compose.setContent { libraryScreen(model, {}, {}, zone) }
        compose.waitUntil { started.isCompleted }
        compose.runOnIdle { session.access.value = LibraryAccess.Denied }
        compose.waitUntil { cancelled.isCompleted }
        compose.onNodeWithText("This photo is no longer available.").assertExists()
        compose.onNodeWithContentDescription("Full-screen photo").assertDoesNotExist()
    }

    @Test
    fun visibleRequestRecoversWhenItsSpeculativePredecessorIsCancelled() =
        runBlocking {
            var admitted = 0
            val modes = listOf(DecodeAdmission.IF_AVAILABLE, DecodeAdmission.WAIT_FOR_SLOT)
            val gated =
                object : LibrarySession by session {
                    override suspend fun load(
                        request: ThumbnailRequest,
                        admission: DecodeAdmission,
                    ): Outcome<android.graphics.Bitmap> {
                        assertEquals(modes[admitted], admission)
                        admitted++
                        if (admitted == 1) awaitCancellation()
                        return Outcome.Error(Failure.MISSING)
                    }
                }
            val previews = LibraryPreviews(gated)
            val scope = AccessScope(1, AccessKind.FULL)
            val request = ThumbnailRequest(session.item.summary.ref, ThumbnailSize(200, 200), scope)
            previews.prefetch(request)
            assertEquals(0, admitted)
            session.prefetchEnabled.value = true
            val speculative = async(start = CoroutineStart.UNDISPATCHED) { previews.prefetch(request) }
            val visible = async(start = CoroutineStart.UNDISPATCHED) { previews.load(request) }
            assertEquals(1, admitted)
            speculative.cancelAndJoin()
            assertEquals(Outcome.Error(Failure.MISSING), visible.await())
            assertEquals(2, admitted)
        }

    @Test
    fun prefetchReversesAndClampsToLoadedNeighbors() {
        assertEquals(listOf(11, 12), prefetchIndices(10, true, 30).toList())
        assertEquals(listOf(9, 8), prefetchIndices(10, false, 30).toList())
        assertEquals(emptyList<Int>(), prefetchIndices(0, false, 30).toList())
        assertEquals(emptyList<Int>(), prefetchIndices(29, true, 30).toList())
        assertEquals(512, previewSide(700))
        assertEquals(233, previewSide(233))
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
        assertEquals(0.6f, restored.viewportFraction)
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
        assertEquals(0.5f, recreated.viewportFraction)
    }

    private fun available(
        epoch: Long,
        kind: AccessKind,
    ) = LibraryAccess.Available(
        AccessScope(epoch, kind),
        CatalogAccess(kind, kind),
    )

    private class TestSession : LibrarySession {
        override val prefetchEnabled = MutableStateFlow(false)
        override val access = MutableStateFlow<LibraryAccess>(LibraryAccess.Denied)
        var entries = true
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

        override suspend fun load(
            request: ThumbnailRequest,
            admission: DecodeAdmission,
        ) = Outcome.Error(Failure.MISSING)

        override fun timeline(
            access: LibraryAccess.Available,
            level: TimelineLevel,
            zone: ZoneId,
            anchor: () -> TimelinePosition?,
        ): Flow<PagingData<TimelineEntry>> {
            requestedAnchor = anchor()
            val range = TimelineBuckets.range(item.summary.capturedMs, level, zone)
            val data = if (entries) listOf(TimelineEntry(item, range)) else emptyList()
            val finished = LoadState.NotLoading(endOfPaginationReached = true)
            val states = LoadStates(LoadState.NotLoading(false), finished, finished)
            return flowOf(PagingData.from(data, sourceLoadStates = states))
        }
    }
}
