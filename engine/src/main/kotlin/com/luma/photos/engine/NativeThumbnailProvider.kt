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
import kotlinx.coroutines.sync.Semaphore

/** Experimental adapter. Published bitmaps are shared read-only references. */
class NativeThumbnailProvider(
    private val resolver: ContentResolver,
    private val access: MediaAccessPolicy,
    executor: Executor,
    permits: Semaphore
) : ThumbnailProvider<Bitmap> {
    private val decoder = BoundedDecode(executor, permits)
    override suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> {
        if (request.scope.kind == AccessKind.DENIED) return Outcome.Error(Failure.DENIED)
        if (request.size.width.toLong() * request.size.height > 512L * 512L)
            return Outcome.Error(Failure.UNSUPPORTED)
        when (val authorized = access.authorize(request.ref, request.scope)) {
            is Outcome.Error -> return authorized
            is Outcome.Ok -> Unit
        }
        val signal = CancellationSignal()
        val decoded = decoder.run(signal::cancel, { result: Outcome<Bitmap> ->
            if (result is Outcome.Ok) result.value.recycle()
        }) { decode(request, signal) } ?: return Outcome.Error(Failure.RETRYABLE)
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
    }

    private fun decode(request: ThumbnailRequest, signal: CancellationSignal): Outcome<Bitmap> = try {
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
}
