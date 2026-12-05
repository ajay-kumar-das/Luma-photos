package com.luma.photos.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoInfoTest {
    private val indexed = PhotoInfo("capture.test.JPG", "image/jpeg", 4096, 64, 48, -1000, "Pictures/Test/")

    @Test
    fun derivesExtensionOnlyFromAnExplicitFilenameSuffix() {
        assertEquals("JPG", indexed.extension)
        for (name in listOf(null, "", ".hidden", "no-extension", "trailing.", "suffix. ")) {
            assertNull(indexed.copy(name = name).extension)
        }
    }

    @Test
    fun exposesOnlyReportedRelativeFolders() {
        assertEquals("Pictures/Test/", relativePhotoFolder(indexed.folder))
        for (folder in listOf(null, "", " ", "/storage/emulated/0", "../Pictures", "Pictures/../private")) {
            assertNull(relativePhotoFolder(folder))
        }
    }

    @Test
    fun cameraEnrichmentPreservesIndexedValuesAndMissingCameraFields() {
        val camera = CameraInfo("Fixture", null, "Test Lens", "35", "100", null, "1/125")
        val enriched = indexed.copy(camera = camera)
        assertNull(indexed.camera)
        assertEquals(indexed.name, enriched.name)
        assertEquals(indexed.mime, enriched.mime)
        assertEquals(indexed.bytes, enriched.bytes)
        assertEquals(indexed.width, enriched.width)
        assertEquals(indexed.height, enriched.height)
        assertEquals(indexed.capturedMs, enriched.capturedMs)
        val stored = checkNotNull(enriched.camera)
        assertEquals("Fixture", stored.make)
        assertNull(stored.model)
        assertEquals("Test Lens", stored.lens)
        assertEquals("35", stored.focalMm)
        assertEquals("100", stored.iso)
        assertNull(stored.aperture)
        assertEquals("1/125", stored.shutterSeconds)
    }
}
