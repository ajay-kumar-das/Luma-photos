package com.luma.photos.data

import android.content.ContentResolver
import android.content.ContentUris
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.exifinterface.media.ExifInterface
import com.luma.photos.core.CameraInfo
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.PhotoInfo
import com.luma.photos.core.relativePhotoFolder
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException

private val columns =
    arrayOf(
        MediaColumns.DISPLAY_NAME,
        MediaColumns.MIME_TYPE,
        MediaColumns.SIZE,
        MediaColumns.WIDTH,
        MediaColumns.HEIGHT,
        MediaColumns.DATE_TAKEN,
        MediaColumns.RELATIVE_PATH,
    )
private const val HEADER_BYTES = 256 * 1024

internal fun AndroidMediaCatalog.readPhotoInfo(
    resolver: ContentResolver,
    ref: MediaRef,
    live: () -> Boolean,
) = flow {
    if (ref.incarnation?.kind != MediaKind.IMAGE) {
        emit(Outcome.Error(Failure.UNSUPPORTED))
        return@flow
    }
    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(ref.id.volume), ref.id.rowId)
    val indexed =
        guardedInfo(ref, live) { signal ->
            resolver.query(uri, columns, null, null, null, signal)?.use {
                if (it.moveToFirst()) it.photoInfo() else null
            } ?: throw FileNotFoundException()
        }
    emit(indexed)
    if (indexed is Outcome.Ok && indexed.value.mime == "image/jpeg") {
        emit(guardedInfo(ref, live) { signal -> indexed.value.copy(camera = cameraInfo(resolver, uri, signal)) })
    }
}

private suspend fun <T> AndroidMediaCatalog.guardedInfo(
    ref: MediaRef,
    live: () -> Boolean,
    read: (CancellationSignal) -> T,
): Outcome<T> =
    cancellableQuery { signal ->
        fun check(): Outcome<Unit> = if (live()) authorize(ref, signal) else Outcome.Error(Failure.STALE)
        try {
            val first = check()
            if (first is Outcome.Error) return@cancellableQuery first
            val value = read(signal)
            val last = check()
            if (last is Outcome.Error) {
                last
            } else if (live()) {
                Outcome.Ok(value)
            } else {
                Outcome.Error(Failure.STALE)
            }
        } catch (_: SecurityException) {
            Outcome.Error(Failure.DENIED)
        } catch (_: FileNotFoundException) {
            Outcome.Error(Failure.MISSING)
        } catch (_: IllegalArgumentException) {
            Outcome.Error(Failure.UNSUPPORTED)
        }
    }

private fun Cursor.photoInfo(): PhotoInfo {
    fun value(column: String) = getString(getColumnIndexOrThrow(column))?.takeIf { it.isNotBlank() }
    val folder = relativePhotoFolder(value(MediaColumns.RELATIVE_PATH))
    return PhotoInfo(
        value(MediaColumns.DISPLAY_NAME)?.substringAfterLast('/'),
        value(MediaColumns.MIME_TYPE),
        value(MediaColumns.SIZE)?.toLongOrNull()?.takeIf { it >= 0 },
        value(MediaColumns.WIDTH)?.toLongOrNull()?.takeIf { it > 0 },
        value(MediaColumns.HEIGHT)?.toLongOrNull()?.takeIf { it > 0 },
        value(MediaColumns.DATE_TAKEN)?.toLongOrNull()?.takeIf { it != 0L },
        folder,
    )
}

private fun cameraInfo(
    resolver: ContentResolver,
    uri: Uri,
    signal: CancellationSignal,
): CameraInfo? {
    val descriptor = resolver.openFileDescriptor(uri, "r", signal) ?: return null
    return try {
        val header = ByteArray(HEADER_BYTES)
        val length =
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { stream ->
                readHeader(stream, header, signal)
            }
        signal.throwIfCanceled()
        val exif = ExifInterface(ByteArrayInputStream(header, 0, length))

        fun tag(key: String) = exif.getAttribute(key)?.trim()?.takeIf { it.isNotEmpty() }
        CameraInfo(
            tag(ExifInterface.TAG_MAKE),
            tag(ExifInterface.TAG_MODEL),
            tag(ExifInterface.TAG_LENS_MODEL),
            tag(ExifInterface.TAG_FOCAL_LENGTH),
            tag(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY),
            tag(ExifInterface.TAG_F_NUMBER),
            tag(ExifInterface.TAG_EXPOSURE_TIME),
        )
    } catch (_: IOException) {
        null
    }
}

private fun readHeader(
    stream: java.io.InputStream,
    header: ByteArray,
    signal: CancellationSignal,
): Int {
    var used = 0
    while (used < header.size) {
        signal.throwIfCanceled()
        val count = stream.read(header, used, minOf(DEFAULT_BUFFER_SIZE, header.size - used))
        if (count <= 0) break
        used += count
    }
    return used
}
