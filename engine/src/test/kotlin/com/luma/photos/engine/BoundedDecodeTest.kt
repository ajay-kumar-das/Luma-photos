package com.luma.photos.engine

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import org.junit.Assert.*
import org.junit.Test

class BoundedDecodeTest {
    @Test fun cancelledWorkerRetainsPermitUntilExit() = runBlocking {
        val executor = DecodeExecutor(1)
        val permits = Semaphore(1)
        val decode = BoundedDecode(executor, permits)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val discarded = CountDownLatch(1)
        try {
            val job = launch(start = CoroutineStart.UNDISPATCHED) {
                decode.run({}, { _: String -> discarded.countDown() }) {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    "image"
                }
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            job.cancelAndJoin()
            assertNull(decode.run({}, {}) { "second" })
            release.countDown()
            assertTrue(discarded.await(5, TimeUnit.SECONDS))
            executor.close()
        } finally { release.countDown(); executor.close() }
    }
    @Test fun workerExceptionCompletesCaller() = runBlocking {
        val executor = DecodeExecutor(1)
        try {
            val decode = BoundedDecode(executor, Semaphore(1))
            try {
                withTimeout(5000) { decode.run<String>({}, {}) { error("decode failure") } }
                fail("Expected worker exception")
            } catch (e: IllegalStateException) { assertEquals("decode failure", e.message) }
        } finally { executor.close() }
    }
}
