package com.luma.photos.core
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaContractsTest {
    private val scope = AccessScope(1, AccessKind.FULL)
    private val filter = MediaFilter()
    private val anchor = PageAnchor(10, MediaId("primary", 1), filter, scope, 2)

    @Test fun validAnchor() {
        assertEquals(Outcome.Ok(Unit), MediaOrdering.validate(anchor, filter, scope, 2))
    }

    @Test fun staleEpoch() {
        assertEquals(Outcome.Error(Failure.STALE), MediaOrdering.validate(anchor, filter, scope.copy(epoch = 2), 2))
    }

    @Test fun staleFilter() {
        val changedFilter = MediaFilter(MediaKind.VIDEO)
        assertEquals(Outcome.Error(Failure.STALE), MediaOrdering.validate(anchor, changedFilter, scope, 2))
    }

    @Test fun staleCatalog() {
        assertEquals(Outcome.Error(Failure.STALE), MediaOrdering.validate(anchor, filter, scope, 3))
    }

    @Test fun deniedOverridesAnchor() {
        val denied = scope.copy(kind = AccessKind.DENIED)
        assertEquals(Outcome.Error(Failure.DENIED), MediaOrdering.validate(anchor, filter, denied, 2))
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidRange() {
        MediaFilter(fromMs = 10, untilMs = 10)
    }

    @Test(expected = IllegalArgumentException::class)
    fun invalidId() {
        MediaId("primary", 0)
    }

    @Test fun stableOrder() {
        fun item(
            volume: String,
            id: Long,
            date: Long,
        ) = MediaSummary(MediaRef(MediaId(volume, id), Revision("v", null, 0, 0)), date, MediaKind.IMAGE)
        val a = item("a", 1, 10)
        val b = item("a", 2, 10)
        val c = item("b", 3, 10)
        val d = item("b", 4, 11)
        assertEquals(listOf(d, b, a, c), listOf(c, a, d, b).sortedWith(MediaOrdering.comparator))
    }
}
