package com.luma.photos.engine

import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Owns admission through worker exit, including cancellation. */
internal class BoundedDecode(private val executor: Executor, private val permits: Semaphore) {
    suspend fun <T : Any> run(cancel: () -> Unit, discard: (T) -> Unit, work: () -> T): T? {
        if (!permits.tryAcquire()) return null
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { cancel() }
            try {
                executor.execute {
                    try {
                        if (!continuation.isActive) return@execute
                        val result = work()
                        continuation.resume(result) { _, value, _ -> value?.let(discard) }
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    } finally { permits.release() }
                }
            } catch (_: RejectedExecutionException) {
                permits.release()
                continuation.resume(null)
            }
        }
    }
}
