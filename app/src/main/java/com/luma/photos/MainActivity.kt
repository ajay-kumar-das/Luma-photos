package com.luma.photos

import android.Manifest
import android.content.ContentUris
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.luma.photos.core.*
import com.luma.photos.data.PrototypeGalleryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val repository = PrototypeGalleryRepository(applicationContext)
        setContent { Gallery(repository) }
    }
}
@Composable
private fun Gallery(repository: MediaRepository) {
    var state by remember { mutableStateOf(GalleryState()) }
    var access by remember { mutableStateOf<Access?>(null) }
    var epoch by remember { mutableIntStateOf(0) }
    var request by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        state = GalleryState()
        epoch++
    }
    LaunchedEffect(epoch) { access = repository.access() }
    LaunchedEffect(access, epoch, request) {
        if (access != null && access != Access.DENIED && state.canLoad) {
            state = state.start()
            state = when(val result = repository.page(Filter(),state.next,60)) {
                is Outcome.Ok -> state.accept(result.value)
                is Outcome.Error -> state.fail(result.reason)
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(12.dp)) {
        BasicText("Library")
        if (access == Access.DENIED || access == Access.SELECTED) {
            BasicText("Manage photo access", Modifier.clickable {
                val permissions = when {
                    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO,Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES,Manifest.permission.READ_MEDIA_VIDEO)
                    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
                }
                launcher.launch(permissions)
            }.padding(16.dp))
        }
        if (access != null && access != Access.DENIED) {
            LazyVerticalGrid(GridCells.Fixed(3),Modifier.weight(1f),horizontalArrangement=Arrangement.spacedBy(2.dp),verticalArrangement=Arrangement.spacedBy(2.dp)) {
                items(state.items,key={ "${it.ref.id.volume}:${it.ref.id.rowId}" }) { item -> Thumbnail(item) }
                item(span={ GridItemSpan(maxLineSpan) }) {
                    when {
                        state.loading -> BasicText("Loading…")
                        state.failure != null -> BasicText("Retry",Modifier.clickable { request++ }.padding(16.dp))
                        state.next != null -> BasicText("Load more",Modifier.clickable { request++ }.padding(16.dp))
                        state.initialized && state.items.isEmpty() -> BasicText("No photos or videos")
                    }
                }
            }
        }
    }
}
@Composable
private fun Thumbnail(item: MediaSummary) {
    val resolver = LocalContext.current.contentResolver
    val bitmap by produceState<android.graphics.Bitmap?>(null,item.ref) {
        value = withContext(Dispatchers.IO) {
            val base = if(item.kind == MediaKind.VIDEO) MediaStore.Video.Media.getContentUri(item.ref.id.volume) else MediaStore.Images.Media.getContentUri(item.ref.id.volume)
            try { resolver.loadThumbnail(ContentUris.withAppendedId(base,item.ref.id.rowId),Size(256,256),null) }
            catch(e: java.io.IOException) { null }
            catch(e: SecurityException) { null }
        }
    }
    Box(Modifier.aspectRatio(1f)) {
        bitmap?.let { Image(it.asImageBitmap(),contentDescription=if(item.kind==MediaKind.VIDEO) "Video" else "Photo",modifier=Modifier.fillMaxSize(),contentScale=ContentScale.Crop) }
    }
}
