package com.luma.photos.engine

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executor
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal const val MAX_DECODE_WORKERS = 2
private const val KEEP_ALIVE_SECONDS = 15L

/** Own one instance per active thumbnail session. Close only after callers stop submitting. */
class DecodeExecutor(workers: Int) : Executor, AutoCloseable {
    init {
        require(workers in 1..MAX_DECODE_WORKERS)
    }

    private val pool =
        ThreadPoolExecutor(
            workers,
            workers,
            KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(workers),
            ThreadPoolExecutor.AbortPolicy(),
        ).apply { allowCoreThreadTimeOut(true) }

    override fun execute(command: Runnable) = pool.execute(command)

    // Graceful shutdown lets accepted tasks finish their cleanup and release permits.
    override fun close() = pool.shutdown()
}
