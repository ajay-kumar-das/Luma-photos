package com.luma.photos.core

/** Serializes admission and policy changes; no lock is held during workload execution. */
class HeavySessionGate(initial: ResourceSnapshot) {
    private var state = initial.copy(heavySessionActive = false)
    private var active = false
    @Synchronized fun update(snapshot: ResourceSnapshot) {
        state = snapshot.copy(heavySessionActive = false)
    }
    @Synchronized fun tryAcquireInference(): Lease? {
        if (active || !ResourcePolicy.evaluate(state).allowInference) return null
        active = true
        return Lease(this)
    }
    @Synchronized private fun release(lease: Lease) {
        if (lease.closed) return
        lease.closed = true
        active = false
    }
    class Lease internal constructor(private val owner: HeavySessionGate) : AutoCloseable {
        internal var closed = false
        override fun close() = owner.release(this)
    }
}
