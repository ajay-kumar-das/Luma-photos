package com.luma.photos.engine

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Own one instance per active thumbnail session. Close only after callers stop submitting. */
class DecodeExecutor(workers: Int) : Executor, AutoCloseable {
    init { require(workers in 1..2) }
    private val pool = ThreadPoolExecutor(
        workers, workers, 15L, TimeUnit.SECONDS,
        ArrayBlockingQueue(workers),
        ThreadPoolExecutor.AbortPolicy()
    ).apply { allowCoreThreadTimeOut(true) }
    override fun execute(command: Runnable) = pool.execute(command)
    // Graceful shutdown lets accepted tasks finish their cleanup and release permits.
    override fun close() = pool.shutdown()
}
