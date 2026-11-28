package com.luma.photos.probe

import com.luma.photos.core.ThumbnailRequest

internal class ProbeThumbnailProvider(activity: ThumbnailProbeActivity) : AutoCloseable {
    private val native = activity.native

    suspend fun load(request: ThumbnailRequest) = native.load(request)

    override fun close() = Unit
}
