package com.luma.photos.engine

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Size
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.ImageUse
import com.luma.photos.core.MediaKind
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
    private val access: NativeMediaAccessPolicy,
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

    override suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> = load(request, DecodeAdmission.IF_AVAILABLE)

    suspend fun load(
        request: ThumbnailRequest,
        admission: DecodeAdmission,
    ): Outcome<Bitmap> =
        when {
            request.scope.kind == AccessKind.DENIED -> Outcome.Error(Failure.DENIED)
            request.use == ImageUse.VIEWER && request.ref.incarnation?.kind != MediaKind.IMAGE ->
                Outcome.Error(Failure.UNSUPPORTED)
            request.use == ImageUse.TILE && request.size.width.toLong() * request.size.height > MAX_THUMBNAIL_PIXELS ->
                Outcome.Error(Failure.UNSUPPORTED)
            else -> session.load(request) { loadBitmap(request, admission) }
        }

    private suspend fun loadBitmap(
        request: ThumbnailRequest,
        admission: DecodeAdmission,
    ): Outcome<Bitmap> {
        coroutineContext.ensureActive()
        val signal = CancellationSignal()
        val result =
            decoder.run(
                waitForSlot = admission == DecodeAdmission.WAIT_FOR_SLOT,
                cancel = signal::cancel,
                discard = { result: Outcome<Bitmap> -> if (result is Outcome.Ok) result.value.recycle() },
            ) {
                guardedNativeDecode(
                    authorize = { access.authorizeForDecode(request.ref, request.scope, signal) },
                    decode = {
                        signal.throwIfCanceled()
                        decode(request, signal)
                    },
                )
            }
        if (result is Outcome.Error) coroutineContext.ensureActive()
        return result ?: Outcome.Error(Failure.RETRYABLE)
    }

    private fun decode(
        request: ThumbnailRequest,
        signal: CancellationSignal,
    ): Outcome<Bitmap> =
        try {
            val id = request.ref.id
            val collection =
                when (request.ref.incarnation?.kind) {
                    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(id.volume)
                    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(id.volume)
                    null -> MediaStore.Files.getContentUri(id.volume)
                }
            val uri = ContentUris.withAppendedId(collection, id.rowId)
            if (request.use == ImageUse.VIEWER) {
                decodeStill(resolver, uri, request.size, signal)
            } else {
                Outcome.Ok(resolver.loadThumbnail(uri, Size(request.size.width, request.size.height), signal))
            }
        } catch (_: SecurityException) {
            Outcome.Error(Failure.DENIED)
        } catch (_: OperationCanceledException) {
            Outcome.Error(Failure.RETRYABLE)
        } catch (failure: ImageDecoder.DecodeException) {
            val reason =
                if (failure.error == ImageDecoder.DecodeException.SOURCE_EXCEPTION) {
                    Failure.RETRYABLE
                } else {
                    Failure.UNSUPPORTED
                }
            Outcome.Error(reason)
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

/** The guard runs inside the accepted worker, including when the executor queues the call. */
internal fun <T> guardedNativeDecode(
    authorize: () -> Outcome<Unit>,
    decode: () -> Outcome<T>,
): Outcome<T> =
    when (val checked = authorize()) {
        is Outcome.Error -> checked
        is Outcome.Ok -> decode()
    }
