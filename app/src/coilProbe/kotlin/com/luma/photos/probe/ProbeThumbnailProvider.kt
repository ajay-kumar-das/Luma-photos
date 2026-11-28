package com.luma.photos.probe

import android.graphics.Bitmap
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DataSource
import coil3.fetch.Fetcher
import coil3.fetch.ImageFetchResult
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.Options
import coil3.request.SuccessResult
import coil3.serviceLoaderEnabled
import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.engine.NativeThumbnailProvider

internal class ProbeThumbnailProvider(activity: ThumbnailProbeActivity) : AutoCloseable {
    private val context = activity.applicationContext
    private val access = activity.access
    private val loader =
        ImageLoader.Builder(context)
            .memoryCache(null)
            .diskCache(null)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .networkCachePolicy(CachePolicy.DISABLED)
            .serviceLoaderEnabled(false)
            .components { add(NativeFetcherFactory(activity.native)) }
            .build()

    suspend fun load(request: ThumbnailRequest): Outcome<Bitmap> {
        val coilRequest =
            ImageRequest.Builder(context)
                .data(request)
                .size(request.size.width, request.size.height)
                .build()
        return when (val result = loader.execute(coilRequest)) {
            is SuccessResult -> {
                when (val checked = access.authorize(request.ref, request.scope)) {
                    is Outcome.Error -> checked
                    is Outcome.Ok -> {
                        if (access.current != request.scope) {
                            Outcome.Error(Failure.STALE)
                        } else {
                            Outcome.Ok((result.image as BitmapImage).bitmap)
                        }
                    }
                }
            }
            is ErrorResult -> {
                val failure = result.throwable
                if (failure is ThumbnailFailure) Outcome.Error(failure.reason) else throw failure
            }
        }
    }

    override fun close() = loader.shutdown()

    private class ThumbnailFailure(val reason: Failure) : Exception()

    private class NativeFetcherFactory(private val native: NativeThumbnailProvider) :
        Fetcher.Factory<ThumbnailRequest> {
        override fun create(
            data: ThumbnailRequest,
            options: Options,
            imageLoader: ImageLoader,
        ): Fetcher =
            Fetcher {
                when (val result = native.load(data)) {
                    is Outcome.Ok -> ImageFetchResult(result.value.asImage(), true, DataSource.DISK)
                    is Outcome.Error -> throw ThumbnailFailure(result.reason)
                }
            }
    }
}
