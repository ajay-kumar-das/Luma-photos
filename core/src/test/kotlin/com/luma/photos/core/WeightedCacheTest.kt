package com.luma.photos.core
import org.junit.Assert.*
import org.junit.Test
class WeightedCacheTest {
    private fun cache() = WeightedCache<String, String>(4) { it.length.toLong() }
    @Test fun evictsLeastRecentlyUsed() {
        val c = cache(); c.put("a","aa"); c.put("b","bb"); c.get("a"); c.put("c","cc")
        assertNull(c.get("b")); assertEquals("aa",c.get("a")); assertEquals(4L,c.bytes())
    }
    @Test fun replacementAccountsBytes() {
        val c = cache(); c.put("a","aaaa"); c.put("a","a"); assertEquals(1L,c.bytes())
    }
    @Test fun oversizedNotRetained() {
        val c = cache(); c.put("a","aaaaa"); assertNull(c.get("a")); assertEquals(0L,c.bytes())
    }
    @Test fun trimToZero() {
        val c = cache(); c.put("a","aa"); c.resize(0); assertNull(c.get("a")); assertEquals(0L,c.bytes())
    }
    @Test fun clearRetainsBudget() {
        val c = cache(); c.put("a","aa"); c.clear(); c.put("b","bbbb"); assertEquals(4L,c.bytes())
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsZeroWeight() { cache().put("a","") }
    @Test fun avoidsOverflow() {
        val c = WeightedCache<String, Long>(Long.MAX_VALUE) { it }
        c.put("a",Long.MAX_VALUE); c.put("b",1); assertEquals(1L,c.bytes())
    }
}
