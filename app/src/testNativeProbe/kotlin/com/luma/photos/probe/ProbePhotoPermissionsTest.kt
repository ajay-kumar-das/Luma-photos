package com.luma.photos.probe

import android.Manifest.permission
import android.os.Build.VERSION_CODES
import com.luma.photos.core.AccessKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ProbePhotoPermissionsTest {
    @Test
    fun requestsOnlyTheReadPermissionsSupportedByTheDevice() {
        val legacy = arrayOf(permission.READ_EXTERNAL_STORAGE)
        assertArrayEquals(legacy, ProbePhotoPermissions(VERSION_CODES.Q).request())
        assertArrayEquals(legacy, ProbePhotoPermissions(VERSION_CODES.S_V2).request())
        val images = arrayOf(permission.READ_MEDIA_IMAGES)
        assertArrayEquals(images, ProbePhotoPermissions(VERSION_CODES.TIRAMISU).request())
        val modern = arrayOf(permission.READ_MEDIA_IMAGES, permission.READ_MEDIA_VISUAL_USER_SELECTED)
        assertArrayEquals(modern, ProbePhotoPermissions(VERSION_CODES.UPSIDE_DOWN_CAKE).request())
        assertArrayEquals(modern, ProbePhotoPermissions(VERSION_CODES.BAKLAVA).request())
    }

    @Test
    fun distinguishesSelectedFullAndDeniedAccess() {
        val permissions = ProbePhotoPermissions(VERSION_CODES.BAKLAVA)
        assertEquals(AccessKind.DENIED, permissions.scope { false })
        assertEquals(AccessKind.SELECTED, permissions.scope { it == permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(AccessKind.FULL, permissions.scope { it == permission.READ_MEDIA_IMAGES })
        assertEquals(AccessKind.FULL, permissions.scope { true })
    }

    @Test
    fun oldDevicesIgnoreGrantsFromNewerPermissionModels() {
        val legacy = ProbePhotoPermissions(VERSION_CODES.S_V2)
        assertEquals(AccessKind.DENIED, legacy.scope { it == permission.READ_MEDIA_IMAGES })
        assertEquals(AccessKind.FULL, legacy.scope { it == permission.READ_EXTERNAL_STORAGE })
        val android13 = ProbePhotoPermissions(VERSION_CODES.TIRAMISU)
        assertEquals(AccessKind.DENIED, android13.scope { it == permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(AccessKind.FULL, android13.scope { it == permission.READ_MEDIA_IMAGES })
    }
}
