package com.luma.photos.engine

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BoundedDecodeTest {
    @Test fun cancelledWorkerRetainsPermitUntilExit() =
        runBlocking {
            val executor = DecodeExecutor(1)
            val decode = BoundedDecode(executor, 1)
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val discarded = CountDownLatch(1)
            val cancellation = CountDownLatch(1)
            try {
                val job =
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        decode.run({ cancellation.countDown() }, { _: String -> discarded.countDown() }) {
                            started.countDown()
                            check(release.await(5, TimeUnit.SECONDS))
                            "image"
                        }
                    }
                assertTrue(started.await(5, TimeUnit.SECONDS))
                job.cancelAndJoin()
                assertTrue(cancellation.await(5, TimeUnit.SECONDS))
                assertNull(decode.run({}, {}) { "second" })
                release.countDown()
                assertTrue(discarded.await(5, TimeUnit.SECONDS))
                executor.close()
            } finally {
                release.countDown()
                executor.close()
            }
        }

    @Test fun workerExceptionCompletesCaller() =
        runBlocking {
            val executor = DecodeExecutor(1)
            try {
                val decode = BoundedDecode(executor, 1)
                try {
                    withTimeout(5000) { decode.run<String>({}, {}) { error("decode failure") } }
                    fail("Expected worker exception")
                } catch (e: IllegalStateException) {
                    assertEquals("decode failure", e.message)
                    assertEquals("recovered", decode.run({}, {}) { "recovered" })
                }
            } finally {
                executor.close()
            }
        }

    @Test
    fun workerErrorCompletesCaller() =
        runBlocking {
            DecodeExecutor(1).use { executor ->
                val decode = BoundedDecode(executor, 1)
                val failure = AssertionError("decode worker failed")
                val actual =
                    runCatching {
                        withTimeout(5000) { decode.run<String>({}, {}) { throw failure } }
                    }.exceptionOrNull()
                assertTrue(actual === failure || actual?.cause === failure)
            }
        }

    @Test
    fun reducingLimitWaitsForExistingNativeWorkToExit() =
        runBlocking {
            DecodeExecutor(2).use { executor ->
                val decode = BoundedDecode(executor, 2)
                val started = CountDownLatch(2)
                val releaseFirst = CountDownLatch(1)
                val releaseSecond = CountDownLatch(1)
                val first =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        decode.run({}, {}) {
                            started.countDown()
                            check(releaseFirst.await(5, TimeUnit.SECONDS))
                            "first"
                        }
                    }
                val second =
                    async(start = CoroutineStart.UNDISPATCHED) {
                        decode.run({}, {}) {
                            started.countDown()
                            check(releaseSecond.await(5, TimeUnit.SECONDS))
                            "second"
                        }
                    }
                try {
                    assertTrue(started.await(5, TimeUnit.SECONDS))
                    decode.setLimit(1)
                    releaseFirst.countDown()
                    assertEquals("first", first.await())
                    assertNull(decode.run({}, {}) { error("Limit allowed a third decode") })
                    releaseSecond.countDown()
                    assertEquals("second", second.await())
                    assertEquals("recovered", decode.run({}, {}) { "recovered" })
                } finally {
                    releaseFirst.countDown()
                    releaseSecond.countDown()
                }
            }
        }
}
