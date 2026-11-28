package com.luma.photos.probe

import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.os.Trace
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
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
    private var image by mutableStateOf<Bitmap?>(null)
    private var status by mutableStateOf("Waiting for fixture images")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        access = ProbeMediaAccess(this)
        val hidden = ResourceSnapshot(DeviceTier.LOW, Pressure.NORMAL, false, false, false, visible = false)
        native = NativeThumbnailProvider(contentResolver, access, access.current, ResourcePolicy.evaluate(hidden))
        provider = ProbeThumbnailProvider(this)
        monitor = AndroidResourceMonitor(this) { native.updateLimits(ResourcePolicy.evaluate(it)) }
        monitor.start()
        setContent {
            Column(Modifier.padding(24.dp)) {
                BasicText(status)
                image?.let { Image(it.asImageBitmap(), "Last fixture thumbnail") }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        monitor.setVisible(true)
        val scope = access.refresh(visible = true)
        native.updateAccess(scope)
        status = "Media read permission is required for the fixture probe"
        if (scope.kind == AccessKind.DENIED) return
        batch = lifecycleScope.launch { runBatch(scope) }
    }

    private suspend fun runBatch(scope: AccessScope) {
        val fixtures = access.fixtures()
        if (fixtures.isEmpty()) {
            status = "No accessible fixture images in Pictures/LumaPhase0"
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
