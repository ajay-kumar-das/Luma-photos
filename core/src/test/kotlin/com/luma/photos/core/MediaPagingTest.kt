package com.luma.photos.core
import org.junit.Assert.*
import org.junit.Test
class MediaPagingTest {
    private fun item(id: Long, time: Long = 10, volume: String = "external_primary") =
        MediaSummary(MediaRef(MediaId(volume,id),Revision("v",null,0,1)),MediaKind.IMAGE,time,1,1,0)
    @Test fun stableOrderingAcrossVolumesAndTies() {
        assertEquals(listOf(item(3),item(2),item(1,9)), listOf(item(1,9),item(2),item(3)).sortedWith(MediaPaging.order))
        assertTrue(MediaPaging.isAfter(item(9,10,"z"),Cursor(10,MediaId("a",1),1)))
    }
    @Test fun cursorExcludesBoundary() {
        val c = Cursor(10,MediaId("external_primary",3),1)
        assertFalse(MediaPaging.isAfter(item(3),c))
        assertTrue(MediaPaging.isAfter(item(2),c))
        assertFalse(MediaPaging.isAfter(item(4),c))
    }
    @Test fun lookaheadCreatesCursor() {
        val p = MediaPaging.pageOf(listOf(item(3),item(2)),1,7)
        assertEquals(listOf(item(3)),p.items)
        assertEquals(Cursor(10,item(3).ref.id,7),p.next)
    }
    @Test fun finalPageHasNoCursor() { assertNull(MediaPaging.pageOf(listOf(item(1)),1,1).next) }
    @Test fun emptyPage() { assertTrue(MediaPaging.pageOf(emptyList(),1,1).items.isEmpty()) }
    @Test(expected=IllegalArgumentException::class) fun rejectsZero() { MediaPaging.validateLimit(0) }
    @Test(expected=IllegalArgumentException::class) fun rejectsOversize() { MediaPaging.validateLimit(201) }
}
