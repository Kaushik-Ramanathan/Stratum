package com.stratum.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import com.stratum.data.model.SessionEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SessionDao {
    @Insert
    suspend fun insert(session: SessionEntity)

    @Query("DELETE FROM sessions WHERE id = :id")
    suspend fun deleteSessionRow(id: String): Int

    @Query("DELETE FROM corrections WHERE sessionId = :id")
    suspend fun deleteSessionCorrections(id: String)

    // Some corrections belong to model initialization and have no user session.
    @Transaction
    suspend fun deleteSession(id: String) {
        if (deleteSessionRow(id) != 0) deleteSessionCorrections(id)
    }

    @Query("SELECT * FROM sessions ORDER BY startTime DESC")
    fun getAllSessions(): Flow<List<SessionEntity>>

    @Query("SELECT * FROM sessions WHERE id = :id LIMIT 1")
    suspend fun getSessionById(id: String): SessionEntity?

    @Query("SELECT * FROM sessions WHERE endTime IS NULL ORDER BY startTime DESC LIMIT 1")
    suspend fun getActiveSession(): SessionEntity?

    @Query("UPDATE sessions SET imageCount = imageCount + :images, detectionCount = detectionCount + :detections, correctionCount = correctionCount + :corrections WHERE id = :sessionId")
    suspend fun updateCounts(sessionId: String, images: Int, detections: Int, corrections: Int)

    @Query("UPDATE sessions SET exported = 1 WHERE id = :id")
    suspend fun markAsExported(id: String)

    @Query("UPDATE sessions SET notes = :notes WHERE id = :id")
    suspend fun updateNotes(id: String, notes: String)
}
