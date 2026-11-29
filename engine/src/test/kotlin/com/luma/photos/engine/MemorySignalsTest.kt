package com.luma.photos.engine

import android.content.ComponentCallbacks2
import com.luma.photos.core.DeviceTier
import com.luma.photos.core.Pressure
import com.luma.photos.core.ResourcePolicy
import com.luma.photos.core.ResourceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySignalsTest {
    private val signals = MemorySignals()

    @Test
    fun hidingClearsVisibilityWithoutInventingPressure() {
        signals.enterForeground(false)
        signals.hide()
        assertFalse(signals.visible)
        assertEquals(Pressure.NORMAL, signals.pressure)
        val limits =
            ResourcePolicy.evaluate(
                ResourceSnapshot(DeviceTier.STANDARD, signals.pressure, false, false, false, signals.visible),
            )
        assertEquals(0L, limits.cacheBytes)
        assertTrue(limits.allowInference)
    }

    @Test
    fun delayedUiHiddenDoesNotOverrideForegroundLifecycle() {
        signals.enterForeground(false)
        signals.trim(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(signals.visible)
        assertEquals(Pressure.NORMAL, signals.pressure)
    }

    @Test
    fun pressureOnlyRecoversOnFreshForegroundWithHealthySystemSample() {
        signals.enterForeground(false)
        signals.trim(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(Pressure.ELEVATED, signals.pressure)
        signals.enterForeground(false)
        assertEquals(Pressure.ELEVATED, signals.pressure)
        signals.hide()
        signals.trim(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(Pressure.CRITICAL, signals.pressure)
        signals.enterForeground(true)
        assertEquals(Pressure.CRITICAL, signals.pressure)
        signals.hide()
        signals.enterForeground(false)
        assertEquals(Pressure.NORMAL, signals.pressure)
    }
}
