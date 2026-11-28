package com.luma.photos.engine

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

class DecodeExecutorTest {
    @Test fun saturationAndGracefulShutdown() {
        val executor = DecodeExecutor(1)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val queued = CountDownLatch(1)
        try {
            executor.execute {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            executor.execute { queued.countDown() }
            try {
                executor.execute {}
                fail("Expected bounded queue rejection")
            } catch (_: RejectedExecutionException) {
            }
            executor.close()
            release.countDown()
            assertTrue(queued.await(5, TimeUnit.SECONDS))
            try {
                executor.execute {}
                fail("Expected closed executor rejection")
            } catch (_: RejectedExecutionException) {
            }
        } finally {
            release.countDown()
            executor.close()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsExcessWorkers() {
        DecodeExecutor(3)
    }
}
