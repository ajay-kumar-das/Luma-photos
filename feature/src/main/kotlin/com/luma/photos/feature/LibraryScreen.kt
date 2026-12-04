package com.luma.photos.feature

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.luma.photos.core.AccessScope
import com.luma.photos.core.MediaKind
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailProvider
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun libraryScreen(
    viewModel: LibraryViewModel,
    requestPermissions: () -> Unit,
    openSettings: () -> Unit,
    zone: ZoneId,
    modifier: Modifier = Modifier,
) {
    val access by viewModel.access.collectAsStateWithLifecycle()
    val level by viewModel.level.collectAsStateWithLifecycle()
    Column(modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text(
            stringResource(R.string.library_title),
            Modifier.padding(vertical = 12.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
        when (val state = access) {
            LibraryAccess.Indexing -> libraryStatus(R.string.library_indexing, busy = true)
            LibraryAccess.Denied -> {
                libraryStatus(R.string.library_permission, R.string.library_allow, requestPermissions)
                Button(onClick = openSettings) { Text(stringResource(R.string.library_settings)) }
            }
            is LibraryAccess.Failed -> libraryStatus(R.string.library_failed, R.string.library_retry, viewModel::retry)
            is LibraryAccess.Available -> {
                if (state.grants.selected || state.grants.images != state.grants.videos) {
                    Button(onClick = requestPermissions) { Text(stringResource(R.string.library_manage)) }
                }
                levelPicker(level, viewModel::setLevel)
                key(state.scope.epoch, zone) { timelineGrid(viewModel, state, level, zone) }
            }
        }
    }
}

@Composable
internal fun levelPicker(
    level: TimelineLevel,
    select: (TimelineLevel) -> Unit,
) {
    Column {
        TimelineLevel.entries.chunked(2).forEach { levels ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                levels.forEach { candidate ->
                    FilterChip(selected = candidate == level, onClick = { select(candidate) }, label = {
                        Text(stringResource(candidate.label))
                    })
                }
            }
        }
    }
}

private val TimelineLevel.label: Int
    get() =
        when (this) {
            TimelineLevel.YEARS -> R.string.library_years
            TimelineLevel.MONTHS -> R.string.library_months
            TimelineLevel.DAYS -> R.string.library_days
            TimelineLevel.ALL_PHOTOS -> R.string.library_all
        }

@Composable
private fun timelineGrid(
    viewModel: LibraryViewModel,
    access: LibraryAccess.Available,
    level: TimelineLevel,
    zone: ZoneId,
) {
    val timeline = remember(level) { viewModel.timeline(access, level, zone) }
    val items = timeline.collectAsLazyPagingItems()
    val grid = key(level) { rememberLazyGridState() }
    rememberViewport(viewModel, grid, items, level)
    val gapPx = with(LocalDensity.current) { TIMELINE_TILE_SPACING.toPx() }
    val pinchStep: (Float, Offset) -> Boolean = { scale, focal ->
        val next = timelinePinchTarget(level, scale)
        if (next != null && items.loadState.refresh is LoadState.NotLoading) {
            closestFocalEntry(grid, items, focal, gapPx)?.let { entry ->
                viewModel.rememberViewport(entry, 0f, level)
                viewModel.setLevel(next)
            }
        }
        // A threshold crossing ends recognition even when the centroid misses loaded media.
        next != null
    }

    Box(Modifier.fillMaxSize().timelinePinch(pinchStep)) {
        when {
            items.loadState.refresh is LoadState.Loading && items.itemCount == 0 ->
                libraryStatus(R.string.library_loading, busy = true)
            items.loadState.refresh is LoadState.Error ->
                libraryStatus(R.string.library_failed, R.string.library_retry, items::retry)
            items.itemCount == 0 -> libraryStatus(R.string.library_empty)
            else ->
                loadedTimelineGrid(grid, items, level) { entry ->
                    timelineTile(entry, access.scope, level, zone, viewModel.previews)
                }
        }
    }
}

@Composable
private fun loadedTimelineGrid(
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    level: TimelineLevel,
    tile: @Composable (TimelineEntry) -> Unit,
) {
    LazyVerticalGrid(
        columns =
            GridCells.Adaptive(
                if (level == TimelineLevel.ALL_PHOTOS) PHOTO_CELL_DP.dp else GROUP_CELL_DP.dp,
            ),
        state = grid,
        horizontalArrangement = Arrangement.spacedBy(TIMELINE_TILE_SPACING),
        verticalArrangement = Arrangement.spacedBy(TIMELINE_TILE_SPACING),
    ) {
        items(items.itemCount, key = items.itemKey { it.stableKey }) { index ->
            items[index]?.let { tile(it) }
        }
        if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
            item { Button(onClick = items::retry) { Text(stringResource(R.string.library_retry)) } }
        }
    }
}

