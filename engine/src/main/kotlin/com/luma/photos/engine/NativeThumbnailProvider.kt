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
import kotlin.coroutines.resumeWithException

/** Experimental adapter. No waiting queue; saturation returns RETRYABLE.
 * Published bitmaps are shared read-only references; consumers must not recycle or mutate.
 */
class NativeThumbnailProvider(
    private val resolver: ContentResolver,
    private val access: MediaAccessPolicy,
    private val executor: Executor,
    private val permits: Semaphore
) : ThumbnailProvider<Bitmap> {
    override suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> {
        if (request.scope.kind == AccessKind.DENIED) return Outcome.Error(Failure.DENIED)
        if (request.size.width.toLong() * request.size.height > 512L * 512L)
            return Outcome.Error(Failure.UNSUPPORTED)
        if (!permits.tryAcquire()) return Outcome.Error(Failure.RETRYABLE)
        var handedOff = false
        try {
            when (val authorized = access.authorize(request.ref, request.scope)) {
                is Outcome.Error -> return authorized
                is Outcome.Ok -> Unit
            }
            val decoded = decode(request) { handedOff = true }
            if (decoded is Outcome.Error) return decoded
            decoded as Outcome.Ok
            var published = false
            try {
                return when (val checked = access.authorize(request.ref, request.scope)) {
                    is Outcome.Error -> checked
                    is Outcome.Ok -> { published = true; decoded }
                }
            } finally {
                if (!published) decoded.value.recycle()
            }
        } finally {
            if (!handedOff) permits.release()
        }
    }

    private suspend fun decode(request: ThumbnailRequest, transfer: () -> Unit): Outcome<Bitmap> =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            transfer()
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
                    } catch (e: RuntimeException) {
                        continuation.resumeWithException(e)
                    } finally {
                        permits.release()
                    }
                }
            } catch (_: RejectedExecutionException) {
                permits.release()
                continuation.resume(Outcome.Error(Failure.RETRYABLE))
            } catch (e: RuntimeException) {
                permits.release()
                continuation.resumeWithException(e)
            }
        }
}
