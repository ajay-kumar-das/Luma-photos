package com.luma.photos.engine

import android.content.ComponentCallbacks2
import com.luma.photos.core.Pressure

/** Tracks reclaim hints. A fresh foreground transition samples system-wide memory pressure. */
internal class MemorySignals {
    var visible = false
        private set
    var pressure = Pressure.NORMAL
        private set

    fun enterForeground(systemLowMemory: Boolean) {
        if (visible) return
        visible = true
        pressure = if (systemLowMemory) Pressure.CRITICAL else Pressure.NORMAL
    }

    fun hide() {
        visible = false
    }

    fun trim(level: Int) {
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> hide()
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> lowMemory()
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> pressure = maxOf(pressure, Pressure.ELEVATED)
        }
    }

    fun lowMemory() {
        pressure = Pressure.CRITICAL
    }
}
