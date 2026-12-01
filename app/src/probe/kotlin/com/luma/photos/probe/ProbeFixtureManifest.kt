package com.luma.photos.probe

import com.luma.photos.core.MediaRef
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest

internal const val MAX_FIXTURES = 100
internal const val FIXTURE_ARCHIVE = "luma-phase0-fixtures.zip"
internal const val FIXTURE_MANIFEST = "luma-phase0-fixtures.manifest"
internal const val FIXTURE_DATASET = "bundled-v1"
internal const val FIXTURE_VOLUME = "external_primary"
private const val INDEX_WIDTH = 5
private const val MAX_FIXTURE_BYTES = 256 * 1024
private const val MANIFEST_ROW_FIELDS = 3
private val sha256Pattern = Regex("[0-9a-f]{64}")
private val fixtureNames = (0 until MAX_FIXTURES).map(::fixtureName).toSet()

internal fun bundledFixturePath(packageName: String) = "Pictures/LumaPhase0/$packageName/"

internal fun fixtureName(index: Int) = "luma-p0-${index.toString().padStart(INDEX_WIDTH, '0')}.jpg"

internal data class FixtureSpec(val name: String, val bytes: Int, val sha256: String) {
    fun verifiedBytes(
        stream: InputStream,
        checkActive: () -> Unit,
    ): ByteArray? {
        checkActive()
        val content = ByteArray(bytes)
        var offset = 0
        while (offset < content.size) {
            checkActive()
            val read = stream.read(content, offset, content.size - offset)
            if (read <= 0) return null
            offset += read
        }
        checkActive()
        return content.takeIf { stream.read() == -1 && it.sha256() == sha256 }
    }
}

internal data class FixtureRow(
    val ref: MediaRef,
    val name: String,
    val owner: String?,
    val path: String?,
    val pending: Boolean,
) {
    fun isAt(
        owner: String,
        path: String,
    ): Boolean = ref.id.volume == FIXTURE_VOLUME && this.owner == owner && this.path == path
}

internal class ProbeFixtureManifest private constructor(
    val id: String,
    val entries: Map<String, FixtureSpec>,
) {
    fun fullBatch(
        rows: List<FixtureRow>,
        owner: String,
        path: String,
    ): List<FixtureRow>? {
        val byName = rows.associateBy { it.name }
        val exact =
            rows.size == entries.size && byName.keys == entries.keys &&
                rows.map { it.ref.id }.distinct().size == entries.size
        if (!exact) return null
        val ordered = entries.keys.map(byName::getValue)
        return ordered.takeIf {
            it.all { row ->
                val bytes = entries.getValue(row.name).bytes.toLong()
                row.isAt(owner, path) && !row.pending && row.ref.revision.bytes == bytes
            }
        }
    }

    companion object {
        fun read(bytes: ByteArray): ProbeFixtureManifest {
            val entries =
                bytes.decodeToString().lineSequence().filter(String::isNotBlank).take(MAX_FIXTURES + 1)
                    .map(::parseEntry).toList()
            val byName = entries.associateBy { it.name }
            if (entries.size != MAX_FIXTURES || byName.keys != fixtureNames) {
                throw IOException("Fixture manifest must describe all bundled photos exactly once")
            }
            return ProbeFixtureManifest(bytes.sha256(), byName.toSortedMap())
        }

        private fun parseEntry(line: String): FixtureSpec {
            val fields = line.split(' ')
            if (fields.size != MANIFEST_ROW_FIELDS || !sha256Pattern.matches(fields.first())) {
                throw IOException("Invalid fixture manifest entry")
            }
            val (hash, length, name) = fields
            val bytes =
                length.toIntOrNull()?.takeIf { it in 1..MAX_FIXTURE_BYTES }
                    ?: throw IOException("Invalid fixture length")
            return FixtureSpec(name, bytes, hash)
        }
    }
}

@OptIn(ExperimentalStdlibApi::class)
internal fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this).toHexString()
