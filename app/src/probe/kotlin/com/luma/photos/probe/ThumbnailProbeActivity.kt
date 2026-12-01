package com.luma.photos.probe

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.luma.photos.core.AccessKind
import com.luma.photos.core.DeviceTier
import com.luma.photos.core.Pressure
import com.luma.photos.core.ResourcePolicy
import com.luma.photos.core.ResourceSnapshot
import com.luma.photos.engine.AndroidResourceMonitor
import com.luma.photos.engine.NativeThumbnailProvider
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException

class ThumbnailProbeActivity : ComponentActivity() {
    internal lateinit var access: ProbeMediaAccess
    internal lateinit var native: NativeThumbnailProvider
    private lateinit var provider: ProbeThumbnailProvider
    private lateinit var monitor: AndroidResourceMonitor
    private lateinit var installer: ProbeFixtureInstaller
    private var operation by mutableStateOf<Job?>(null)
    private var requestedRun: String? = null
    private var resumed = false
    private var requestingAccess by mutableStateOf(false)
    private var confirmingCleanup by mutableStateOf(false)
    private var accessKind by mutableStateOf(AccessKind.DENIED)
    private var image by mutableStateOf<Bitmap?>(null)
    private var status by mutableStateOf("Bundled thumbnail benchmark")
    private val requestPhotoAccess =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requestingAccess = false
            if (resumed) refreshFixtures()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
        val store = ProbeFixtureStore(applicationContext)
        access = ProbeMediaAccess(applicationContext, store)
        installer = ProbeFixtureInstaller(store)
        val hidden = ResourceSnapshot(DeviceTier.LOW, Pressure.NORMAL, false, false, false, visible = false)
        native = NativeThumbnailProvider(contentResolver, access, access.current, ResourcePolicy.evaluate(hidden))
        provider = ProbeThumbnailProvider(this)
        monitor = AndroidResourceMonitor(this) { native.updateLimits(ResourcePolicy.evaluate(it)) }
        monitor.start()
        if (savedInstanceState == null) {
            requestedRun = requestedBenchmark(intent.getStringExtra(DATASET_EXTRA), intent.getStringExtra(RUN_EXTRA))
        }
        setContent {
            probeScreen(status, image) {
                val enabled = operation == null && !requestingAccess
                if (confirmingCleanup) {
                    probeAction("Confirm removal of verified test photos", enabled) { maintainFixtures(cleanup = true) }
                    probeAction("Cancel removal", enabled) { confirmingCleanup = false }
                } else {
                    probeAction("Run bundled 100-photo benchmark", enabled && accessKind == AccessKind.FULL) {
                        startBenchmark(manualBenchmarkId())
                    }
                    probeAction("Add or verify bundled test photos", enabled) { maintainFixtures(cleanup = false) }
                    probeAction("Remove verified test photos", enabled) { confirmingCleanup = true }
                    probeAccessActions(accessKind, requestingAccess || !enabled, ::requestAccess, ::openPhotoSettings)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        monitor.setVisible(true)
        if (!requestingAccess) refreshFixtures()
    }

    private fun refreshFixtures() {
        operation?.cancel()
        operation = null
        monitor.setForegroundBusy(false)
        image = null
        confirmingCleanup = false
        val scope = access.refresh(visible = true)
        native.updateAccess(scope)
        accessKind = scope.kind
        status =
            if (scope.kind == AccessKind.FULL) {
                "Choose the bundled thumbnail benchmark."
            } else {
                "Allow full photo access to run the bundled benchmark."
            }
        val launchRun = requestedRun
        requestedRun = null
        if (launchRun != null) startBenchmark(launchRun)
    }

    private fun requestAccess() {
        if (requestingAccess) return
        requestingAccess = true
        requestPhotoAccess.launch(access.permissions.request())
    }

    private fun openPhotoSettings() {
        val appUri = Uri.fromParts("package", packageName, null)
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri))
    }

    private fun maintainFixtures(cleanup: Boolean) =
        runOperation {
            confirmingCleanup = false
            status = if (cleanup) "Removing verified test photos…" else "Verifying bundled test photos…"
            status =
                try {
                    if (cleanup) {
                        "Removed ${installer.cleanup()} verified test photos."
                    } else {
                        installer.install()
                        "Bundled test photos are ready."
                    }
                } catch (_: IOException) {
                    "Fixture maintenance could not complete. Check storage and fixture integrity."
                } catch (_: SecurityException) {
                    "Android blocked fixture maintenance."
                }
        }

    private fun startBenchmark(runId: String) =
        runOperation {
            status = "Checking the bundled fixture set…"
            val scope = access.current
            val result = runVerifiedBenchmark(access, scope, provider::load) { monitor.setForegroundBusy(it) }
            if (access.current == scope && resumed) {
                image = result.preview
                status = result.status
                Log.i(PROBE_TAG, result.log(runId))
            }
        }

    private fun runOperation(action: suspend () -> Unit) {
        if (operation != null || !resumed) return
        image = null
        val task =
            lifecycleScope.launch(start = CoroutineStart.LAZY) {
                try {
                    action()
                } finally {
                    if (operation == coroutineContext[Job]) operation = null
                }
            }
        operation = task
        task.start()
    }

    override fun onPause() {
        resumed = false
        operation?.cancel()
        operation = null
        native.updateAccess(access.refresh(visible = false))
        image = null
        monitor.setVisible(false)
        super.onPause()
    }

    override fun onDestroy() {
        try {
            monitor.close()
        } finally {
            try {
                provider.close()
            } finally {
                try {
                    native.close()
                } finally {
                    super.onDestroy()
                }
            }
        }
    }
}
