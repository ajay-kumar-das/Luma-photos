package com.luma.photos.engine

/** Main-thread registration ownership. Cleanup runs in reverse order, including partial startup. */
internal class ResourceRegistrations : AutoCloseable {
    private val unregister = ArrayDeque<() -> Unit>()

    fun register(
        acquire: () -> Unit,
        release: () -> Unit,
    ) {
        acquire()
        unregister.addLast(release)
    }

    override fun close() {
        var failure: Throwable? = null
        while (unregister.isNotEmpty()) {
            val cleanup = unregister.removeLast()
            runCatching(cleanup).exceptionOrNull()?.let { error ->
                val earlier = failure
                if (earlier == null) {
                    failure = error
                } else if (earlier !== error) {
                    earlier.addSuppressed(error)
                }
            }
        }
        failure?.let { throw it }
    }

    fun rollback(failure: Throwable): Nothing {
        runCatching(::close).exceptionOrNull()?.let { if (it !== failure) failure.addSuppressed(it) }
        throw failure
    }
}
