package com.luma.photos.ai

import android.app.Application
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.luma.photos.R
import com.luma.photos.core.Outcome
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val TAG = "LumaAiProbe"
private const val RUN_EXTRA = "com.luma.photos.ai.FIXTURE_RUN"
private val RUN_ID = Regex("[0-9a-f]{32}")

class AiProbeApplication : Application() {
    internal val probe by lazy {
        val config = getString(R.string.luma_ai_models)
        val models = config.split(',').filter(String::isNotBlank).map { AiModel.valueOf(it.uppercase()) }
        AiProbe(assets, models)
    }
}

class AiProbeActivity : ComponentActivity() {
    private var operation by mutableStateOf<Job?>(null)
    private var status by mutableStateOf("Offline AI fixture probe")
    private var requestedRun: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            requestedRun = intent.getStringExtra(RUN_EXTRA)?.takeIf(RUN_ID::matches)
        }
        setContent {
            Column(
                Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                BasicText(status)
                if (operation == null) {
                    BasicText(
                        "Run bundled fixtures",
                        Modifier.clickable(role = Role.Button) { start(null) }.padding(8.dp),
                    )
                } else {
                    BasicText("Cancel", Modifier.clickable(role = Role.Button) { cancel() }.padding(8.dp))
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        requestedRun?.let(::start)
        requestedRun = null
    }

    private fun start(runId: String?) {
        if (operation != null) return
        val probe = (application as AiProbeApplication).probe
        val running =
            lifecycleScope.launch(start = CoroutineStart.LAZY) {
                try {
                    status = "Running bundled fixtures…"
                    val result =
                        when (val outcome = probe.run()) {
                            is Outcome.Ok -> "result=ok ${outcome.value}"
                            is Outcome.Error -> "result=failed reason=${outcome.reason}"
                        }
                    status = result
                    if (runId != null) Log.i(TAG, "run_id=$runId $result")
                } finally {
                    operation = null
                }
            }
        operation = running
        running.start()
    }

    private fun cancel() {
        operation?.cancel()
        if (operation != null) status = "Fixture run cancelled"
    }

    override fun onStop() {
        cancel()
        super.onStop()
    }
}
