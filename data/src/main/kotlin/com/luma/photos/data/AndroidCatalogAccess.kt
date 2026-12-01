package com.luma.photos.data

import android.Manifest.permission.READ_EXTERNAL_STORAGE
import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess

class AndroidCatalogAccess(private val context: Context) {
    fun current(): CatalogAccess =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val selected =
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    granted(READ_MEDIA_VISUAL_USER_SELECTED)
            CatalogAccess(grant(granted(READ_MEDIA_IMAGES), selected), grant(granted(READ_MEDIA_VIDEO), selected))
        } else {
            val grant = grant(granted(READ_EXTERNAL_STORAGE), false)
            CatalogAccess(grant, grant)
        }

    fun requestPermissions(): Array<String> =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE ->
                arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)
            else -> arrayOf(READ_EXTERNAL_STORAGE)
        }

    private fun granted(permission: String): Boolean {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun grant(
        full: Boolean,
        selected: Boolean,
    ): AccessKind =
        when {
            full -> AccessKind.FULL
            selected -> AccessKind.SELECTED
            else -> AccessKind.DENIED
        }
}
