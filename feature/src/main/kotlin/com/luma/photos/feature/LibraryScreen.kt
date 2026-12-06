package com.luma.photos.feature

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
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
    val photo by viewModel.photo.collectAsStateWithLifecycle()
    photo?.let { ref ->
        photoViewer(ref, access, viewModel.previews, viewModel.photoInfo) { viewModel.selectPhoto(null) }
        return
    }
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
                key(state, zone) { timelineBrowser(viewModel, state, level, zone) }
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
private fun timelineBrowser(
    model: LibraryViewModel,
    access: LibraryAccess.Available,
    level: TimelineLevel,
    zone: ZoneId,
) {
    val nav = remember { TimelineNavigation(model) }
    val stop = nav.stop
    levelPicker(level) { nav.pick(it) }
    BackHandler(enabled = nav.history.isNotEmpty(), onBack = nav::back)
    val items = key(level) { remember { model.timeline(access, level, zone) }.collectAsLazyPagingItems() }
    val grid = key(level) { rememberLazyGridState() }
    var focus by remember { mutableStateOf(Offset.Zero) }
    var scale by remember { mutableStateOf(1f) }
    val resolve by rememberUpdatedState<(Offset) -> TimelineEntry?> { point ->
        val hit = grid.layoutInfo.visibleItemsInfo.minByOrNull { tile ->
            val dx = point.x - point.x.coerceIn(tile.offset.x.toFloat(), (tile.offset.x + tile.size.width).toFloat())
            val dy = point.y - point.y.coerceIn(tile.offset.y.toFloat(), (tile.offset.y + tile.size.height).toFloat())
            dx * dx + dy * dy
        }
        hit?.let { items.itemSnapshotList.getOrNull(it.index)?.takeIf { entry -> entry.stableKey == hit.key } }
    }
    Box(
        Modifier.fillMaxSize().timelinePinch(nav, { resolve(it) }) { point, factor ->
            focus = point
            scale = factor
        },
    ) {
        key(level) {
            timelineGrid(model, access, level, zone, grid, items, nav, Modifier.graphicsLayer {
                transformOrigin = TransformOrigin(focus.x / size.width.coerceAtLeast(1f), focus.y / size.height.coerceAtLeast(1f))
                scaleX = scale
                scaleY = scale
            }, stop)
        }
    }
}

@Composable
private fun timelineGrid(
    viewModel: LibraryViewModel,
    access: LibraryAccess.Available,
    level: TimelineLevel,
    zone: ZoneId,
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    nav: TimelineNavigation,
    modifier: Modifier,
    stop: Int,
) {
    rememberViewport(viewModel, grid, items, nav)
    prefetchTimeline(viewModel, grid, items, access.scope)

    when {
        items.loadState.refresh is LoadState.Loading && items.itemCount == 0 ->
            libraryStatus(R.string.library_loading, busy = true)
        items.loadState.refresh is LoadState.Error ->
            libraryStatus(R.string.library_failed, R.string.library_retry, items::retry)
        items.itemCount == 0 -> libraryStatus(R.string.library_empty)
        else ->
            LazyVerticalGrid(
                modifier = modifier,
                columns = if (level == TimelineLevel.ALL_PHOTOS) GridCells.Fixed(if (stop == LAST_STOP) 3 else 5) else GridCells.Adaptive(GROUP_CELL_DP.dp),
                state = grid,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(items.itemCount, key = items.itemKey { it.stableKey }) { index ->
                    items[index]?.let { entry -> timelineTile(entry, access.scope, level, zone, viewModel) { nav.drill(entry) } }
                }
                if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
                    item { Button(onClick = items::retry) { Text(stringResource(R.string.library_retry)) } }
                }
            }
    }
}

@Composable
private fun rememberViewport(
    viewModel: LibraryViewModel,
    grid: LazyGridState,
    items: LazyPagingItems<TimelineEntry>,
    nav: TimelineNavigation,
) {
    val restoreFraction = remember { viewModel.viewportFraction() }
    val latestItems by rememberUpdatedState(items)
    LaunchedEffect(grid, nav.ticket) {
        val ticket = nav.ticket
        val target = nav.target
        if (target != null) {
            val index = snapshotFlow { items.itemSnapshotList.indexOfFirst { it?.let(target::matches) == true } }.first { it >= 0 }
            grid.scrollToItem(index, -target.y)
        }
        val first = snapshotFlow { grid.layoutInfo.visibleItemsInfo.firstOrNull() }.filterNotNull().first()
        if (target == null && grid.firstVisibleItemIndex == 0 && grid.firstVisibleItemScrollOffset == 0 && restoreFraction > 0) {
            grid.scrollToItem(0, (restoreFraction * first.size.height).roundToInt())
        }
        snapshotFlow {
            val index = grid.firstVisibleItemIndex
            val height = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.size?.height ?: 0
            val entry = latestItems.itemSnapshotList.getOrNull(index)
            if (nav.ticket != ticket || grid.layoutInfo.visibleItemsInfo.none { it.index == index && it.key == entry?.stableKey } || height == 0 || entry == null) null else entry to grid.firstVisibleItemScrollOffset.toFloat() / height
        }.filterNotNull().collect { (entry, fraction) -> viewModel.rememberViewport(entry, fraction) }
    }
}

@Composable
private fun timelineTile(
    entry: TimelineEntry,
    scope: AccessScope,
    level: TimelineLevel,
    zone: ZoneId,
    viewModel: LibraryViewModel,
    drill: () -> Unit,
) {
    val item = entry.media.summary
    var side by remember { mutableIntStateOf(0) }
    val bitmap by key(item.ref, scope, side) {
        produceState<Bitmap?>(null) {
            if (side == 0) return@produceState
            val request = ThumbnailRequest(item.ref, ThumbnailSize(side, side), scope)
            val result = viewModel.previews.load(request)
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
    val open =
        if (entry.range != null) {
            Modifier.clickable(onClick = drill)
        } else if (item.kind == MediaKind.IMAGE) {
            Modifier.clickable { viewModel.selectPhoto(item.ref) }
        } else {
            Modifier
        }
    Column(open.testTag(entry.stableKey).semantics(mergeDescendants = true) { contentDescription = description }) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1f)
                .onSizeChanged { side = previewSide(it.width) }
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            bitmap?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
            if (item.kind == MediaKind.VIDEO) {
                Text(
                    stringResource(R.string.library_video_mark),
                    Modifier.align(Alignment.BottomEnd)
                        .background(MaterialTheme.colorScheme.surface).padding(horizontal = 4.dp),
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

private const val GROUP_CELL_DP = 140
