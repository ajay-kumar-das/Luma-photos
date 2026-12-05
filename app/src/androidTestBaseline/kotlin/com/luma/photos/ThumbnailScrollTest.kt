package com.luma.photos

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.ImageUse
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import com.luma.photos.data.CatalogDatabase
import com.luma.photos.data.CatalogView
import com.luma.photos.data.TimelineRepository
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibrarySession
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.ZoneId

class ThumbnailScrollTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun forwardAndReverseAcrossThirtyThousandRowCatalog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val session = GeneratedSession(TimelineRepository(database))
        try {
            database.openHelper.writableDatabase.execSQL(
                """
                WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ids WHERE i<30000)
                INSERT INTO media(volume,rowId,kind,capturedMs,providerEpoch,generation,incarnation,
                    modifiedSeconds,bytes,selection,hidden)
                SELECT 'fixture',i,0,30001-i,'v',1,1,1,100,NULL,0 FROM ids
                """.trimIndent(),
            )
            val model = LibraryViewModel(session, SavedStateHandle())
            compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, ZoneId.of("UTC")) } }
            val photos = compose.onAllNodesWithContentDescription("Photo,", substring = true)
            compose.waitUntil(TIMEOUT_MS) { photos.fetchSemanticsNodes().isNotEmpty() }
            val tileWidth =
                photos[0]
                    .fetchSemanticsNode()
                    .boundsInRoot.width
                    .toInt()
            val grid = compose.onNode(hasScrollAction())
            val stride = grid.fetchSemanticsNode().boundsInRoot.height
            repeat(SCROLL_STEPS) { grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, stride) } }
            val forward = session.highestRow
            assertTrue(forward > INITIAL_PAGE)
            repeat(SCROLL_STEPS) { grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, -stride) } }
            compose.waitForIdle()
            assertTrue(session.firstRequests > 1)
            assertTrue(session.peak in 1..2)
            assertTrue(session.sides.any { kotlin.math.abs(it - tileWidth.coerceAtMost(MAX_SIDE)) <= 1 })
            assertTrue(session.sides.all { it in 1..MAX_SIDE })
            Log.i(
                "LumaCatalogBenchmark",
                "P2_UI rows=30000 steps=$SCROLL_STEPS each_way highest_row=$forward calls=${session.calls} " +
                    "peak=${session.peak} cancelled=${session.cancelled} sizes=${session.sides}",
            )
        } finally {
            compose.runOnIdle { session.access.value = LibraryAccess.Denied }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun backFromFailedPhotoRestoresScrolledRoomTileAndOffset() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val session = GeneratedSession(TimelineRepository(database))
        try {
            database.openHelper.writableDatabase.execSQL(
                """
                WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ids WHERE i<600)
                INSERT INTO media(volume,rowId,kind,capturedMs,providerEpoch,generation,incarnation,
                    modifiedSeconds,bytes,selection,hidden)
                SELECT 'fixture',i,0,i*86400000,'v',1,1,1,100,NULL,0 FROM ids
                """.trimIndent(),
            )
            val model = LibraryViewModel(session, SavedStateHandle())
            compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, ZoneId.of("UTC")) } }
            val photos = compose.onAllNodesWithContentDescription("Photo,", substring = true)
            compose.waitUntil(TIMEOUT_MS) { photos.fetchSemanticsNodes().size > MIN_VISIBLE }
            val grid = compose.onNode(hasScrollAction())
            val height = photos[0].fetchSemanticsNode().boundsInRoot.height
            grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, height * SCROLL_ROWS) }
            compose.waitForIdle()
            val tile = photos.fetchSemanticsNodes().first { it.boundsInRoot.height == height }
            val label = tile.config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription].single()
            val before = tile.boundsInRoot
            compose.onNodeWithContentDescription(label).performClick()
            compose.onNodeWithText("Could not open this photo.").assertExists()
            compose.onNodeWithText("Back to Library").performClick()
            compose.waitUntil(TIMEOUT_MS) {
                val restored = compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().singleOrNull()
                restored?.boundsInRoot == before
            }
        } finally {
            compose.runOnIdle { session.access.value = LibraryAccess.Denied }
            compose.waitForIdle()
            database.close()
        }
    }

    private class GeneratedSession(
        private val repo: TimelineRepository,
    ) : LibrarySession {
        private val grants = CatalogAccess(AccessKind.FULL, AccessKind.FULL)
        private val full = LibraryAccess.Available(AccessScope(1, AccessKind.FULL), grants)
        override val access = MutableStateFlow<LibraryAccess>(full)
        override val prefetchEnabled = MutableStateFlow(true)
        val sides = mutableSetOf<Int>()
        var peak = 0
        var calls = 0
        var cancelled = 0
        var firstRequests = 0
        var highestRow = 0L
        private var active = 0
        private val bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override suspend fun whileVisible() = Unit

        override fun refresh(hide: Boolean) = Unit

        override fun timeline(
            access: LibraryAccess.Available,
            level: TimelineLevel,
            zone: ZoneId,
            anchor: () -> TimelinePosition?,
        ) = repo.timeline(CatalogView(grants, setOf("fixture"), ""), level, zone, anchor) {
            this.access.value == access
        }

        override suspend fun load(
            request: ThumbnailRequest,
            admission: DecodeAdmission,
        ): Outcome<Bitmap> {
            if (request.use == ImageUse.VIEWER) return Outcome.Error(Failure.CORRUPT)
            highestRow = maxOf(highestRow, request.ref.id.rowId)
            if (request.ref.id.rowId == 1L) firstRequests++
            sides += request.size.width
            assertEquals(request.size.width, request.size.height)
            calls++
            active++
            peak = maxOf(peak, active)
            try {
                yield()
                return Outcome.Ok(bitmap)
            } catch (failure: kotlinx.coroutines.CancellationException) {
                cancelled++
                throw failure
            } finally {
                active--
            }
        }
    }

    private companion object {
        const val MIN_VISIBLE = 4
        const val SCROLL_ROWS = 8.5f
        const val TIMEOUT_MS = 30_000L
        const val SCROLL_STEPS = 24
        const val INITIAL_PAGE = 120
        const val MAX_SIDE = 512
    }
}
