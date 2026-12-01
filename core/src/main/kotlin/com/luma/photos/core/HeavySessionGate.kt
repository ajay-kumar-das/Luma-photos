package com.luma.photos.core

/** One admission authority; leases are identity-checked and cannot be forged. */
class HeavySessionGate(initial: ResourceSnapshot) {
    private var state = initial
    private var active: AutoCloseable? = null

    @Synchronized fun update(snapshot: ResourceSnapshot) {
        state = snapshot
    }

    @Synchronized fun tryAcquireInference(): AutoCloseable? {
        if (active != null || !ResourcePolicy.evaluate(state).allowInference) return null
        val lease =
            object : AutoCloseable {
                override fun close() {
                    release(this)
                }
            }
        active = lease
        return lease
    }

    @Synchronized private fun release(lease: AutoCloseable) {
        if (active === lease) active = null
    }
}
