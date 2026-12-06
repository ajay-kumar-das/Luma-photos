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
import kotlinx.coroutines.flow.collectLatest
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
    fun hit(point: Offset): TimelineEntry? {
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
        return items.itemSnapshotList.getOrNull(tile.index)?.takeIf { it.stableKey == tile.key && point.y <= bottom }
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
                    snapshotFlow { page.items.itemSnapshotList.indexOfFirst { it?.let(target::matches) == true } }
                        .collectLatest { index ->
                            if (index >= 0 && nav.ticket == ticket) {
                                page.grid.scrollToItem(index, -target.y)
                                val entry = page.items.itemSnapshotList.getOrNull(index)
                                if (entry != null && target.matches(entry)) model.rememberViewport(entry, 0f)
                            }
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
        if (target != null) {
            page.grid.interactionSource.interactions
                .filterIsInstance<DragInteraction.Start>()
                .first()
            restoration.cancel()
        } else {
            restoration.join()
        }
        snapshotFlow(page::top).filterNotNull().collect { (entry, offset) ->
            if (nav.ticket == ticket) model.rememberViewport(entry, offset)
        }
    }
}
