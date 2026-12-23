package com.stratum.transport

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * End-to-end JVM integration test of LocalNetworkTransport and GatewayAddressValidator
 * against a real local loopback ServerSocket HTTP gateway (zero external dependencies,
 * zero internet required).
 */
class WifiGatewayTransportTest {

    private lateinit var serverSocket: ServerSocket
    private lateinit var baseUrl: String
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var running = false

    private val storedMessages = CopyOnWriteArrayList<JSONObject>()
    private val ackedIds = mutableSetOf<String>()
    private val storedAttachments = mutableMapOf<String, ByteArray>()

    @Before
    fun setUp() {
        storedMessages.clear()
        ackedIds.clear()
        storedAttachments.clear()

        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        baseUrl = "http://127.0.0.1:${serverSocket.localPort}"
        running = true

        executor.submit {
            while (running && !serverSocket.isClosed) {
                try {
                    val client = serverSocket.accept()
                    executor.submit { handleClient(client) }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    @After
    fun tearDown() {
        running = false
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }

    private fun handleClient(socket: Socket) {
        socket.use { s ->
            val input = BufferedInputStream(s.getInputStream())
            val headerBytes = ByteArrayOutputStream()
            var prev = -1
            var prev2 = -1
            var prev3 = -1
            var cur: Int
            while (input.read().also { cur = it } != -1) {
                headerBytes.write(cur)
                if (prev3 == '\r'.code && prev2 == '\n'.code && prev == '\r'.code && cur == '\n'.code) {
                    break
                }
                prev3 = prev2
                prev2 = prev
                prev = cur
            }
            val headerStr = headerBytes.toString(Charsets.UTF_8.name())
            if (headerStr.isBlank()) return
            val lines = headerStr.split("\r\n")
            val reqLineParts = lines[0].split(" ")
            if (reqLineParts.size < 2) return
            val pathWithQuery = reqLineParts[1]
            val path = pathWithQuery.substringBefore("?")
            val query = pathWithQuery.substringAfter("?", "")

            val headers = mutableMapOf<String, String>()
            for (i in 1 until lines.size) {
                val idx = lines[i].indexOf(":")
                if (idx > 0) {
                    headers[lines[i].substring(0, idx).trim().lowercase()] = lines[i].substring(idx + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val bodyBytes = ByteArray(contentLength)
            var readTotal = 0
            while (readTotal < contentLength) {
                val r = input.read(bodyBytes, readTotal, contentLength - readTotal)
                if (r <= 0) break
                readTotal += r
            }
            val bodyStr = bodyBytes.toString(Charsets.UTF_8)

            var status = "200 OK"
            var contentType = "application/json"
            val extraHeaders = mutableMapOf<String, String>()
            val responseBytes: ByteArray = when (path) {
                "/api/health" -> JSONObject().apply {
                    put("status", "HEALTHY")
                    put("gateway_id", "TEST-LOCAL-WIFI-GW")
                    put("protocol_version", "3.1")
                    put("connected_devices", 2)
                    put("registered_devices", 2)
                    put("latest_checkpoint_version", 1)
                }.toString().toByteArray(Charsets.UTF_8)

                "/api/devices/register" -> {
                    val req = JSONObject(bodyStr)
                    val devId = req.getString("device_id")
                    JSONObject().apply {
                        put("status", "REGISTERED")
                        put("device_id", devId)
                        put("worker_id", req.getString("worker_id"))
                        put("device_token", "tok-$devId")
                        put("gateway_id", "TEST-LOCAL-WIFI-GW")
                    }.toString().toByteArray(Charsets.UTF_8)
                }

                "/api/sync/push" -> {
                    val req = JSONObject(bodyStr)
                    val msgs = req.getJSONArray("messages")
                    val acks = JSONArray()
                    for (i in 0 until msgs.length()) {
                        val m = msgs.getJSONObject(i)
                        val mid = m.getString("message_id")
                        val dup = storedMessages.any { it.getString("message_id") == mid }
                        if (!dup) storedMessages.add(m)
                        acks.put(JSONObject().apply {
                            put("message_id", mid)
                            put("status", if (dup) "DUPLICATE_ACCEPTED" else "ACCEPTED")
                            put("received_at_epoch_ms", System.currentTimeMillis())
                            put("gateway_id", "TEST-LOCAL-WIFI-GW")
                        })
                    }
                    JSONObject().apply {
                        put("status", "SUCCESS")
                        put("processed_count", acks.length())
                        put("acknowledgments", acks)
                    }.toString().toByteArray(Charsets.UTF_8)
                }

                "/api/sync/pull" -> {
                    val workerId = query.split("&").firstOrNull { it.startsWith("worker_id=") }?.substringAfter("=") ?: ""
                    val incoming = JSONArray()
                    synchronized(ackedIds) {
                        for (m in storedMessages) {
                            val mid = m.getString("message_id")
                            val sender = m.getString("sender_id")
                            val recipient = m.getString("recipient_id")
                            if (sender != workerId && (recipient == workerId || recipient == "GROUP_RIG_ALL") && !ackedIds.contains("$workerId:$mid")) {
                                incoming.put(m)
                            }
                        }
                    }
                    JSONObject().apply {
                        put("incoming_messages", incoming)
                    }.toString().toByteArray(Charsets.UTF_8)
                }

                "/api/sync/ack" -> {
                    val devId = headers["x-device-id"] ?: ""
                    val req = JSONObject(bodyStr)
                    val ids = req.getJSONArray("message_ids")
                    val workerKey = if (devId == "dev-b") "worker-b" else devId
                    synchronized(ackedIds) {
                        for (i in 0 until ids.length()) {
                            ackedIds.add("$workerKey:${ids.getString(i)}")
                        }
                    }
                    """{"status":"SUCCESS","acknowledged_count":${ids.length()}}""".toByteArray(Charsets.UTF_8)
                }

                "/api/attachments/upload" -> {
                    val id = "att-test-1"
                    val sampleAudio = "M4A_CONTENT_BYTES".toByteArray(Charsets.UTF_8)
                    storedAttachments[id] = sampleAudio
                    val sha = LocalNetworkTransport.sha256Hex(sampleAudio)
                    JSONObject().apply {
                        put("status", "UPLOADED")
                        put("attachment_id", id)
                        put("filename", "voice.m4a")
                        put("content_type", "audio/mp4")
                        put("size_bytes", sampleAudio.size)
                        put("sha256", sha)
                    }.toString().toByteArray(Charsets.UTF_8)
                }

                "/api/attachments/att-test-1" -> {
                    val data = storedAttachments["att-test-1"]!!
                    contentType = "audio/mp4"
                    extraHeaders["X-Content-SHA256"] = LocalNetworkTransport.sha256Hex(data)
                    data
                }

                else -> {
                    status = "404 Not Found"
                    """{"detail":"not found"}""".toByteArray(Charsets.UTF_8)
                }
            }

            val out = s.getOutputStream()
            val respHeader = buildString {
                append("HTTP/1.1 ").append(status).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(responseBytes.size).append("\r\n")
                append("Connection: close\r\n")
                extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                append("\r\n")
            }
            out.write(respHeader.toByteArray(Charsets.UTF_8))
            out.write(responseBytes)
            out.flush()
        }
    }

    @Test
    fun testGatewayAddressValidatorEnforcesLocalNetworkSecurity() {
        assertTrue(GatewayAddressValidator.validate("192.168.137.1", "8000") is GatewayValidationResult.Valid)
        assertTrue(GatewayAddressValidator.validate("10.0.0.15", "8000") is GatewayValidationResult.Valid)
        assertTrue(GatewayAddressValidator.validate("172.16.5.2", "8080") is GatewayValidationResult.Valid)
        assertTrue(GatewayAddressValidator.validate("127.0.0.1", "8000") is GatewayValidationResult.Valid)

        assertTrue(GatewayAddressValidator.validate("", "8000") is GatewayValidationResult.Invalid)
        assertTrue(GatewayAddressValidator.validate("0.0.0.0", "8000") is GatewayValidationResult.Invalid)
        assertTrue(GatewayAddressValidator.validate("192.168.137.1", "99999") is GatewayValidationResult.Invalid)
        assertTrue(GatewayAddressValidator.validate("8.8.8.8", "8000") is GatewayValidationResult.Invalid)
        assertTrue(GatewayAddressValidator.validate("example.com", "8000") is GatewayValidationResult.Invalid)

        val httpsValid = GatewayAddressValidator.validate("https://gateway.example.com", "8443")
        assertTrue(httpsValid is GatewayValidationResult.Valid)
        assertEquals("https://gateway.example.com:8443", (httpsValid as GatewayValidationResult.Valid).baseUrl())
    }

    @Test
    fun testHealthCheckReachableAndUnreachable(): Unit = runBlocking {
        val transport = LocalNetworkTransport(baseUrl)
        val health = transport.testHealth()
        assertTrue("Expected reachable health, got $health", health.reachable)
        assertEquals("TEST-LOCAL-WIFI-GW", health.gatewayId)
        assertEquals(2, health.connectedDevices)

        val unconfigured = LocalNetworkTransport("")
        assertFalse(unconfigured.isAvailable())
    }

    @Test
    fun testTwoDeviceChatRelayAckAndVoiceAttachmentTransfer(): Unit = runBlocking {
        val phoneA = LocalNetworkTransport(baseUrl)
        val phoneB = LocalNetworkTransport(baseUrl)

        val regA = phoneA.registerDevice("dev-a", "worker-a", "Phone A", "Pixel", "PKA", "FPA", 0, 100L)
        val regB = phoneB.registerDevice("dev-b", "worker-b", "Phone B", "Samsung", "PKB", "FPB", 0, 100L)
        assertTrue(regA.success && regB.success)

        val tmpDir = Files.createTempDirectory("fm_test_voice").toFile()
        val voiceFile = File(tmpDir, "note.m4a").apply {
            writeBytes("M4A_CONTENT_BYTES".toByteArray(Charsets.UTF_8))
        }
        val voiceSha = LocalNetworkTransport.sha256Hex(voiceFile)

        val chatEnv = MessageEnvelope(
            id = "chat-1",
            senderId = "worker-a",
            senderName = "Phone A",
            recipientId = "GROUP_RIG_ALL",
            messageType = "TEXT",
            priority = MessagePriority.NORMAL,
            payloadJson = """{"text":"Inspecting pump 4"}"""
        )
        val voiceEnv = MessageEnvelope(
            id = "voice-1",
            senderId = "worker-a",
            senderName = "Phone A",
            recipientId = "worker-b",
            messageType = "VOICE_NOTE",
            priority = MessagePriority.NORMAL,
            payloadJson = """{"text":"Voice memo","isVoiceNote":true,"voiceDurationSec":3}""",
            attachmentPath = voiceFile.absolutePath,
            attachmentSha256 = voiceSha,
            attachmentContentType = "audio/mp4"
        )

        val tx = phoneA.transmitBatch(listOf(chatEnv, voiceEnv))
        assertTrue("Expected Success, got $tx", tx is TransmissionResult.Success)
        assertEquals(2, (tx as TransmissionResult.Success).acks.size)
        assertEquals("att-test-1", voiceEnv.attachmentId)

        val received = phoneB.pollIncoming("worker-b", 0L, "dev-b")
        assertEquals(2, received.size)
        val rxVoice = received.first { it.id == "voice-1" }
        assertNotNull(rxVoice.attachmentId)

        val downloadedFile = File(tmpDir, "rx_voice.m4a")
        val dlOk = phoneB.downloadAttachment(rxVoice.attachmentId!!, downloadedFile, rxVoice.attachmentSha256)
        assertTrue(dlOk)
        assertEquals("M4A_CONTENT_BYTES", downloadedFile.readText(Charsets.UTF_8))

        assertTrue(phoneB.acknowledgeIncoming(received.map { it.id }))
        assertEquals(0, phoneB.pollIncoming("worker-b", 0L, "dev-b").size)

        tmpDir.deleteRecursively()
    }
}
