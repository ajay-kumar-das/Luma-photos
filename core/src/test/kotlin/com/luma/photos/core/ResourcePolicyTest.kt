package com.luma.photos.core
import org.junit.Assert.*
import org.junit.Test
class ResourcePolicyTest {
    private val normal = ResourceState(false, Pressure.NORMAL, false, false, false, false, false)
    @Test fun conservativeDefault() { val b = ResourcePolicy.evaluate(normal); assertEquals(8*1024*1024,b.cacheBytes); assertEquals(2,b.decodePermits); assertTrue(b.inferenceAllowed) }
    @Test fun criticalPressure() { val b=ResourcePolicy.evaluate(normal.copy(pressure=Pressure.CRITICAL)); assertEquals(0,b.cacheBytes); assertFalse(b.inferenceAllowed); assertFalse(b.prefetchAllowed) }
    @Test fun lowRam() { val b=ResourcePolicy.evaluate(normal.copy(lowRam=true)); assertEquals(1,b.decodePermits); assertEquals(4*1024*1024,b.cacheBytes) }
    @Test fun busyOrConstrainedDisablesInference() { listOf(normal.copy(scrolling=true),normal.copy(playback=true),normal.copy(exporting=true),normal.copy(batterySaver=true),normal.copy(thermalLimited=true),normal.copy(pressure=Pressure.MODERATE)).forEach { assertFalse(ResourcePolicy.evaluate(it).inferenceAllowed) } }
}
