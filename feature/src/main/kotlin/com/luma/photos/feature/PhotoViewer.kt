package com.luma.photos.feature

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.luma.photos.core.Failure
import com.luma.photos.core.ImageUse
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.ThumbnailProvider
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize

private const val MAX_SIDE = 2048

@Composable
internal fun photoViewer(
    ref: MediaRef,
    access: LibraryAccess,
    provider: ThumbnailProvider<Bitmap>,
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
            val target = size
            val result by key(ref, scope, target) {
                produceState<Outcome<Bitmap>?>(null) {
                    if (scope != null && target != null) {
                        value = provider.load(ThumbnailRequest(ref, target, scope, ImageUse.VIEWER))
                    }
                }
            }
            when (val image = result) {
                is Outcome.Ok ->
                    Image(
                        image.value.asImageBitmap(),
                        stringResource(R.string.viewer_photo),
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                    )
                is Outcome.Error -> {
                    val missing = image.reason in unavailable
                    val message = if (missing) R.string.viewer_unavailable else R.string.viewer_failed
                    Text(stringResource(message))
                }
                null -> {
                    val denied = access == LibraryAccess.Denied || access is LibraryAccess.Failed
                    Text(stringResource(if (denied) R.string.viewer_unavailable else R.string.viewer_loading))
                }
            }
            Button(onClick = close, modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding()) {
                Text(stringResource(R.string.viewer_back))
            }
        }
    }
}

private val unavailable = setOf(Failure.DENIED, Failure.STALE, Failure.MISSING)
