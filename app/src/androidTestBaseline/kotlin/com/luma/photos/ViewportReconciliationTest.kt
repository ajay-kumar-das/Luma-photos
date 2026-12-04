package com.luma.photos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.paging.PagingData
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.CatalogItem
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.MediaSummary
import com.luma.photos.core.Revision
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import com.luma.photos.data.CatalogDatabase
import com.luma.photos.data.TimelineRepository
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibrarySession
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

class ViewportReconciliationTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()
    private lateinit var database: CatalogDatabase
    private lateinit var session: RoomPinchTest.RoomSession
    private lateinit var saved: SavedStateHandle
    private val zone = ZoneId.of("UTC")
    private val height = mutableStateOf(800.dp)
    private val next = AtomicReference<CompletableDeferred<Unit>?>()
    private val blocked = CompletableDeferred<Unit>()
    private val zoneStart = Instant.parse("2024-03-15T12:00:00Z").toEpochMilli()

    @Before
    fun setup() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        database.openHelper.writableDatabase.execSQL(
            """
            WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ids WHERE i < 20)
            INSERT INTO media(volume,rowId,kind,capturedMs,providerEpoch,generation,incarnation,
                modifiedSeconds,bytes,selection,hidden)
            SELECT 'external',i,0,? - (i-1)*86400000,'v',1,1,1,100,NULL,0 FROM ids
            """.trimIndent(),
            arrayOf(zoneStart),
        )
        session = RoomPinchTest.RoomSession(TimelineRepository(database))
        session.release.complete(Unit)
    }

    @After
    fun close() {
        compose.runOnIdle { session.access.value = LibraryAccess.Denied }
        compose.waitForIdle()
        database.close()
    }

    @Test
    fun passiveBucketDeletionReplacesGenerationAndSurvivesActivityRecreation() {
        render(FIRST_ROW)
        assertTop("Mar 15, 2024, 1 item")
        val resume = CompletableDeferred<Unit>()
        next.set(resume)
        database.runInTransaction {
            database.openHelper.writableDatabase.execSQL("DELETE FROM media WHERE rowId = 1")
        }
        compose.waitUntil(TIMEOUT_MS) { blocked.isCompleted }
        assertEquals(FIRST_ROW, savedRow())
        resume.complete(Unit)
        assertTop("Mar 14, 2024, 1 item")
        compose.waitUntil(TIMEOUT_MS) { savedRow() == SECOND_ROW }
        compose.onNodeWithContentDescription("Mar 15, 2024, 1 item").assertDoesNotExist()
        compose.activityRule.scenario.recreate()
        render(FIRST_ROW)
        assertTop("Mar 14, 2024, 1 item")
        assertEquals(
            SECOND_ROW,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
        assertEquals(SECOND_ROW, savedRow())
    }

    @Test
    fun passiveResizeFallsBackOnlyAfterRestoredBucketLeavesTheViewport() {
        database.openHelper.writableDatabase.execSQL("DELETE FROM media WHERE rowId > 3")
        render(THIRD_ROW)
        assertTop("Mar 15, 2024, 1 item")
        compose.onNodeWithContentDescription("Mar 13, 2024, 1 item").assertIsDisplayed()
        assertEquals(THIRD_ROW, savedRow())
        compose.runOnIdle { height.value = 230.dp }
        assertTop("Mar 15, 2024, 1 item")
        compose.waitUntil(TIMEOUT_MS) { savedRow() == FIRST_ROW }
        compose.activityRule.scenario.recreate()
        render(THIRD_ROW)
        assertTop("Mar 15, 2024, 1 item")
        assertEquals(
            FIRST_ROW,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
    }

    private fun render(initial: Long) {
        val gated =
            object : LibrarySession by session {
                override fun timeline(
                    access: LibraryAccess.Available,
                    level: TimelineLevel,
                    zone: ZoneId,
                    anchor: () -> TimelinePosition?,
                ): Flow<PagingData<TimelineEntry>> =
                    session.timeline(access, level, zone, anchor).onEach {
                        next.getAndSet(null)?.let { gate ->
                            blocked.complete(Unit)
                            gate.await()
                        }
                    }
            }
        val factory =
            viewModelFactory {
                initializer {
                    saved = createSavedStateHandle()
                    LibraryViewModel(gated, saved).also { model ->
                        val kind = MediaKind.IMAGE
                        val revision = Revision("v", 1, 1, FIXTURE_BYTES)
                        val ref = MediaRef(MediaId("external", initial), revision, MediaIncarnation(kind, 1))
                        val media = CatalogItem(MediaSummary(ref, zoneStart - (initial - 1) * DAY_MS, kind))
                        model.rememberViewport(TimelineEntry(media), 0f)
                        model.setLevel(TimelineLevel.DAYS)
                    }
                }
            }
        compose.activityRule.scenario.onActivity { activity ->
            val model = ViewModelProvider(activity, factory)[LibraryViewModel::class.java]
            activity.setContent {
                MaterialTheme {
                    Box(
                        Modifier.width(320.dp).height(height.value),
                    ) { libraryScreen(model, {}, {}, zone) }
                }
            }
        }
    }

    private fun savedRow(): Long? = saved.get<Bundle>("anchor")?.getLong("row")

    private fun assertTop(label: String) {
        compose.waitUntil(TIMEOUT_MS) {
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

    private companion object {
        const val FIXTURE_BYTES = 100L
        const val FIRST_ROW = 1L
        const val SECOND_ROW = 2L
        const val DAY_MS = 86_400_000L
        const val THIRD_ROW = 3L
        const val TIMEOUT_MS = 30_000L
    }
}
