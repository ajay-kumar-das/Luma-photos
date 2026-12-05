package com.luma.photos.feature

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt

private const val PERCENT = 100
private const val ZOOM_STEP = 2f

@Composable
internal fun zoomablePhoto(
    bitmap: Bitmap,
    close: () -> Unit,
    covered: Boolean,
    info: () -> Unit,
) {
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val frame = remember(viewport, bitmap) { PhotoFrame(viewport, IntSize(bitmap.width, bitmap.height)) }
    var pose by remember(frame) { mutableStateOf(PhotoTransform()) }
    val onInfo by rememberUpdatedState(info)
    val onClose by rememberUpdatedState(close)
    val photo = stringResource(R.string.viewer_photo)
    val level = stringResource(R.string.viewer_zoom_level, (pose.scale * PERCENT).roundToInt())
    Box(Modifier.fillMaxSize().onSizeChanged { viewport = it }) {
        Box(
            Modifier.fillMaxSize().clipToBounds().semantics {
                contentDescription = photo
                stateDescription = level
            }.pointerInput(frame, covered) {
                if (covered) return@pointerInput
                photoGestures(frame, { pose }, { pose = it }, { onClose() }, { onInfo() })
            },
        ) {
            Image(
                remember(bitmap) { bitmap.asImageBitmap() },
                null,
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = pose.scale
                    scaleY = pose.scale
                    translationX = pose.offset.x
                    translationY = pose.offset.y
                },
                contentScale = ContentScale.Fit,
            )
        }
        if (covered) return@Box
        val zoomBy = { factor: Float -> pose = frame.transform(pose, factor, frame.center) }
        Row(Modifier.align(Alignment.BottomCenter).safeDrawingPadding()) {
            Button(onClick = { zoomBy(ZOOM_STEP) }, enabled = pose.scale < MAX_ZOOM) {
                Text(stringResource(R.string.viewer_zoom_in))
            }
            Button(onClick = { zoomBy(1f / ZOOM_STEP) }, enabled = pose.scale > 1f) {
                Text(stringResource(R.string.viewer_zoom_out))
            }
            Button(onClick = { pose = PhotoTransform() }, enabled = pose.scale > 1f) {
                Text(stringResource(R.string.viewer_reset))
            }
        }
    }
}
