package com.stratum.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.stratum.data.model.OutboxMessageEntity

@Dao
interface OutboxMessageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: OutboxMessageEntity)

    @Query("SELECT * FROM outbox_messages WHERE deliveryStatus != 'DELIVERED' ORDER BY timestampEpochMs ASC")
    suspend fun getPendingMessages(): List<OutboxMessageEntity>

    @Query("SELECT * FROM outbox_messages WHERE deliveryStatus = 'DELIVERED' ORDER BY ackReceivedAt DESC LIMIT 200")
    suspend fun getDeliveredMessages(): List<OutboxMessageEntity>

    @Query("SELECT * FROM outbox_messages WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): OutboxMessageEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM outbox_messages WHERE id = :id OR contentHash = :contentHash)")
    suspend fun existsByIdOrHash(id: String, contentHash: String): Boolean

    @Query("UPDATE outbox_messages SET deliveryStatus = :status, ackReceivedAt = :ackReceivedAt, attachmentId = COALESCE(:attachmentId, attachmentId) WHERE id = :id")
    suspend fun markDelivered(id: String, status: String, ackReceivedAt: Long, attachmentId: String?)

    @Query("UPDATE outbox_messages SET deliveryStatus = :status, retryCount = :retryCount, nextAttemptEpochMs = :nextAttemptEpochMs WHERE id = :id")
    suspend fun updateRetry(id: String, status: String, retryCount: Int, nextAttemptEpochMs: Long)

    @Query("DELETE FROM outbox_messages WHERE id = :id")
    suspend fun deleteById(id: String)
}
