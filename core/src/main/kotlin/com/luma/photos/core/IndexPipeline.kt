package com.luma.photos.core

/** Replaceable processor. Implementations must be main-safe and cancellation-aware. */
interface IndexProcessor {
    val stage: IndexStage
    val modelVersion: Int
    suspend fun process(ref: MediaRef): Outcome<IndexResult>
}
data class IndexResult(val ref: MediaRef, val stage: IndexStage, val modelVersion: Int, val tags: Set<String>)
class ProcessorRegistry(processors: List<IndexProcessor>) {
    private val byStage = processors.associateBy { it.stage }
    init {
        require(byStage.size == processors.size) { "Duplicate stage" }
        require(processors.all { it.modelVersion > 0 }) { "Invalid model version" }
    }
    fun resolve(stage: IndexStage): Outcome<IndexProcessor> =
        byStage[stage]?.let { Outcome.Ok(it) } ?: Outcome.Error(Failure.UNSUPPORTED)
}
