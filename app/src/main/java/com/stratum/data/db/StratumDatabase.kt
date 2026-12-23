package com.stratum.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.stratum.data.model.CheckpointEntity
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.OutboxMessageEntity
import com.stratum.data.model.SessionEntity
import com.stratum.data.model.SyncRecordEntity
import com.stratum.security.DatabaseKeyManager
import net.sqlcipher.database.SupportFactory

@Database(
    entities = [
        CorrectionEntity::class,
        SessionEntity::class,
        CheckpointEntity::class,
        SyncRecordEntity::class,
        OutboxMessageEntity::class
    ],
    version = 2,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class StratumDatabase : RoomDatabase() {

    abstract fun correctionDao(): CorrectionDao
    abstract fun sessionDao(): SessionDao
    abstract fun checkpointDao(): CheckpointDao
    abstract fun syncRecordDao(): SyncRecordDao
    abstract fun outboxMessageDao(): OutboxMessageDao

    companion object {
        @Volatile
        private var INSTANCE: StratumDatabase? = null

        /**
         * Non-destructive migration adding encrypted DTN outbox persistence while
         * preserving all existing corrections, sessions, checkpoints, and sync records.
         */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `outbox_messages` (
                        `id` TEXT NOT NULL,
                        `senderId` TEXT NOT NULL,
                        `senderName` TEXT NOT NULL,
                        `recipientId` TEXT NOT NULL,
                        `timestampEpochMs` INTEGER NOT NULL,
                        `messageType` TEXT NOT NULL,
                        `priority` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `gpsLat` REAL,
                        `gpsLon` REAL,
                        `isLastKnownGps` INTEGER NOT NULL,
                        `attachmentPath` TEXT,
                        `attachmentId` TEXT,
                        `attachmentSha256` TEXT,
                        `attachmentContentType` TEXT,
                        `retryCount` INTEGER NOT NULL,
                        `maxRetries` INTEGER NOT NULL,
                        `deliveryStatus` TEXT NOT NULL,
                        `ackReceivedAt` INTEGER,
                        `contentHash` TEXT NOT NULL,
                        `nextAttemptEpochMs` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context, deviceId: String = (context.applicationContext as? com.stratum.StratumApp)?.deviceId ?: "stratum_key"): StratumDatabase {
            val effectiveDeviceId = (context.applicationContext as? com.stratum.StratumApp)?.deviceId ?: deviceId
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context, effectiveDeviceId).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context, deviceId: String): StratumDatabase {
            val appCtx = context.applicationContext
            val dbFile = appCtx.getDatabasePath("stratum.db")
            val passphrase = DatabaseKeyManager.getOrCreateDatabasePassphrase(
                context = appCtx,
                dbFile = dbFile,
                legacyDeviceId = deviceId
            )
            val supportFactory = SupportFactory(passphrase)

            return Room.databaseBuilder(
                appCtx,
                StratumDatabase::class.java,
                "stratum.db"
            )
                .openHelperFactory(supportFactory)
                .addMigrations(MIGRATION_1_2)
                .build()
        }
    }
}
