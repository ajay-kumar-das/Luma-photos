package com.luma.photos

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri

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
