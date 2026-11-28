package com.luma.photos.core

data class ThumbnailSize(val width: Int, val height: Int) {
    init { require(width in 1..2048 && height in 1..2048) }
}
data class ThumbnailRequest(val ref: MediaRef, val size: ThumbnailSize, val scope: AccessScope)
/** Implementations must authorize before decoding and revalidate before publication.
 * Cancellation propagates; caller owns the returned image according to adapter contract.
 * No unbounded cache or queue. Image type is supplied by the platform adapter.
 */
interface ThumbnailProvider<out Image> {
    suspend fun load(request: ThumbnailRequest): Outcome<Image>
}
