package com.luma.photos.data

import androidx.sqlite.db.SimpleSQLiteQuery
import com.luma.photos.core.AccessKind
import com.luma.photos.core.TimelinePosition

/** One B-tree seek per permitted (mounted volume, media kind); the outer sort sees at most one row per seek. */
internal suspend fun TimelineDao.dateEdge(
    view: CatalogView,
    direction: Direction,
    startMs: Long? = null,
): TimelinePosition? {
    val arms = mutableListOf<String>()
    val args = mutableListOf<Any>()
    val order = if (direction == Direction.NEWER) "ASC" else "DESC"
    for (volume in view.volumes) {
        for ((kind, grant) in listOf(IMAGE_KIND to view.access.images, VIDEO_KIND to view.access.videos)) {
            if (grant == AccessKind.DENIED) continue
            val selected = grant == AccessKind.SELECTED
            val index = if (selected) "media_date_selected" else "media_date_full"
            val where = StringBuilder("volume = ? AND kind = ? AND hidden = 0")
            args.add(volume)
            args.add(kind)
            if (selected) {
                where.append(" AND selection = ?")
                args.add(view.selection)
            }
            if (startMs != null) {
                where.append(if (direction == Direction.NEWER) " AND capturedMs >= ?" else " AND capturedMs < ?")
                args.add(startMs)
            }
            val candidate = "SELECT * FROM media INDEXED BY $index WHERE $where"
            arms.add("SELECT * FROM ($candidate ORDER BY capturedMs $order, rowId $order LIMIT 1)")
        }
    }
    if (arms.isEmpty()) return null
    val volumeOrder = if (direction == Direction.NEWER) "DESC" else "ASC"
    val sorting = " ORDER BY capturedMs $order, volume $volumeOrder, rowId $order LIMIT 1"
    val sql = arms.joinToString(" UNION ALL ", postfix = sorting)
    return rows(SimpleSQLiteQuery(sql, args.toTypedArray())).firstOrNull()?.item()?.position
}
