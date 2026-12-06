package com.luma.photos.data

import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.room.withTransaction
import com.luma.photos.core.TimelineAnchorResolution
import com.luma.photos.core.TimelineBuckets
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import com.luma.photos.core.TimelineRange
import com.luma.photos.core.nearestTimelinePosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference

class TimelineRepository(
    private val database: CatalogDatabase,
) {
    private val dao = database.timeline()

    fun timeline(
        view: CatalogView,
        level: TimelineLevel,
        zone: ZoneId,
        anchor: () -> TimelinePosition?,
        isCurrent: () -> Boolean,
    ): Flow<PagingData<TimelineEntry>> =
        channelFlow {
            val query = TimelineQuery(view)
            val active = AtomicReference<CatalogPagingSource?>()
            val ready = CompletableDeferred<Unit>()
            launch {
                database.invalidationTracker.createFlow("media").collect {
                    if (!ready.complete(Unit)) active.get()?.invalidate()
                }
            }
            ready.await()
            Pager(PagingConfig(PAGE_SIZE, PREFETCH, false, INITIAL_LOAD, MAX_RETAINED), anchor()) {
                CatalogPagingSource(database, query, level, zone, isCurrent, anchor).also(active::set)
            }.flow.collect { send(it) }
        }.buffer(Channel.CONFLATED)

    suspend fun dateBounds(
        view: CatalogView,
        zone: ZoneId,
    ): com.luma.photos.core.ScrubDates? =
        database.withTransaction {
            val query = TimelineQuery(view)

            fun first(direction: Direction) = query.page(direction, null, true, 1)
            val oldest = dao.rows(first(Direction.NEWER)).firstOrNull() ?: return@withTransaction null
            val newest = dao.rows(first(Direction.OLDER)).first()
            com.luma.photos.core.ScrubDates
                .from(oldest.capturedMs, newest.capturedMs, zone)
        }

    suspend fun dateAnchor(
        view: CatalogView,
        day: java.time.LocalDate,
        zone: ZoneId,
    ): TimelinePosition? =
        database.withTransaction {
            val query = TimelineQuery(view)
            val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
            val next =
                dao
                    .rows(query.edge(start, Direction.NEWER, true))
                    .firstOrNull()
                    ?.item()
                    ?.position
            if (next != null &&
                java.time.Instant
                    .ofEpochMilli(next.capturedMs)
                    .atZone(zone)
                    .toLocalDate() == day
            ) {
                next
            } else {
                val prior =
                    dao
                        .rows(query.edge(start, Direction.OLDER, false))
                        .firstOrNull()
                        ?.item()
                        ?.position
                nearestTimelinePosition(start, next, prior)
            }
        }

    suspend fun count(
        view: CatalogView,
        range: TimelineRange,
    ): Int = dao.count(TimelineQuery(view).range(range, true))

    private companion object {
        const val PAGE_SIZE = 60
        const val PREFETCH = 30
        const val INITIAL_LOAD = 120
        const val MAX_RETAINED = 300
    }
}

internal class CatalogPagingSource(
    private val database: CatalogDatabase,
    private val query: TimelineQuery,
    private val level: TimelineLevel,
    private val zone: ZoneId,
    private val isCurrent: () -> Boolean = { true },
    private val viewportAnchor: () -> TimelinePosition? = { null },
) : PagingSource<TimelinePosition, TimelineEntry>() {
    private val dao = database.timeline()

    override fun getRefreshKey(state: PagingState<TimelinePosition, TimelineEntry>): TimelinePosition? =
        viewportAnchor() ?: state.anchorPosition?.let { state.closestItemToPosition(it)?.media?.position }

    override suspend fun load(params: LoadParams<TimelinePosition>): LoadResult<TimelinePosition, TimelineEntry> =
        try {
            requireCurrent()
            val direction = if (params is LoadParams.Prepend) Direction.NEWER else Direction.OLDER
            val refresh = params is LoadParams.Refresh
            val items =
                database.withTransaction {
                    val key = params.key?.let { if (refresh) resolveAnchor(it) else it }
                    if (level == TimelineLevel.ALL_PHOTOS) {
                        dao
                            .rows(query.page(direction, key?.let(::TimelineBound), refresh, params.loadSize))
                            .mapIndexed { index, row ->
                                val resolution =
                                    if (index == 0 && refresh && key != null) {
                                        params.key?.let { TimelineAnchorResolution(it, key) }
                                    } else {
                                        null
                                    }
                                TimelineEntry(row.item(), anchorResolution = resolution)
                            }
                    } else {
                        groups(key, direction, refresh, params.loadSize, params.key.takeIf { refresh })
                    }
                }
            requireCurrent()
            if (invalid) LoadResult.Invalid() else page(items, direction, refresh, params)
        } catch (failure: android.database.SQLException) {
            LoadResult.Error(failure)
        }

    private fun requireCurrent() {
        if (!isCurrent()) throw CancellationException("Catalog access changed")
    }

    private suspend fun resolveAnchor(anchor: TimelinePosition): TimelinePosition? =
        dao
            .rows(query.exact(anchor))
            .firstOrNull()
            ?.item()
            ?.position ?: nearestTimelinePosition(
            anchor.capturedMs,
            dao
                .rows(query.edge(anchor.capturedMs, Direction.NEWER, false))
                .firstOrNull()
                ?.item()
                ?.position,
            dao
                .rows(query.edge(anchor.capturedMs, Direction.OLDER, true))
                .firstOrNull()
                ?.item()
                ?.position,
        )

    private fun page(
        items: List<TimelineEntry>,
        direction: Direction,
        refresh: Boolean,
        params: LoadParams<TimelinePosition>,
    ): LoadResult.Page<TimelinePosition, TimelineEntry> {
        val ordered = if (direction == Direction.NEWER) items.asReversed() else items
        val full = items.size == params.loadSize
        val hasNewer = if (refresh) params.key != null else direction == Direction.OLDER || full
        val hasOlder = direction == Direction.NEWER || full
        return LoadResult.Page(
            ordered,
            ordered
                .firstOrNull()
                ?.media
                ?.position
                ?.takeIf { hasNewer },
            ordered
                .lastOrNull()
                ?.media
                ?.position
                ?.takeIf { hasOlder },
        )
    }

    private suspend fun groups(
        key: TimelinePosition?,
        direction: Direction,
        refresh: Boolean,
        limit: Int,
        requested: TimelinePosition?,
    ): List<TimelineEntry> {
        var range = key?.let { TimelineBuckets.range(it.capturedMs, level, zone) }
        return buildList {
            repeat(limit) { index ->
                val previous = range
                val current =
                    if (index == 0 && refresh && previous != null) {
                        previous
                    } else {
                        nextRange(previous, direction)
                    }
                if (current == null) return@buildList
                val row = dao.rows(query.range(current, false)).firstOrNull()
                if (row == null) return@buildList
                val count = dao.count(query.range(current, true))
                val resolution =
                    if (index == 0 && requested != null && key != null) {
                        TimelineAnchorResolution(requested, key)
                    } else {
                        null
                    }
                add(TimelineEntry(row.item(), current, count, resolution))
                range = current
            }
        }
    }

    private suspend fun nextRange(
        previous: TimelineRange?,
        direction: Direction,
    ): TimelineRange? {
        val next =
            when {
                previous == null -> query.page(direction, null, false, 1)
                direction == Direction.NEWER -> query.edge(previous.endExclusiveMs, direction, true)
                else -> query.edge(previous.startMs, direction, false)
            }
        return dao.rows(next).firstOrNull()?.let { TimelineBuckets.range(it.capturedMs, level, zone) }
    }
}
