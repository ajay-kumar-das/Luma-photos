package com.luma.photos.feature

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import com.luma.photos.core.MediaKind
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import com.luma.photos.core.TimelineEntry
import com.luma.photos.core.TimelineLevel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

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
    LaunchedEffect(access) {
        if (access == LibraryAccess.Denied || access is LibraryAccess.Failed) viewModel.browser = null
    }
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
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    val nav =
        remember {
            model.browser?.takeIf { it.access == access && it.zone == zone }
                ?: TimelineNavigation(model, access, zone).also { model.browser = it }
        }
    BackHandler(enabled = nav.history.isNotEmpty(), onBack = nav::back)
    val items = key(level) { remember { model.timeline(access, level, zone) }.collectAsLazyPagingItems() }
    timelineControls(model, nav, level, items)
    val grid = key(level) { rememberLazyGridState() }
    var focus by remember { mutableStateOf(Offset.Zero) }
    var scale by remember { mutableStateOf(1f) }
    val page = TimelinePage(grid, items, level, zone, access.scope)
    var motion by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        val systemScale = coroutineContext[MotionDurationScale]
        androidx.compose.runtime
            .snapshotFlow { systemScale?.scaleFactor != 0f }
            .collect { motion = it }
    }
    val densityLabel = stringResource(if (nav.stop == LAST_STOP) R.string.library_dense else R.string.library_wide)
    val densityAction =
        Modifier.semantics {
            if (level == TimelineLevel.ALL_PHOTOS) {
                customActions = listOf(CustomAccessibilityAction(densityLabel, nav::density))
            }
        }
    val resolve by rememberUpdatedState<(Offset) -> TimelineTarget?> { page.hit(it, model.viewportPosition) }
    val surface = Modifier.fillMaxSize().testTag("timeline-surface").then(densityAction)
    Box(
        surface.timelinePinch(nav, { resolve(it) }) { point, factor ->
            focus = point
            scale = if (motion) factor else 1f
        },
    ) {
        key(level) {
            timelineGrid(
                model,
                page,
                nav,
                Modifier.graphicsLayer {
                    transformOrigin =
                        TransformOrigin(
                            focus.x / size.width.coerceAtLeast(1f),
                            focus.y / size.height.coerceAtLeast(1f),
                        )
                    scaleX = scale
                    scaleY = scale
                },
            )
        }
    }
}

@Composable
private fun timelineGrid(
    viewModel: LibraryViewModel,
    page: TimelinePage,
    nav: TimelineNavigation,
    modifier: Modifier,
) {
    val (grid, items, level) = page
    rememberViewport(viewModel, page, nav)
    prefetchTimeline(viewModel, grid, items, page.scope)

    when {
        items.loadState.refresh is LoadState.Loading && items.itemCount == 0 ->
            libraryStatus(R.string.library_loading, busy = true)
        items.loadState.refresh is LoadState.Error ->
            libraryStatus(R.string.library_failed, R.string.library_retry, items::retry)
        items.itemCount == 0 -> libraryStatus(R.string.library_empty)
        else ->
            LazyVerticalGrid(
                modifier = modifier,
                columns =
                    if (level == TimelineLevel.ALL_PHOTOS) {
                        GridCells.Fixed(if (nav.stop == LAST_STOP) WIDE_COLUMNS else DENSE_COLUMNS)
                    } else {
                        GridCells.Adaptive(GROUP_CELL_DP.dp)
                    },
                state = grid,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val snapshot = items.itemSnapshotList
                // A layout may still ask for keys from its previous interval after Paging drops a page.
                items(snapshot.size, key = { index -> snapshot[index]?.stableKey ?: index }) { index ->
                    if (items.itemSnapshotList.getOrNull(index)?.stableKey == snapshot[index]?.stableKey) {
                        items[index]?.let { entry ->
                            timelineTile(entry, page, viewModel) { nav.drill(entry, page.top()) }
                        }
                    }
                }
                if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
                    item { Button(onClick = items::retry) { Text(stringResource(R.string.library_retry)) } }
                }
            }
    }
}

@Composable
private fun timelineTile(
    entry: TimelineEntry,
    page: TimelinePage,
    viewModel: LibraryViewModel,
    drill: () -> Unit,
) {
    val scope = page.scope
    val item = entry.media.summary
    var side by remember { mutableIntStateOf(0) }
    val preview by key(item.ref, scope, side) {
        produceState<Outcome<Bitmap>?>(null) {
            if (side == 0) return@produceState
            val request = ThumbnailRequest(item.ref, ThumbnailSize(side, side), scope)
            value = viewModel.previews.load(request)
        }
    }
    val caption = remember(entry, page.level, page.zone) { formatDate(entry, page.level, page.zone) }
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
            Modifier.clickable {
                page.top()?.let { (top, fraction) -> viewModel.rememberViewport(top, fraction) }
                viewModel.selectPhoto(item.ref)
            }
        } else {
            Modifier
        }
    Column(open.testTag(entry.stableKey).semantics(mergeDescendants = true) { contentDescription = description }) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .onSizeChanged { side = previewSide(it.width) }
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            when (val image = preview) {
                is Outcome.Ok ->
                    Image(image.value.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                is Outcome.Error -> Text(stringResource(R.string.preview_unavailable), Modifier.align(Alignment.Center))
                null -> Unit
            }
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

private const val GROUP_CELL_DP = 140

@Composable
private fun timelineControls(
    model: LibraryViewModel,
    nav: TimelineNavigation,
    level: TimelineLevel,
    items: androidx.paging.compose.LazyPagingItems<TimelineEntry>,
) {
    val dates = model.dates
    var open by remember(nav, nav.ticket) { mutableStateOf(false) }
    FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
        levelPicker(level) { nav.pick(it) }
        if (dates != null) {
            TextButton(onClick = { open = true }) { Text(stringResource(R.string.library_jump_date)) }
        }
    }
    if (open && dates != null) {
        dateDialog(dates, nav, model.viewportPosition, { open = false }) { position ->
            nav.seek(position)
            items.refresh()
        }
    }
}
