package com.luma.photos.probe

import android.Manifest
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaAccessPolicy
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.Revision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val MAX_FIXTURES = 100
private const val FIXTURE_PATH = "Pictures/LumaPhase0/"

internal class ProbeMediaAccess(private val context: Context) : MediaAccessPolicy {
    private val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    @Volatile
    var current = AccessScope(0, AccessKind.DENIED)
        private set

    fun refresh(visible: Boolean): AccessScope {
        current = AccessScope(current.epoch + 1, if (visible) permission() else AccessKind.DENIED)
        return current
    }

    private fun permission(): AccessKind =
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                granted(Manifest.permission.READ_MEDIA_IMAGES) -> AccessKind.FULL
            Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU &&
                granted(Manifest.permission.READ_EXTERNAL_STORAGE) -> AccessKind.FULL
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ->
                AccessKind.SELECTED
            else -> AccessKind.DENIED
        }

    private fun granted(permission: String): Boolean {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
    }

    override suspend fun scope() = current

    override suspend fun authorize(
        ref: MediaRef,
        scope: AccessScope,
    ): Outcome<Unit> =
        withContext(Dispatchers.IO) {
            when {
                scope != current -> Outcome.Error(Failure.STALE)
                scope.kind != permission() || scope.kind == AccessKind.DENIED -> Outcome.Error(Failure.DENIED)
                else -> checkFixture(ref)
            }
        }

    private fun checkFixture(ref: MediaRef): Outcome<Unit> =
        try {
            val uri = ContentUris.withAppendedId(collection, ref.id.rowId)
            val matches =
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.Images.Media.SIZE, MediaStore.Images.Media.DATE_MODIFIED),
                    fixtureQuery(),
                    null,
                ).use { cursor ->
                    cursor != null && cursor.moveToFirst() &&
                        cursor.getLong(0) == ref.revision.bytes && cursor.getLong(1) == ref.revision.modifiedSeconds
                }
            if (matches) Outcome.Ok(Unit) else Outcome.Error(Failure.STALE)
        } catch (_: SecurityException) {
            Outcome.Error(Failure.DENIED)
        }

    suspend fun fixtures(): List<MediaRef> =
        withContext(Dispatchers.IO) {
            try {
                context.contentResolver.query(
                    collection,
                    arrayOf(
                        MediaStore.Images.Media._ID,
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATE_MODIFIED,
                    ),
                    fixtureQuery().apply {
                        putInt(ContentResolver.QUERY_ARG_LIMIT, MAX_FIXTURES)
                        putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media._ID))
                        putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_ASCENDING)
                    },
                    null,
                ).use { cursor ->
                    buildList {
                        while (size < MAX_FIXTURES && cursor?.moveToNext() == true) {
                            val id = MediaId(MediaStore.VOLUME_EXTERNAL_PRIMARY, cursor.getLong(0))
                            add(MediaRef(id, Revision("fixture", null, cursor.getLong(2), cursor.getLong(1))))
                        }
                    }
                }
            } catch (_: SecurityException) {
                emptyList()
            }
        }

    private fun fixtureQuery() =
        Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.Images.Media.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(FIXTURE_PATH))
        }
}
