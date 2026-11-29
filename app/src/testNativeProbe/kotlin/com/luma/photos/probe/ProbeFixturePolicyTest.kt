package com.luma.photos.probe

import com.luma.photos.core.AccessKind
import com.luma.photos.core.AccessScope
import com.luma.photos.core.Failure
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaRef
import com.luma.photos.core.Outcome
import com.luma.photos.core.Revision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ProbeFixturePolicyTest {
    private val owner = "com.luma.photos.nativeprobe"
    private val path = bundledFixturePath(owner)
    private val manifest = testManifest()
    private val rows =
        manifest.entries.values.mapIndexed { index, spec ->
            val id = MediaId(FIXTURE_VOLUME, index.toLong() + 1)
            val ref = MediaRef(id, Revision("provider", 1, 1, spec.bytes.toLong()))
            FixtureRow(ref, spec.name, owner, path, false)
        }

    @Test
    fun fullBatchRequiresEveryExactPublishedIdentity() {
        assertEquals(rows, manifest.fullBatch(rows.reversed(), owner, path))
        assertNull(manifest.fullBatch(rows.dropLast(1), owner, path))
        assertNull(manifest.fullBatch(rows + rows.first(), owner, path))
        assertNull(manifest.fullBatch(rows.dropLast(1) + rows.first(), owner, path))
        assertNull(manifest.fullBatch(replaceFirst { it.copy(pending = true) }, owner, path))
        assertNull(manifest.fullBatch(replaceFirst { it.copy(name = "other.jpg") }, owner, path))
    }

    @Test
    fun rejectsForeignVolumeOwnerAndSharedPath() {
        val first = rows.first()
        val foreign = first.ref.copy(id = first.ref.id.copy(volume = "foreign"))
        assertNull(manifest.fullBatch(replaceFirst { it.copy(ref = foreign) }, owner, path))
        assertNull(manifest.fullBatch(replaceFirst { it.copy(owner = "foreign") }, owner, path))
        assertNull(manifest.fullBatch(replaceFirst { it.copy(path = "Pictures/LumaPhase0/") }, owner, path))
        assertThrows(IOException::class.java) {
            installableFixtureRows(replaceFirst { it.copy(owner = "foreign") }, manifest, owner, path)
        }
    }

    @Test
    fun selectedAndRevokedAccessCannotStartOrUseBenchmark() {
        val full = AccessScope(1, AccessKind.FULL)
        val selected = full.copy(kind = AccessKind.SELECTED)
        val denied = ProbeAccessSnapshot(selected).rejects(selected, AccessKind.SELECTED)
        assertEquals(Outcome.Error(Failure.DENIED), denied)
        val snapshot = ProbeAccessSnapshot(full, rows.associateBy { it.ref.id })
        assertNull(snapshot.rejects(full, AccessKind.FULL))
        assertEquals(Outcome.Error(Failure.DENIED), snapshot.rejects(full, AccessKind.SELECTED))
        assertEquals(Outcome.Error(Failure.STALE), snapshot.rejects(full.copy(epoch = 0), AccessKind.FULL))
        val first = rows.first()
        assertEquals(first, snapshot.expected(first.ref))
        assertNull(snapshot.expected(first.ref.copy(revision = first.ref.revision.copy(generation = 2))))
    }

    @Test
    fun finalBatchRejectsEarlierFixtureChangeAndMissingMembership() {
        val snapshot = ProbeAccessSnapshot(AccessScope(1, AccessKind.FULL), rows.associateBy { it.ref.id })
        assertEquals(Outcome.Ok(Unit), snapshot.confirmRows(rows.reversed()))
        assertEquals(Outcome.Error(Failure.STALE), snapshot.confirmRows(rows.drop(1)))
        val changed =
            replaceFirst { row ->
                row.copy(ref = row.ref.copy(revision = row.ref.revision.copy(generation = 2)))
            }
        assertEquals(Outcome.Error(Failure.STALE), snapshot.confirmRows(changed))
    }

    @Test
    fun partialImportRestartsPendingAndPreservesVerifiedPublishedRows() {
        val existing = installableFixtureRows(rows.take(1), manifest, owner, path)
        assertTrue(fixtureToWrite(existing[rows.last().name]) { error("Missing row was read") })
        assertTrue(fixtureToWrite(rows.first().copy(pending = true)) { error("Pending row was reused") })
        assertFalse(fixtureToWrite(rows.first()) { true })
        assertThrows(IOException::class.java) { fixtureToWrite(rows.first()) { false } }
    }

    @Test
    fun cleanupSkipsCorruptRowsAndRowsChangedAfterVerification() {
        val row = rows.first()
        assertFalse(
            removeVerifiedFixture(row, { false }, { error("Invalid row was queried") }, { error("Invalid delete") }),
        )
        assertFalse(removeVerifiedFixture(row, { true }, { row.copy(owner = "foreign") }, { error("Stale delete") }))
        assertTrue(removeVerifiedFixture(row, { true }, { row }, { true }))
    }

    @Test
    fun benchmarkIntentRequiresExplicitDatasetAndValidRunId() {
        val runId = "2bf601b2-9ef8-48c1-b781-ca6c0e4f0af1"
        assertEquals(runId, requestedBenchmark(FIXTURE_DATASET, runId))
        assertNull(requestedBenchmark(null, runId))
        assertNull(requestedBenchmark("shared", runId))
        assertNull(requestedBenchmark(FIXTURE_DATASET, "invalid"))
    }

    private fun replaceFirst(change: (FixtureRow) -> FixtureRow) = listOf(change(rows.first())) + rows.drop(1)
}
