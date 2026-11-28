package com.luma.photos.core
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResourcePolicyTest {
    private val normal = ResourceSnapshot(DeviceTier.STANDARD, Pressure.NORMAL, false, false, false)

    @Test fun standardBudget() {
        assertEquals(8L * 1024 * 1024, ResourcePolicy.evaluate(normal).cacheBytes)
    }

    @Test fun lowRamLimits() {
        val x = ResourcePolicy.evaluate(normal.copy(tier = DeviceTier.LOW))
        assertEquals(4L * 1024 * 1024, x.cacheBytes)
        assertEquals(1, x.decodePermits)
    }

    @Test fun highRamBudget() {
        assertEquals(12L * 1024 * 1024, ResourcePolicy.evaluate(normal.copy(tier = DeviceTier.HIGH)).cacheBytes)
    }

    @Test fun elevatedPressure() {
        val x = ResourcePolicy.evaluate(normal.copy(pressure = Pressure.ELEVATED))
        assertEquals(4L * 1024 * 1024, x.cacheBytes)
        assertFalse(x.allowInference)
    }

    @Test fun criticalPressure() {
        val x = ResourcePolicy.evaluate(normal.copy(pressure = Pressure.CRITICAL))
        assertEquals(0L, x.cacheBytes)
        assertFalse(x.allowInference)
    }

    @Test fun idleAllowsInference() {
        assertTrue(ResourcePolicy.evaluate(normal).allowInference)
    }

    @Test fun foregroundBlocksInference() {
        assertFalse(ResourcePolicy.evaluate(normal.copy(foregroundBusy = true)).allowInference)
    }

    @Test fun batterySaverBlocksInference() {
        assertFalse(ResourcePolicy.evaluate(normal.copy(batterySaver = true)).allowInference)
    }

    @Test fun hiddenTrimsCacheWithoutBlockingBackgroundInference() {
        val limits = ResourcePolicy.evaluate(normal.copy(visible = false))
        assertEquals(0L, limits.cacheBytes)
        assertEquals(1, limits.decodePermits)
        assertTrue(limits.allowInference)
    }

    @Test fun hiddenCriticalPressureStillBlocksInference() {
        assertFalse(ResourcePolicy.evaluate(normal.copy(visible = false, pressure = Pressure.CRITICAL)).allowInference)
    }

    @Test fun heavySessionBlocksInference() {
        assertFalse(ResourcePolicy.evaluate(normal.copy(heavySessionActive = true)).allowInference)
    }
}
