package com.luma.photos.ai

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import kotlin.math.ceil

private const val MAX_FIXTURE_EDGE = 768
internal const val IMAGE_CHANNELS = 3
private const val CHANNEL_MAX = 255
private const val RED_SHIFT = 16
private const val GREEN_SHIFT = 8
private const val OCR_WIDTH = 320
private const val OCR_HEIGHT = 48
private const val OCR_SCALE = 127.5f
private const val OCR_MEAN = 127.5f
private const val DETECTION_EDGE = 640
private const val EMBEDDING_EDGE = 112
private const val LABEL_EDGE = 224
private const val IMAGENET_RED_MEAN = 0.485f
private const val IMAGENET_GREEN_MEAN = 0.456f
private const val IMAGENET_BLUE_MEAN = 0.406f
private const val IMAGENET_RED_STD = 0.229f
private const val IMAGENET_GREEN_STD = 0.224f
private const val IMAGENET_BLUE_STD = 0.225f
private val labelMean = floatArrayOf(IMAGENET_RED_MEAN, IMAGENET_GREEN_MEAN, IMAGENET_BLUE_MEAN)
private val labelStd = floatArrayOf(IMAGENET_RED_STD, IMAGENET_GREEN_STD, IMAGENET_BLUE_STD)

internal enum class ImageInput(val width: Int, val height: Int) {
    OCR(OCR_WIDTH, OCR_HEIGHT),
    DETECTION(DETECTION_EDGE, DETECTION_EDGE),
    EMBEDDING(EMBEDDING_EDGE, EMBEDDING_EDGE),
    LABELS(LABEL_EDGE, LABEL_EDGE),
    ;

    val shape get() = longArrayOf(1, IMAGE_CHANNELS.toLong(), height.toLong(), width.toLong())
}

internal fun AssetManager.fixture(name: String): Bitmap {
    val path = "ai/fixtures/$name"
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    open(path).use { BitmapFactory.decodeStream(it, null, bounds) }
    if (!validFixtureDimensions(bounds.outWidth, bounds.outHeight)) throw IOException("Invalid fixture image bounds")
    val options = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
    return open(path).use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException("Corrupt fixture image")
}

internal fun validFixtureDimensions(
    width: Int,
    height: Int,
): Boolean = width in 1..MAX_FIXTURE_EDGE && height in 1..MAX_FIXTURE_EDGE

internal inline fun <T> Bitmap.useBitmap(block: (Bitmap) -> T): T =
    try {
        block(this)
    } finally {
        recycle()
    }

internal fun Bitmap.prepare(kind: ImageInput): AiInput {
    require(validFixtureDimensions(width, height))
    val contentWidth =
        if (kind == ImageInput.OCR) {
            ceil(width.toDouble() * kind.height / height).toInt().coerceIn(1, kind.width)
        } else {
            kind.width
        }
    val resized = Bitmap.createScaledBitmap(this, contentWidth, kind.height, true)
    try {
        val pixels = IntArray(contentWidth * kind.height)
        resized.getPixels(pixels, 0, contentWidth, 0, 0, contentWidth, kind.height)
        return AiInput(
            kind.shape,
            encodePixels(kind, contentWidth, pixels),
        )
    } finally {
        if (resized !== this) resized.recycle()
    }
}

private fun encodePixels(
    kind: ImageInput,
    contentWidth: Int,
    pixels: IntArray,
): FloatArray {
    val plane = kind.width * kind.height
    val result = FloatArray(plane * IMAGE_CHANNELS)
    pixels.forEachIndexed { pixel, color ->
        val index = pixel / contentWidth * kind.width + pixel % contentWidth
        val red = color ushr RED_SHIFT and CHANNEL_MAX
        val green = color ushr GREEN_SHIFT and CHANNEL_MAX
        val blue = color and CHANNEL_MAX
        val bgr = kind == ImageInput.OCR || kind == ImageInput.DETECTION
        result[index] = normalize(if (bgr) blue else red, 0, kind)
        result[plane + index] = normalize(green, 1, kind)
        result[2 * plane + index] = normalize(if (bgr) red else blue, 2, kind)
    }
    return result
}

private fun normalize(
    value: Int,
    channel: Int,
    kind: ImageInput,
): Float =
    when (kind) {
        ImageInput.OCR -> (value - OCR_MEAN) / OCR_SCALE
        ImageInput.LABELS -> (value.toFloat() / CHANNEL_MAX - labelMean[channel]) / labelStd[channel]
        ImageInput.DETECTION, ImageInput.EMBEDDING -> value.toFloat()
    }

internal fun AiTensor.vector(dimensions: Int): FloatArray {
    require(shape.contentEquals(longArrayOf(1, dimensions.toLong())) && values.size == dimensions)
    return values
}

internal suspend fun AiModelSession.values(
    assets: AssetManager,
    name: String,
    kind: ImageInput,
    output: String,
): AiTensor = evaluate(assets.input(name, kind), setOf(output)).getValue(output)

internal suspend fun AssetManager.input(
    name: String,
    kind: ImageInput,
): AiInput {
    currentCoroutineContext().ensureActive()
    val prepared = fixture(name).useBitmap { image -> image.prepare(kind) }
    currentCoroutineContext().ensureActive()
    return prepared
}

internal fun AssetManager.lines(name: String): List<String> {
    val reader = open("ai/models/$name").bufferedReader(Charsets.UTF_8)
    return reader.use { it.readLines() }
}
