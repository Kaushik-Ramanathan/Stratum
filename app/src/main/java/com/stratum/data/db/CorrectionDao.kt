package com.stratum.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.stratum.data.model.CorrectionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CorrectionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(correction: CorrectionEntity)

    @Query("SELECT * FROM corrections ORDER BY timestamp DESC")
    fun getAllCorrections(): Flow<List<CorrectionEntity>>

    @Query("SELECT * FROM corrections ORDER BY timestamp DESC")
    suspend fun getAllCorrectionsOnce(): List<CorrectionEntity>

    @Query("SELECT * FROM corrections WHERE sessionId = :sessionId ORDER BY timestamp DESC")
    suspend fun getCorrectionsBySessionId(sessionId: String): List<CorrectionEntity>

    @Query("SELECT * FROM corrections WHERE usedInTraining = 0")
    suspend fun getUnusedCorrections(): List<CorrectionEntity>

    @Query("SELECT COUNT(*) FROM corrections")
    suspend fun getCorrectionCount(): Int

    @Query("SELECT COUNT(*) FROM corrections WHERE usedInTraining = 0")
    suspend fun getUnusedCorrectionCount(): Int

    @Query("SELECT COUNT(*) FROM corrections WHERE usedInTraining = 0")
    fun observeUnusedCount(): Flow<Int>

    @Query("UPDATE corrections SET usedInTraining = 1 WHERE usedInTraining = 0")
    suspend fun markCorrectionsAsUsed()

    @Query("UPDATE corrections SET usedInTraining = 1 WHERE id = :id")
    suspend fun markCorrectionUsed(id: String)

    @Query("DELETE FROM corrections WHERE id = :id")
    suspend fun deleteCorrectionById(id: String)

    @Query("SELECT * FROM corrections WHERE timestamp > :timestamp ORDER BY timestamp DESC")
    suspend fun getCorrectionsAfterTimestamp(timestamp: Long): List<CorrectionEntity>
}
