package com.luma.photos.probe

import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

internal const val MAX_FIXTURES = 100
internal const val FIXTURE_PATH = "Pictures/LumaPhase0/"
internal const val FIXTURE_ARCHIVE = "luma-phase0-fixtures.zip"
private const val INDEX_WIDTH = 5

internal fun bundledFixturePath(packageName: String) = "$FIXTURE_PATH$packageName/"

internal fun fixtureName(index: Int) = "luma-p0-${index.toString().padStart(INDEX_WIDTH, '0')}.jpg"

internal fun readFixtureArchive(
    input: InputStream,
    alreadyPublished: Set<String>,
    publish: (String, InputStream) -> Unit,
) {
    val remaining = (0 until MAX_FIXTURES).mapTo(mutableSetOf(), ::fixtureName)
    ZipInputStream(input).use { archive ->
        val files = generateSequence { archive.nextEntry }.filterNot { it.isDirectory }
        for (entry in files) {
            val name = entry.name.removePrefix("LumaPhase0/")
            if (entry.name == name || !remaining.remove(name)) throw IOException("Unexpected probe fixture entry")
            if (name !in alreadyPublished) publish(name, archive)
        }
    }
    if (remaining.isNotEmpty()) throw IOException("Probe fixture archive is incomplete")
}
