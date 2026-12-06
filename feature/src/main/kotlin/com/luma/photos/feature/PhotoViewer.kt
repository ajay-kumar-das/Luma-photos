package com.luma.photos.feature

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.ImageUse
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.PhotoInfo
import com.luma.photos.core.ThumbnailProvider
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import kotlinx.coroutines.flow.Flow

private const val MAX_SIDE = 2048

@Composable
internal fun photoViewer(
    ref: MediaRef,
    access: LibraryAccess,
    provider: ThumbnailProvider<Bitmap>,
    info: (MediaRef, AccessScope) -> Flow<Outcome<PhotoInfo>>,
    close: () -> Unit,
) {
    BackHandler(onBack = close)
    var size by remember { mutableStateOf<ThumbnailSize?>(null) }
    Surface {
        Box(
            Modifier.fillMaxSize().onSizeChanged {
                if (it.width > 0 && it.height > 0) {
                    size = ThumbnailSize(it.width.coerceAtMost(MAX_SIDE), it.height.coerceAtMost(MAX_SIDE))
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            val phase by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
            val scope = (access as? LibraryAccess.Available)?.scope?.takeIf { phase == Lifecycle.State.RESUMED }
            var showInfo by remember(ref, scope) { mutableStateOf(false) }
            val target = size
            var attempt by remember(ref, scope) { mutableIntStateOf(0) }
            val result by key(ref, scope, target, attempt) {
                produceState<Outcome<Bitmap>?>(null) {
                    if (scope != null && target != null) {
                        value = provider.load(ThumbnailRequest(ref, target, scope, ImageUse.VIEWER))
                    }
                }
            }
            val visibility = if (showInfo) Modifier.clearAndSetSemantics {} else Modifier
            Box(visibility.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (val image = result) {
                    is Outcome.Ok ->
                        key(ref, scope, image.value) {
                            zoomablePhoto(image.value, close, showInfo) { showInfo = true }
                        }
                    else -> viewerStatus(image as? Outcome.Error, access) { attempt++ }
                }
            }
            if (scope != null && !showInfo) {
                val position = Modifier.align(Alignment.TopEnd).safeDrawingPadding()
                Button(onClick = { showInfo = true }, modifier = position) {
                    Text(stringResource(R.string.photo_info))
                }
            }
            if (!showInfo) {
                Button(onClick = close, modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding()) {
                    Text(stringResource(R.string.viewer_back))
                }
            }
            if (showInfo && scope != null) {
                val source = remember(ref, scope) { info(ref, scope) }
                infoSheet(source) { showInfo = false }
            }
        }
    }
}

@Composable
private fun viewerStatus(
    error: Outcome.Error?,
    access: LibraryAccess,
    retry: () -> Unit,
) {
    val message =
        when {
            error?.reason in unavailable -> R.string.viewer_unavailable
            error?.reason == Failure.UNSUPPORTED -> R.string.viewer_decode_failed
            error != null -> R.string.viewer_failed
            access == LibraryAccess.Denied || access is LibraryAccess.Failed -> R.string.viewer_unavailable
            else -> R.string.viewer_loading
        }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(message))
        if (error?.reason == Failure.RETRYABLE && access is LibraryAccess.Available) {
            Button(onClick = retry) { Text(stringResource(R.string.library_retry)) }
        }
    }
}

private val unavailable = setOf(Failure.DENIED, Failure.STALE, Failure.MISSING)
