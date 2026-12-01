package com.luma.photos.probe

import android.Manifest.permission
import android.os.Build.VERSION_CODES
import com.luma.photos.core.AccessKind

internal class ProbePhotoPermissions(sdk: Int) {
    private val full =
        if (sdk >= VERSION_CODES.TIRAMISU) permission.READ_MEDIA_IMAGES else permission.READ_EXTERNAL_STORAGE
    private val selected =
        permission.READ_MEDIA_VISUAL_USER_SELECTED.takeIf { sdk >= VERSION_CODES.UPSIDE_DOWN_CAKE }

    fun request(): Array<String> = listOfNotNull(full, selected).toTypedArray()

    fun scope(granted: (String) -> Boolean): AccessKind =
        when {
            granted(full) -> AccessKind.FULL
            selected != null && granted(selected) -> AccessKind.SELECTED
            else -> AccessKind.DENIED
        }
}
