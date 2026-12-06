package com.luma.photos.data

import android.content.Context
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.luma.photos.core.CatalogItem
import com.luma.photos.core.MediaId
import com.luma.photos.core.MediaIncarnation
import com.luma.photos.core.MediaKind
import com.luma.photos.core.MediaRef
import com.luma.photos.core.MediaSummary
import com.luma.photos.core.ProviderSnapshot
import com.luma.photos.core.Revision

@Entity(
    tableName = "media",
    primaryKeys = ["volume", "rowId"],
    indices = [
        Index(
            value = ["capturedMs", "volume", "rowId"],
            orders = [Index.Order.DESC, Index.Order.ASC, Index.Order.DESC],
        ),
        Index(value = ["volume", "kind"]),
        Index(value = ["volume", "kind", "hidden", "capturedMs", "rowId"], name = "media_date_full"),
        Index(value = ["volume", "kind", "hidden", "selection", "capturedMs", "rowId"], name = "media_date_selected"),
    ],
)
internal data class MediaRow(
    val volume: String,
    val rowId: Long,
    val kind: Int,
    val capturedMs: Long,
    val providerEpoch: String,
    val generation: Long?,
    val incarnation: Long,
    val modifiedSeconds: Long,
    val bytes: Long,
    val selection: String?,
    val hidden: Boolean,
) {
    fun item(): CatalogItem {
        val mediaKind = if (kind == IMAGE_KIND) MediaKind.IMAGE else MediaKind.VIDEO
        val revision = Revision(providerEpoch, generation, modifiedSeconds, bytes)
        val ref = MediaRef(MediaId(volume, rowId), revision, MediaIncarnation(mediaKind, incarnation))
        return CatalogItem(MediaSummary(ref, capturedMs, mediaKind))
    }
}

@Entity(tableName = "sync_checkpoint", primaryKeys = ["volume", "kind"])
internal data class Checkpoint(
    val volume: String,
    val kind: Int,
    val version: String,
    val generation: Long?,
) {
    fun snapshot() = ProviderSnapshot(version, generation)
}

@Entity(tableName = "scan_stage", primaryKeys = ["volume", "rowId"], indices = [Index(value = ["volume", "kind"])])
internal data class StagedRow(
    val volume: String,
    val rowId: Long,
    val kind: Int,
    val capturedMs: Long,
    val generation: Long?,
    val incarnation: Long,
    val modifiedSeconds: Long,
    val bytes: Long,
    val detailed: Boolean,
    val hidden: Boolean = false,
)

internal const val IMAGE_KIND = 0
internal const val VIDEO_KIND = 1

internal val MediaKind.code: Int get() = if (this == MediaKind.IMAGE) IMAGE_KIND else VIDEO_KIND

private const val CHECKPOINT_VERSION = 3
private const val CATALOG_VERSION = 4

@Database(
    entities = [MediaRow::class, Checkpoint::class, StagedRow::class],
    version = CATALOG_VERSION,
    exportSchema = true,
)
abstract class CatalogDatabase : RoomDatabase() {
    internal abstract fun timeline(): TimelineDao

    internal abstract fun sync(): SyncDao

    companion object {
        internal val migration1To2 =
            object : Migration(1, 2) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE INDEX IF NOT EXISTS index_media_capturedMs_volume_rowId " +
                            "ON media(capturedMs DESC, volume ASC, rowId DESC)",
                    )
                }
            }

        internal val migration2To3 =
            object : Migration(2, CHECKPOINT_VERSION) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    // Version 2 could keep a full checkpoint after writing a selected scan.
                    db.execSQL("DELETE FROM sync_checkpoint")
                }
            }

        internal val migration3To4 =
            object : Migration(CHECKPOINT_VERSION, CATALOG_VERSION) {
                override fun migrate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE INDEX media_date_full ON media(volume,kind,hidden,capturedMs,rowId)")
                    db.execSQL(
                        "CREATE INDEX media_date_selected ON media(volume,kind,hidden,selection,capturedMs,rowId)",
                    )
                }
            }

        fun open(context: Context): CatalogDatabase =
            Room
                .databaseBuilder(context.applicationContext, CatalogDatabase::class.java, "media-catalog.db")
                .addMigrations(migration1To2, migration2To3, migration3To4)
                .build()
    }
}
