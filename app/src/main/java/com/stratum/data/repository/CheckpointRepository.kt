package com.stratum.data.repository

import com.stratum.data.db.CheckpointDao
import com.stratum.data.model.CheckpointEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CheckpointRepository(private val checkpointDao: CheckpointDao) {

    suspend fun saveNewCheckpoint(checkpoint: CheckpointEntity) = withContext(Dispatchers.IO) {
        checkpointDao.deactivateAllCheckpoints()
        checkpointDao.insert(checkpoint.copy(isActive = true))
    }

    suspend fun getActiveCheckpoint(): CheckpointEntity? = withContext(Dispatchers.IO) {
        checkpointDao.getActiveCheckpoint()
    }

    suspend fun rollbackToCheckpoint(checkpointId: String) = withContext(Dispatchers.IO) {
        checkpointDao.deactivateAllCheckpoints()
        checkpointDao.activateCheckpoint(checkpointId)
    }

    suspend fun getAllCheckpoints(): List<CheckpointEntity> = withContext(Dispatchers.IO) {
        checkpointDao.getAllCheckpoints()
    }

    suspend fun getLatestCheckpoint(): CheckpointEntity? = withContext(Dispatchers.IO) {
        checkpointDao.getLatestCheckpoint()
    }

    suspend fun pruneOldCheckpoints(keepCount: Int = 5) = withContext(Dispatchers.IO) {
        checkpointDao.deleteOldCheckpoints(keepCount)
    }
}
