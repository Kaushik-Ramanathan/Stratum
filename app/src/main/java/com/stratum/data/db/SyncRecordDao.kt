package com.stratum.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import com.stratum.data.model.SyncRecordEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface SyncRecordDao {
    @Insert
    suspend fun insert(syncRecord: SyncRecordEntity)

    @Query("SELECT * FROM sync_records ORDER BY timestamp DESC")
    fun getAllSyncRecords(): Flow<List<SyncRecordEntity>>

    @Query("SELECT * FROM sync_records WHERE peerDeviceId = :peerDeviceId ORDER BY timestamp DESC")
    suspend fun getSyncRecordsByPeerId(peerDeviceId: String): List<SyncRecordEntity>
}
