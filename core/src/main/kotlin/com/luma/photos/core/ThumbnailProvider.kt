package com.luma.photos.core

data class ThumbnailSize(val width: Int, val height: Int) {
    init { require(width in 1..2048 && height in 1..2048) }
}
data class ThumbnailRequest(val ref: MediaRef, val size: ThumbnailSize, val scope: AccessScope)
/** Implementations must authorize before decoding and revalidate before publication.
 * Cancellation propagates; published images are shared read-only references; consumers must not dispose or mutate them.
 * No unbounded cache or queue. Image type is supplied by the platform adapter.
 */
interface ThumbnailProvider<out Image> {
    suspend fun load(request: ThumbnailRequest): Outcome<Image>
}
