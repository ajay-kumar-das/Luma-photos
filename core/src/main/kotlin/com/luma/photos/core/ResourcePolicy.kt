package com.luma.photos.core

enum class DeviceTier { LOW, STANDARD, HIGH }
enum class Pressure { NORMAL, ELEVATED, CRITICAL }
data class ResourceSnapshot(
    val tier: DeviceTier,
    val pressure: Pressure,
    val batterySaver: Boolean,
    val foregroundBusy: Boolean,
    val heavySessionActive: Boolean,
    val visible: Boolean = true
)
data class ResourceLimits(val cacheBytes: Long, val decodePermits: Int, val allowInference: Boolean)
object ResourcePolicy {
    fun evaluate(state: ResourceSnapshot): ResourceLimits {
        val mib = when (state.tier) {
            DeviceTier.LOW -> 4L
            DeviceTier.STANDARD -> 8L
            DeviceTier.HIGH -> 12L
        }
        val cache = when (state.pressure) {
            Pressure.NORMAL -> mib
            Pressure.ELEVATED -> mib / 2
            Pressure.CRITICAL -> 0L
        }
        return ResourceLimits(
            if (state.visible) cache * 1024 * 1024 else 0L,
            if (!state.visible || state.tier == DeviceTier.LOW || state.pressure != Pressure.NORMAL) 1 else 2,
            state.pressure == Pressure.NORMAL && !state.batterySaver &&
                !state.foregroundBusy && !state.heavySessionActive
        )
    }
}
