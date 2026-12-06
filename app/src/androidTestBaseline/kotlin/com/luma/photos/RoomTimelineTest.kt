package com.luma.photos

import android.util.Log
import android.view.KeyEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.lifecycle.SavedStateHandle
import androidx.paging.PagingData
import androidx.paging.filter
import androidx.paging.map
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import com.luma.photos.core.ScrubDates
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import com.luma.photos.data.CatalogDatabase
import com.luma.photos.data.CatalogView
import com.luma.photos.data.TimelineRepository
import com.luma.photos.feature.LibraryAccess
import com.luma.photos.feature.LibraryDateAccess
import com.luma.photos.feature.LibrarySession
import com.luma.photos.feature.LibraryViewModel
import com.luma.photos.feature.libraryScreen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class RoomTimelineTest {
    @get:Rule
    val compose = createComposeRule()
    private lateinit var database: CatalogDatabase
    internal lateinit var session: RoomSession
    private val zone = ZoneId.of("UTC")
    internal val activeZone = androidx.compose.runtime.mutableStateOf(zone)

    @Before
    fun seedCatalog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        val start = Instant.parse("2024-03-15T12:00:00Z").toEpochMilli()
        // Rows 1 and 2 share a day. Each older day has 20 photos. Only rows 3+ are selected.
        database.openHelper.writableDatabase.execSQL(
            """
            WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i + 1 FROM ids WHERE i < 30000)
            INSERT INTO media(volume,rowId,kind,capturedMs,providerEpoch,generation,incarnation,
                modifiedSeconds,bytes,selection,hidden)
            SELECT 'external',i,0,? - CASE WHEN i <= 2 THEN i ELSE
                (1 + (i - 3) / 20) * 86400000 + i END,'v',1,1,1,100,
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
        session.fixture?.close()
        database.close()
    }

    @Test
    fun delayedGroupedRefreshPreservesNonRepresentativeFocalIdentity() {
        val focal = startAndPinch()
        session.release.complete(Unit)
        val group = compose.visibleTile("Mar 15, 2024, 2 items").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(kotlin.math.abs(group.top + group.height * FOCAL_FRACTION - focal) <= group.height)
        compose.assertFirstGroup("Mar 15, 2024, 2 items")
        compose.onNodeWithText("All Photos").performClick()
        compose.awaitPhoto()
        assertEquals(
            2L,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
        Log.i("LumaCatalogBenchmark", "30000 rows: grouped pinch retained focal row 2")
    }

    @Test
    fun accessibilityScrollSupersedesPendingFocalPlacement() {
        session.maskFirstDay.value = true
        startAndPinch()
        session.release.complete(Unit)
        compose.visibleTile("Mar 14, 2024, 20 items")
        val grid = compose.onNode(hasScrollAction())
        val before = compose.firstGroup()
        val height = grid.fetchSemanticsNode().boundsInRoot.height
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, height) }
        compose.waitUntil(LOAD_TIMEOUT_MS) { compose.firstGroup() != before }
        val chosen = compose.firstGroup()
        // The old focal row (2) is still unavailable. A semantic scroll must own the new anchor now.
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            (
                session.activeAnchor
                    ?.invoke()
                    ?.id
                    ?.rowId ?: 0
            ) > FIRST_SELECTED_ROW
        }
        val afterInput = session.activeAnchor?.invoke()
        session.maskFirstDay.value = false
        compose.waitUntil(LOAD_TIMEOUT_MS) { session.unmasked.isCompleted }
        compose.waitForIdle()
        compose.visibleTile(chosen)
        compose.onNodeWithContentDescription("Mar 15, 2024, 2 items").assertDoesNotExist()
        assertEquals(afterInput, session.restartAnchor.get())
    }

    @Test
    fun compactDateControlsRemainOperable() {
        checkCompactDates(compose, session, zone)
    }

    @Test
    fun scrubDateAcrossThirtyThousandRows() {
        checkScrubDates(compose, session, zone)
    }

    @Test
    fun pendingUtcRestoreCannotPublishAfterZoneChangeAndAccessLoss() {
        startAndPinch()
        val nextZone = ZoneId.of("Pacific/Kiritimati")
        compose.runOnIdle { activeZone.value = nextZone }
        compose.waitUntil(LOAD_TIMEOUT_MS) { session.observedZone.get() == nextZone }
        compose.runOnIdle { session.access.value = LibraryAccess.Denied }
        compose.onNodeWithText("Allow access").assertIsDisplayed()
        session.release.complete(Unit)
        compose.onNodeWithTag("timeline-surface").assertDoesNotExist()
        compose.runOnIdle { session.access.value = available(2, AccessKind.SELECTED) }
        compose.assertFirstGroup("Mar 15, 2024, 20 items")
        compose.onNodeWithContentDescription("Mar 16, 2024, 2 items").assertDoesNotExist()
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
        compose.assertFirstGroup("Mar 14, 2024, 20 items")
        compose.onNodeWithContentDescription("Mar 15, 2024", substring = true).assertDoesNotExist()
        compose.onNodeWithText("All Photos").performClick()
        compose.awaitPhoto()
        assertEquals(
            FIRST_SELECTED_ROW,
            session.requested
                .get()
                ?.id
                ?.rowId,
        )
        Log.i("LumaCatalogBenchmark", "30000 rows: removed focal row 2 resolved to selected row 3")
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
        val before = compose.visibleTile(year).fetchSemanticsNode().boundsInRoot
        compose.visibleTile(year).performClick()
        compose.visibleTile(month).performClick()
        compose.visibleTile(day).performTouchInput {
            down(0, center - Offset(2f, 0f))
            down(1, center + Offset(2f, 0f))
            cancel()
        }
        compose.visibleTile(day).performClick()
        compose.assertTieOrder(video, photo)
        for (label in listOf(day, month, year)) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.visibleTile(label)
        }
        assertEquals(before, compose.visibleTile(year).fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun maintainedPinchCrossesMultipleStopsAndReversesBeforeLift() {
        val native = TimelineJpeg()
        session.fixture = native
        val model = LibraryViewModel(session, SavedStateHandle())
        model.setLevel(TimelineLevel.YEARS)
        compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, zone) } }
        val tile = compose.visibleTile("2024,").fetchSemanticsNode().boundsInRoot
        val surface = compose.onNodeWithTag("timeline-surface")
        val origin = tile.center - surface.fetchSemanticsNode().boundsInRoot.topLeft
        val gap = Offset(tile.width / INITIAL_GAP_DIVISOR, 0f)
        val initial = compose.nativeCounts(session, native)
        surface.performTouchInput {
            down(0, origin - gap)
            down(1, origin + gap)
            for (frame in 1..PREVIEW_FRAMES) {
                val spread = gap * (1f + frame * PREVIEW_INCREMENT)
                spreadAt(origin, spread)
            }
        }
        compose.waitForIdle()
        assertEquals(initial, compose.nativeCounts(session, native))
        Log.i("LumaCatalogBenchmark", "Preview frames=$PREVIEW_FRAMES reads/workers/pagers=$initial")
        surface.performTouchInput {
            spreadAt(origin, gap * FULL_SPREAD)
        }
        compose.onNodeWithText("All Photos").assertIsSelected()
        surface.performTouchInput {
            spreadAt(origin, gap * NEAR_TERMINAL)
        }
        val terminal = surface.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Show five columns", terminal.label)
        surface.performTouchInput {
            spreadAt(origin, gap)
            up(1)
            up(0)
        }
        compose.onNodeWithText("Years").assertIsSelected()
        compose.visibleTile("2024,")
        surface.performTouchInput {
            down(0, origin - gap)
            down(1, origin + gap)
            spreadAt(origin, gap * MONTH_SPAN)
        }
        compose.onNodeWithText("Months").assertIsSelected()
        surface.performTouchInput {
            spreadAt(origin, gap * DAY_SPAN)
        }
        compose.onNodeWithText("Loading media…").assertIsDisplayed()
        surface.performTouchInput {
            spreadAt(origin, gap * MONTH_SPAN)
            up(1)
            up(0)
        }
        session.release.complete(Unit)
        compose.visibleTile("March 2024,")
        compose.onNodeWithText("Months").assertIsSelected()
    }

    @Test
    fun deepAfterPageDropsChangesDensityWithoutOpeningAnotherPager() {
        val saved = SavedStateHandle()
        val model = androidx.compose.runtime.mutableStateOf(LibraryViewModel(session, saved))
        compose.setContent {
            androidx.compose.runtime.key(model.value) { MaterialTheme { libraryScreen(model.value, {}, {}, zone) } }
        }
        compose.awaitPhoto()
        val grid = compose.onNode(hasScrollAction())

        fun firstRow() =
            compose
                .onAllNodesWithContentDescription("Photo,", substring = true)
                .fetchSemanticsNodes()
                .minOf { it.config[SemanticsProperties.TestTag].split(':')[1].toInt() }
        val height = grid.fetchSemanticsNode().boundsInRoot.height
        var row = firstRow()
        while (row < DEEP_ROW) {
            grid.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, height) }
            compose.waitUntil(LOAD_TIMEOUT_MS) { firstRow() > row }
            row = firstRow()
        }
        val key = mediaKey(row)
        val indexOf = grid.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
        val retainedIndex = indexOf(key)
        org.junit.Assert.assertTrue("row=$row retainedIndex=$retainedIndex", retainedIndex in 0 until row - 1)
        val count = session.pagers.get()
        val surface = compose.onNodeWithTag("timeline-surface")
        val action = surface.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        compose.runOnIdle { org.junit.Assert.assertTrue(action.action()) }
        compose.waitForIdle()
        assertEquals(count, session.pagers.get())
        compose.onNodeWithTag(key).assertIsDisplayed()
        val previous = firstRow()
        grid.performSemanticsAction(SemanticsActions.ScrollBy) { scroll -> scroll(0f, height) }
        compose.waitUntil(LOAD_TIMEOUT_MS) { firstRow() > previous }
        val afterScroll = firstRow()
        compose.runOnIdle { model.value = LibraryViewModel(session, saved) }
        compose.waitUntil(LOAD_TIMEOUT_MS) {
            session.requested
                .get()
                ?.id
                ?.rowId == afterScroll.toLong()
        }
        val restored = surface.fetchSemanticsNode().config[SemanticsActions.CustomActions].single()
        assertEquals("Show three columns", restored.label)
        val result = "30000 rows: density switch at row=$row retainedIndex=$retainedIndex pagers=$count"
        Log.i("LumaCatalogBenchmark", result)
    }

    internal class RoomSession(
        private val repository: TimelineRepository,
    ) : LibrarySession {
        override val access = MutableStateFlow<LibraryAccess>(available(1, AccessKind.FULL))
        val release = CompletableDeferred<Unit>()
        val maskFirstDay = MutableStateFlow(false)
        val unmasked = CompletableDeferred<Unit>()
        val restartAnchor = AtomicReference<TimelinePosition?>()

        @Volatile var activeAnchor: (() -> TimelinePosition?)? = null
        val pagers = AtomicInteger()
        val reads = AtomicInteger()
        var fixture: TimelineJpeg? = null
        val requested = AtomicReference<TimelinePosition?>()
        val observedZone = AtomicReference<ZoneId>()

        @Volatile
        var epoch = 0L

        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        override fun timeline(
            access: LibraryAccess.Available,
            level: TimelineLevel,
            zone: ZoneId,
            anchor: () -> TimelinePosition?,
        ): Flow<PagingData<TimelineEntry>> =
            flow {
                pagers.incrementAndGet()
                requested.set(anchor())
                observedZone.set(zone)
                epoch = access.scope.epoch
                if (level == TimelineLevel.DAYS) release.await()
                val view = CatalogView(access.grants, setOf("external"), "selected")

                fun pages() = repository.timeline(view, level, zone, anchor) { this@RoomSession.access.value == access }
                if (level == TimelineLevel.DAYS && maskFirstDay.value) {
                    activeAnchor = anchor
                    emitAll(
                        maskFirstDay.flatMapLatest { hidden ->
                            restartAnchor.set(anchor())
                            pages().map { page ->
                                if (hidden) {
                                    page.filter { it.media.position.id.rowId > 2 }
                                } else {
                                    page.map {
                                        unmasked.complete(Unit)
                                        it
                                    }
                                }
                            }
                        },
                    )
                } else {
                    emitAll(pages())
                }
            }

        override suspend fun whileVisible() = Unit

        override fun refresh(hide: Boolean) = Unit

        val boundsReads = AtomicInteger()
        val dateReads = AtomicInteger()
        var dateGate = CompletableDeferred<Unit>()
        var holdDate = false

        override val dates =
            object : LibraryDateAccess {
                private val mounted = setOf("external")

                private fun view(access: LibraryAccess.Available) = CatalogView(access.grants, mounted, "selected")

                override suspend fun bounds(
                    access: LibraryAccess.Available,
                    zone: ZoneId,
                ): Outcome<ScrubDates> {
                    boundsReads.incrementAndGet()
                    val span = repository.dateBounds(view(access), zone)
                    return span?.let { Outcome.Ok(it) } ?: Outcome.Error(Failure.MISSING)
                }

                override suspend fun resolve(
                    access: LibraryAccess.Available,
                    day: LocalDate,
                    zone: ZoneId,
                ): Outcome<TimelinePosition> {
                    dateReads.incrementAndGet()
                    val row = repository.dateAnchor(view(access), day, zone)
                    if (holdDate) dateGate.await()
                    return row?.let { Outcome.Ok(it) } ?: Outcome.Error(Failure.MISSING)
                }
            }

        override val prefetchEnabled = MutableStateFlow(false)

        override suspend fun load(
            request: ThumbnailRequest,
            admission: DecodeAdmission,
        ): Outcome<android.graphics.Bitmap> {
            reads.incrementAndGet()
            return fixture?.load(request, admission) ?: Outcome.Error(Failure.MISSING)
        }
    }

    internal companion object {
        const val FOCAL_FRACTION = 0.72f
        const val FIRST_SELECTED_ROW = 3L
        const val FINGER_SPREAD = 0.33f
        const val INITIAL_GAP_DIVISOR = 16f
        const val DEEP_ROW = 576
        const val FULL_SPREAD = 10f
        const val NEAR_TERMINAL = 4.2f
        const val MONTH_SPAN = 1.5f
        const val DAY_SPAN = 2.2f
        const val PREVIEW_FRAMES = 8
        const val PREVIEW_INCREMENT = 0.02f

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

private const val TIE_PHOTO_ID = 25_001L
private const val TIE_VIDEO_ID = 25_002L
private const val DAY_MS = 86_400_000L

private fun ComposeContentTestRule.visibleTile(label: String): SemanticsNodeInteraction {
    waitUntil(LOAD_TIMEOUT_MS) {
        onAllNodesWithContentDescription(label, substring = true).fetchSemanticsNodes().size == 1
    }
    return onNodeWithContentDescription(label, substring = true).assertIsDisplayed()
}

private const val LOAD_TIMEOUT_MS = 30_000L

private fun mediaKey(row: Int) = "external:$row:v:1:IMAGE"

private fun ComposeContentTestRule.assertTieOrder(
    video: String,
    photo: String,
) {
    val first = visibleTile(video).fetchSemanticsNode().boundsInRoot
    val second = visibleTile(photo).fetchSemanticsNode().boundsInRoot
    org.junit.Assert.assertTrue(first.top < second.top || (first.top == second.top && first.left < second.left))
}

private fun androidx.compose.ui.test.TouchInjectionScope.spreadAt(
    origin: Offset,
    gap: Offset,
) {
    updatePointerTo(0, origin - gap)
    updatePointerTo(1, origin + gap)
    move()
}

private fun ComposeContentTestRule.nativeCounts(
    session: RoomTimelineTest.RoomSession,
    native: TimelineJpeg,
): Triple<Int, Int, Int> {
    waitUntil(LOAD_TIMEOUT_MS) { native.completed.get() == session.reads.get() && native.successes.get() > 0 }
    return Triple(session.reads.get(), native.entries.get(), session.pagers.get())
}

private fun ComposeContentTestRule.assertFirstGroup(label: String) {
    this.waitUntil(LOAD_TIMEOUT_MS) {
        this.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()
    }
    val tile =
        this
            .onNodeWithContentDescription(label)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
    val grid = this.onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
    org.junit.Assert.assertTrue(kotlin.math.abs(grid.top - tile.top) <= tile.height)
}

private fun ComposeContentTestRule.firstGroup(): String =
    onAllNodesWithContentDescription("items", substring = true)
        .fetchSemanticsNodes()
        .minWith(compareBy({ it.boundsInRoot.top }, { it.boundsInRoot.left }))
        .config[SemanticsProperties.ContentDescription]
        .single()

private fun ComposeContentTestRule.awaitPhoto() {
    this.waitUntil(LOAD_TIMEOUT_MS) {
        this.onAllNodesWithContentDescription("Photo,", substring = true).fetchSemanticsNodes().size >= 2
    }
}

private fun RoomTimelineTest.startAndPinch(): Float {
    val model = LibraryViewModel(session, SavedStateHandle())
    compose.setContent { MaterialTheme { libraryScreen(model, {}, {}, activeZone.value) } }
    compose.awaitPhoto()
    val target = compose.onAllNodesWithContentDescription("Photo,", substring = true)[1]
    val bounds = target.fetchSemanticsNode().boundsInRoot
    target.performTouchInput {
        val origin = Offset(center.x, height * RoomTimelineTest.FOCAL_FRACTION)
        val spread = Offset(width * RoomTimelineTest.FINGER_SPREAD, 0f)
        pinch(
            start0 = origin - spread,
            end0 = origin - spread / 2f,
            start1 = origin + spread,
            end1 = origin + spread / 2f,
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
    return bounds.top + bounds.height * RoomTimelineTest.FOCAL_FRACTION
}
