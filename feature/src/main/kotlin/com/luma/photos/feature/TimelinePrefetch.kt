package com.luma.photos.feature

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.LazyPagingItems
import com.luma.photos.core.AccessScope
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import com.luma.photos.core.TimelineEntry
import kotlinx.coroutines.flow.collectLatest

// The native decoder admits square previews up to 512 x 512 pixels.
internal fun previewSide(width: Int): Int = width.coerceIn(0, MAX_SIDE)

@Composable
internal fun prefetchTimeline(
    model: LibraryViewModel,
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    scope: AccessScope,
) {
    val enabled by model.prefetchEnabled.collectAsStateWithLifecycle()
    LaunchedEffect(enabled, grid, items, scope) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow {
            val visible = grid.layoutInfo.visibleItemsInfo
            val forward = grid.lastScrolledForward
            val edge = if (forward) visible.lastOrNull() else visible.firstOrNull()
            if (!grid.isScrollInProgress || edge == null) return@snapshotFlow emptyList()
            val side = previewSide(edge.size.width)
            if (side == 0) return@snapshotFlow emptyList()
            val snapshot = items.itemSnapshotList
            if (snapshot.getOrNull(edge.index)?.stableKey != edge.key) return@snapshotFlow emptyList()
            prefetchIndices(edge.index, forward, snapshot.size).mapNotNull { index ->
                val entry = snapshot.getOrNull(index) ?: return@mapNotNull null
                ThumbnailRequest(entry.media.summary.ref, ThumbnailSize(side, side), scope)
            }
        }.collectLatest { requests -> requests.forEach { model.previews.prefetch(it) } }
    }
}

internal fun prefetchIndices(
    edge: Int,
    forward: Boolean,
    count: Int,
): IntProgression =
    if (forward) {
        (edge + 1)..minOf(edge + LOOKAHEAD, count - 1)
    } else {
        (edge - 1) downTo maxOf(edge - LOOKAHEAD, 0)
    }

private const val MAX_SIDE = 512
private const val LOOKAHEAD = 2
