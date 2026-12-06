package com.luma.photos.data

import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.database.Cursor
import android.database.SQLException
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.ProviderSnapshot
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException

class AndroidMediaCatalog(private val context: Context) {
    private val resolver = context.contentResolver
    private val dispatcher = Dispatchers.IO.limitedParallelism(1)

    internal val provider: CatalogProvider =
        object : CatalogProvider {
            override suspend fun volumes(): Set<String> = withContext(dispatcher) { mountedVolumes() }

            override suspend fun snapshot(volume: String): ProviderSnapshot =
                withContext(dispatcher) {
                    readSnapshot(volume)
                }

            override suspend fun scan(
                scan: ProviderScan,
                consume: suspend (List<StagedRow>) -> Unit,
            ) {
                var after = 0L
                do {
                    val rows = cancellableQuery { signal -> scanPage(scan, after, signal) }
                    if (rows.isEmpty()) return
                    consume(rows)
                    after = rows.last().rowId
                } while (rows.size == BATCH_SIZE)
            }
        }

    fun photoInfo(
        ref: MediaRef,
        live: () -> Boolean,
    ) = readPhotoInfo(resolver, ref, live)

    suspend fun authorize(ref: MediaRef): Outcome<Unit> = cancellableQuery { authorize(ref, it) }

    fun authorize(
        ref: MediaRef,
        signal: CancellationSignal,
    ): Outcome<Unit> {
        val incarnation = ref.incarnation ?: return Outcome.Error(Failure.STALE)
        return try {
            val id = ref.id
            if (id.volume !in mountedVolumes() || readVersion(id.volume) != ref.revision.providerEpoch) {
                Outcome.Error(Failure.STALE)
            } else {
                val uri = ContentUris.withAppendedId(collection(id.volume, incarnation.kind), id.rowId)
                val query = rowsProjection(idsOnly = false)
                resolver.query(uri, query, null, null, null, signal)?.use { it.authorizeRow(ref, incarnation) }
                    ?: Outcome.Error(Failure.RETRYABLE)
            }
        } catch (_: SecurityException) {
            Outcome.Error(Failure.DENIED)
        } catch (_: IllegalArgumentException) {
            Outcome.Error(Failure.STALE)
        } catch (_: SQLException) {
            Outcome.Error(Failure.RETRYABLE)
        } catch (_: OperationCanceledException) {
            Outcome.Error(Failure.RETRYABLE)
        }
    }

    private fun mountedVolumes(): Set<String> = MediaStore.getExternalVolumeNames(context) + MediaStore.VOLUME_INTERNAL

    private fun readSnapshot(volume: String): ProviderSnapshot =
        ProviderSnapshot(
            readVersion(volume),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && volume != MediaStore.VOLUME_INTERNAL) {
                MediaStore.getGeneration(context, volume)
            } else {
                null
            },
        )

    private fun readVersion(volume: String): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            MediaStore.getVersion(context, volume)
        } else {
            MediaStore.getVersion(context)
        }

    private fun scanPage(
        scan: ProviderScan,
        after: Long,
        signal: CancellationSignal,
    ): List<StagedRow> {
        val delta = scan.delta
        val generation =
            if (delta == null) {
                ""
            } else {
                " AND ${MediaColumns.GENERATION_MODIFIED} > ? AND ${MediaColumns.GENERATION_MODIFIED} <= ?"
            }
        val args =
            if (delta == null) {
                arrayOf(after.toString())
            } else {
                arrayOf(after.toString(), delta.after.toString(), delta.through.toString())
            }
        val selection =
            Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaColumns._ID} > ?$generation")
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, args)
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaColumns._ID} ASC")
                putInt(ContentResolver.QUERY_ARG_LIMIT, BATCH_SIZE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && scan.volume != MediaStore.VOLUME_INTERNAL) {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }
            }
        val uri = collection(scan.volume, scan.kind)

        @Suppress("DEPRECATION")
        val collection =
            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q && scan.volume != MediaStore.VOLUME_INTERNAL) {
                MediaStore.setIncludePending(uri)
            } else {
                uri
            }
        return resolver.query(collection, rowsProjection(scan.idsOnly), selection, signal)
            ?.use { it.readPage(scan, after, signal) } ?: throw IOException("MediaStore returned no cursor")
    }

    private fun collection(
        volume: String,
        kind: MediaKind,
    ): Uri =
        when (kind) {
            MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volume)
            MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volume)
        }

    internal suspend fun <T> cancellableQuery(
        lane: CoroutineDispatcher = dispatcher,
        block: (CancellationSignal) -> T,
    ): T =
        withContext(lane) {
            suspendCancellableCoroutine { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                continuation.resumeWith(runCatching { block(signal) })
            }
        }
}

