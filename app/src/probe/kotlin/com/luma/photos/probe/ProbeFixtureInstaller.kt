package com.luma.photos.probe

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext

private val installMutex = Mutex()

/** Creates only app-owned, synthetic benchmark images. A pending record can be retried in place. */
internal class ProbeFixtureInstaller(private val context: Context) {
    private val resolver = context.contentResolver
    private val collection = Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val path = bundledFixturePath(context.packageName)

    suspend fun install() =
        withContext(Dispatchers.IO) {
            installMutex.withLock {
                val job = currentCoroutineContext()
                val records = readOwnedRecords()
                readFixtureArchive(context.assets.open(FIXTURE_ARCHIVE), emptySet()) { name, source ->
                    job.ensureActive()
                    val expected = source.readBytes()
                    val record = records[name]
                    if (record == null || record.pending || !matches(record.uri, expected)) {
                        writePhoto(record?.uri ?: createPending(name), expected.inputStream(), job)
                    }
                }
            }
        }

    @Suppress("DEPRECATION")
    private fun readOwnedRecords(): Map<String, Record> {
        val includePending = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
        val uri = if (includePending) collection else MediaStore.setIncludePending(collection)
        val query =
            Bundle().apply {
                val selection = "${Media.RELATIVE_PATH} = ? AND ${Media.OWNER_PACKAGE_NAME} = ?"
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(path, context.packageName))
                if (includePending) putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            }
        val columns = arrayOf(Media.DISPLAY_NAME, Media._ID, Media.IS_PENDING)
        return resolver.query(uri, columns, query, null).use { cursor ->
            if (cursor == null) throw IOException("Unable to read installed probe fixtures")
            buildMap {
                while (cursor.moveToNext()) {
                    val name = cursor.getString(0)
                    val photo = ContentUris.withAppendedId(collection, cursor.getLong(1))
                    val record = Record(photo, cursor.getInt(2) != 0)
                    if (get(name)?.pending != false) put(name, record)
                }
            }
        }
    }

    private fun matches(
        uri: Uri,
        expected: ByteArray,
    ): Boolean {
        val digest = MessageDigest.getInstance("SHA-256")
        val expectedHash = digest.digest(expected)
        val actualHash =
            resolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                var count = input.read(buffer)
                while (count != -1) {
                    digest.update(buffer, 0, count)
                    count = input.read(buffer)
                }
                digest.digest()
            }
        return actualHash != null && MessageDigest.isEqual(expectedHash, actualHash)
    }

    private fun createPending(name: String): Uri {
        val values =
            ContentValues().apply {
                put(Media.DISPLAY_NAME, name)
                put(Media.MIME_TYPE, "image/jpeg")
                put(Media.RELATIVE_PATH, path)
                put(Media.IS_PENDING, 1)
            }
        return resolver.insert(collection, values) ?: throw IOException("Unable to create a probe fixture")
    }

    private fun writePhoto(
        uri: Uri,
        source: InputStream,
        job: CoroutineContext,
    ) {
        setPending(uri, true)
        val destination = resolver.openOutputStream(uri, "wt") ?: throw IOException("Unable to open a probe fixture")
        destination.use { source.copyTo(it) }
        job.ensureActive()
        setPending(uri, false)
    }

    private fun setPending(
        uri: Uri,
        pending: Boolean,
    ) {
        val values = ContentValues().apply { put(Media.IS_PENDING, if (pending) 1 else 0) }
        if (resolver.update(uri, values, null, null) != 1) throw IOException("Unable to update probe fixture state")
    }

    private data class Record(val uri: Uri, val pending: Boolean)
}
