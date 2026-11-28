package com.luma.photos.core

import org.junit.Assert.*
import org.junit.Test

class ProcessorRegistryTest {
    private class Fake(override val stage: IndexStage, override val modelVersion: Int = 1): IndexProcessor {
        override suspend fun process(ref: MediaRef): Outcome<IndexResult> =
            Outcome.Ok(IndexResult(ref, stage, modelVersion, emptySet()))
    }
    @Test fun resolvesRegisteredStrategy() {
        val processor = Fake(IndexStage.OCR)
        assertEquals(Outcome.Ok(processor), ProcessorRegistry(listOf(processor)).resolve(IndexStage.OCR))
    }
    @Test fun missingStrategyIsExplicit() {
        assertEquals(Outcome.Error(Failure.UNSUPPORTED), ProcessorRegistry(emptyList()).resolve(IndexStage.FACES))
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsDuplicateStage() {
        ProcessorRegistry(listOf(Fake(IndexStage.OCR), Fake(IndexStage.OCR)))
    }
    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidVersion() {
        ProcessorRegistry(listOf(Fake(IndexStage.OCR, 0)))
    }
    @Test fun independentStrategiesCoexist() {
        val a = Fake(IndexStage.OCR)
        val b = Fake(IndexStage.FACES)
        val registry = ProcessorRegistry(listOf(a,b))
        assertEquals(Outcome.Ok(a), registry.resolve(a.stage))
        assertEquals(Outcome.Ok(b), registry.resolve(b.stage))
    }
}
