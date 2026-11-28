package com.luma.photos.probe

import android.Manifest.permission
import com.luma.photos.core.AccessKind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class ProbePhotoPermissionsTest {
    @Test
    fun requestsOnlyTheReadPermissionsSupportedByTheDevice() {
        assertArrayEquals(arrayOf(permission.READ_EXTERNAL_STORAGE), ProbePhotoPermissions(29).request())
        assertArrayEquals(arrayOf(permission.READ_EXTERNAL_STORAGE), ProbePhotoPermissions(32).request())
        assertArrayEquals(arrayOf(permission.READ_MEDIA_IMAGES), ProbePhotoPermissions(33).request())
        val modern = arrayOf(permission.READ_MEDIA_IMAGES, permission.READ_MEDIA_VISUAL_USER_SELECTED)
        assertArrayEquals(modern, ProbePhotoPermissions(34).request())
        assertArrayEquals(modern, ProbePhotoPermissions(36).request())
    }

    @Test
    fun distinguishesSelectedFullAndDeniedAccess() {
        val permissions = ProbePhotoPermissions(36)
        assertEquals(AccessKind.DENIED, permissions.scope { false })
        assertEquals(AccessKind.SELECTED, permissions.scope { it == permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(AccessKind.FULL, permissions.scope { it == permission.READ_MEDIA_IMAGES })
        assertEquals(AccessKind.FULL, permissions.scope { true })
    }

    @Test
    fun oldDevicesIgnoreGrantsFromNewerPermissionModels() {
        val legacy = ProbePhotoPermissions(32)
        assertEquals(AccessKind.DENIED, legacy.scope { it == permission.READ_MEDIA_IMAGES })
        assertEquals(AccessKind.FULL, legacy.scope { it == permission.READ_EXTERNAL_STORAGE })
        val android13 = ProbePhotoPermissions(33)
        assertEquals(AccessKind.DENIED, android13.scope { it == permission.READ_MEDIA_VISUAL_USER_SELECTED })
        assertEquals(AccessKind.FULL, android13.scope { it == permission.READ_MEDIA_IMAGES })
    }
}
