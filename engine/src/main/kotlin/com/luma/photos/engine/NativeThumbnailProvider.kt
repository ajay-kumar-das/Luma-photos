package com.luma.photos.engine

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Size
import com.luma.photos.core.*
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlin.coroutines.resume

/** Experimental native adapter. Executor and permits are shared and owned by the caller.
 * Returned bitmap is exclusively caller-owned; no internal cache.
 */
class NativeThumbnailProvider(
    private val resolver: ContentResolver,
    private val access: MediaAccessPolicy,
    private val executor: Executor,
    private val permits: Semaphore
) : ThumbnailProvider<Bitmap> {
    override suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> {
        if (request.scope.kind == AccessKind.DENIED) return Outcome.Error(Failure.DENIED)
        // Conservative spike limit, not a general decoded-memory guarantee.
        if (request.size.width.toLong() * request.size.height > 512L * 512L)
            return Outcome.Error(Failure.UNSUPPORTED)
        return run {
            when (val authorized = access.authorize(request.ref, request.scope)) {
                is Outcome.Error -> authorized
                is Outcome.Ok -> {
                    when (val decoded = decode(request)) {
                        is Outcome.Error -> decoded
                        is Outcome.Ok -> {
                            var transferred = false
                            try {
                                when (val checked = access.authorize(request.ref, request.scope)) {
                                    is Outcome.Error -> checked
                                    is Outcome.Ok -> { transferred = true; decoded }
                                }
                            } finally {
                                if (!transferred) decoded.value.recycle()
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun decode(request: ThumbnailRequest): Outcome<Bitmap> {
        permits.acquire()
        return suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                executor.execute {
                    try {
                    if (!continuation.isActive) return@execute
                    val result: Outcome<Bitmap> = try {
                        val uri = ContentUris.withAppendedId(
                            MediaStore.Files.getContentUri(request.ref.id.volume), request.ref.id.rowId
                        )
                        Outcome.Ok(resolver.loadThumbnail(uri, Size(request.size.width, request.size.height), signal))
                    } catch (_: SecurityException) {
                        Outcome.Error(Failure.DENIED)
                    } catch (_: OperationCanceledException) {
                        Outcome.Error(Failure.RETRYABLE)
                    } catch (_: IOException) {
                        Outcome.Error(Failure.RETRYABLE)
                    } catch (_: IllegalArgumentException) {
                        Outcome.Error(Failure.UNSUPPORTED)
                    }
                    continuation.resume(result) { _, value, _ ->
                        if (value is Outcome.Ok) value.value.recycle()
                    }
                    } finally { permits.release() }
                }
            } catch (_: RejectedExecutionException) {
                permits.release()
                continuation.resume(Outcome.Error(Failure.RETRYABLE))
            }
        }
    }
}
