package com.luma.photos.data
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.luma.photos.core.Access

/** Platform adapter. Mixed image/video grants are conservatively SELECTED. */
class MediaPermissionReader(private val context: Context) {
    private fun granted(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    fun access(): Access {
        if (Build.VERSION.SDK_INT < 33) return if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) Access.FULL else Access.DENIED
        val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
        val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
        return when {
            images && videos -> Access.FULL
            images || videos -> Access.SELECTED
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> Access.SELECTED
            else -> Access.DENIED
        }
    }
}
