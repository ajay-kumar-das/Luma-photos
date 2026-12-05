package com.luma.photos

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri

private const val JPEG_QUALITY = 90
private const val FIXTURE_SIZE = 64

internal fun publishRedJpeg(
    resolver: ContentResolver,
    uri: Uri,
) {
    val bitmap = Bitmap.createBitmap(FIXTURE_SIZE, FIXTURE_SIZE, Bitmap.Config.ARGB_8888)
    try {
        bitmap.eraseColor(android.graphics.Color.RED)
        checkNotNull(resolver.openOutputStream(uri)).use {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it))
        }
    } finally {
        bitmap.recycle()
    }
}
