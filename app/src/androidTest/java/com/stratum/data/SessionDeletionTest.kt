package com.stratum.data

import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CorrectionEntity
import com.stratum.data.model.SessionEntity
import com.stratum.data.repository.SessionRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class SessionDeletionTest {
    private val db = Room.inMemoryDatabaseBuilder(
        InstrumentationRegistry.getInstrumentation().targetContext, StratumDatabase::class.java
    ).build()
    private val sessions = SessionRepository(db.sessionDao())

    @After fun close() = db.close()

    private suspend fun addCorrection(sessionId: String, trained: Boolean = false) {
        db.correctionDao().insert(CorrectionEntity(
            sessionId = sessionId, imageUri = "", originalBboxJson = "{}",
            correctionType = "FP", originalClass = "Crack", originalConfidence = 0.5f,
            workerId = "test", usedInTraining = trained
        ))
    }

    @Test fun endRemovesOnlyTheChosenSessionAndItsCorrections() = runBlocking {
        val old = SessionEntity(workerId = "test", endTime = 123, exported = true)
        db.sessionDao().insert(old)
        val active = sessions.createNewSession("test")
        addCorrection(active.id)
        addCorrection(active.id, trained = true)
        addCorrection(old.id)
        addCorrection("pretrained_base")

        sessions.endSession(active.id)
        sessions.endSession(active.id)
        assertNull(sessions.getActiveSession())
        assertEquals(listOf(old), sessions.getAllSessions().first())
        assertTrue(db.correctionDao().getCorrectionsBySessionId(active.id).isEmpty())
        assertEquals(1, db.correctionDao().getCorrectionsBySessionId(old.id).size)

        val next = sessions.createNewSession("test")
        sessions.endSession(old.id)
        sessions.endSession("pretrained_base")
        assertEquals(next, sessions.getActiveSession())
        assertEquals(listOf(next), sessions.getAllSessions().first())
        assertEquals("pretrained_base", db.correctionDao().getAllCorrectionsOnce().single().sessionId)
    }

    @Test fun failedCorrectionDeleteRollsBackSessionDelete() = runBlocking {
        val active = sessions.createNewSession("test")
        addCorrection(active.id)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER prevent_delete BEFORE DELETE ON corrections BEGIN SELECT RAISE(ABORT, 'stop'); END"
        )
        try {
            sessions.endSession(active.id)
            fail("Expected the correction delete to fail")
        } catch (_: SQLiteException) {
            assertEquals(active, sessions.getActiveSession())
            assertEquals(1, db.correctionDao().getCorrectionCount())
        }
    }
}
