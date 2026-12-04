package com.luma.photos

import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

    private class RoomSession(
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
        const val LOAD_TIMEOUT_MS = 30_000L
        const val FIRST_SELECTED_ROW = 3L
        const val FINGER_SPREAD = 0.33f

        fun available(
            epoch: Long,
            kind: AccessKind,
        ) = LibraryAccess.Available(AccessScope(epoch, kind), CatalogAccess(kind, kind))
    }
}