enum class MediaChange { CONTENT, STORAGE }

fun observeMediaChanges(
    context: Context,
    onChange: (MediaChange) -> Unit,
): AutoCloseable {
    val resolver = context.contentResolver
    val observer =
        object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) = onChange(MediaChange.CONTENT)
        }
    val receiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context,
                intent: Intent,
            ) = onChange(MediaChange.STORAGE)
        }
    val storage =
        IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
    resolver.registerContentObserver(Uri.parse("content://media"), true, observer)
    var registered = false
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(receiver, storage, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(receiver, storage)
        }
        registered = true
    } finally {
        if (!registered) resolver.unregisterContentObserver(observer)
    }
    return AutoCloseable {
        try {
            resolver.unregisterContentObserver(observer)
        } finally {
            context.unregisterReceiver(receiver)
        }
    }
}

private fun Cursor.readPage(
    scan: ProviderScan,
    after: Long,
    signal: CancellationSignal,
): List<StagedRow> =
    buildList {
        var previous = after
        while (size < BATCH_SIZE && moveToNext()) {
            signal.throwIfCanceled()
            val rowId = getLong(ROW_ID)
            if (rowId <= previous) throw IOException("MediaStore violated increasing row ID order")
            previous = rowId
            add(
                if (scan.idsOnly) {
                    StagedRow(scan.volume, rowId, scan.kind.code, 0, null, 0, 0, 0, false)
                } else {
                    readRow(scan, rowId)
                },
            )
        }
    }

private fun Cursor.readRow(
    scan: ProviderScan,
    rowId: Long,
): StagedRow {
    val added = getLong(DATE_ADDED)
    val modified = getLong(DATE_MODIFIED)
    val taken = getLong(DATE_TAKEN)
    val captured =
        if (taken != 0L && taken in MIN_DATE_MS..MAX_DATE_MS) {
            taken
        } else {
            added.takeIf { it > 0 }
                ?.coerceAtMost(MAX_DATE_MS / MILLIS_PER_SECOND)?.times(MILLIS_PER_SECOND) ?: 0
        }
    return StagedRow(
        scan.volume,
        rowId,
        scan.kind.code,
        captured,
        if (hasGenerations) getLong(GENERATION_MODIFIED) else null,
        if (hasGenerations) getLong(GENERATION_ADDED) else added,
        modified,
        getLong(SIZE).coerceAtLeast(0),
        true,
        hidden = hidden(),
    )
}

private fun rowsProjection(idsOnly: Boolean): Array<String> {
    if (idsOnly) return arrayOf(MediaColumns._ID)
    val columns =
        arrayOf(
            MediaColumns._ID,
            MediaColumns.DATE_TAKEN,
            MediaColumns.DATE_ADDED,
            MediaColumns.DATE_MODIFIED,
            MediaColumns.SIZE,
            MediaColumns.IS_PENDING,
        )
    return if (hasGenerations) {
        columns + arrayOf(MediaColumns.GENERATION_MODIFIED, MediaColumns.GENERATION_ADDED, MediaColumns.IS_TRASHED)
    } else {
        columns
    }
}

private val hasGenerations: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

private fun Cursor.authorizeRow(
    ref: MediaRef,
    incarnation: MediaIncarnation,
): Outcome<Unit> =
    when {
        !moveToFirst() -> Outcome.Error(Failure.MISSING)
        hidden() || !matchesRevision(ref, incarnation) -> Outcome.Error(Failure.STALE)
        else -> Outcome.Ok(Unit)
    }

private fun Cursor.matchesRevision(
    ref: MediaRef,
    incarnation: MediaIncarnation,
): Boolean {
    val revision = ref.revision
    val added = getLong(if (hasGenerations) GENERATION_ADDED else DATE_ADDED)
    return added == incarnation.added && getLong(DATE_MODIFIED) == revision.modifiedSeconds &&
        getLong(SIZE).coerceAtLeast(0) == revision.bytes &&
        (!hasGenerations || getLong(GENERATION_MODIFIED) == revision.generation)
}

private fun Cursor.hidden(): Boolean = getInt(IS_PENDING) != 0 || (hasGenerations && getInt(IS_TRASHED) != 0)

private const val ROW_ID = 0
private const val DATE_TAKEN = 1
private const val DATE_ADDED = 2
private const val DATE_MODIFIED = 3
private const val SIZE = 4
private const val IS_PENDING = 5
private const val GENERATION_MODIFIED = 6
private const val GENERATION_ADDED = 7
private const val IS_TRASHED = 8

private const val BATCH_SIZE = 256
private const val MIN_DATE_MS = -62135596800000L
private const val MAX_DATE_MS = 253402300799999L
private const val MILLIS_PER_SECOND = 1000L
