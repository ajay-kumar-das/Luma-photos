package com.luma.photos.data

import android.util.Log
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.test.platform.app.InstrumentationRegistry
import com.luma.photos.core.AccessKind
import com.luma.photos.core.CatalogAccess
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ScrubCatalogTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @get:Rule
    val migration = MigrationTestHelper(instrumentation, CatalogDatabase::class.java)

    @Test
    fun sparseSelectedDatesExcludeHiddenDetachedAndDeniedMedia() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, CatalogDatabase::class.java).build()
            try {
                val sql = db.openHelper.writableDatabase
                val recent = LocalDate.parse("2024-04-10")
                val old = recent.minusMonths(1)
                val zone = ZoneId.of("America/New_York")

                fun insert(
                    id: Int,
                    day: LocalDate,
                    membership: String?,
                    volume: String,
                    hidden: Int,
                    kind: Int,
                ) {
                    val time =
                        day
                            .atTime(12, 0)
                            .atZone(zone)
                            .toInstant()
                            .toEpochMilli()
                    sql.execSQL(
                        "INSERT INTO media VALUES (?,?,?,?, 'v',1,1,1,100,?,?)",
                        arrayOf(volume, id, kind, time, membership, hidden),
                    )
                }
                insert(1, old, "grant", "local", 0, 0)
                insert(2, recent, "grant", "local", 0, 0)
                insert(3, recent.plusMonths(1), null, "local", 0, 0)
                insert(4, old.minusMonths(1), "grant", "local", 1, 0)
                insert(5, old.minusMonths(1), "grant", "removed", 0, 0)
                insert(6, old.minusMonths(1), "grant", "local", 0, 1)
                val view = CatalogView(CatalogAccess(AccessKind.SELECTED, AccessKind.DENIED), setOf("local"), "grant")
                val repository = TimelineRepository(db)
                val range = requireNotNull(repository.dateBounds(view, zone))
                assertEquals(old, range.first)
                assertEquals(recent, range.last)
                assertEquals(1L, repository.dateAnchor(view, old.plusDays(2), zone)?.id?.rowId)
                assertEquals(2L, repository.dateAnchor(view, recent.minusDays(2), zone)?.id?.rowId)
                sql.execSQL("DELETE FROM media WHERE rowId=2")
                assertEquals(1L, repository.dateAnchor(view, recent, zone)?.id?.rowId)
                assertNull(repository.dateBounds(view.copy(selection = "revoked"), zone))
            } finally {
                db.close()
            }
        }

    @Test
    fun migrationPreservesThirtyThousandRowsAndReportsIndexCost() {
        val name = "generated-date-index.db"
        try {
            val before =
                migration.createDatabase(name, PREVIOUS).use { db ->
                    db.execSQL(
                        """
                        WITH RECURSIVE ids(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM ids WHERE i<30000)
                        INSERT INTO media SELECT 'external',i,0,i,'v',1,1,1,100,CASE WHEN i%50=0 THEN 'grant' END,0 FROM ids
                        """.trimIndent(),
                    )
                    db.query("PRAGMA page_count").use {
                        it.moveToFirst()
                        it.getLong(0)
                    }
                }
            migration.runMigrationsAndValidate(name, CURRENT, true, CatalogDatabase.migration3To4).use { db ->
                db.query("SELECT COUNT(*) FROM media").use {
                    it.moveToFirst()
                    assertEquals(30000, it.getInt(0))
                }
                val pages =
                    db.query("PRAGMA page_count").use {
                        it.moveToFirst()
                        it.getLong(0)
                    }
                val size =
                    db.query("PRAGMA page_size").use {
                        it.moveToFirst()
                        it.getLong(0)
                    }
                val delta = (pages - before) * size
                Log.i("LumaCatalogBenchmark", "30000 rows: scrubber indexes added $delta database bytes")
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private companion object {
        const val PREVIOUS = 3
        const val CURRENT = 4
    }
}
