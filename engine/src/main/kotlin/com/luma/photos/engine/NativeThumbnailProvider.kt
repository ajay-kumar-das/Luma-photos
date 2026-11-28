package com.luma.photos.engine

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Size
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaAccessPolicy
import com.luma.photos.core.Outcome
import com.luma.photos.core.ResourceLimits
import com.luma.photos.core.ThumbnailProvider
import com.luma.photos.core.ThumbnailRequest
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.coroutines.coroutineContext

private const val MAX_THUMBNAIL_PIXELS = 512L * 512

/** Owns one active thumbnail session. Share it across consumers of the same access policy. */
class NativeThumbnailProvider(
    private val resolver: ContentResolver,
    private val access: MediaAccessPolicy,
    initialScope: AccessScope,
    initialLimits: ResourceLimits,
) : ThumbnailProvider<Bitmap>, AutoCloseable {
    private val executor = DecodeExecutor(MAX_DECODE_WORKERS)
    private val decoder = BoundedDecode(executor, initialLimits.decodePermits)
    private val session =
        ThumbnailSession(
            access,
            initialScope,
            initialLimits.cacheBytes,
            { bitmap: Bitmap -> bitmap.allocationByteCount.toLong() },
            Bitmap::recycle,
        )

    fun updateAccess(scope: AccessScope) = session.updateAccess(scope)

    fun updateLimits(limits: ResourceLimits) {
        session.resizeCache(limits.cacheBytes)
        decoder.setLimit(limits.decodePermits)
    }

    override suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> =
        when {
            request.scope.kind == AccessKind.DENIED -> Outcome.Error(Failure.DENIED)
            request.size.width.toLong() * request.size.height > MAX_THUMBNAIL_PIXELS ->
                Outcome.Error(Failure.UNSUPPORTED)
            else -> session.load(request) { loadBitmap(request) }
        }

    private suspend fun loadBitmap(request: ThumbnailRequest): Outcome<Bitmap> {
        val authorization = authorizeDecode(request)
        if (authorization is Outcome.Error) return authorization
        coroutineContext.ensureActive()
        val signal = CancellationSignal()
        val result =
            decoder.run(
                cancel = signal::cancel,
                discard = { result: Outcome<Bitmap> -> if (result is Outcome.Ok) result.value.recycle() },
            ) {
                if (signal.isCanceled) Outcome.Error(Failure.RETRYABLE) else decode(request, signal)
            }
        if (result is Outcome.Error) coroutineContext.ensureActive()
        return result ?: Outcome.Error(Failure.RETRYABLE)
    }

    private suspend fun authorizeDecode(request: ThumbnailRequest): Outcome<Unit> {
        if (access.scope() != request.scope) return Outcome.Error(Failure.STALE)
        val authorization = access.authorize(request.ref, request.scope)
        return when {
            authorization is Outcome.Error -> authorization
            access.scope() != request.scope -> Outcome.Error(Failure.STALE)
            else -> authorization
        }
    }

    private fun decode(
        request: ThumbnailRequest,
        signal: CancellationSignal,
    ): Outcome<Bitmap> =
        try {
            val uri =
                ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri(request.ref.id.volume),
                    request.ref.id.rowId,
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

    override fun close() {
        session.close()
        executor.close()
    }
}
