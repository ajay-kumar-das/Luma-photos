package com.luma.photos.core
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class HeavySessionGateTest {
    private val normal = ResourceSnapshot(DeviceTier.STANDARD, Pressure.NORMAL, false, false, false)

    @Test fun exclusiveAndReusable() {
        val gate = HeavySessionGate(normal)
        val lease = requireNotNull(gate.tryAcquireInference())
        assertNull(gate.tryAcquireInference())
        lease.close()
        requireNotNull(gate.tryAcquireInference()).close()
    }

    @Test fun repeatedCloseDoesNotReleaseNewLease() {
        val gate = HeavySessionGate(normal)
        val first = requireNotNull(gate.tryAcquireInference())
        first.close()
        val second = requireNotNull(gate.tryAcquireInference())
        first.close()
        assertNull(gate.tryAcquireInference())
        second.close()
    }

    @Test fun pressurePreventsNewAdmission() {
        val gate = HeavySessionGate(normal)
        gate.update(normal.copy(pressure = Pressure.CRITICAL))
        assertNull(gate.tryAcquireInference())
    }

    @Test fun externalHeavySessionBlocksAdmission() {
        val gate = HeavySessionGate(normal.copy(heavySessionActive = true))
        assertNull(gate.tryAcquireInference())
        gate.update(normal)
        requireNotNull(gate.tryAcquireInference()).close()
    }

    @Test fun simultaneousRequestsOnlyOneWins() {
        val gate = HeavySessionGate(normal)
        val pool = Executors.newFixedThreadPool(4)
        val start = CountDownLatch(1)
        try {
            val futures =
                (1..4).map {
                    pool.submit<AutoCloseable?> {
                        start.await()
                        gate.tryAcquireInference()
                    }
                }
            start.countDown()
            val leases = futures.mapNotNull { it.get(5, TimeUnit.SECONDS) }
            try {
                assertEquals(1, leases.size)
            } finally {
                leases.forEach { it.close() }
            }
        } finally {
            pool.shutdownNow()
        }
    }
}
