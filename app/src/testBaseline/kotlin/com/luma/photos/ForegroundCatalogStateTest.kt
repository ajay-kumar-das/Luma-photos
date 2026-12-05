package com.luma.photos

import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Revision
import com.luma.photos.data.CatalogView
import com.luma.photos.data.MediaChange
import com.luma.photos.feature.LibraryAccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundCatalogStateTest {
    private val full = CatalogAccess(AccessKind.FULL, AccessKind.FULL)
    private val selected = CatalogAccess(AccessKind.FULL, AccessKind.SELECTED)
    private val versions = mapOf("external_primary" to "provider")
    private val view = CatalogView(full, versions.keys, "", versions)

    @Test
    fun ordinaryFullAccessUpdatesKeepThePublicationAndItsPagingGeneration() {
        val state = ForegroundCatalogState()
        val initial = checkNotNull(state.prepare(view))
        state.publish(initial)
        repeat(BURST_EVENTS) { state.observeChange(MediaChange.CONTENT, full) }
        state.checkAuthority(versions)
        assertNull(state.prepare(view.copy()))
        assertSame(initial, state.publication)
        assertEquals(initial.access.scope, state.scope())
    }

    @Test
    fun accessSelectionStorageAndProviderChangesHideTheOldPublication() {
        val state = ForegroundCatalogState()
        val initial = checkNotNull(state.prepare(view))
        state.publish(initial)
        state.observeChange(MediaChange.CONTENT, selected)
        assertEquals(LibraryAccess.Indexing, state.access.value)
        assertTrue(state.scope().epoch > initial.access.scope.epoch)
        val limited = view.copy(access = selected, selection = "selected")
        state.publish(checkNotNull(state.prepare(limited)))
        state.observeChange(MediaChange.CONTENT, selected)
        assertNull(state.publication)
        state.publish(checkNotNull(state.prepare(view)))
        state.observeChange(MediaChange.STORAGE, full)
        assertNull(state.publication)
        state.publish(checkNotNull(state.prepare(view)))
        state.checkAuthority(versions.mapValues { "new-provider" })
        assertNull(state.publication)
        assertEquals(AccessKind.DENIED, state.scope().kind)
    }

    @Test
    fun permitsOnlyKnownMediaKindsWithGrants() {
        val ref = MediaRef(MediaId("external_primary", 1), Revision("provider", null, 1, 1))
        val image = ref.copy(incarnation = MediaIncarnation(MediaKind.IMAGE, 2))
        val video = ref.copy(incarnation = MediaIncarnation(MediaKind.VIDEO, 2))
        val imageOnly = CatalogAccess(AccessKind.FULL, AccessKind.DENIED)
        assertFalse(imageOnly.permitsPreview(ref))
        assertTrue(imageOnly.permitsPreview(image))
        assertFalse(imageOnly.permitsPreview(video))
        assertTrue(selected.permitsPreview(video))
    }

    @Test
    fun burstDuringCoalescingSchedulesOneRefreshWithoutWaitingForSilence() =
        runBlocking {
            val changes = Channel<Unit>(Channel.CONFLATED)
            var iterations = 0
            var windows = 0
            refreshCatalog(changes, coalesce = {
                windows++
                repeat(BURST_EVENTS) { changes.trySend(Unit) }
            }) {
                iterations++
                if (iterations == 1) changes.trySend(Unit) else changes.close()
                false
            }
            assertEquals(2, iterations)
            assertEquals(1, windows)
        }

    @Test
    fun staleScanRetriesOnceThenWaitsForAnotherEvent() =
        runBlocking {
            val changes = Channel<Unit>(Channel.CONFLATED)
            val second = CompletableDeferred<Unit>()
            var iterations = 0
            val job =
                launch {
                    refreshCatalog(changes, coalesce = {}) {
                        iterations++
                        if (iterations == 2) second.complete(Unit)
                        true
                    }
                }
            second.await()
            assertEquals(2, iterations)
            changes.close()
            job.join()
            assertEquals(2, iterations)
        }

    private companion object {
        const val BURST_EVENTS = 100
    }
}