/** Only loaded tiles within one grid gap can become the new focal item. */
private fun closestFocalEntry(
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    focal: Offset,
    gapPx: Float,
): TimelineEntry? {
    val snapshot = items.itemSnapshotList
    var nearest: TimelineEntry? = null
    var nearestDistance = gapPx * gapPx
    for (item in grid.layoutInfo.visibleItemsInfo) {
        val entry = snapshot.getOrNull(item.index) ?: continue
        val distance = focalTileDistanceSquared(focal, item.offset, item.size)
        if (distance < nearestDistance) {
            nearest = entry
            nearestDistance = distance
        }
    }
    return nearest
}

/**
 * Track one pair until release. An extra contact or a lifted member ends recognition.
 * After interception, drain the remaining contacts before admitting another gesture.
 */
@Composable
private fun Modifier.timelinePinch(onStep: (Float, Offset) -> Boolean): Modifier {
    val latestStep by rememberUpdatedState(onStep)
    return pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var accumulated = 1f
            var paired = false
            var finished = false
            var intercepted = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.count { it.pressed }
                if (pressed > 2 || (paired && event.changes.any { !it.pressed })) finished = true
                if (!finished && pressed == 2) {
                    paired = true
                    accumulated *= event.calculateZoom()
                    if (abs(accumulated - 1f) >= PINCH_INTERCEPT) intercepted = true
                    if (intercepted) finished = latestStep(accumulated, event.calculateCentroid(useCurrent = true))
                }
                if (intercepted || finished) event.changes.forEach { it.consume() }
            } while (pressed > 0)
        }
    }
}

@Composable
private fun rememberViewport(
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
        snapshotFlow {
            val index = grid.firstVisibleItemIndex
            val height =
                grid.layoutInfo.visibleItemsInfo
                    .firstOrNull { it.index == index }
                    ?.size
                    ?.height ?: 0
            val entry = latestItems.itemSnapshotList.getOrNull(index)
            if (height == 0 || entry == null) null else entry to grid.firstVisibleItemScrollOffset.toFloat() / height
        }.filterNotNull().collect { (entry, fraction) -> viewModel.rememberViewport(entry, fraction, level) }
    }
}

@Composable
private fun timelineTile(
    entry: TimelineEntry,
    scope: AccessScope,
    level: TimelineLevel,
    zone: ZoneId,
    previews: ThumbnailProvider<Bitmap>,
) {
    val item = entry.media.summary
    val bitmap by key(item.ref, scope) {
        produceState<Bitmap?>(null) {
            val request = ThumbnailRequest(item.ref, ThumbnailSize(PREVIEW_DIMENSION, PREVIEW_DIMENSION), scope)
            val result = previews.load(request)
            value = (result as? Outcome.Ok)?.value
        }
    }
    val caption = remember(entry, level, zone) { formatDate(entry, level, zone) }
    val description =
        when {
            entry.range != null -> pluralStringResource(R.plurals.library_group, entry.count, caption, entry.count)
            item.kind == MediaKind.VIDEO -> stringResource(R.string.library_video, caption)
            else -> stringResource(R.string.library_photo, caption)
        }
    Column(Modifier.semantics(mergeDescendants = true) { contentDescription = description }) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceVariant)) {
            bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (item.kind == MediaKind.VIDEO) {
                Text(
                    stringResource(R.string.library_video_mark),
                    Modifier
                        .align(Alignment.BottomEnd)
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = 4.dp),
                )
            }
        }
        if (entry.range != null) Text(caption, style = MaterialTheme.typography.labelLarge)
    }
}

private fun formatDate(
    entry: TimelineEntry,
    level: TimelineLevel,
    zone: ZoneId,
): String {
    val formatter =
        when (level) {
            TimelineLevel.YEARS -> DateTimeFormatter.ofPattern("uuuu")
            TimelineLevel.MONTHS -> DateTimeFormatter.ofPattern("LLLL uuuu")
            else -> DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        }
    return formatter.withZone(zone).format(Instant.ofEpochMilli(entry.range?.startMs ?: entry.media.summary.capturedMs))
}

@Composable
private fun libraryStatus(
    message: Int,
    action: Int? = null,
    onAction: () -> Unit = {},
    busy: Boolean = false,
) {
    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busy) CircularProgressIndicator()
        Text(stringResource(message))
        if (action != null) Button(onClick = onAction) { Text(stringResource(action)) }
    }
}

private const val PINCH_INTERCEPT = 0.08f
private val TIMELINE_TILE_SPACING = 4.dp
private const val PHOTO_CELL_DP = 96
private const val GROUP_CELL_DP = 140
private const val PREVIEW_DIMENSION = 128
