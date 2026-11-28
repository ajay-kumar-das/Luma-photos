package com.luma.photos.data

import android.content.ContentResolver
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Build
import android.provider.MediaStore
import com.luma.photos.core.*

/** Blocking adapter: callers must invoke on a bounded IO dispatcher.
 * Prototype queries one volume; catalog reconciliation owns multi-volume merging.
 */
class MediaStorePageSource(private val context: android.content.Context) {
    private val resolver: ContentResolver = context.contentResolver
    fun read(volume: String, beforeDate: Long?, beforeId: Long?, limit: Int, signal: CancellationSignal? = null): List<MediaSummary> {
        MediaPaging.validateLimit(limit)
        require((beforeDate == null) == (beforeId == null))
        val uri = MediaStore.Files.getContentUri(volume)
        val projection = arrayOf("_id", "media_type", "date_added", "date_modified", "_size", "width", "height", "duration") + if (Build.VERSION.SDK_INT >= 30) arrayOf("generation_modified") else emptyArray<String>()
        val version = if (Build.VERSION.SDK_INT >= 30) MediaStore.getVersion(context, volume) else MediaStore.getVersion(context)
        val selection = StringBuilder("media_type IN (1,3) AND is_pending = 0")
        val args = mutableListOf<String>()
        if (beforeDate != null && beforeId != null) {
            selection.append(" AND (date_added < ? OR (date_added = ? AND _id < ?))")
            args.addAll(listOf(beforeDate.toString(), beforeDate.toString(), beforeId.toString()))
        }
        val query = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection.toString())
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args.toTypedArray())
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf("date_added", "_id"))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_DESCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, limit + 1)
        }
        val rows = ArrayList<MediaSummary>(limit + 1)
        resolver.query(uri, projection, query, signal)?.use { c ->
            while (rows.size <= limit && c.moveToNext()) {
                rows.add(MediaSummary(
                    MediaRef(MediaId(volume,c.getLong(0)), Revision(version,if (Build.VERSION.SDK_INT >= 30) c.getLong(8) else null,c.getLong(3),c.getLong(4))),
                    if (c.getInt(1)==3) MediaKind.VIDEO else MediaKind.IMAGE,
                    c.getLong(2)*1000, c.getInt(5),c.getInt(6),c.getLong(7)
                ))
            }
        } ?: error("MediaStore returned no cursor")
        return rows
    }
}
