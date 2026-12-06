package com.luma.photos.feature

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Offset
import androidx.paging.compose.LazyPagingItems
import com.luma.photos.core.AccessScope
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.ZoneId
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
        val restoration =
            launch {
                if (target != null) {
                    page.place(target, { nav.current(ticket) })?.let { model.rememberViewport(it, 0f) }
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
        val interrupt =
            launch {
                page.grid.interactionSource.interactions
                    .filterIsInstance<DragInteraction.Start>()
                    .first()
                restoration.cancel()
            }
        restoration.join()
        interrupt.cancel()
        if (!nav.current(ticket)) return@LaunchedEffect
        nav.releaseTarget()
        var placed = if (target == null) null else page.top()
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
    val match =
        snapshotFlow {
            val snapshot = items.itemSnapshotList
            val index = snapshot.indexOfFirst { it?.let(target::matches) == true }
            val state = items.loadState
            val terminal =
                state.refresh is androidx.paging.LoadState.Error ||
                    state.prepend.endOfPaginationReached &&
                    state.append.endOfPaginationReached
            if (index >= 0 || terminal) index to snapshot.getOrNull(index) else null
        }.filterNotNull().first()
    val (index, expected) = match
    if (index < 0 || !current()) return null
    grid.scrollToItem(index, -target.y)
    val tile = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index && it.key == expected?.stableKey }
    if (tile != null && current()) {
        val offset = (target.tileFraction * tile.size.height).roundToInt() - target.y
        grid.scrollToItem(index, offset)
    }
    val rendered = grid.layoutInfo.visibleItemsInfo.any { it.index == index && it.key == expected?.stableKey }
    return items.itemSnapshotList.getOrNull(index)?.takeIf { current() && rendered && it == expected }
}
