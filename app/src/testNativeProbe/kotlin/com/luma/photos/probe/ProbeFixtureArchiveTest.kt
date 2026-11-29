package com.luma.photos.probe

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProbeFixtureArchiveTest {
    private val photos = fixturePayloads()
    private val manifest = testManifest(photos)

    @Test
    fun checksAllBundledPayloadsBeforeHandingThemToTheInstaller() {
        val visited = mutableListOf<String>()
        readFixtureArchive(archive(photos).inputStream(), manifest, {}) { spec, bytes ->
            assertArrayEquals(photos.getValue(spec.name), bytes)
            visited += spec.name
        }
        assertEquals(photos.keys.toList(), visited)
    }

    @Test
    fun rejectsSameLengthCorruptionBeforePublishingAnEntry() {
        val first = photos.keys.first()
        val corrupt = photos.toMutableMap()
        corrupt[first] = photos.getValue(first).reversedArray()
        assertThrows(IOException::class.java) {
            readFixtureArchive(archive(corrupt).inputStream(), manifest, {}) { _, _ ->
                error("Corrupt fixture reached the publisher")
            }
        }
    }

    @Test
    fun rejectsUnexpectedPathsBeforePublishingAnEntry() {
        assertThrows(IOException::class.java) {
            val unexpected = archive(mapOf("../anything.jpg" to byteArrayOf(1)))
            readFixtureArchive(unexpected.inputStream(), manifest, {}) { _, _ ->
                error("Unexpected fixture reached the publisher")
            }
        }
    }

    @Test
    fun rejectsTruncatedArchive() {
        val incomplete = photos - photos.keys.last()
        assertThrows(IOException::class.java) {
            readFixtureArchive(archive(incomplete).inputStream(), manifest, {}) { _, _ -> }
        }
    }

    private fun archive(entries: Map<String, ByteArray>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            entries.forEach { (name, data) ->
                zip.putNextEntry(ZipEntry("LumaPhase0/$name"))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}

internal fun fixturePayloads(): Map<String, ByteArray> =
    (0 until MAX_FIXTURES).associate { index -> fixtureName(index) to "image $index".encodeToByteArray() }

internal fun testManifest(photos: Map<String, ByteArray> = fixturePayloads()): ProbeFixtureManifest {
    val manifest =
        photos.entries.joinToString("\n") { (name, bytes) ->
            "${bytes.sha256()} ${bytes.size} $name"
        }
    return ProbeFixtureManifest.read(manifest.encodeToByteArray())
}
