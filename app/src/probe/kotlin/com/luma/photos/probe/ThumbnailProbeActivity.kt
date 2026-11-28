package com.luma.photos.probe

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.os.Trace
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
import com.luma.photos.core.AccessScope
import com.luma.photos.core.DeviceTier
import com.luma.photos.core.Outcome
import com.luma.photos.core.Pressure
import com.luma.photos.core.ResourcePolicy
import com.luma.photos.core.ResourceSnapshot
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import com.luma.photos.engine.AndroidResourceMonitor
import com.luma.photos.engine.NativeThumbnailProvider
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.TimeUnit

private const val THUMBNAIL_EDGE_PIXELS = 256
private const val TRACE_NAME = "Luma P0 thumbnail batch"
private const val TAG = "LumaPhase0"

class ThumbnailProbeActivity : ComponentActivity() {
    internal lateinit var access: ProbeMediaAccess
    internal lateinit var native: NativeThumbnailProvider
    private lateinit var provider: ProbeThumbnailProvider
    private lateinit var monitor: AndroidResourceMonitor
    private var batch: Job? = null
    private var resumed = false
    private var requestingAccess by mutableStateOf(false)
    private var accessKind by mutableStateOf(AccessKind.DENIED)
    private var canPrepare by mutableStateOf(false)
    private var image by mutableStateOf<Bitmap?>(null)
    private var status by mutableStateOf("Waiting for fixture images")
    private val requestPhotoAccess =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            requestingAccess = false
            if (resumed) refreshFixtures()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT))
        access = ProbeMediaAccess(this)
        val hidden = ResourceSnapshot(DeviceTier.LOW, Pressure.NORMAL, false, false, false, visible = false)
        native = NativeThumbnailProvider(contentResolver, access, access.current, ResourcePolicy.evaluate(hidden))
        provider = ProbeThumbnailProvider(this)
        monitor = AndroidResourceMonitor(this) { native.updateLimits(ResourcePolicy.evaluate(it)) }
        monitor.start()
        setContent {
            probeScreen(status, image) {
                if (canPrepare) probeAction("Add 100 test photos", true, ::prepareFixtures)
                probeAccessActions(accessKind, requestingAccess, ::requestAccess, ::openPhotoSettings)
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
        batch?.cancel()
        batch = null
        monitor.setForegroundBusy(false)
        canPrepare = false
        image = null
        val scope = access.refresh(visible = true)
        native.updateAccess(scope)
        accessKind = scope.kind
        if (scope.kind == AccessKind.DENIED) {
            status = "Add the test photos first if you want to select them in Android’s permission dialog."
            canPrepare = true
        } else {
            status = "Loading test photos…"
            batch = lifecycleScope.launch { runBatch(scope) }
        }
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

    private fun prepareFixtures() {
        if (!canPrepare) return
        canPrepare = false
        status = "Adding test photos…"
        val scope = access.current
        batch =
            lifecycleScope.launch {
                val added =
                    try {
                        ProbeFixtureInstaller(applicationContext).install()
                        true
                    } catch (_: IOException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                when {
                    !added -> {
                        status = "Couldn’t add the test photos. Check available storage and try again."
                        canPrepare = true
                    }
                    scope.kind == AccessKind.DENIED -> {
                        status = "Test photos added. Tap Allow photo access and select them when Android asks."
                    }
                    else -> runBatch(scope)
                }
            }
    }

    private suspend fun runBatch(scope: AccessScope) {
        val fixtures = access.fixtures()
        if (fixtures.isEmpty()) {
            status = "Add the included test photos to run the thumbnail test."
            canPrepare = true
            return
        }
        val cookie = scope.epoch.toInt()
        val start = SystemClock.elapsedRealtimeNanos()
        var loaded = 0
        val size = ThumbnailSize(THUMBNAIL_EDGE_PIXELS, THUMBNAIL_EDGE_PIXELS)
        Trace.beginAsyncSection(TRACE_NAME, cookie)
        monitor.setForegroundBusy(true)
        try {
            for (ref in fixtures) {
                val result = provider.load(ThumbnailRequest(ref, size, scope))
                if (result is Outcome.Ok && access.current == scope) {
                    loaded++
                    image = result.value
                }
            }
            val elapsed = TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - start)
            status = "Loaded $loaded of ${fixtures.size} fixture thumbnails in $elapsed ms"
            Log.i(TAG, "fixture_count=${fixtures.size} loaded=$loaded elapsed_ms=$elapsed")
        } finally {
            if (access.current == scope) monitor.setForegroundBusy(false)
            Trace.endAsyncSection(TRACE_NAME, cookie)
        }
    }

    override fun onPause() {
        resumed = false
        batch?.cancel()
        batch = null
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
                native.close()
            }
        }
        super.onDestroy()
    }
}
