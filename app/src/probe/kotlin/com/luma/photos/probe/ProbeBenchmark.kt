package com.luma.photos.probe

import android.graphics.Bitmap
import android.os.SystemClock
import android.os.Trace
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import java.util.UUID
import java.util.concurrent.TimeUnit

internal const val PROBE_TAG = "LumaPhase0"
internal const val DATASET_EXTRA = "com.luma.photos.probe.DATASET"
internal const val RUN_EXTRA = "com.luma.photos.probe.RUN_ID"
private const val THUMBNAIL_EDGE = 256
private const val TRACE_NAME = "Luma P0 thumbnail batch"
private val runIdPattern = Regex("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")

internal fun requestedBenchmark(
    dataset: String?,
    runId: String?,
): String? = runId?.takeIf { dataset == FIXTURE_DATASET && runIdPattern.matches(it) }

internal fun manualBenchmarkId(): String = UUID.randomUUID().toString()

internal data class FixtureTiming(val elapsedMs: Long, val preview: Bitmap)

internal suspend fun measureFixtures(
    batch: ProbeBatch,
    scope: AccessScope,
    load: suspend (ThumbnailRequest) -> Outcome<Bitmap>,
): Outcome<FixtureTiming> {
    val cookie = scope.epoch.toInt()
    val size = ThumbnailSize(THUMBNAIL_EDGE, THUMBNAIL_EDGE)
    Trace.beginAsyncSection(TRACE_NAME, cookie)
    val start = SystemClock.elapsedRealtimeNanos()
    try {
        var last: Bitmap? = null
        for (fixture in batch.fixtures) {
            when (val decoded = load(ThumbnailRequest(fixture, size, scope))) {
                is Outcome.Error -> return decoded
                is Outcome.Ok -> last = decoded.value
            }
        }
        val elapsed = TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - start)
        return Outcome.Ok(FixtureTiming(elapsed, checkNotNull(last)))
    } finally {
        Trace.endAsyncSection(TRACE_NAME, cookie)
    }
}

internal data class ProbeBenchmarkResult(
    val status: String,
    val details: String,
    val preview: Bitmap? = null,
) {
    fun log(runId: String) = "run_id=$runId dataset=$FIXTURE_DATASET $details"
}

internal suspend fun runVerifiedBenchmark(
    access: ProbeMediaAccess,
    scope: AccessScope,
    load: suspend (ThumbnailRequest) -> Outcome<Bitmap>,
    setBusy: (Boolean) -> Unit,
): ProbeBenchmarkResult {
    val prepared = access.prepare(scope)
    if (prepared is Outcome.Error) return invalidBenchmark(prepared)
    val batch = (prepared as Outcome.Ok).value
    setBusy(true)
    return try {
        when (val result = measureFixtures(batch, scope, load)) {
            is Outcome.Error -> invalidBenchmark(result)
            is Outcome.Ok -> {
                when (val checked = access.confirm(scope)) {
                    is Outcome.Error -> invalidBenchmark(checked)
                    is Outcome.Ok -> successfulBenchmark(batch, result.value)
                }
            }
        }
    } finally {
        if (access.current == scope) setBusy(false)
    }
}

private fun invalidBenchmark(error: Outcome.Error) =
    ProbeBenchmarkResult(
        "Benchmark incomplete (${error.reason}). Verify full photo access and the bundled fixtures.",
        "result=invalid reason=${error.reason}",
    )

private fun successfulBenchmark(
    batch: ProbeBatch,
    result: FixtureTiming,
) = ProbeBenchmarkResult(
    "Loaded $MAX_FIXTURES verified thumbnails in ${result.elapsedMs} ms",
    "manifest=${batch.manifestId} result=valid " +
        "fixture_count=$MAX_FIXTURES loaded=$MAX_FIXTURES elapsed_ms=${result.elapsedMs}",
    result.preview,
)
