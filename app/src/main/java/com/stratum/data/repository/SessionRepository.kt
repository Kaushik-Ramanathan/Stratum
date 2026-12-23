package com.stratum.data.repository

import com.stratum.data.db.SessionDao
import com.stratum.data.model.SessionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

class SessionRepository(private val sessionDao: SessionDao) {

    suspend fun createNewSession(
        workerId: String,
        lat: Double? = null,
        lng: Double? = null,
        locationName: String? = null
    ): SessionEntity = withContext(Dispatchers.IO) {
        val session = SessionEntity(
            id = UUID.randomUUID().toString(),
            workerId = workerId,
            startTime = System.currentTimeMillis(),
            latitude = lat,
            longitude = lng,
            locationName = locationName
        )
        sessionDao.insert(session)
        session
    }

    suspend fun endSession(sessionId: String) = withContext(Dispatchers.IO) {
        sessionDao.getSessionById(sessionId)?.let {
            sessionDao.update(it.copy(endTime = System.currentTimeMillis()))
        }
    }

    suspend fun incrementCounts(
        sessionId: String,
        images: Int = 0,
        detections: Int = 0,
        corrections: Int = 0
    ) = withContext(Dispatchers.IO) {
        sessionDao.updateCounts(sessionId, images, detections, corrections)
    }

    suspend fun getActiveSession(): SessionEntity? = withContext(Dispatchers.IO) {
        sessionDao.getActiveSession()
    }

    fun getAllSessions(): Flow<List<SessionEntity>> =
        sessionDao.getAllSessions()

    suspend fun getSessionById(id: String): SessionEntity? = withContext(Dispatchers.IO) {
        sessionDao.getSessionById(id)
    }

    suspend fun markAsExported(id: String) = withContext(Dispatchers.IO) {
        sessionDao.markAsExported(id)
    }

    suspend fun updateNotes(id: String, notes: String) = withContext(Dispatchers.IO) {
        sessionDao.updateNotes(id, notes)
    }
}
