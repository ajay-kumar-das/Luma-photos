package com.luma.photos.data

import android.content.ContentResolver
import android.os.ParcelFileDescriptor
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.PhotoInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import java.io.FileNotFoundException
import java.util.concurrent.atomic.AtomicBoolean

internal suspend fun checkPhotoInfoReads(
    adapter: AndroidMediaCatalog,
    resolver: ContentResolver,
    ref: MediaRef,
) {
    val stale = ref.copy(revision = ref.revision.copy(bytes = ref.revision.bytes + 1))
    assertEquals(Outcome.Error(Failure.STALE), adapter.photoInfo(stale) { true }.first())
    val unavailable = adapter.readPhotoInfo(resolver, ref, { true }) { _, _ -> throw FileNotFoundException() }.toList()
    assertEquals(2, unavailable.size)
    assertEquals(unavailable.first(), unavailable.last())
    checkHeldRead(adapter, resolver, ref, revoke = false)
    checkHeldRead(adapter, resolver, ref, revoke = true)
}

private suspend fun checkHeldRead(
    adapter: AndroidMediaCatalog,
    resolver: ContentResolver,
    ref: MediaRef,
    revoke: Boolean,
) = coroutineScope {
    val pipe = ParcelFileDescriptor.createPipe()
    val readDescriptor = pipe[0].fileDescriptor
    val live = AtomicBoolean(true)
    // The duplicate observes bytes available without consuming them. Keep the writer open through cancellation.
    ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(pipe[0].fileDescriptor)).use { observer ->
        ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { writer ->
            writer.write(1)
            assertEquals(1, observer.available())
            val opened = CompletableDeferred<Unit>()
            val indexed = CompletableDeferred<PhotoInfo>()
            val read =
                async {
                    val rows = mutableListOf<Outcome<PhotoInfo>>()
                    adapter.readPhotoInfo(resolver, ref, live::get) { _, _ ->
                        opened.complete(Unit)
                        pipe[0]
                    }.collect {
                        rows.add(it)
                        if (it is Outcome.Ok) indexed.complete(it.value)
                    }
                    rows
                }
            try {
                withTimeout(5000) {
                    assertNotNull(indexed.await().name)
                    opened.await()
                    while (observer.available() != 0) yield()
                    assertEquals(Outcome.Ok(Unit), adapter.authorize(ref))
                    assertFalse(read.isCompleted)
                    if (revoke) {
                        live.set(false)
                        writer.close()
                        assertEquals(Outcome.Error(Failure.STALE), read.await().last())
                    } else {
                        read.cancelAndJoin()
                    }
                }
                assertFalse(readDescriptor.valid())
                val next = withTimeout(5000) { adapter.photoInfo(ref) { true }.toList() }
                assertTrue(next.last() is Outcome.Ok)
                assertNull((next.first() as Outcome.Ok).value.camera)
            } finally {
                writer.close()
                pipe[0].close()
                read.cancelAndJoin()
            }
        }
    }
}
