package com.luma.photos.probe

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProbeFixtureArchiveTest {
    private val names = (0 until MAX_FIXTURES).map(::fixtureName)

    @Test
    fun installsAllFixturesAndASecondRunSkipsThem() {
        val saved = mutableMapOf<String, String>()
        readFixtureArchive(archive(names).inputStream(), emptySet()) { name, source ->
            saved[name] = source.readBytes().decodeToString()
        }
        assertEquals(names.associateWith { it }, saved)
        readFixtureArchive(archive(names).inputStream(), saved.keys) { _, _ ->
            error("A published fixture was written again")
        }
    }

    @Test
    fun retryOnlyWritesFixturesThatWereNotPublished() {
        val published = mutableSetOf<String>()
        val issue =
            runCatching {
                readFixtureArchive(archive(names).inputStream(), published) { name, _ ->
                    if (name == names.last()) throw IOException("Out of storage")
                    published += name
                }
            }.exceptionOrNull()
        assertTrue(issue is IOException)
        assertEquals(names.dropLast(1).toSet(), published)
        val filled = mutableListOf<String>()
        readFixtureArchive(archive(names).inputStream(), published) { name, _ -> filled += name }
        assertEquals(listOf(names.last()), filled)
    }

    @Test(expected = IOException::class)
    fun rejectsFilesOutsideTheBundledFixtureNames() {
        readFixtureArchive(archive(listOf("../anything.jpg")).inputStream(), emptySet()) { _, _ ->
            error("An invalid entry reached the publisher")
        }
    }

    @Test(expected = IOException::class)
    fun rejectsAnIncompleteArchive() {
        readFixtureArchive(archive(names.dropLast(1)).inputStream(), names.toSet()) { _, _ ->
            error("A published fixture was written again")
        }
    }

    private fun archive(names: List<String>): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            names.forEach { name ->
                zip.putNextEntry(ZipEntry("LumaPhase0/$name"))
                zip.write(name.toByteArray())
                zip.closeEntry()
            }
        }
        return bytes.toByteArray()
    }
}
