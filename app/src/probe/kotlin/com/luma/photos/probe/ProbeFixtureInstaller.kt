package com.luma.photos.probe

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/** Repairs unpublished fixtures in place and preserves every published original. */
internal class ProbeFixtureInstaller(private val store: ProbeFixtureStore) {
    suspend fun install() =
        edit {
            val rows = store.rows(includePending = true)
            val records = installableFixtureRows(rows, store.manifest, store.owner, store.path)
            readFixtureArchive(store.openArchive(), store.manifest, checkActive) { spec, content ->
                val existing = records[spec.name]
                val pending =
                    fixtureToWrite(existing) { row ->
                        store.matchesContent(row, spec, checkActive = checkActive)
                    }
                if (pending) {
                    val row = existing ?: store.insertPending(spec)
                    store.writePending(row, content)
                    checkActive()
                    val saved = store.row(row.ref.id, includePending = true)
                    if (saved == null || !saved.pending ||
                        !store.matchesContent(saved, spec, checkActive = checkActive)
                    ) {
                        throw IOException("Pending fixture did not retain verified content")
                    }
                    checkActive()
                    store.publish(saved)
                }
            }
        }

    suspend fun cleanup(): Int =
        edit {
            val entries = store.manifest.entries
            store.rows(includePending = true).count { row ->
                checkActive()
                val spec = entries[row.name]
                spec != null && store.deleteVerified(row, spec, checkActive)
            }
        }

    private suspend fun <T> edit(operation: FixtureEdit.() -> T): T =
        withContext(Dispatchers.IO) {
            // Serialize install and removal without queuing a second maintenance operation.
            if (!mutationActive.compareAndSet(false, true)) throw IOException("Fixture maintenance already running")
            try {
                val context = currentCoroutineContext()
                FixtureEdit(context::ensureActive).operation()
            } finally {
                mutationActive.set(false)
            }
        }

    private class FixtureEdit(val checkActive: () -> Unit)

    private companion object {
        val mutationActive = AtomicBoolean()
    }
}

internal fun installableFixtureRows(
    rows: List<FixtureRow>,
    manifest: ProbeFixtureManifest,
    owner: String,
    path: String,
): Map<String, FixtureRow> {
    val records = rows.associateBy { it.name }
    val ids = rows.map { it.ref.id }.toSet()
    val unexpected = rows.any { !it.isAt(owner, path) || it.name !in manifest.entries }
    if (records.size != rows.size || ids.size != rows.size || unexpected) {
        throw IOException("Unexpected row in the fixture directory")
    }
    return records
}

internal fun fixtureToWrite(
    existing: FixtureRow?,
    matchesContent: (FixtureRow) -> Boolean,
): Boolean {
    if (existing == null || existing.pending) return true
    // Only a slot that was already pending can be rewritten.
    if (!matchesContent(existing)) throw IOException("Published fixture content has changed")
    return false
}
