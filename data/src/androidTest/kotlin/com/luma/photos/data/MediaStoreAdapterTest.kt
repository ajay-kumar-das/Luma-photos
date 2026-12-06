package com.luma.photos.data

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaKind
import com.luma.photos.core.Outcome
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MediaStoreAdapterTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val adapter = AndroidMediaCatalog(context)
    private val primary = MediaStore.VOLUME_EXTERNAL_PRIMARY

    @Test
    fun projectionAndAuthorizationFollowTheRealProvider() =
        runBlocking {
            assertTrue(primary in adapter.provider.volumes())
            assertTrue(MediaStore.VOLUME_INTERNAL in adapter.provider.volumes())
            assertTrue(adapter.provider.snapshot(MediaStore.VOLUME_INTERNAL).version.isNotBlank())
            val resolver = context.contentResolver
            val collection = MediaStore.Images.Media.getContentUri(primary)
            val values =
                ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "catalog-adapter-fixture.jpg")
                    put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/LumaCatalogTests")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            val uri = checkNotNull(resolver.insert(collection, values))
            try {
                val id = ContentUris.parseId(uri)
                val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                try {
                    checkNotNull(resolver.openOutputStream(uri)).use { stream ->
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, stream))
                    }
                } finally {
                    bitmap.recycle()
                }
                assertTrue(adapter.provider.requireFixture(primary, id).hidden)
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                val row = adapter.provider.requireFixture(primary, id)
                assertFalse(row.hidden)
                assertTrue(row.bytes > 0)
                val snapshot = adapter.provider.snapshot(primary)
                assertEquals(Build.VERSION.SDK_INT >= 30, row.generation != null)
                val item =
                    MediaRow(
                        primary, id, row.kind, row.capturedMs, snapshot.version, row.generation,
                        row.incarnation, row.modifiedSeconds, row.bytes, null, row.hidden,
                    ).item()
                val ref = item.summary.ref
                assertEquals(Outcome.Ok(Unit), adapter.authorize(ref))
                verifyCatalog(item.position)
                checkPhotoInfoReads(adapter, resolver, ref)
                val stale = ref.copy(revision = ref.revision.copy(bytes = row.bytes + 1))
                assertEquals(Outcome.Error(Failure.STALE), adapter.authorize(stale))
                val original = checkNotNull(ref.incarnation)
                val reused = ref.copy(incarnation = original.copy(added = original.added + 1))
                assertEquals(Outcome.Error(Failure.STALE), adapter.authorize(reused))
                val wrongKind = ref.copy(incarnation = original.copy(kind = MediaKind.VIDEO))
                assertTrue(adapter.authorize(wrongKind) is Outcome.Error)
                assertEquals(Outcome.Error(Failure.STALE), adapter.authorize(ref.copy(incarnation = null)))
                if (Build.VERSION.SDK_INT >= 30) {
                    val trash = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, 1) }
                    resolver.update(uri, trash, null, null)
                    assertTrue(adapter.provider.requireFixture(primary, id).hidden)
                }
            } finally {
                resolver.delete(uri, null, null)
            }
        }

    @Test
    fun cancellationInterruptsNativeWorkAndObserverReceivesProviderEvents() =
        runBlocking {
            val entered = CompletableDeferred<Unit>()
            val cancelled = CountDownLatch(1)
            val query =
                async {
                    adapter.cancellableQuery { signal ->
                        signal.setOnCancelListener { cancelled.countDown() }
                        entered.complete(Unit)
                        check(cancelled.await(5, TimeUnit.SECONDS))
                        signal.throwIfCanceled()
                    }
                }
            withTimeout(5000) { entered.await() }
            query.cancelAndJoin()
            assertEquals(0L, cancelled.count)

            val changed = CompletableDeferred<Unit>()
            observeMediaChanges(context) { changed.complete(Unit) }.use {
                context.contentResolver.notifyChange(MediaStore.Images.Media.getContentUri(primary), null)
                withTimeout(5000) { changed.await() }
            }
        }

    private suspend fun verifyCatalog(position: TimelinePosition) {
        val database = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
        try {
            val scope = CatalogAccess(AccessKind.FULL, AccessKind.DENIED)
            val sync = CatalogSynchronizer(database, adapter.provider) { scope }
            val view = (sync.synchronize(scope, "fixture") { true } as Outcome.Ok).value
            val rows = database.timeline().rows(TimelineQuery(view).exact(position))
            assertEquals(position, rows.single().item().position)
        } finally {
            database.close()
        }
    }
}
