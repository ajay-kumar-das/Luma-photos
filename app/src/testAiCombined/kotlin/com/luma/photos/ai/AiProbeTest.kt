package com.luma.photos.ai

import com.luma.photos.core.Failure
import com.luma.photos.core.Outcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

class AiProbeTest {
    @Test
    fun modelBytesRequireExactLengthAndDigest() {
        val digest = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        val expected = "abc"
        val actual = expected.byteInputStream().checkedBytes(expected.length, digest) {}.decodeToString()
        assertEquals(expected, actual)
        for (invalid in listOf("abd", "ab", "abcd")) {
            assertThrows(IOException::class.java) { invalid.byteInputStream().checkedBytes(expected.length, digest) {} }
        }
    }

    @Test
    fun invalidImageBoundsAreRejected() {
        val small = ImageInput.EMBEDDING.width
        assertTrue(validFixtureDimensions(small, small))
        assertFalse(validFixtureDimensions(0, small))
        assertFalse(validFixtureDimensions(small, Int.MAX_VALUE))
    }

    @Test
    fun failuresAreTypedAndThePermitIsReusable() =
        runBlocking {
            val gate = InferenceAdmission(Dispatchers.Unconfined)
            assertEquals(Outcome.Error(Failure.MISSING), gate.run<Unit> { throw FileNotFoundException() })
            assertEquals(Outcome.Error(Failure.CORRUPT), gate.run<Unit> { throw IOException() })
            assertEquals(Outcome.Ok(Unit), gate.run { Outcome.Ok(Unit) })
        }

    @Test
    fun cancelledInferenceKeepsItsPermitUntilCleanupFinishes() =
        runBlocking {
            val gate = InferenceAdmission(Dispatchers.Unconfined)
            val started = CompletableDeferred<Unit>()
            val cleaning = CompletableDeferred<Unit>()
            val finish = CompletableDeferred<Unit>()
            val work =
                launch {
                    gate.run<Unit> {
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            withContext(NonCancellable) {
                                cleaning.complete(Unit)
                                finish.await()
                            }
                        }
                    }
                }
            started.await()
            assertEquals(Outcome.Error(Failure.RETRYABLE), gate.run { Outcome.Ok(Unit) })
            work.cancel()
            cleaning.await()
            assertEquals(Outcome.Error(Failure.RETRYABLE), gate.run { Outcome.Ok(Unit) })
            finish.complete(Unit)
            work.cancelAndJoin()
            assertEquals(Outcome.Ok(Unit), gate.run { Outcome.Ok(Unit) })
        }

    @Test
    fun nativeCancellationIsRequestedAtMostOnceAndNeverAfterClose() {
        var signals = 0
        val live = InferenceTermination { signals++ }
        live.request()
        live.request()
        live.close()
        val closed = InferenceTermination { signals++ }
        closed.close()
        closed.request()
        assertEquals(1, signals)
    }

    @Test
    fun decodesCtcBlankAndRepeatedTokens() {
        val steps = listOf(1, 1, 0, 1, 2, 2)
        val scores = FloatArray(OCR_CLASSES * steps.size)
        steps.forEachIndexed { index, token -> scores[index * OCR_CLASSES + token] = 1f }
        val output = AiTensor(longArrayOf(1, steps.size.toLong(), OCR_CLASSES.toLong()), scores)
        val dictionary = List(OCR_CLASSES - 1) { ('A' + it).toString() }
        assertEquals("AAB", decodeText(output, dictionary))
        assertThrows(IllegalArgumentException::class.java) {
            decodeText(output.copy(shape = longArrayOf(1)), dictionary)
        }
    }

    @Test
    fun metricsRejectDegenerateVectorsAndHandleWordAndCharacterEdits() {
        assertEquals(1.0, cosine(floatArrayOf(1f, 0f), floatArrayOf(1f, 0f)), 0.0)
        assertEquals(0.0, cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 1f)), 0.0)
        assertThrows(IllegalArgumentException::class.java) { cosine(floatArrayOf(0f), floatArrayOf(1f)) }
        assertEquals(2, editDistance("photo".toList(), "hots".toList()))
        assertEquals(1, editDistance(listOf("Read", "offline"), listOf("Read")))
    }
}
