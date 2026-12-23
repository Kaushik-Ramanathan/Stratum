package com.stratum.data.repository

import com.stratum.data.db.CorrectionDao
import com.stratum.data.model.CorrectionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class CorrectionRepository(private val correctionDao: CorrectionDao) {

    suspend fun insertCorrection(correction: CorrectionEntity) = withContext(Dispatchers.IO) {
        correctionDao.insert(correction)
    }

    fun getAllCorrections(): Flow<List<CorrectionEntity>> =
        correctionDao.getAllCorrections()

    suspend fun getCorrectionsBySessionId(sessionId: String) = withContext(Dispatchers.IO) {
        correctionDao.getCorrectionsBySessionId(sessionId)
    }

    suspend fun getUnusedCorrections() = withContext(Dispatchers.IO) {
        correctionDao.getUnusedCorrections()
    }

    suspend fun getCorrectionCount() = withContext(Dispatchers.IO) {
        correctionDao.getCorrectionCount()
    }

    suspend fun getUnusedCorrectionCount() = withContext(Dispatchers.IO) {
        correctionDao.getUnusedCorrectionCount()
    }

    suspend fun markCorrectionsAsUsed() = withContext(Dispatchers.IO) {
        correctionDao.markCorrectionsAsUsed()
    }

    suspend fun deleteCorrectionById(id: String) = withContext(Dispatchers.IO) {
        correctionDao.deleteCorrectionById(id)
    }

    suspend fun getCorrectionsAfterTimestamp(timestamp: Long) = withContext(Dispatchers.IO) {
        correctionDao.getCorrectionsAfterTimestamp(timestamp)
    }
}
