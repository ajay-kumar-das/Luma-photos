package com.luma.photos.core

enum class DeviceTier { LOW, STANDARD, HIGH }

enum class Pressure { NORMAL, ELEVATED, CRITICAL }

data class ResourceSnapshot(
    val tier: DeviceTier,
    val pressure: Pressure,
    val batterySaver: Boolean,
    val foregroundBusy: Boolean,
    val heavySessionActive: Boolean,
    val visible: Boolean = true,
)

data class ResourceLimits(val cacheBytes: Long, val decodePermits: Int, val allowInference: Boolean)

object ResourcePolicy {
    private const val BYTES_PER_MIB = 1024L * 1024
    private const val LOW_CACHE_MIB = 4L
    private const val STANDARD_CACHE_MIB = 8L
    private const val HIGH_CACHE_MIB = 12L

    fun evaluate(state: ResourceSnapshot): ResourceLimits {
        val mib =
            when (state.tier) {
                DeviceTier.LOW -> LOW_CACHE_MIB
                DeviceTier.STANDARD -> STANDARD_CACHE_MIB
                DeviceTier.HIGH -> HIGH_CACHE_MIB
            }
        val cache =
            when (state.pressure) {
                Pressure.NORMAL -> mib
                Pressure.ELEVATED -> mib / 2
                Pressure.CRITICAL -> 0L
            }
        return ResourceLimits(
            if (state.visible) cache * BYTES_PER_MIB else 0L,
            if (!state.visible || state.tier == DeviceTier.LOW || state.pressure != Pressure.NORMAL) 1 else 2,
            state.pressure == Pressure.NORMAL && !state.batterySaver &&
                !state.foregroundBusy && !state.heavySessionActive,
        )
    }
}
