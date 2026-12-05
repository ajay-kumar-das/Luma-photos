package com.luma.photos.feature

import android.graphics.Bitmap
import com.luma.photos.core.DecodeAdmission
import com.luma.photos.core.ThumbnailProvider
import com.luma.photos.core.ThumbnailRequest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/** Visible cells may wait. A speculative request only enters when both gates are immediately available. */
internal class LibraryPreviews(
    private val session: LibrarySession,
) : ThumbnailProvider<Bitmap> {
    private val permits = Semaphore(2)
    private val lanes = Array(REQUEST_LANES) { Mutex() }

    override suspend fun load(request: ThumbnailRequest) =
        lane(request).withLock {
            permits.withPermit { session.load(request, DecodeAdmission.WAIT_FOR_SLOT) }
        }

    suspend fun prefetch(request: ThumbnailRequest) {
        val lane = lane(request)
        if (!session.prefetchEnabled.value || !lane.tryLock()) return
        try {
            if (!permits.tryAcquire()) return
            try {
                session.load(request, DecodeAdmission.IF_AVAILABLE)
            } finally {
                permits.release()
            }
        } finally {
            lane.unlock()
        }
    }

    // Fixed stripes serialize a visible request behind an identical cache warm without per-item state.
    private fun lane(request: ThumbnailRequest) = lanes[Math.floorMod(request.hashCode(), REQUEST_LANES)]
}

private const val REQUEST_LANES = 8
