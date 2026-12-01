package com.luma.photos.ai

import kotlin.math.exp
import kotlin.math.sqrt

internal const val OCR_CLASSES = 6906
private const val CTC_OUTPUT_RANK = 3
private const val BOX_HEIGHT_OFFSET = 3
private const val YUNET_STRIDE_FINE = 8
private const val YUNET_STRIDE_MEDIUM = 16
private const val YUNET_STRIDE_COARSE = 32
private const val BOX_VALUES = 4
private const val SCORE_THRESHOLD = 0.65f
private const val NMS_IOU = 0.3f
private const val MAX_CANDIDATES = 200
private const val MAX_FACES = 16

internal fun decodeText(
    output: AiTensor,
    dictionary: List<String>,
): String {
    require(dictionary.size + 1 == OCR_CLASSES)
    require(output.shape.size == CTC_OUTPUT_RANK && output.shape[0] == 1L && output.shape[2] == OCR_CLASSES.toLong())
    require(output.values.size == output.shape[1].toInt() * OCR_CLASSES)
    return buildString {
        var previous = 0
        for (step in output.values.indices step OCR_CLASSES) {
            val token = maxIndex(output.values, step, OCR_CLASSES)
            if (token != 0 && token != previous) append(dictionary[token - 1])
            previous = token
        }
    }
}

internal fun maxIndex(
    values: FloatArray,
    offset: Int,
    count: Int,
): Int {
    require(count > 0)
    var best = 0
    for (index in 0 until count) {
        val value = values[offset + index]
        require(value.isFinite())
        if (value > values[offset + best]) best = index
    }
    return best
}

internal fun cosine(
    first: FloatArray,
    second: FloatArray,
): Double {
    require(first.isNotEmpty() && first.size == second.size)
    var dot = 0.0
    var firstSquare = 0.0
    var secondSquare = 0.0
    for (index in first.indices) {
        val a = first[index].toDouble()
        val b = second[index].toDouble()
        dot += a * b
        firstSquare += a * a
        secondSquare += b * b
    }
    val magnitude = sqrt(firstSquare * secondSquare)
    require(magnitude.isFinite() && magnitude > 0.0)
    return dot / magnitude
}

internal data class FaceBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    private val area get() = (right - left).coerceAtLeast(0f) * (bottom - top).coerceAtLeast(0f)

    fun overlap(other: FaceBox): Float {
        val width = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f)
        val height = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
        val intersection = width * height
        if (intersection == 0f) return 0f
        return intersection / (area + other.area - intersection)
    }
}

private val detectorStrides = listOf(YUNET_STRIDE_FINE, YUNET_STRIDE_MEDIUM, YUNET_STRIDE_COARSE)
internal val detectorOutputs = detectorStrides.flatMap { listOf("cls_$it", "obj_$it", "bbox_$it") }.toSet()

internal fun decodeFaces(outputs: Map<String, AiTensor>): List<FaceBox> {
    val candidates = detectorStrides.flatMap { stride -> readFaceCandidates(outputs, stride) }
    val strongest = candidates.sortedByDescending { it.score }.take(MAX_CANDIDATES)
    val kept = mutableListOf<FaceBox>()
    for ((box) in strongest) {
        if (kept.size == MAX_FACES) break
        if (kept.none { box.overlap(it) > NMS_IOU }) kept.add(box)
    }
    return kept
}

private data class ScoredFace(val box: FaceBox, val score: Float)

private fun readFaceCandidates(
    outputs: Map<String, AiTensor>,
    stride: Int,
): List<ScoredFace> {
    val grid = ImageInput.DETECTION.width / stride
    val cells = grid * grid
    val classScores = outputs.getValue("cls_$stride").values
    val objectScores = outputs.getValue("obj_$stride").values
    val boxes = outputs.getValue("bbox_$stride").values
    require(classScores.size == cells && objectScores.size == cells && boxes.size == cells * BOX_VALUES)
    return buildList {
        for (index in 0 until cells) {
            val confidence = sqrt(classScores[index].coerceIn(0f, 1f) * objectScores[index].coerceIn(0f, 1f))
            if (confidence >= SCORE_THRESHOLD) {
                val offset = index * BOX_VALUES
                val cx = index % grid + boxes[offset]
                val cy = index / grid + boxes[offset + 1]
                val halfW = exp(boxes[offset + 2]) / 2
                val halfH = exp(boxes[offset + BOX_HEIGHT_OFFSET]) / 2
                val box =
                    FaceBox(
                        (cx - halfW) / grid,
                        (cy - halfH) / grid,
                        (cx + halfW) / grid,
                        (cy + halfH) / grid,
                    )
                if (box.overlap(unitImage) > 0f) add(ScoredFace(box, confidence))
            }
        }
    }
}

private val unitImage = FaceBox(0f, 0f, 1f, 1f)

internal fun <T> editDistance(
    expected: List<T>,
    actual: List<T>,
): Int {
    var previous = IntArray(actual.size + 1) { it }
    var current = IntArray(previous.size)
    expected.forEachIndexed { row, token ->
        current[0] = row + 1
        actual.forEachIndexed { column, observed ->
            val cost = if (token == observed) 0 else 1
            current[column + 1] = minOf(current[column] + 1, previous[column + 1] + 1, previous[column] + cost)
        }
        val finished = current
        current = previous
        previous = finished
    }
    return previous.last()
}
