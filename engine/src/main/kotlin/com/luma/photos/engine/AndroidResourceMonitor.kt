package com.luma.photos.engine

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Looper
import android.os.PowerManager
import com.luma.photos.core.DeviceTier
import com.luma.photos.core.Pressure
import com.luma.photos.core.ResourceSnapshot

private const val LOW_MEMORY_CLASS_MIB = 192
private const val HIGH_MEMORY_CLASS_MIB = 384

/** Registers passive signals for an explicitly owned session. All calls are on the main thread. */
class AndroidResourceMonitor(
    context: Context,
    private val onChanged: (ResourceSnapshot) -> Unit,
) : ComponentCallbacks2, AutoCloseable {
    private val app = context.applicationContext
    private val activity = app.getSystemService(ActivityManager::class.java)
    private val power = app.getSystemService(PowerManager::class.java)
    private val tier =
        when {
            activity.isLowRamDevice || activity.memoryClass < LOW_MEMORY_CLASS_MIB -> DeviceTier.LOW
            activity.memoryClass >= HIGH_MEMORY_CLASS_MIB -> DeviceTier.HIGH
            else -> DeviceTier.STANDARD
        }
    private val signals = MemorySignals()
    private var busy = false
    private var started = false
    private val registrations = ResourceRegistrations()
    private var lastPublished: ResourceSnapshot? = null
    private val thermalListener = PowerManager.OnThermalStatusChangedListener { publish() }
    private val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) {
                publish()
            }
        }

    fun start() {
        checkMainThread()
        if (started) return
        val setup =
            runCatching {
                registrations.register(
                    { app.registerComponentCallbacks(this) },
                    { app.unregisterComponentCallbacks(this) },
                )
                registrations.register(
                    { power.addThermalStatusListener(app.mainExecutor, thermalListener) },
                    { power.removeThermalStatusListener(thermalListener) },
                )
                registrations.register({ registerPowerReceiver(app, receiver) }, { app.unregisterReceiver(receiver) })
                started = true
                publish()
            }
        setup.exceptionOrNull()?.let {
            started = false
            lastPublished = null
            registrations.rollback(it)
        }
    }

    fun setForegroundBusy(value: Boolean) {
        checkMainThread()
        busy = value
        publish()
    }

    /** Composition root forwards visibility transitions for its workload. */
    fun setVisible(value: Boolean) {
        checkMainThread()
        if (value && !signals.visible) {
            val info = ActivityManager.MemoryInfo()
            activity.getMemoryInfo(info)
            signals.enterForeground(info.lowMemory)
        } else if (!value) {
            signals.hide()
            busy = false
        }
        publish()
    }

    override fun onTrimMemory(level: Int) {
        if (!started) return
        signals.trim(level)
        if (!signals.visible) busy = false
        publish()
    }

    @Deprecated("Legacy low-memory callback is still supported on older devices.")
    override fun onLowMemory() {
        if (!started) return
        signals.lowMemory()
        publish()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    private fun publish() {
        if (!started) return
        val thermalStatus = power.currentThermalStatus
        val thermal =
            when {
                thermalStatus >= PowerManager.THERMAL_STATUS_SEVERE -> Pressure.CRITICAL
                thermalStatus >= PowerManager.THERMAL_STATUS_MODERATE -> Pressure.ELEVATED
                else -> Pressure.NORMAL
            }
        val snapshot =
            ResourceSnapshot(
                tier = tier,
                pressure = maxOf(signals.pressure, thermal),
                batterySaver = power.isPowerSaveMode,
                foregroundBusy = busy && signals.visible,
                heavySessionActive = false,
                visible = signals.visible,
            )
        if (snapshot == lastPublished) return
        lastPublished = snapshot
        onChanged(snapshot)
    }

    override fun close() {
        checkMainThread()
        if (!started) return
        started = false
        lastPublished = null
        busy = false
        signals.hide()
        registrations.close()
    }
}

private fun checkMainThread() = check(Looper.myLooper() == Looper.getMainLooper())

private fun registerPowerReceiver(
    app: Context,
    receiver: BroadcastReceiver,
) {
    val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
    } else {
        app.registerReceiver(receiver, filter)
    }
}
