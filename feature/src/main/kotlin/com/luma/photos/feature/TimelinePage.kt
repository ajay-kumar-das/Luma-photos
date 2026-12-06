package com.luma.photos.feature

import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.luma.photos.core.AccessScope
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class TimelinePage(
    val grid: LazyGridState,
    val items: LazyPagingItems<TimelineEntry>,
    val level: TimelineLevel,
    val zone: ZoneId,
    val scope: AccessScope,
) {
    fun hit(
        point: Offset,
        saved: com.luma.photos.core.TimelinePosition?,
    ): TimelineTarget? {
        val tile =
            grid.layoutInfo.visibleItemsInfo.minByOrNull {
                val x = it.offset.x.toFloat()
                val y = it.offset.y.toFloat()
                val dx = point.x - point.x.coerceIn(x, x + it.size.width)
                val dy = point.y - point.y.coerceIn(y, y + it.size.height)
                dx * dx + dy * dy
            } ?: return null
        // Permit the small inter-tile gutter, but never target a distant tile from empty space.
        val bottom = grid.layoutInfo.visibleItemsInfo.maxOf { it.offset.y + it.size.height }
        val entryAtIndex = items.itemSnapshotList.getOrNull(tile.index)
        return entryAtIndex?.takeIf { it.stableKey == tile.key && point.y <= bottom }?.let { entry ->
            val position = saved?.takeIf { TimelineTarget(it, 0).matches(entry) } ?: entry.media.position
            val fraction = ((point.y - tile.offset.y) / tile.size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
            TimelineTarget(position, point.y.roundToInt(), fraction)
        }
    }

    fun top(): Pair<TimelineEntry, Float>? {
        val index = grid.firstVisibleItemIndex
        val tile = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
        return items.itemSnapshotList
            .getOrNull(index)
            ?.takeIf { it.stableKey == tile.key && tile.size.height > 0 }
            ?.let { it to grid.firstVisibleItemScrollOffset.toFloat() / tile.size.height }
    }
}

@Composable
internal fun rememberViewport(
    model: LibraryViewModel,
    page: TimelinePage,
    nav: TimelineNavigation,
) {
    LaunchedEffect(page, nav.ticket) {
        val ticket = nav.ticket
        val target = nav.target
        val fraction = model.viewportFraction
        var committed = false
        val restoration =
            launch {
                if (target != null) {
                    page.place(target) { nav.current(ticket) }?.let {
                        model.rememberViewport(it, 0f)
                        committed = true
                    }
                } else {
                    val tile =
                        snapshotFlow {
                            page.grid.layoutInfo.visibleItemsInfo
                                .firstOrNull()
                        }.filterNotNull().first()
                    if (fraction > 0 && page.grid.firstVisibleItemIndex == 0) {
                        page.grid.scrollToItem(0, (fraction * tile.size.height).roundToInt())
                    }
                }
            }
        restoration.join()
        if (!nav.current(ticket)) return@LaunchedEffect
        nav.releaseTarget()
        var placed = if (committed) page.top() else null
        snapshotFlow(page::top).filterNotNull().collect { (entry, offset) ->
            if (nav.current(ticket) && (entry to offset) != placed) {
                placed = null
                model.rememberViewport(entry, offset)
            }
        }
    }
}

private suspend fun TimelinePage.place(
    target: TimelineTarget,
    current: () -> Boolean,
): TimelineEntry? {
    // Empty and failed destinations have no grid layout on which to acquire a scroll mutation.
    snapshotFlow { destination(target) != null || grid.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
    var index = destination(target)
    if (index == null) {
        // Waiting participates in Compose scroll arbitration. A later drag, keyboard or
        // semantics scroll cancels this child job before the delayed target can publish.
        // Leave the mutation before using scrollToItem, which owns its own mutation.
        grid.scroll { index = snapshotFlow { destination(target) }.filterNotNull().first() }
    }
    val start = index ?: -1
    var accepted: TimelineEntry? = null
    if (start >= 0 && current()) {
        grid.scrollToItem(start, -target.y)
        var remaining = MAX_PLACEMENT_PASSES
        while (accepted == null && remaining > 0 && current()) {
            remaining--
            val tile = renderedTarget(target) ?: break
            val offset = (target.tileFraction * tile.size.height).roundToInt() - target.y
            grid.scrollToItem(tile.index, offset)
            val placed = renderedTarget(target)
            if (placed != null && accepts(placed, target) && current()) {
                accepted = items.itemSnapshotList.getOrNull(placed.index)
            }
        }
    }
    return accepted
}

private fun TimelinePage.destination(target: TimelineTarget): Int? {
    val index = items.itemSnapshotList.indexOfFirst { it?.let(target::matches) == true }
    val state = items.loadState
    val exhausted = state.prepend.endOfPaginationReached && state.append.endOfPaginationReached
    val terminal = state.refresh is LoadState.Error || exhausted
    return index.takeIf { it >= 0 || terminal }
}

private fun TimelinePage.renderedTarget(target: TimelineTarget): LazyGridItemInfo? =
    grid.layoutInfo.visibleItemsInfo.firstOrNull { tile ->
        val entry = items.itemSnapshotList.getOrNull(tile.index)
        entry != null && entry.stableKey == tile.key && target.matches(entry)
    }

private fun TimelinePage.accepts(
    tile: LazyGridItemInfo,
    target: TimelineTarget,
): Boolean {
    val height = tile.size.height
    val error = tile.offset.y + target.tileFraction * height - target.y
    val atStart = !grid.canScrollBackward && items.loadState.prepend.endOfPaginationReached
    val atEnd = !grid.canScrollForward && items.loadState.append.endOfPaginationReached
    return focalPlacementAccepted(height, error, atStart, atEnd)
}

private const val MAX_PLACEMENT_PASSES = 2

internal fun focalPlacementAccepted(
    rowHeight: Int,
    errorPx: Float,
    atStart: Boolean,
    atEnd: Boolean,
): Boolean = rowHeight > 0 && (abs(errorPx) <= rowHeight || errorPx < 0 && atStart || errorPx > 0 && atEnd)
