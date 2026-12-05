package com.luma.photos.data

import com.luma.photos.core.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

/** Exercises the same provider contract against deterministic and platform adapters. */
internal suspend fun CatalogProvider.requireFixture(
    volume: String,
    id: Long,
): StagedRow {
    var previous = 0L
    var fixture: StagedRow? = null
    scan(ProviderScan(volume, MediaKind.IMAGE)) { rows ->
        assertTrue(rows.size in 1..256)
        rows.forEach { row ->
            assertEquals(volume, row.volume)
            assertEquals(IMAGE_KIND, row.kind)
            assertTrue(row.detailed)
            assertTrue(row.rowId > previous)
            previous = row.rowId
            if (row.rowId == id) fixture = row
        }
    }
    return checkNotNull(fixture)
}
