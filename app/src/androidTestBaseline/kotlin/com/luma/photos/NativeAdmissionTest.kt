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
import com.luma.photos.core.ThumbnailSize
import com.luma.photos.engine.NativeMediaAccessPolicy
import com.luma.photos.engine.NativeThumbnailProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private const val VISIBLE_SIDE = 64
private const val PREFETCH_SIDE = 32
private const val RESPONSE_TIMEOUT_MS = 5000L
private const val DECODE_TIMEOUT_MS = 10000L
private const val WORKER_TIMEOUT_SECONDS = 30L

class NativeAdmissionTest {
    @Test
    fun cancelledWorkerUnderReducedCapacitySkipsPrefetchAndRecoversVisibleDecode() =
        runBlocking {
            val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "luma-admission.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(volume), values))
            try {
                // Keep the owned fixture pending so publication cannot race the thumbnail descriptor open.
                publishRedJpeg(resolver, uri)
                val policy = HeldWorkerPolicy()
                val id = MediaId(volume, ContentUris.parseId(uri))
                val ref = MediaRef(id, Revision("test", 1, 0, 1), MediaIncarnation(MediaKind.IMAGE, 1))
                val request = ThumbnailRequest(ref, ThumbnailSize(VISIBLE_SIDE, VISIBLE_SIDE), policy.scope())
                NativeThumbnailProvider(resolver, policy, request.scope, ResourceLimits(0, 2, false)).use { provider ->
                    try {
                        val held =
                            async(start = CoroutineStart.UNDISPATCHED) {
                                provider.load(request, DecodeAdmission.WAIT_FOR_SLOT)
                            }
                        val signal = withTimeout(RESPONSE_TIMEOUT_MS) { policy.started.await() }
                        provider.updateLimits(ResourceLimits(0, 1, false))
                        held.cancelAndJoin()
                        assertTrue(signal.isCanceled)
                        val visible =
                            async(start = CoroutineStart.UNDISPATCHED) {
                                provider.load(request, DecodeAdmission.WAIT_FOR_SLOT)
                            }
                        val speculative = request.copy(size = ThumbnailSize(PREFETCH_SIDE, PREFETCH_SIDE))
                        assertEquals(
                            Outcome.Error(Failure.RETRYABLE),
                            withTimeout(RESPONSE_TIMEOUT_MS) {
                                provider.load(speculative, DecodeAdmission.IF_AVAILABLE)
                            },
                        )
                        assertFalse(visible.isCompleted)
                        assertEquals(1, policy.calls.get())
                        policy.release.countDown()
                        val result = withTimeout(DECODE_TIMEOUT_MS) { visible.await() }
                        val entries = policy.calls.get()
                        val diagnostic = "Visible result=$result, native worker entries=$entries"
                        assertTrue(diagnostic, result is Outcome.Ok)
                        assertEquals(diagnostic, 2, entries)
                    } finally {
                        policy.release.countDown()
                    }
                }
            } finally {
                resolver.delete(uri, null, null)
            }
            Unit
        }

    private class HeldWorkerPolicy : NativeMediaAccessPolicy {
        val calls = AtomicInteger()
        val started = CompletableDeferred<CancellationSignal>()
        val release = CountDownLatch(1)

        override suspend fun scope() = AccessScope(1, AccessKind.FULL)

        override suspend fun authorize(
            ref: MediaRef,
            scope: AccessScope,
        ) = Outcome.Ok(Unit)

        override fun authorizeForDecode(
            ref: MediaRef,
            scope: AccessScope,
            signal: CancellationSignal,
        ): Outcome<Unit> {
            if (calls.incrementAndGet() == 1) {
                started.complete(signal)
                check(release.await(WORKER_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                return Outcome.Error(Failure.RETRYABLE)
            }
            return Outcome.Ok(Unit)
        }
    }
}
