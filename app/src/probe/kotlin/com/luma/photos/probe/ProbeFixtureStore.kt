package com.luma.photos.probe

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Revision
import java.io.IOException

/** MediaStore boundary for the single app-specific benchmark directory. All I/O is off main. */
internal class ProbeFixtureStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val collection = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    val owner = context.packageName
    val path = bundledFixturePath(owner)
    val manifest by lazy { context.assets.open(FIXTURE_MANIFEST).use { ProbeFixtureManifest.read(it.readBytes()) } }

    fun openArchive() = context.assets.open(FIXTURE_ARCHIVE)

    fun rows(includePending: Boolean = false): List<FixtureRow> = query(includePending)

    fun row(
        id: MediaId,
        includePending: Boolean = false,
        signal: CancellationSignal? = null,
    ): FixtureRow? {
        if (id.volume != FIXTURE_VOLUME) return null
        return query(includePending, id.rowId, signal).singleOrNull()
    }

    @Suppress("DEPRECATION")
    private fun query(
        includePending: Boolean,
        rowId: Long? = null,
        signal: CancellationSignal? = null,
    ): List<FixtureRow> {
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val uri = if (includePending && !modern) MediaStore.setIncludePending(collection) else collection
        val projection =
            mutableListOf(
                Media._ID,
                Media.VOLUME_NAME,
                Media.DISPLAY_NAME,
                Media.OWNER_PACKAGE_NAME,
                Media.RELATIVE_PATH,
                Media.IS_PENDING,
                Media.DATE_MODIFIED,
                Media.SIZE,
            )
        if (modern) projection.add(Media.GENERATION_MODIFIED)
        val version = if (modern) MediaStore.getVersion(context, FIXTURE_VOLUME) else MediaStore.getVersion(context)
        val args =
            Bundle().apply {
                val location = "${Media.RELATIVE_PATH} = ?"
                val where = if (rowId == null) location else "$location AND ${Media._ID} = ?"
                val values = listOfNotNull(path, rowId?.toString())
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, where)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, values.toTypedArray())
                putInt(ContentResolver.QUERY_ARG_LIMIT, MAX_FIXTURES + 1)
                if (includePending && modern) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
        return resolver.query(uri, projection.toTypedArray(), args, signal).use { cursor ->
            if (cursor == null) throw IOException("Fixture query unavailable")
            buildList {
                while (size <= MAX_FIXTURES && cursor.moveToNext()) {
                    add(cursor.fixtureRow(version, modern))
                }
            }
        }
    }

    fun matchesContent(
        row: FixtureRow,
        spec: FixtureSpec,
        signal: CancellationSignal? = null,
        checkActive: () -> Unit = {},
    ): Boolean {
        val expected = row.isAt(owner, path) && spec.name == row.name
        return expected && resolver.openAssetFileDescriptor(itemUri(collection, row.ref.id), "r", signal)
            ?.hasVerifiedContent(spec) {
                signal?.throwIfCanceled()
                checkActive()
            } == true
    }

    fun insertPending(spec: FixtureSpec): FixtureRow {
        val values =
            ContentValues().apply {
                put(Media.DISPLAY_NAME, spec.name)
                put(Media.MIME_TYPE, "image/jpeg")
                put(Media.RELATIVE_PATH, path)
                put(Media.IS_PENDING, 1)
            }
        val uri = resolver.insert(collection, values) ?: throw IOException("Unable to create a fixture")
        return row(MediaId(FIXTURE_VOLUME, ContentUris.parseId(uri)), includePending = true)
            ?: throw IOException("Unable to read pending fixture")
    }

    fun writePending(
        row: FixtureRow,
        content: ByteArray,
    ) {
        if (!row.isAt(owner, path) || !row.pending || this.row(row.ref.id, includePending = true) != row) {
            throw IOException("Pending fixture identity changed")
        }
        val destination =
            resolver.openOutputStream(itemUri(collection, row.ref.id), "wt")
                ?: throw IOException("Unable to open pending fixture")
        destination.use { it.write(content) }
    }

    fun publish(row: FixtureRow) {
        val values = ContentValues().apply { put(Media.IS_PENDING, 0) }
        val predicate = row.predicate()
        if (resolver.update(itemUri(collection, row.ref.id), values, predicate.first, predicate.second) != 1) {
            throw IOException("Unable to publish pending fixture")
        }
    }

    fun deleteVerified(
        row: FixtureRow,
        spec: FixtureSpec,
        checkActive: () -> Unit,
    ): Boolean {
        return removeVerifiedFixture(
            row,
            verify = { matchesContent(row, spec, checkActive = checkActive) },
            current = {
                checkActive()
                this.row(row.ref.id, includePending = true)
            },
            delete = {
                checkActive()
                val predicate = row.predicate()
                resolver.delete(itemUri(collection, row.ref.id), predicate.first, predicate.second) == 1
            },
        )
    }
}

private fun itemUri(
    collection: Uri,
    id: MediaId,
): Uri = ContentUris.withAppendedId(collection, id.rowId)

private fun FixtureRow.predicate(): Pair<String, Array<String>> {
    val fields =
        mutableListOf(
            Media.VOLUME_NAME to ref.id.volume,
            Media.RELATIVE_PATH to checkNotNull(path),
            Media.OWNER_PACKAGE_NAME to checkNotNull(owner),
            Media.DISPLAY_NAME to name,
            Media.IS_PENDING to if (pending) "1" else "0",
        )
    fields.add(Media.SIZE to ref.revision.bytes.toString())
    fields.add(Media.DATE_MODIFIED to ref.revision.modifiedSeconds.toString())
    ref.revision.generation?.let { fields.add(Media.GENERATION_MODIFIED to it.toString()) }
    val where =
        fields.joinToString(" AND ") { (column, value) ->
            val term = "$column = ?"
            // Pending rows can have SQL NULL size or modification time before the first scan.
            val pendingMetadata = column == Media.SIZE || column == Media.DATE_MODIFIED
            if (pending && pendingMetadata && value == "0") "($term OR $column IS NULL)" else term
        }
    return where to fields.map { it.second }.toTypedArray()
}

private fun android.content.res.AssetFileDescriptor.hasVerifiedContent(
    spec: FixtureSpec,
    checkActive: () -> Unit,
): Boolean {
    val stream =
        try {
            createInputStream()
        } catch (failure: IOException) {
            runCatching(::close).exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    return stream.use { spec.verifiedBytes(it, checkActive) != null }
}

private fun Cursor.fixtureRow(
    version: String,
    modern: Boolean,
): FixtureRow {
    fun text(column: String) = getString(getColumnIndexOrThrow(column))

    fun number(column: String) = getLong(getColumnIndexOrThrow(column))
    val generation = if (modern) number(Media.GENERATION_MODIFIED) else null
    val revision = Revision(version, generation, number(Media.DATE_MODIFIED), number(Media.SIZE))
    val ref = MediaRef(MediaId(text(Media.VOLUME_NAME), number(Media._ID)), revision)
    return FixtureRow(
        ref,
        text(Media.DISPLAY_NAME),
        text(Media.OWNER_PACKAGE_NAME),
        text(Media.RELATIVE_PATH),
        number(Media.IS_PENDING) != 0L,
    )
}

internal fun removeVerifiedFixture(
    expected: FixtureRow,
    verify: () -> Boolean,
    current: () -> FixtureRow?,
    delete: () -> Boolean,
): Boolean = verify() && current() == expected && delete()
