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
    fun item() =
        CatalogItem(
            MediaSummary(
                MediaRef(MediaId(volume, rowId), Revision(providerEpoch, generation, modifiedSeconds, bytes)),
                capturedMs,
                if (kind == IMAGE_KIND) MediaKind.IMAGE else MediaKind.VIDEO,
            ),
            incarnation,
        )
}

@Entity(tableName = "sync_checkpoint", primaryKeys = ["volume", "kind"])
internal data class Checkpoint(val volume: String, val kind: Int, val version: String, val generation: Long?) {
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

@Database(entities = [MediaRow::class, Checkpoint::class, StagedRow::class], version = 2, exportSchema = true)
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

        fun open(context: Context): CatalogDatabase =
            Room.databaseBuilder(context.applicationContext, CatalogDatabase::class.java, "media-catalog.db")
                .addMigrations(migration1To2)
                .build()
    }
}
