package com.luma.photos.core
import org.junit.Assert.*
import org.junit.Test
class GalleryStateTest {
    private val item = MediaSummary(MediaRef(MediaId("v",1),Revision("v",null,0,1)),MediaKind.IMAGE,1,1,1,0)
    @Test fun initialLoadAllowed() { assertTrue(GalleryState().canLoad) }
    @Test fun concurrentLoadBlocked() { assertFalse(GalleryState().start().canLoad) }
    @Test fun terminalPageStopsLoading() { assertFalse(GalleryState().accept(Page(listOf(item),null)).canLoad) }
    @Test fun duplicateIdentityRemoved() {
        val state = GalleryState(items=listOf(item)).accept(Page(listOf(item),null))
        assertEquals(listOf(item),state.items)
    }
    @Test fun failureAllowsRetry() { assertTrue(GalleryState().start().fail(Failure.RETRYABLE).canLoad) }
}
