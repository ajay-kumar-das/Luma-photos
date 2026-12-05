package com.luma.photos

import android.content.ContentResolver
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val LANDMARK_X = 0.7f
private const val LANDMARK_RADIUS = 0.04f
private const val JPEG_QUALITY = 90
private const val FIXTURE_SIZE = 64

internal fun publishRedJpeg(
    resolver: ContentResolver,
    uri: Uri,
    captured: Instant? = null,
) {
    val bitmap = Bitmap.createBitmap(FIXTURE_SIZE, FIXTURE_SIZE, Bitmap.Config.ARGB_8888)
    try {
        bitmap.eraseColor(android.graphics.Color.RED)
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.GREEN }
        android.graphics.Canvas(bitmap).drawCircle(
            FIXTURE_SIZE * LANDMARK_X,
            FIXTURE_SIZE / 2f,
            FIXTURE_SIZE * LANDMARK_RADIUS,
            paint,
        )
        checkNotNull(resolver.openOutputStream(uri)).use {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it))
        }
    } finally {
        bitmap.recycle()
    }
    if (captured != null) writeCaptureDate(resolver, uri, captured)
}

private fun writeCaptureDate(
    resolver: ContentResolver,
    uri: Uri,
    captured: Instant,
) {
    val timestamp =
        DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
            .withZone(ZoneOffset.UTC).format(captured)
    checkNotNull(resolver.openFileDescriptor(uri, "rw")).use {
        val exif = ExifInterface(it.fileDescriptor)
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, timestamp)
        exif.saveAttributes()
    }
}
