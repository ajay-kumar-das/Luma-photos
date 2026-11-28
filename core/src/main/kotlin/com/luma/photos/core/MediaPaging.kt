package com.luma.photos.core

/** Deterministic keyset ordering shared by adapters and contract tests. */
object MediaPaging {
    val order: Comparator<MediaSummary> = compareByDescending<MediaSummary> { it.capturedMs }
        .thenBy { it.ref.id.volume }.thenByDescending { it.ref.id.rowId }
    fun isAfter(item: MediaSummary, cursor: Cursor): Boolean {
        val id = item.ref.id
        return item.capturedMs < cursor.capturedMs ||
            (item.capturedMs == cursor.capturedMs &&
                (id.volume > cursor.id.volume ||
                    (id.volume == cursor.id.volume && id.rowId < cursor.id.rowId)))
    }
    fun validateLimit(limit: Int) { require(limit in 1..200) }
    fun pageOf(sorted: List<MediaSummary>, limit: Int, revision: Long): Page<MediaSummary> {
        validateLimit(limit)
        require(sorted.size <= limit + 1)
        val items = sorted.take(limit)
        val next = if (sorted.size > limit) items.last().let { Cursor(it.capturedMs, it.ref.id, revision) } else null
        return Page(items, next)
    }
}
