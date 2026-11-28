package com.luma.photos.engine

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import com.luma.photos.core.DeviceTier
import com.luma.photos.core.Pressure
import com.luma.photos.core.ResourceSnapshot

/** Main-thread owned, explicitly registered by composition root. No polling. */
class AndroidResourceMonitor(context: Context, private val onChanged: (ResourceSnapshot) -> Unit) :
    ComponentCallbacks2, AutoCloseable {
    private val app = context.applicationContext
    private val activity = app.getSystemService(ActivityManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val tier = when {
        activity.isLowRamDevice || activity.memoryClass < 192 -> DeviceTier.LOW
        activity.memoryClass >= 384 -> DeviceTier.HIGH
        else -> DeviceTier.STANDARD
    }
    private var pressure = Pressure.NORMAL
    private var busy = false
    private var visible = false
    private var started = false
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { publish() }
    private val receiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent) { publish() }
    }
    fun start() {
        if (started) return
        app.registerComponentCallbacks(this)
        try {
            power.addThermalStatusListener(app.mainExecutor, thermalListener)
            try {
                val filter = android.content.IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                else app.registerReceiver(receiver, filter)
            } catch (e: RuntimeException) {
                power.removeThermalStatusListener(thermalListener)
                throw e
            }
        } catch (e: RuntimeException) {
            app.unregisterComponentCallbacks(this)
            throw e
        }
        started = true
        publish()
    }
    fun setForegroundBusy(value: Boolean) { busy = value; publish() }
    /** Call from the application visibility lifecycle, not each grid cell. */
    fun setVisible(value: Boolean) {
        visible = value
        if (value) {
            val info = ActivityManager.MemoryInfo()
            activity.getMemoryInfo(info)
            pressure = if (info.lowMemory) Pressure.CRITICAL else Pressure.NORMAL
        }
        publish()
    }
    override fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            visible = false
            publish()
            return
        }
        val next = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> Pressure.CRITICAL
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> Pressure.CRITICAL
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> Pressure.ELEVATED
            else -> pressure
        }
        if (next.ordinal > pressure.ordinal) pressure = next
        publish()
    }
    override fun onLowMemory() { pressure = Pressure.CRITICAL; publish() }
    override fun onConfigurationChanged(newConfig: Configuration) = Unit
    private fun publish() {
        if (!started) return
        val thermal = when {
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> Pressure.CRITICAL
            power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> Pressure.ELEVATED
            else -> Pressure.NORMAL
        }
        onChanged(ResourceSnapshot(tier, maxOf(pressure, thermal, if (visible) Pressure.NORMAL else Pressure.CRITICAL), power.isPowerSaveMode, busy, false))
    }
    override fun close() {
        if (!started) return
        started = false
        app.unregisterComponentCallbacks(this)
        try { power.removeThermalStatusListener(thermalListener) } finally { app.unregisterReceiver(receiver) }
    }
}
