package com.luma.photos.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailSize
import java.io.FileNotFoundException
import java.util.concurrent.Callable
import kotlin.math.sqrt

private const val MAX_VIEWER_PIXELS = 2_097_152

internal fun fittedSize(
    width: Int,
    height: Int,
    viewport: ThumbnailSize,
): ThumbnailSize {
    val scale =
        minOf(
            1.0,
            viewport.width.toDouble() / width,
            viewport.height.toDouble() / height,
            sqrt(MAX_VIEWER_PIXELS.toDouble() / width / height),
        )
    return ThumbnailSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
}

internal fun decodeStill(
    resolver: ContentResolver,
    uri: Uri,
    viewport: ThumbnailSize,
    signal: CancellationSignal,
): Outcome<Bitmap> {
    val source =
        ImageDecoder.createSource(
            Callable {
                signal.throwIfCanceled()
                resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw FileNotFoundException()
            },
        )
    val image =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            signal.throwIfCanceled()
            val size = fittedSize(info.size.width, info.size.height, viewport)
            decoder.setTargetSize(size.width, size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.SRGB))
        }
    return Outcome.Ok(image)
}
