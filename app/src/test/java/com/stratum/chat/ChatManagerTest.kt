package com.stratum.chat

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ChatManagerTest {

    @Test
    fun testChatMessageCreation() {
        val msg = ChatMessage(
            id = "MSG-1",
            senderId = "OPERATOR-A",
            senderName = "Inspector Alice",
            text = "Check the girder connection on North tower",
            isMine = true,
            isAlert = false,
            sessionId = "SESSION-TEST-01",
            defectReference = "Beam #42 crack",
            isVoiceNote = false,
            voiceDurationSec = 0
        )

        assertEquals("MSG-1", msg.id)
        assertEquals("Inspector Alice", msg.senderName)
        assertEquals("Check the girder connection on North tower", msg.text)
        assertEquals("SESSION-TEST-01", msg.sessionId)
        assertEquals("Beam #42 crack", msg.defectReference)
        assertFalse(msg.isVoiceNote)
        assertTrue(msg.isMine)
    }

    @Test
    fun testVoiceNoteMessageCreation() {
        val voiceMsg = ChatMessage(
            id = "VOICE-1",
            senderId = "OPERATOR-B",
            senderName = "Inspector Dave",
            text = "🎙️ Voice note: Severe Spalling Column C3",
            isMine = true,
            isAlert = false,
            sessionId = "SESSION-TEST-02",
            defectReference = "Severe Spalling Column C3",
            isVoiceNote = true,
            voiceDurationSec = 6,
            audioFilePath = "/data/user/0/com.stratum/cache/voice_note_123.m4a"
        )

        assertTrue(voiceMsg.isVoiceNote)
        assertEquals(6, voiceMsg.voiceDurationSec)
        assertEquals("/data/user/0/com.stratum/cache/voice_note_123.m4a", voiceMsg.audioFilePath)
        assertTrue(voiceMsg.text.contains("Voice note"))
        assertEquals("Severe Spalling Column C3", voiceMsg.defectReference)
    }

    @Test
    fun testSafetyBroadcastMessage() {
        val alertMsg = ChatMessage(
            id = "ALERT-1",
            senderId = "mesh-peer",
            senderName = "AI Safety Broadcast (Worker #42)",
            text = "⚠️ CRITICAL SAFETY BROADCAST: SEVERE CRACK detected (94% confidence) by Worker #42. Team alerted offline.",
            isMine = false,
            isAlert = true,
            sessionId = "SESSION-100",
            defectReference = "Severe Crack (94%)",
            isVoiceNote = false,
            voiceDurationSec = 0
        )

        assertTrue(alertMsg.isAlert)
        assertFalse(alertMsg.isMine)
        assertTrue(alertMsg.text.contains("CRITICAL SAFETY BROADCAST"))
        assertEquals("Severe Crack (94%)", alertMsg.defectReference)
    }

    @Test
    fun testJsonPayloadRoundTrip() {
        val original = ChatMessage(
            id = "TEST-UUID",
            senderId = "DEV-ALPHA",
            senderName = "Lead Sarah",
            text = "Pillar 7 exhibits critical shearing",
            timestamp = 1720000000000L,
            isMine = false,
            isAlert = true,
            sessionId = "SESSION-URGENT",
            defectReference = "Pillar 7 Shear",
            isVoiceNote = true,
            voiceDurationSec = 4
        )

        val json = JSONObject().apply {
            put("id", original.id)
            put("senderId", original.senderId)
            put("senderName", original.senderName)
            put("text", original.text)
            put("timestamp", original.timestamp)
            put("isAlert", original.isAlert)
            put("sessionId", original.sessionId ?: "")
            put("defectReference", original.defectReference ?: "")
            put("isVoiceNote", original.isVoiceNote)
            put("voiceDurationSec", original.voiceDurationSec)
        }.toString()

        val parsedJson = JSONObject(json)
        val deserialized = ChatMessage(
            id = parsedJson.optString("id", UUID.randomUUID().toString()),
            senderId = parsedJson.optString("senderId", "Peer"),
            senderName = parsedJson.optString("senderName", "Inspector"),
            text = parsedJson.optString("text", ""),
            timestamp = parsedJson.optLong("timestamp", System.currentTimeMillis()),
            isMine = false,
            isAlert = parsedJson.optBoolean("isAlert", false),
            sessionId = parsedJson.optString("sessionId", "").takeIf { it.isNotEmpty() },
            defectReference = parsedJson.optString("defectReference", "").takeIf { it.isNotEmpty() },
            isVoiceNote = parsedJson.optBoolean("isVoiceNote", false),
            voiceDurationSec = parsedJson.optInt("voiceDurationSec", 0)
        )

        assertEquals(original.id, deserialized.id)
        assertEquals(original.senderId, deserialized.senderId)
        assertEquals(original.senderName, deserialized.senderName)
        assertEquals(original.text, deserialized.text)
        assertEquals(original.timestamp, deserialized.timestamp)
        assertEquals(original.isAlert, deserialized.isAlert)
        assertEquals(original.sessionId, deserialized.sessionId)
        assertEquals(original.defectReference, deserialized.defectReference)
        assertEquals(original.isVoiceNote, deserialized.isVoiceNote)
        assertEquals(original.voiceDurationSec, deserialized.voiceDurationSec)
    }
}
