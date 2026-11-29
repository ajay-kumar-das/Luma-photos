package com.luma.photos.engine

import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.RejectedExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Admits without waiting. Once submitted, the worker owns its slot until it exits. */
internal class BoundedDecode(
    private val executor: DecodeExecutor,
    initialLimit: Int,
) {
    init {
        require(initialLimit in 1..MAX_DECODE_WORKERS)
    }

    private var limit = initialLimit
    private var running = 0

    @Synchronized
    fun setLimit(value: Int) {
        require(value in 1..MAX_DECODE_WORKERS)
        limit = value
    }

    @Synchronized
    private fun tryAcquire(): Boolean {
        if (running >= limit) return false
        running++
        return true
    }

    @Synchronized
    private fun release() {
        running--
    }

    suspend fun <T : Any> run(
        cancel: () -> Unit,
        discard: (T) -> Unit,
        work: () -> T,
    ): T? =
        suspendCancellableCoroutine { continuation ->
            if (!continuation.isActive || !tryAcquire()) {
                continuation.resume(null)
                return@suspendCancellableCoroutine
            }
            continuation.invokeOnCancellation { cancel() }
            var submitted = false
            var rejected = false
            try {
                executor.execute {
                    val result =
                        try {
                            if (!continuation.isActive) return@execute
                            // Transport all worker failures across the executor boundary.
                            runCatching(work)
                        } finally {
                            release()
                        }
                    result.fold(
                        { value -> continuation.resume(value) { _, undelivered, _ -> undelivered?.let(discard) } },
                        continuation::resumeWithException,
                    )
                }
                submitted = true
            } catch (_: RejectedExecutionException) {
                rejected = true
            } finally {
                if (!submitted) release()
            }
            if (rejected) continuation.resume(null)
        }
}
