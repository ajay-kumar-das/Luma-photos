package com.luma.photos.probe

import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

internal fun readFixtureArchive(
    input: InputStream,
    manifest: ProbeFixtureManifest,
    checkActive: () -> Unit,
    publish: (FixtureSpec, ByteArray) -> Unit,
) {
    val remaining = manifest.entries.toMutableMap()
    ZipInputStream(input).use { archive ->
        val files = generateSequence { archive.nextEntry }.filterNot { it.isDirectory }
        for (entry in files) {
            val name = entry.name.removePrefix("LumaPhase0/")
            val fixture =
                remaining.remove(name)?.takeIf { entry.name != name }
                    ?: throw IOException("Unexpected probe fixture entry")
            publish(fixture, readVerifiedFixture(fixture, archive, checkActive))
        }
    }
    if (remaining.isNotEmpty()) throw IOException("Probe fixture archive is incomplete")
}

private fun readVerifiedFixture(
    fixture: FixtureSpec,
    archive: InputStream,
    checkActive: () -> Unit,
): ByteArray =
    fixture.verifiedBytes(archive, checkActive)
        ?: throw IOException("Fixture archive content disagrees with its manifest")
