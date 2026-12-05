package com.luma.photos.core

/** Image and video grants are independent, including when either kind is selected-only. */
data class CatalogAccess(val images: AccessKind, val videos: AccessKind) {
    val denied: Boolean get() = images == AccessKind.DENIED && videos == AccessKind.DENIED
    val selected: Boolean get() = images == AccessKind.SELECTED || videos == AccessKind.SELECTED

    fun forKind(kind: MediaKind): AccessKind =
        when (kind) {
            MediaKind.IMAGE -> images
            MediaKind.VIDEO -> videos
        }
}

data class CatalogItem(val summary: MediaSummary) {
    private val incarnation = requireNotNull(summary.ref.incarnation)

    init {
        require(incarnation.kind == summary.kind)
    }

    val position: TimelinePosition
        get() =
            TimelinePosition(
                summary.ref.id,
                summary.capturedMs,
                summary.ref.revision.providerEpoch,
                incarnation.added,
                incarnation.kind,
            )
}

/** Captured time survives deletion. Epoch and incarnation distinguish reused provider IDs. */
data class TimelinePosition(
    val id: MediaId,
    val capturedMs: Long,
    val providerEpoch: String,
    val incarnation: Long,
    val kind: MediaKind? = null,
)

data class TimelineAnchorResolution(val requested: TimelinePosition, val resolved: TimelinePosition)

data class TimelineEntry(
    val media: CatalogItem,
    val range: TimelineRange? = null,
    val count: Int = 1,
    val anchorResolution: TimelineAnchorResolution? = null,
) {
    val stableKey: String
        get() =
            range?.startMs?.toString() ?: media.position.let {
                "${it.id.volume}:${it.id.rowId}:${it.providerEpoch}:${it.incarnation}:${it.kind}"
            }
}

data class ProviderSnapshot(val version: String, val generation: Long?)

sealed interface SyncPlan {
    data object Snapshot : SyncPlan

    data object Selection : SyncPlan

    data object Unchanged : SyncPlan

    data class Delta(val after: Long, val through: Long) : SyncPlan

    companion object {
        fun choose(
            access: AccessKind,
            previous: ProviderSnapshot?,
            current: ProviderSnapshot,
        ): SyncPlan? {
            val before = previous?.takeIf { it.version == current.version }?.generation
            val after = current.generation
            return when {
                access == AccessKind.DENIED -> null
                access == AccessKind.SELECTED -> Selection
                before != null && before == after -> Unchanged
                before != null && after != null && after > before -> Delta(before, after)
                else -> Snapshot
            }
        }
    }
}

/** Earlier timeline entry wins an equal-distance fallback. Unsigned subtraction handles Long endpoints. */
fun nearestTimelinePosition(
    capturedMs: Long,
    newer: TimelinePosition?,
    older: TimelinePosition?,
): TimelinePosition? =
    when {
        older == null -> newer
        newer == null -> older
        newer.capturedMs.toULong() - capturedMs.toULong() <= capturedMs.toULong() - older.capturedMs.toULong() -> newer
        else -> older
    }
