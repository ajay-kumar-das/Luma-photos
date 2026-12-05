package com.luma.photos.engine

import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaAccessPolicy
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.Revision
import com.luma.photos.core.ThumbnailRequest
import com.luma.photos.core.ThumbnailSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailSessionTest {
    private val scope = AccessScope(1, AccessKind.SELECTED)
    private val request =
        ThumbnailRequest(
            MediaRef(MediaId("external_primary", 1), Revision("provider", 1, 0, 1)),
            ThumbnailSize(100, 100),
            scope,
        )
    private val access = FakeAccess(scope)
    private val discarded = mutableListOf<Image>()
    private val session = ThumbnailSession(access, scope, 4, Image::bytes, { discarded.add(it) })

    @Test
    fun boundedThumbnailChurnAndCriticalTrim() =
        runBlocking {
            val budget = 8L * 1024 * 1024
            val image = Image(256L * 256 * 4)
            val catalog = ThumbnailSession(access, scope, budget, Image::bytes) {}
            var decodes = 0

            suspend fun visit(row: Long) {
                val ref = request.ref.copy(id = request.ref.id.copy(rowId = row))
                catalog.load(request.copy(ref = ref)) {
                    decodes++
                    Outcome.Ok(image)
                }
            }
            for (row in 1L..30_000L) visit(row)
            assertEquals(budget, catalog.cachedBytes)
            for (row in 30_000L downTo 29_969L) visit(row)
            assertEquals(30_000, decodes)
            catalog.resizeCache(0)
            assertEquals(0L, catalog.cachedBytes)
            visit(30_000)
            assertEquals(30_001, decodes)
            catalog.close()
        }

    @Test
    fun authorizesEveryCacheHitAndNeverDiscardsPublishedImages() =
        runBlocking {
            val image = Image()
            assertSame(image, (session.load(request) { Outcome.Ok(image) } as Outcome.Ok).value)
            assertSame(image, (session.load(request) { error("Expected cached bitmap") } as Outcome.Ok).value)
            access.allowed = false
            assertEquals(Outcome.Error(Failure.DENIED), session.load(request) { error("Access denied") })
            access.allowed = true
            val replacement = Image(2)
            assertSame(replacement, (session.load(request) { Outcome.Ok(replacement) } as Outcome.Ok).value)
            session.resizeCache(0)
            session.close()
            assertTrue(discarded.isEmpty())
        }

    @Test
    fun discardsUnpublishedImageWhenMembershipChangesDuringDecode() =
        runBlocking {
            val image = Image()
            val result =
                session.load(request) {
                    access.allowed = false
                    Outcome.Ok(image)
                }
            assertEquals(Outcome.Error(Failure.DENIED), result)
            assertEquals(listOf(image), discarded)
        }

    @Test
    fun recognizesChangedPolicyEpochEvenBeforeInvalidationCallback() =
        runBlocking {
            val image = Image()
            val result =
                session.load(request) {
                    access.current = scope.copy(epoch = 2)
                    Outcome.Ok(image)
                }
            assertEquals(Outcome.Error(Failure.STALE), result)
            assertEquals(listOf(image), discarded)
        }

    @Test
    fun invalidationCancelsOldRequestsAndRejectsOldEntries() =
        runBlocking {
            assertEquals(Outcome.Ok(Image()), session.load(request) { Outcome.Ok(Image()) })
            val other = request.copy(size = ThumbnailSize(50, 50))
            val held =
                async(start = CoroutineStart.UNDISPATCHED) {
                    session.load(other) { awaitCancellation() }
                }
            access.current = scope.copy(epoch = 2)
            session.updateAccess(access.current)
            held.join()
            assertTrue(held.isCancelled)
            assertEquals(Outcome.Error(Failure.STALE), session.load(request) { error("Old epoch") })
            val next = request.copy(scope = access.current)
            val newImage = Image(2)
            assertSame(newImage, (session.load(next) { Outcome.Ok(newImage) } as Outcome.Ok).value)
            assertTrue(discarded.isEmpty())
        }

    @Test
    fun duplicateDoesNotStartAnotherDecodeAndReservationRecovers() =
        runBlocking {
            val image = Image()
            val release = CompletableDeferred<Unit>()
            val first =
                async(start = CoroutineStart.UNDISPATCHED) {
                    session.load(request) {
                        release.await()
                        Outcome.Ok(image)
                    }
                }
            assertEquals(Outcome.Error(Failure.RETRYABLE), session.load(request) { error("Duplicate decode") })
            release.complete(Unit)
            assertEquals(Outcome.Ok(image), first.await())
            assertEquals(Outcome.Ok(image), session.load(request) { error("Expected cached bitmap") })
        }

    @Test
    fun closesWhilePublicationAuthorizationIsSuspended() =
        runBlocking {
            val image = Image()
            val held =
                async(start = CoroutineStart.UNDISPATCHED) {
                    session.load(request) {
                        access.wait = true
                        Outcome.Ok(image)
                    }
                }
            session.close()
            held.join()
            assertTrue(held.isCancelled)
            assertEquals(listOf(image), discarded)
        }

    @Test
    fun reusedProviderIdCannotUseOlderBitmapOrPublishAnInFlightIncarnation() =
        runBlocking {
            val original = request.copy(ref = request.ref.copy(incarnation = MediaIncarnation(MediaKind.IMAGE, 1)))
            val newer = original.copy(ref = original.ref.copy(incarnation = MediaIncarnation(MediaKind.VIDEO, 2)))
            access.expected = original.ref
            val first = Image()
            assertSame(first, (session.load(original) { Outcome.Ok(first) } as Outcome.Ok).value)
            access.expected = newer.ref
            assertEquals(Outcome.Error(Failure.STALE), session.load(original) { error("Stale cache hit") })
            val rejected = Image(2)
            val raced =
                session.load(newer) {
                    access.expected = original.ref
                    Outcome.Ok(rejected)
                }
            assertEquals(Outcome.Error(Failure.STALE), raced)
            assertEquals(listOf(rejected), discarded)
            access.expected = newer.ref
            val replacement = Image(3)
            assertSame(replacement, (session.load(newer) { Outcome.Ok(replacement) } as Outcome.Ok).value)
        }

    private data class Image(val bytes: Long = 1)

    private class FakeAccess(var current: AccessScope) : MediaAccessPolicy {
        var allowed = true
        var wait = false
        var expected: MediaRef? = null

        override suspend fun scope() = current

        override suspend fun authorize(
            ref: MediaRef,
            scope: AccessScope,
        ): Outcome<Unit> {
            if (wait) awaitCancellation()
            return when {
                !allowed -> Outcome.Error(Failure.DENIED)
                expected != null && expected != ref -> Outcome.Error(Failure.STALE)
                else -> Outcome.Ok(Unit)
            }
        }
    }
}
