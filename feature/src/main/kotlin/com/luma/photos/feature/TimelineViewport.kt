package com.luma.photos.feature

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
internal fun rememberViewport(
    viewModel: LibraryViewModel,
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    level: TimelineLevel,
) {
    val restoreFraction = remember(grid) { viewModel.viewportFraction() }
    val latestItems by rememberUpdatedState(items)
    LaunchedEffect(grid) {
        val first = snapshotFlow { grid.layoutInfo.visibleItemsInfo.firstOrNull() }.filterNotNull().first()
        if (grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0 && restoreFraction > 0) {
            grid.scrollToItem(0, (restoreFraction * first.size.height).roundToInt())
        }
        // Prepending newer buckets can put a neighbor before the focal tile, especially in
        // a short Years grid. Keep the focus while its tile remains visible.
        var restoring by mutableStateOf(viewModel.viewportPosition())
        launch {
            snapshotFlow { grid.isScrollInProgress }.first { it }
            restoring = null
        }
        snapshotFlow { visibleViewport(grid, latestItems, restoring) }
            .filterNotNull()
            .collect { (entry, fraction) ->
                viewModel.rememberViewport(entry, fraction, level)
                if (restoring != null) restoring = viewModel.viewportPosition()
            }
    }
}

private fun visibleViewport(
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    restoring: TimelinePosition?,
): Pair<TimelineEntry, Float>? {
    val visible = grid.layoutInfo.visibleItemsInfo
    val snapshot = items.itemSnapshotList
    val focal =
        restoring?.let { target ->
            visible.firstOrNull { tile ->
                val entry = snapshot.getOrNull(tile.index).forRenderedKey(tile.key)
                val range = entry?.range
                entry?.anchorResolution?.requested == target ||
                    entry?.media?.position == target ||
                    (range != null && target.capturedMs in range.startMs until range.endExclusiveMs)
            }
        }
    val tile =
        focal ?: visible.firstOrNull { it.index == grid.firstVisibleItemIndex }?.takeIf {
            restoring == null ||
                items.loadState.let { states ->
                    states.refresh is LoadState.NotLoading &&
                        states.prepend is LoadState.NotLoading &&
                        states.append !is LoadState.Loading &&
                        visible.all { info ->
                            snapshot.getOrNull(info.index)?.stableKey == info.key
                        }
                }
        }
    if (tile == null || tile.size.height == 0) return null
    val fraction = (-tile.offset.y).coerceAtLeast(0).toFloat() / tile.size.height
    return snapshot.getOrNull(tile.index).forRenderedKey(tile.key)?.let { it to fraction }
}

internal fun TimelineEntry?.forRenderedKey(key: Any): TimelineEntry? = this?.takeIf { it.stableKey == key }
