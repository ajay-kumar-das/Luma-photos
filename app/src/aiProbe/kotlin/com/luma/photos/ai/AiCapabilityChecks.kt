package com.luma.photos.ai

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.media.FaceDetector
import java.util.Locale

private const val VECTOR_SIZE = 128
private const val LABEL_COUNT = 1000
private const val FIXTURE_MATCH_IOU = 0.5f
private const val NATIVE_FACE_EDGE = 320
private const val NATIVE_MAX_FACES = 16
private const val PERCENT_SCALE = 100.0

internal suspend fun checkModel(
    model: AiModel,
    assets: AssetManager,
    session: AiModelSession,
): String =
    when (model) {
        AiModel.OCR -> ocrCheck(session, assets)
        AiModel.DETECTION -> detectionCheck(session, assets)
        AiModel.EMBEDDING -> embeddingCheck(session, assets)
        AiModel.LABELS -> labelCheck(session, assets)
    }

private suspend fun ocrCheck(
    session: AiModelSession,
    assets: AssetManager,
): String {
    val dictionary = assets.lines("ocr-characters.txt") + " "
    val expected = listOf("LUMA PHOTOS", "Invoice 12345", "Read offline!", "Gallery at 120 Hz")
    val predicted =
        expected.indices.map { index ->
            val output = session.values(assets, "text-$index.png", ImageInput.OCR, "fetch_name_0")
            decodeText(output, dictionary).trim()
        }
    val pairs = expected.zip(predicted)
    val charErrors = pairs.sumOf { (want, actual) -> editDistance(want.toList(), actual.toList()) }
    val wordErrors = pairs.sumOf { (want, actual) -> editDistance(want.words(), actual.words()) }
    val chars = expected.sumOf(String::length)
    val words = expected.sumOf { it.words().size }
    return "ocr_cer=${percent(charErrors, chars)} ocr_wer=${percent(wordErrors, words)} ocr_lines=${pairs.size}"
}

private val faceExpectations =
    listOf(
        "portrait-a.jpg" to FaceBox(COLLINS_LEFT, COLLINS_TOP, COLLINS_RIGHT, COLLINS_BOTTOM),
        "portrait-b.jpg" to FaceBox(HOPPER_LEFT, HOPPER_TOP, HOPPER_RIGHT, HOPPER_BOTTOM),
    )

// Normalized face boxes hand-annotated on the fixed benchmark portraits.
private const val COLLINS_LEFT = 0.33f
private const val COLLINS_TOP = 0.13f
private const val COLLINS_RIGHT = 0.54f
private const val COLLINS_BOTTOM = 0.34f
private const val HOPPER_LEFT = 0.30f
private const val HOPPER_TOP = 0.24f
private const val HOPPER_RIGHT = 0.72f
private const val HOPPER_BOTTOM = 0.58f

private suspend fun detectionCheck(
    session: AiModelSession,
    assets: AssetManager,
): String {
    var confirmed = 0
    var predictions = 0
    var nativeCount = 0
    for ((name, expected) in faceExpectations) {
        val detections = decodeFaces(session.evaluate(assets.input(name, ImageInput.DETECTION), detectorOutputs))
        predictions += detections.size
        if (detections.any { it.overlap(expected) >= FIXTURE_MATCH_IOU }) confirmed++
        nativeCount += assets.fixture(name).useBitmap(::nativeFaceCount)
    }
    val input = ImageInput.DETECTION
    val negative = FloatArray(input.width * input.height * IMAGE_CHANNELS)
    val emptyCount = decodeFaces(session.evaluate(AiInput(input.shape, negative), detectorOutputs)).size
    val precision = percent(confirmed, (predictions + emptyCount).coerceAtLeast(1))
    val recall = percent(confirmed, faceExpectations.size)
    return "face_precision=$precision face_recall=$recall native_face_count=$nativeCount face_negative=$emptyCount"
}

private fun nativeFaceCount(bitmap: Bitmap): Int {
    val scaled = Bitmap.createScaledBitmap(bitmap, NATIVE_FACE_EDGE, NATIVE_FACE_EDGE, true)
    try {
        val rgb565 = checkNotNull(scaled.copy(Bitmap.Config.RGB_565, false))
        return rgb565.useBitmap {
            val faces = arrayOfNulls<FaceDetector.Face>(NATIVE_MAX_FACES)
            FaceDetector(NATIVE_FACE_EDGE, NATIVE_FACE_EDGE, faces.size).findFaces(it, faces)
        }
    } finally {
        if (scaled !== bitmap) scaled.recycle()
    }
}

private suspend fun embeddingCheck(
    session: AiModelSession,
    assets: AssetManager,
): String {
    val anchor = session.values(assets, "face-a.png", ImageInput.EMBEDDING, "fc1").vector(VECTOR_SIZE)
    val matched = session.values(assets, "face-a-flip.png", ImageInput.EMBEDDING, "fc1").vector(VECTOR_SIZE)
    val unrelated = session.values(assets, "face-b.png", ImageInput.EMBEDDING, "fc1").vector(VECTOR_SIZE)
    return "face_same=${decimal(cosine(anchor, matched))} face_different=${decimal(cosine(anchor, unrelated))}"
}

private val expectedLabels =
    mapOf(
        "cat" to setOf("Egyptian cat", "tabby", "tiger cat"),
        "coffee" to setOf("espresso", "cup", "coffee mug"),
        "rocket" to setOf("projectile", "missile", "space shuttle"),
    )

private suspend fun labelCheck(
    session: AiModelSession,
    assets: AssetManager,
): String {
    val dictionary = assets.lines("imagenet-labels.txt")
    require(dictionary.size == LABEL_COUNT)
    val images =
        expectedLabels.keys.associateWith { name ->
            session.values(assets, "$name.jpg", ImageInput.LABELS, "output").vector(LABEL_COUNT)
        }
    val exact =
        images.count { (name, scores) ->
            dictionary[maxIndex(scores, 0, LABEL_COUNT)] in expectedLabels.getValue(name)
        }
    val retrieved =
        expectedLabels.keys.count { name ->
            val query = session.values(assets, "$name-flip.jpg", ImageInput.LABELS, "output").vector(LABEL_COUNT)
            images.maxBy { cosine(query, it.value) }.key == name
        }
    return "labels_top1=$exact labels_count=${images.size} image_retrieval_at1=$retrieved queries=${images.size}"
}

private fun String.words() = split(' ').filter(String::isNotEmpty)

private fun decimal(value: Double) = String.format(Locale.ROOT, "%.3f", value)

private fun percent(
    value: Int,
    total: Int,
) = decimal(value * PERCENT_SCALE / total)
