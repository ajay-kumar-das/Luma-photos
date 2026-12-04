package com.luma.photos

import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.lifecycle.SavedStateHandle
import androidx.paging.PagingData
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import com.luma.photos.data.CatalogDatabase
import com.luma.photos.data.CatalogView
import com.luma.photos.data.TimelineRepository
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibrarySession
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

class RoomPinchTest {
    @get:Rule
    val compose = createComposeRule()
    private lateinit var database: CatalogDatabase
    private lateinit var session: RoomSession
    private val zone = ZoneId.of("UTC")

    @Before
    fun seedCatalog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val start = Instant.parse("2024-03-15T12:00:00Z").toEpochMilli()
        // Rows 1 and 2 share a day. Each older day has 100 photos. Only rows 3+ are selected.
        database.openHelper.writableDatabase.execSQL(
            """
            WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM ids WHERE i < 100000)
            INSERT INTO media(volume,rowId,kind,capturedMs,providerEpoch,generation,incarnation,
                modifiedSeconds,bytes,selection,hidden)
            SELECT 'external',i,0,? - CASE WHEN i <= 2 THEN i ELSE
                (1 + (i - 3) / 100) * 86400000 + i END,'v',1,1,1,100,
                CASE WHEN i >= 3 THEN 'selected' END,0 FROM ids
            """.trimIndent(),
            arrayOf(start),
        )
        session = RoomSession(TimelineRepository(database))
    }

    @After
    fun closeCatalog() {
        compose.runOnIdle { session.access.value = LibraryAccess.Denied }
        compose.waitForIdle()
        database.close()
    }

    @Test
    fun delayedGroupedRefreshPreservesNonRepresentativeFocalIdentity() {
        startAndPinch()
        session.release.complete(Unit)
        assertFirstGroup("Mar 15, 2024, 2 items")
        compose.onNodeWithText("All Photos").performClick()
        awaitPhoto()
        assertEquals(
            2L,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
        Log.i("LumaCatalogBenchmark", "100000 rows: grouped pinch retained focal row 2")
    }

    @Test
    fun removalDuringGroupedRefreshSelectsNearestVisibleDay() {
        startAndPinch()
        database.openHelper.writableDatabase.execSQL("DELETE FROM media WHERE rowId = 2")
        compose.runOnIdle { session.access.value = available(2, AccessKind.SELECTED) }
        compose.waitUntil(LOAD_TIMEOUT_MS) { session.epoch == 2L }
        assertEquals(
            2L,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
        session.release.complete(Unit)
        assertFirstGroup("Mar 14, 2024, 100 items")
        compose.onNodeWithContentDescription("Mar 15, 2024", substring = true).assertDoesNotExist()
        compose.onNodeWithText("All Photos").performClick()
        awaitPhoto()
        assertEquals(
            FIRST_SELECTED_ROW,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
        Log.i("LumaCatalogBenchmark", "100000 rows: removed focal row 2 resolved to selected row 3")
    }

    @Test
    fun deepYearAndMonthRoundTripPreservesSecondOfTwoTimestampTies() {
        database.seedYearEndTies()
        session.release.complete(Unit)
        val model = LibraryViewModel(session, SavedStateHandle())
        model.setLevel(TimelineLevel.YEARS)
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        val year = "2022,"
        val month = "December 2022,"
        val day = "Dec 31, 2022, 2 items"
        val photo = "Photo, Dec 31, 2022"
        val video = "Video, Dec 31, 2022"
        pinchTile(year, expand = true)
        pinchTile(month, expand = true)
        pinchTile(day, expand = true)
        assertTieOrder(video, photo)
        pinchTile(photo, expand = false)
        val focal = session.requested.get()
        assertEquals(TIE_PHOTO_ID, focal?.id?.rowId)
        for (label in listOf(day, month)) {
            pinchTile(label, expand = false)
            assertEquals("Pinch at $label", focal, session.requested.get())
        }
        for (label in listOf(year, month, day)) {
            pinchTile(label, expand = true)
            assertEquals("Pinch at $label", focal, session.requested.get())
        }
        val restored = compose.visibleTile(photo).fetchSemanticsNode().boundsInRoot
        val grid = compose.onNode(hasScrollAction())
        assertEquals(grid.fetchSemanticsNode().boundsInRoot.top, restored.top, 1f)
        // The higher ID precedes the restored photo and can be one row above the viewport.
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -restored.height) }
        assertTieOrder(video, photo)
        Log.i("LumaCatalogBenchmark", "100000 rows: Years/Months/Days round trip restored tied photo 50001")
    }

    private fun pinchTile(
        label: String,
        expand: Boolean,
    ) {
        compose.visibleTile(label).performTouchInput {
            val wide = Offset(width * FINGER_SPREAD, 0f)
            val narrow = wide / 2f
            val start = if (expand) narrow else wide
            val end = if (expand) wide else narrow
            pinch(start0 = center - start, end0 = center - end, start1 = center + start, end1 = center + end)
        }
    }

    private fun assertTieOrder(
        video: String,
        photo: String,
    ) {
        val first = compose.visibleTile(video).fetchSemanticsNode().boundsInRoot
        val second = compose.visibleTile(photo).fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(first.top < second.top || (first.top == second.top && first.left < second.left))
    }

    private fun startAndPinch() {
        val model = LibraryViewModel(session, SavedStateHandle())
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        awaitPhoto()
        compose.onAllNodesWithContentDescription("Photo,", substring = true)[1].performTouchInput {
            val spread = Offset(width * FINGER_SPREAD, 0f)
            pinch(
                start0 = center - spread,
                end0 = center - spread / 2f,
                start1 = center + spread,
                end1 = center + spread / 2f,
            )
        }
        compose.onNodeWithText("Days").assertIsSelected()
        compose.onNodeWithText("Loading media…").assertIsDisplayed()
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            session.requested
                .get()
                ?.id
                ?.rowId == 2L
        }
    }

    private fun awaitPhoto() {
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithContentDescription("Photo,", substring = true).fetchSemanticsNodes().size >= 2
        }
    }

    private fun assertFirstGroup(label: String) {
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
        }
        val tile =
            compose
                .onNodeWithContentDescription(label)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val grid = compose.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        assertEquals(grid.top, tile.top, 1f)
    }

    internal class RoomSession(
        private val repository: TimelineRepository,
    ) : LibrarySession {
        override val access = MutableStateFlow<LibraryAccess>(available(1, AccessKind.FULL))
        val release = CompletableDeferred<Unit>()
        val requested = AtomicReference<TimelinePosition?>()

        @Volatile
        var epoch = 0L

        override fun timeline(
            access: LibraryAccess.Available,
            level: TimelineLevel,
            zone: ZoneId,
            anchor: () -> TimelinePosition?,
        ): Flow<PagingData<TimelineEntry>> =
            flow {
                requested.set(anchor())
                epoch = access.scope.epoch
                if (level == TimelineLevel.DAYS) release.await()
                val view = CatalogView(access.grants, setOf("external"), "selected")
                emitAll(repository.timeline(view, level, zone, anchor) { this@RoomSession.access.value == access })
            }

        override suspend fun whileVisible() = Unit

        override fun refresh(hide: Boolean) = Unit

        override suspend fun load(request: ThumbnailRequest) = Outcome.Error(Failure.MISSING)
    }

    private companion object {
        const val FIRST_SELECTED_ROW = 3L
        const val FINGER_SPREAD = 0.33f

        fun available(
            epoch: Long,
            kind: AccessKind,
        ) = LibraryAccess.Available(AccessScope(epoch, kind), CatalogAccess(kind, kind))
    }
}

