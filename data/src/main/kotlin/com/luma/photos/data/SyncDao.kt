package com.luma.photos.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
internal interface SyncDao {
    @Query("SELECT * FROM sync_checkpoint WHERE volume = :volume AND kind = :kind")
    suspend fun checkpoint(
        volume: String,
        kind: Int,
    ): Checkpoint?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun save(checkpoint: Checkpoint)

    @Query("DELETE FROM sync_checkpoint WHERE kind IN (:kinds)")
    suspend fun invalidateCheckpoints(kinds: List<Int>)

    @Query(
        """
        DELETE FROM sync_checkpoint WHERE volume = :volume AND kind != :kind AND EXISTS (
            SELECT 1 FROM scan_stage AS s JOIN media AS m ON m.volume = s.volume AND m.rowId = s.rowId
            WHERE s.volume = :volume AND s.kind = :kind AND s.detailed = 1 AND m.kind = sync_checkpoint.kind
        )
        """,
    )
    suspend fun invalidateDisplacedKinds(
        volume: String,
        kind: Int,
    )

    @Query("DELETE FROM scan_stage")
    suspend fun clearStage()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun stage(rows: List<StagedRow>)

    @Query(
        """
        DELETE FROM media WHERE volume = :volume AND kind = :kind AND NOT EXISTS
            (SELECT 1 FROM scan_stage AS s WHERE s.volume = media.volume AND s.rowId = media.rowId
                AND s.kind = media.kind)
        """,
    )
    suspend fun reconcile(
        volume: String,
        kind: Int,
    )

    @Query(
        """
        UPDATE media SET ($MEDIA_FIELDS) = ($STAGED_FIELDS)
        WHERE volume = :volume AND rowId IN
            (SELECT rowId FROM scan_stage WHERE volume = :volume AND kind = :kind AND detailed = 1)
            AND ($MEDIA_FIELDS) IS NOT ($STAGED_FIELDS)
        """,
    )
    suspend fun updateExisting(
        volume: String,
        kind: Int,
        epoch: String,
        selection: String?,
    ): Int

    @Query(
        """
        INSERT OR IGNORE INTO media
            (volume, rowId, kind, capturedMs, providerEpoch, generation, incarnation,
                modifiedSeconds, bytes, selection, hidden)
        SELECT volume, rowId, kind, capturedMs, :epoch, generation, incarnation,
                modifiedSeconds, bytes, :selection, hidden
        FROM scan_stage WHERE volume = :volume AND kind = :kind AND detailed = 1
        """,
    )
    suspend fun insertNew(
        volume: String,
        kind: Int,
        epoch: String,
        selection: String?,
    )
}

private const val MEDIA_FIELDS =
    "kind, capturedMs, providerEpoch, generation, incarnation, modifiedSeconds, bytes, selection, hidden"

private const val STAGED_FIELDS =
    "SELECT s.kind, s.capturedMs, :epoch, s.generation, s.incarnation, " +
        "s.modifiedSeconds, s.bytes, :selection, s.hidden " +
        "FROM scan_stage AS s WHERE s.volume = media.volume AND s.rowId = media.rowId"
