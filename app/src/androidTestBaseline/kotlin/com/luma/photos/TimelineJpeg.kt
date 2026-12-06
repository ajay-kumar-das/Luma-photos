package com.luma.photos

import android.content.ContentUris
import android.content.ContentValues
import android.os.CancellationSignal
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.ResourceLimits
import com.luma.photos.core.Revision
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.engine.NativeMediaAccessPolicy
import com.luma.photos.engine.NativeThumbnailProvider
import java.util.concurrent.atomic.AtomicInteger

// Synthetic catalog rows share this generated JPEG; native admission and decoding use its real owned URI.
internal class TimelineJpeg : AutoCloseable {
    val entries = AtomicInteger()
    val successes = AtomicInteger()
    val completed = AtomicInteger()
    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val scope = AccessScope(1, AccessKind.FULL)
    private val uri =
        requireNotNull(
            resolver.insert(
                MediaStore.Images.Media.getContentUri(volume),
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "luma-timeline-generated.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                },
            ),
        )
    private val ref =
        MediaRef(
            MediaId(volume, ContentUris.parseId(uri)),
            Revision("test", 1, 0, 1),
            MediaIncarnation(MediaKind.IMAGE, 1),
        )
    private val policy =
        object : NativeMediaAccessPolicy {
            override suspend fun scope() = this@TimelineJpeg.scope

            override suspend fun authorize(
                ref: MediaRef,
                scope: AccessScope,
            ): Outcome<Unit> =
                if (ref == this@TimelineJpeg.ref && scope == this@TimelineJpeg.scope) {
                    Outcome.Ok(Unit)
                } else {
                    Outcome.Error(Failure.DENIED)
                }

            override fun authorizeForDecode(
                ref: MediaRef,
                scope: AccessScope,
                signal: CancellationSignal,
            ): Outcome<Unit> {
                signal.throwIfCanceled()
                entries.incrementAndGet()
                return Outcome.Ok(Unit)
            }
        }
    private val provider = NativeThumbnailProvider(resolver, policy, scope, ResourceLimits(0, 1, false))

    init {
        publishRedJpeg(resolver, uri)
    }

    suspend fun load(
        request: ThumbnailRequest,
        admission: DecodeAdmission,
    ): Outcome<android.graphics.Bitmap> {
        try {
            val result = provider.load(request.copy(ref = ref), admission)
            when (result) {
                is Outcome.Ok -> successes.incrementAndGet()
                is Outcome.Error ->
                    check(result.reason == Failure.RETRYABLE) {
                        "Unexpected generated JPEG result: $result"
                    }
            }
            return result
        } finally {
            completed.incrementAndGet()
        }
    }

    override fun close() {
        try {
            provider.close()
        } finally {
            resolver.delete(uri, null, null)
        }
    }
}
