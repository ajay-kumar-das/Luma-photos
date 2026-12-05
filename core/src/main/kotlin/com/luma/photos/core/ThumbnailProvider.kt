package com.luma.photos.core

private const val MAX_THUMBNAIL_DIMENSION = 2048

data class ThumbnailSize(val width: Int, val height: Int) {
    init {
        require(width in 1..MAX_THUMBNAIL_DIMENSION && height in 1..MAX_THUMBNAIL_DIMENSION)
    }
}

enum class DecodeAdmission { WAIT_FOR_SLOT, IF_AVAILABLE }

enum class ImageUse { TILE, VIEWER }

data class ThumbnailRequest(
    val ref: MediaRef,
    val size: ThumbnailSize,
    val scope: AccessScope,
    val use: ImageUse = ImageUse.TILE,
)

/**
 * Authorizes before decode and before returning an image, including cache hits. Cancellation propagates.
 * Publishers atomically check the current access epoch when handing an image to the caller.
 * Consumers must drop images on epoch changes and must never mutate or recycle shared images.
 */
interface ThumbnailProvider<out Image> {
    suspend fun load(request: ThumbnailRequest): Outcome<Image>
}
