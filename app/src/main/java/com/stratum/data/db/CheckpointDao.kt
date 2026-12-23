package com.stratum.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.stratum.data.model.CheckpointEntity

@Dao
interface CheckpointDao {
    @Insert
    suspend fun insert(checkpoint: CheckpointEntity)

    @Query("SELECT * FROM checkpoints WHERE isActive = 1 LIMIT 1")
    suspend fun getActiveCheckpoint(): CheckpointEntity?

    @Query("SELECT * FROM checkpoints ORDER BY version DESC")
    suspend fun getAllCheckpoints(): List<CheckpointEntity>

    @Query("UPDATE checkpoints SET isActive = 0")
    suspend fun deactivateAllCheckpoints()

    @Query("UPDATE checkpoints SET isActive = 1 WHERE id = :id")
    suspend fun activateCheckpoint(id: String)

    @Query("SELECT * FROM checkpoints WHERE id = :id LIMIT 1")
    suspend fun getCheckpointById(id: String): CheckpointEntity?

    @Query("SELECT * FROM checkpoints ORDER BY version DESC LIMIT 1")
    suspend fun getLatestCheckpoint(): CheckpointEntity?

    @Query("DELETE FROM checkpoints WHERE id NOT IN (SELECT id FROM checkpoints ORDER BY version DESC LIMIT :keepCount)")
    suspend fun deleteOldCheckpoints(keepCount: Int)

    @Query("DELETE FROM checkpoints")
    suspend fun deleteAllCheckpoints()
}
