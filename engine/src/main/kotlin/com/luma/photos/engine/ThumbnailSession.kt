package com.luma.photos.engine

import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.ImageUse
import com.luma.photos.core.MediaAccessPolicy
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.WeightedCache
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

private const val MAX_PENDING_REQUESTS = 4

/** One cache and one bounded set of requests for the active access epoch. */
internal class ThumbnailSession<Image : Any>(
    private val access: MediaAccessPolicy,
    initialScope: AccessScope,
    cacheBytes: Long,
    private val weigh: (Image) -> Long,
    private val discard: (Image) -> Unit,
) : AutoCloseable {
    private data class CachedImage<Image>(val value: Image, val bytes: Long)

    private val cache = WeightedCache<ThumbnailRequest, CachedImage<Image>>(cacheBytes) { it.bytes }
    private val active = mutableMapOf<ThumbnailRequest, Job>()
    private var scope = initialScope
    private var closed = false

    fun updateAccess(value: AccessScope) {
        val invalidated =
            synchronized(this) {
                if (closed || value == scope) return
                require(value.epoch > scope.epoch)
                scope = value
                cache.clear()
                active.values.toList()
            }
        invalidated.forEach { it.cancel() }
    }

    internal val cachedBytes: Long get() = cache.bytes()

    fun resizeCache(bytes: Long) = cache.resize(bytes)

    override fun close() {
        val invalidated =
            synchronized(this) {
                if (closed) return
                closed = true
                cache.clear()
                active.values.toList()
            }
        invalidated.forEach { it.cancel() }
    }

    suspend fun load(
        request: ThumbnailRequest,
        decode: suspend () -> Outcome<Image>,
    ): Outcome<Image> =
        coroutineScope {
            admit(request, coroutineContext[Job]!!)?.let { return@coroutineScope it }
            try {
                loadAdmitted(request, decode)
            } finally {
                synchronized(this@ThumbnailSession) { active.remove(request) }
            }
        }

    @Synchronized
    private fun admit(
        request: ThumbnailRequest,
        job: Job,
    ): Outcome.Error? =
        when {
            closed || request.scope != scope -> Outcome.Error(Failure.STALE)
            active.size >= MAX_PENDING_REQUESTS || request in active -> Outcome.Error(Failure.RETRYABLE)
            else -> {
                active[request] = job
                null
            }
        }

    private suspend fun loadAdmitted(
        request: ThumbnailRequest,
        decode: suspend () -> Outcome<Image>,
    ): Outcome<Image> {
        authorize(request)?.let { return reject(request, it) }
        coroutineContext.ensureActive()
        return when (val cached = getCached(request)) {
            is Outcome.Error -> cached
            is Outcome.Ok ->
                cached.value?.let { Outcome.Ok(it) } ?: when (val decoded = decode()) {
                    is Outcome.Error -> reject(request, decoded)
                    is Outcome.Ok -> publish(request, decoded.value)
                }
        }
    }

    @Synchronized
    private fun getCached(request: ThumbnailRequest): Outcome<Image?> =
        if (closed || request.scope != scope) {
            Outcome.Error(Failure.STALE)
        } else {
            Outcome.Ok(cache.get(request)?.value)
        }

    private suspend fun publish(
        request: ThumbnailRequest,
        image: Image,
    ): Outcome<Image> {
        var published = false
        try {
            authorize(request)?.let { return reject(request, it) }
            val entry = CachedImage(image, weigh(image))
            return synchronized(this) {
                coroutineContext.ensureActive()
                if (closed || request.scope != scope) {
                    Outcome.Error(Failure.STALE)
                } else {
                    if (request.use == ImageUse.TILE) cache.put(request, entry)
                    published = true
                    Outcome.Ok(image)
                }
            }
        } finally {
            if (!published) discard(image)
        }
    }

    private suspend fun authorize(request: ThumbnailRequest): Outcome.Error? {
        if (access.scope() != request.scope) return Outcome.Error(Failure.STALE)
        val authorization = access.authorize(request.ref, request.scope)
        return when {
            authorization is Outcome.Error -> authorization
            access.scope() != request.scope -> Outcome.Error(Failure.STALE)
            else -> null
        }
    }

    @Synchronized
    private fun reject(
        request: ThumbnailRequest,
        error: Outcome.Error,
    ): Outcome.Error {
        if (request.scope == scope && error.reason in invalidAccess) cache.clear()
        return error
    }

    private companion object {
        val invalidAccess = setOf(Failure.DENIED, Failure.STALE, Failure.MISSING)
    }
}
