package com.luma.photos.data

import androidx.room.Dao
import androidx.room.RawQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteQuery
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.TimelinePosition
import com.luma.photos.core.TimelineRange

/** A session receives this view only after a successful check of its mounted volumes and grants. */
data class CatalogView(
    val access: CatalogAccess,
    val volumes: Set<String>,
    val selection: String,
    val versions: Map<String, String> = emptyMap(),
)

@Dao
internal interface TimelineDao {
    @RawQuery
    suspend fun rows(query: SupportSQLiteQuery): List<MediaRow>

    @RawQuery
    suspend fun count(query: SupportSQLiteQuery): Int
}

internal data class TimelineBound(val ms: Long, val volume: String, val id: Long) {
    constructor(position: TimelinePosition) : this(position.capturedMs, position.id.volume, position.id.rowId)
}

internal enum class Direction { NEWER, OLDER }

/** SQL expressions are fixed. Only values, including volume names, are passed as bind arguments. */
internal class TimelineQuery(view: CatalogView) {
    private val predicates = mutableListOf<String>()
    private val accessArgs = mutableListOf<Any>()

    init {
        if (view.volumes.isEmpty() || view.access.denied) {
            predicates += "0"
        } else {
            predicates += "hidden = 0"
            predicates += "volume IN (${view.volumes.joinToString { "?" }})"
            accessArgs.addAll(view.volumes)
            val scopes = listOf(view.access.images to IMAGE_KIND, view.access.videos to VIDEO_KIND)
            predicates +=
                scopes.filter { it.first != AccessKind.DENIED }.joinToString(" OR ", "(", ")") { (access, kind) ->
                    if (access == AccessKind.FULL) {
                        "kind = $kind"
                    } else {
                        accessArgs += view.selection
                        "(kind = $kind AND selection = ?)"
                    }
                }
        }
    }

    fun page(
        direction: Direction,
        bound: TimelineBound?,
        inclusive: Boolean,
        limit: Int,
    ): SupportSQLiteQuery {
        if (bound == null) return query(order = direction, limit = limit)
        val older = direction == Direction.OLDER
        val byTime = if (older) "<" else ">"
        val byVolume = if (older) ">" else "<"
        val byId = if (inclusive) "$byTime=" else byTime
        val timeRange = if (older) "<=" else ">="
        return query(
            "capturedMs $timeRange ? AND (capturedMs $byTime ? OR (capturedMs = ? AND " +
                "(volume $byVolume ? OR (volume = ? AND rowId $byId ?))))",
            listOf(bound.ms, bound.ms, bound.ms, bound.volume, bound.volume, bound.id),
            direction,
            limit,
        )
    }

    fun range(
        range: TimelineRange,
        count: Boolean,
    ): SupportSQLiteQuery =
        query(
            "capturedMs >= ? AND capturedMs < ?",
            listOf(range.startMs, range.endExclusiveMs),
            limit = if (count) null else 1,
            target = if (count) QueryTarget.COUNT else QueryTarget.ROWS,
        )

    fun edge(
        ms: Long,
        direction: Direction,
        inclusive: Boolean,
    ): SupportSQLiteQuery {
        val op = if (direction == Direction.NEWER) ">" else "<"
        val equality = if (inclusive) "=" else ""
        return query("capturedMs $op$equality ?", listOf(ms), direction, 1)
    }

    fun exact(position: TimelinePosition): SupportSQLiteQuery =
        query(
            "volume = ? AND rowId = ? AND providerEpoch = ? AND incarnation = ? AND kind = ?",
            with(position) {
                listOf(id.volume, id.rowId, providerEpoch, incarnation, kind?.code ?: -1)
            },
            limit = 1,
            target = QueryTarget.IDENTITY,
        )

    private enum class QueryTarget { COUNT, ROWS, IDENTITY }

    private fun query(
        extra: String? = null,
        args: List<Any> = emptyList(),
        order: Direction = Direction.OLDER,
        limit: Int? = null,
        target: QueryTarget = QueryTarget.ROWS,
    ): SupportSQLiteQuery {
        val where = (predicates + listOfNotNull(extra)).joinToString(" AND ")
        val selection = if (target == QueryTarget.COUNT) "COUNT(*)" else "*"
        val sorting =
            when (order) {
                Direction.OLDER -> "capturedMs DESC, volume ASC, rowId DESC"
                Direction.NEWER -> "capturedMs ASC, volume DESC, rowId ASC"
            }
        val trailing = if (target == QueryTarget.COUNT) "" else " ORDER BY $sorting LIMIT ${requireNotNull(limit)}"
        val index = if (target == QueryTarget.IDENTITY) "" else " INDEXED BY index_media_capturedMs_volume_rowId"
        return SimpleSQLiteQuery(
            "SELECT $selection FROM media$index WHERE $where$trailing",
            (accessArgs + args).toTypedArray(),
        )
    }
}
