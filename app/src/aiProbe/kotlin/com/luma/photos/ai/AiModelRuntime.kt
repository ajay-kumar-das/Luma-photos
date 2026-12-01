package com.luma.photos.ai

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtException
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.io.InputStream
import java.nio.FloatBuffer
import java.security.MessageDigest

private const val MODEL_READ_CHUNK = 64 * 1024
private const val MAX_OUTPUT_FLOATS = 300_000
private const val OCR_MODEL_BYTES = 4_462_639
private const val DETECTION_MODEL_BYTES = 100_416
private const val EMBEDDING_MODEL_BYTES = 9_896_933
private const val LABEL_MODEL_BYTES = 3_655_033

internal enum class AiModel(val file: String, val bytes: Int, val sha256: String) {
    OCR("ocr.onnx", OCR_MODEL_BYTES, "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6"),
    DETECTION("yunet.onnx", DETECTION_MODEL_BYTES, "321aa5a6afabf7ecc46a3d06bfab2b579dc96eb5c3be7edd365fa04502ad9294"),
    EMBEDDING("sface.onnx", EMBEDDING_MODEL_BYTES, "2b0e941e6f16cc048c20aee0c8e31f569118f65d702914540f7bfdc14048d78a"),
    LABELS("mobilenet.onnx", LABEL_MODEL_BYTES, "cc028fe6cae7bc11a4ff53cfc9b79c920e8be65ce33a904ec3e2a8f66d77f95f"),
    ;

    val path get() = "ai/models/$file"
}

@OptIn(ExperimentalStdlibApi::class)
internal fun InputStream.checkedBytes(
    size: Int,
    digest: String,
    checkActive: () -> Unit,
): ByteArray {
    val bytes = ByteArray(size)
    val sha256 = MessageDigest.getInstance("SHA-256")
    var offset = 0
    while (offset < size) {
        checkActive()
        val count = read(bytes, offset, minOf(MODEL_READ_CHUNK, size - offset))
        if (count <= 0) throw IOException("Truncated model")
        sha256.update(bytes, offset, count)
        offset += count
    }
    if (read() != -1 || sha256.digest().toHexString() != digest) throw IOException("Model integrity failed")
    return bytes
}

internal class AiModelRuntime {
    private val environment =
        OrtEnvironment.getEnvironment(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR).apply {
            setTelemetry(false)
        }

    val version get() = environment.version

    fun open(bytes: ByteArray): AiModelSession =
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(1)
            options.setInterOpNumThreads(1)
            options.setMemoryPatternOptimization(false)
            options.setCPUArenaAllocator(false)
            options.setDeterministicCompute(true)
            AiModelSession(environment, environment.createSession(bytes, options))
        }
}

internal class AiModelSession(
    private val environment: OrtEnvironment,
    private val session: OrtSession,
) : AutoCloseable {
    suspend fun evaluate(
        input: AiInput,
        outputs: Set<String>,
    ): Map<String, AiTensor> =
        suspendCancellableCoroutine { continuation ->
            val result =
                runCatching {
                    OrtSession.RunOptions().use { options ->
                        val termination =
                            InferenceTermination {
                                try {
                                    options.setTerminate(true)
                                } catch (_: OrtException) {
                                    // The coroutine still drops the result and keeps admission until native exit.
                                }
                            }
                        continuation.invokeOnCancellation { termination.request() }
                        try {
                            continuation.context.ensureActive()
                            infer(input, outputs, options)
                        } finally {
                            termination.close()
                        }
                    }
                }
            continuation.resumeWith(result)
        }

    private fun infer(
        input: AiInput,
        outputs: Set<String>,
        options: OrtSession.RunOptions,
    ): Map<String, AiTensor> =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(input.values), input.shape).use { tensor ->
            session.run(mapOf(session.inputNames.single() to tensor), outputs, options).use { result ->
                outputs.associateWith { name ->
                    val output = requireNotNull(result.get(name).orElse(null) as? OnnxTensor)
                    val shape = output.info.shape
                    require(output.info.numElements in 1..MAX_OUTPUT_FLOATS.toLong())
                    val data = requireNotNull(output.floatBuffer) { "Expected floating-point output" }
                    AiTensor(shape, FloatArray(data.remaining()).also { data.get(it) })
                }
            }
        }

    override fun close() = session.close()
}

internal data class AiTensor(val shape: LongArray, val values: FloatArray)

internal data class AiInput(val shape: LongArray, val values: FloatArray)

/** Serializes cancellation with native handle close. The native inference call holds no lock. */
internal class InferenceTermination(private val terminate: () -> Unit) {
    private var active = true

    @Synchronized
    fun request() {
        if (active) {
            active = false
            terminate()
        }
    }

    @Synchronized
    fun close() {
        active = false
    }
}
