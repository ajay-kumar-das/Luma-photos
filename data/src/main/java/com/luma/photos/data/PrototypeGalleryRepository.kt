package com.luma.photos.data
import android.content.Context
import android.provider.MediaStore
import com.luma.photos.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Temporary single-volume adapter, not the final Room-backed catalog. */
class PrototypeGalleryRepository(context: Context): MediaRepository {
    private val app = context.applicationContext
    private val permissions = MediaPermissionReader(app)
    private val source = MediaStorePageSource(app)
    override suspend fun access() = permissions.access()
    override suspend fun page(filter: Filter, cursor: Cursor?, limit: Int): Outcome<Page<MediaSummary>> = withContext(Dispatchers.IO.limitedParallelism(2)) {
        if (permissions.access() == Access.DENIED) return@withContext Outcome.Error(Failure.DENIED)
        if (filter != Filter()) return@withContext Outcome.Error(Failure.UNSUPPORTED)
        if (cursor != null && (cursor.catalogRevision != 0L || cursor.id.volume != MediaStore.VOLUME_EXTERNAL_PRIMARY)) return@withContext Outcome.Error(Failure.STALE_CURSOR)
        try {
            val rows = source.read(MediaStore.VOLUME_EXTERNAL_PRIMARY,cursor?.capturedMs?.div(1000),cursor?.id?.rowId,limit)
            Outcome.Ok(MediaPaging.pageOf(rows,limit,0))
        } catch (e: SecurityException) { Outcome.Error(Failure.DENIED) }
        catch (e: android.database.SQLException) { Outcome.Error(Failure.RETRYABLE) }
    }
    override suspend fun reconcile(): Outcome<Unit> = Outcome.Error(Failure.UNSUPPORTED)
}
