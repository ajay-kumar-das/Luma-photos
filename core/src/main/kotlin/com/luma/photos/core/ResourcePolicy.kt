package com.luma.photos.core

enum class Pressure { NORMAL, MODERATE, CRITICAL }
data class ResourceState(val lowRam: Boolean, val pressure: Pressure, val scrolling: Boolean, val playback: Boolean, val exporting: Boolean, val batterySaver: Boolean, val thermalLimited: Boolean)
data class ResourceBudget(val cacheBytes: Int, val decodePermits: Int, val inferenceAllowed: Boolean, val prefetchAllowed: Boolean)
object ResourcePolicy {
    fun evaluate(state: ResourceState): ResourceBudget {
        val critical = state.pressure == Pressure.CRITICAL
        val constrained = state.lowRam || state.pressure != Pressure.NORMAL || state.thermalLimited
        val busy = state.scrolling || state.playback || state.exporting
        val cacheMiB = if (critical) 0 else if (constrained) 4 else 8
        return ResourceBudget(cacheMiB * 1024 * 1024, if (constrained || state.exporting) 1 else 2,
            !busy && !state.batterySaver && !state.thermalLimited && state.pressure == Pressure.NORMAL,
            !critical && !state.exporting && !state.thermalLimited && state.pressure == Pressure.NORMAL)
    }
}
