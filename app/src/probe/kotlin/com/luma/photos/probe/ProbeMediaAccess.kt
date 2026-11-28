package com.luma.photos.probe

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

private const val PATH_COLUMN = 2
private const val NAME_COLUMN = 3
private const val OWNER_COLUMN = 4

internal class ProbeMediaAccess(private val context: Context) : MediaAccessPolicy {
    private val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val bundledPath = bundledFixturePath(context.packageName)
    private val expectedNames = (0 until MAX_FIXTURES).mapTo(mutableSetOf(), ::fixtureName)
    val permissions = ProbePhotoPermissions(Build.VERSION.SDK_INT)

    @Volatile
    var current = AccessScope(0, AccessKind.DENIED)
        private set

    fun refresh(visible: Boolean): AccessScope {
        current = AccessScope(current.epoch + 1, if (visible) permission() else AccessKind.DENIED)
        return current
    }

    private fun permission(): AccessKind = permissions.scope(::granted)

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
                scope != current || ref.id.volume != MediaStore.VOLUME_EXTERNAL_PRIMARY -> Outcome.Error(Failure.STALE)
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
                    arrayOf(
                        MediaStore.Images.Media.SIZE,
                        MediaStore.Images.Media.DATE_MODIFIED,
                        MediaStore.Images.Media.RELATIVE_PATH,
                        MediaStore.Images.Media.DISPLAY_NAME,
                        MediaStore.Images.Media.OWNER_PACKAGE_NAME,
                    ),
                    null,
                    null,
                ).use { cursor ->
                    cursor != null && cursor.moveToFirst() &&
                        cursor.getString(PATH_COLUMN) == bundledPath &&
                        cursor.getString(NAME_COLUMN) in expectedNames &&
                        cursor.getString(OWNER_COLUMN) == context.packageName &&
                        cursor.getLong(0) == ref.revision.bytes && cursor.getLong(1) == ref.revision.modifiedSeconds
                }
            if (matches) Outcome.Ok(Unit) else Outcome.Error(Failure.STALE)
        } catch (_: SecurityException) {
            Outcome.Error(Failure.DENIED)
        }

    suspend fun fixtures(): List<MediaRef> =
        withContext(Dispatchers.IO) {
            try {
                readFixtures(bundledPath).takeIf { it.size == MAX_FIXTURES }.orEmpty()
            } catch (_: SecurityException) {
                emptyList()
            }
        }

    private fun readFixtures(path: String): List<MediaRef> =
        context.contentResolver.query(
            collection,
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_MODIFIED,
                MediaStore.Images.Media.DISPLAY_NAME,
            ),
            Bundle().apply {
                putString(
                    ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND " +
                        "${MediaStore.Images.Media.OWNER_PACKAGE_NAME} = ?",
                )
                putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(path, context.packageName))
                putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(MediaStore.Images.Media.DISPLAY_NAME))
                putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_ASCENDING)
            },
            null,
        ).use { cursor ->
            buildList {
                val names = mutableSetOf<String>()
                while (cursor?.moveToNext() == true) {
                    val name = cursor.getString(NAME_COLUMN)
                    if (name !in expectedNames || !names.add(name)) return emptyList()
                    val id = MediaId(MediaStore.VOLUME_EXTERNAL_PRIMARY, cursor.getLong(0))
                    add(MediaRef(id, Revision("fixture", null, cursor.getLong(2), cursor.getLong(1))))
                }
            }
        }
}
