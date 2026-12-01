package com.luma.photos.ai

import ai.onnxruntime.OrtException
import android.content.res.AssetManager
import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException

internal class AiProbe(
    private val assets: AssetManager,
    private val models: List<AiModel>,
) {
    private val admission = InferenceAdmission(Dispatchers.Default)

    suspend fun run(): Outcome<String> =
        admission.run {
            val runtime = AiModelRuntime()
            val metrics =
                models.map { model ->
                    val job = currentCoroutineContext()
                    val bytes =
                        assets.open(model.path).use { it.checkedBytes(model.bytes, model.sha256, job::ensureActive) }
                    job.ensureActive()
                    runtime.open(bytes).use { checkModel(model, assets, it) }
                }
            Outcome.Ok(("runtime=${runtime.version} " + metrics.joinToString(" ")).trimEnd())
        }
}

/** The caller keeps its permit through native termination and cleanup. Admission never waits. */
internal class InferenceAdmission(private val dispatcher: CoroutineDispatcher) {
    private val permit = Semaphore(1)

    suspend fun <T> run(operation: suspend () -> Outcome<T>): Outcome<T> {
        if (!permit.tryAcquire()) return Outcome.Error(Failure.RETRYABLE)
        try {
            return withContext(dispatcher) { checkedInference(operation) }
        } finally {
            permit.release()
        }
    }
}

private suspend fun <T> checkedInference(operation: suspend () -> Outcome<T>): Outcome<T> =
    try {
        currentCoroutineContext().ensureActive()
        operation().also { currentCoroutineContext().ensureActive() }
    } catch (_: FileNotFoundException) {
        Outcome.Error(Failure.MISSING)
    } catch (_: IOException) {
        Outcome.Error(Failure.CORRUPT)
    } catch (_: OrtException) {
        currentCoroutineContext().ensureActive()
        Outcome.Error(Failure.UNSUPPORTED)
    } catch (_: IllegalArgumentException) {
        Outcome.Error(Failure.CORRUPT)
    } catch (_: LinkageError) {
        Outcome.Error(Failure.UNSUPPORTED)
    }