private fun CatalogDatabase.seedYearEndTies() {
    val db = openHelper.writableDatabase
    val day = Instant.parse("2022-12-31T00:00:00Z").toEpochMilli()
    // Move that day's original rows to the preceding day, then give two deep IDs the same instant.
    db.execSQL(
        "UPDATE media SET capturedMs = capturedMs - 86400000 WHERE capturedMs BETWEEN ? AND ?",
        arrayOf(day, day + DAY_MS - 1),
    )
    db.execSQL(
        "UPDATE media SET capturedMs = ?, kind = CASE WHEN rowId = ? THEN 1 ELSE 0 END WHERE rowId IN (?, ?)",
        arrayOf(day, TIE_VIDEO_ID, TIE_VIDEO_ID, TIE_PHOTO_ID),
    )
}

private const val TIE_PHOTO_ID = 50_001L
private const val TIE_VIDEO_ID = 50_002L
private const val DAY_MS = 86_400_000L

private fun ComposeContentTestRule.visibleTile(label: String): SemanticsNodeInteraction {
    waitUntil(LOAD_TIMEOUT_MS) {
        onAllNodesWithContentDescription(label, substring = true).fetchSemanticsNodes().size == 1
    }
    return onNodeWithContentDescription(label, substring = true).assertIsDisplayed()
}

private const val LOAD_TIMEOUT_MS = 30_000L
