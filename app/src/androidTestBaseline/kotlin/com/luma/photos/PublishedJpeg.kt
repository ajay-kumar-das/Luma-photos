package com.luma.photos

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build

private const val LANDMARK_X = 0.7f
private const val LANDMARK_RADIUS = 0.04f
private const val JPEG_QUALITY = 90
private const val FIXTURE_SIZE = 64

internal fun publishRedJpeg(
    resolver: ContentResolver,
    uri: Uri,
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
}

internal fun grantLibraryAccess(instrumentation: android.app.Instrumentation) {
    val permissions =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)
        } else {
            listOf(READ_EXTERNAL_STORAGE)
        }
    val app = instrumentation.targetContext.packageName
    permissions.forEach { instrumentation.uiAutomation.grantRuntimePermission(app, it) }
}

internal fun writeCameraModel(
    resolver: ContentResolver,
    uri: Uri,
) {
    checkNotNull(resolver.openFileDescriptor(uri, "rw")).use {
        val exif = android.media.ExifInterface(it.fileDescriptor)
        exif.setAttribute(android.media.ExifInterface.TAG_MODEL, "Generated Camera")
        exif.saveAttributes()
    }
}
