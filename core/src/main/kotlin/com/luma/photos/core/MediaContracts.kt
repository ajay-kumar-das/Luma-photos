package com.luma.photos.core

data class MediaId(val volume: String, val rowId: Long) {
    init {
        require(volume.isNotBlank())
        require(rowId > 0)
    }
}

data class Revision(val providerEpoch: String, val generation: Long?, val modifiedSeconds: Long, val bytes: Long) {
    init {
        require(providerEpoch.isNotBlank())
        require(bytes >= 0)
        require(generation == null || generation >= 0)
    }
}

data class MediaRef(val id: MediaId, val revision: Revision, val incarnation: MediaIncarnation? = null)

data class MediaIncarnation(val kind: MediaKind, val added: Long)

enum class MediaKind { IMAGE, VIDEO }

enum class AccessKind { FULL, SELECTED, DENIED }

data class AccessScope(val epoch: Long, val kind: AccessKind) {
    init {
        require(epoch >= 0)
    }
}

data class MediaSummary(val ref: MediaRef, val capturedMs: Long, val kind: MediaKind)

data class MediaFilter(val kind: MediaKind? = null, val fromMs: Long? = null, val untilMs: Long? = null) {
    init {
        require(fromMs == null || untilMs == null || fromMs < untilMs)
    }
}

data class PageAnchor(
    val capturedMs: Long,
    val id: MediaId,
    val filter: MediaFilter,
    val scope: AccessScope,
    val catalogRevision: Long,
)

enum class Failure { DENIED, MISSING, STALE, RETRYABLE, UNSUPPORTED, CORRUPT, NO_SPACE }

sealed interface Outcome<out T> {
    data class Ok<T>(val value: T) : Outcome<T>

    data class Error(val reason: Failure) : Outcome<Nothing>
}

interface MediaAccessPolicy {
    suspend fun scope(): AccessScope

    suspend fun authorize(
        ref: MediaRef,
        scope: AccessScope,
    ): Outcome<Unit>
}

interface MediaSynchronizer {
    suspend fun reconcile(scope: AccessScope): Outcome<Unit>
}

object MediaOrdering {
    val comparator: Comparator<MediaSummary> =
        compareByDescending<MediaSummary> { it.capturedMs }
            .thenBy { it.ref.id.volume }.thenByDescending { it.ref.id.rowId }

    fun validate(
        anchor: PageAnchor,
        filter: MediaFilter,
        scope: AccessScope,
        revision: Long,
    ): Outcome<Unit> =
        when {
            scope.kind == AccessKind.DENIED -> Outcome.Error(Failure.DENIED)
            anchor.filter != filter || anchor.scope != scope || anchor.catalogRevision != revision ->
                Outcome.Error(Failure.STALE)
            else -> Outcome.Ok(Unit)
        }
}
