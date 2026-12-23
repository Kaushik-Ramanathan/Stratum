package com.stratum.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/**
 * Local Wi-Fi Gateway Transport (Windows 11 Mobile Hotspot / Local LAN).
 * Connects directly to the laptop-hosted Stratum FastAPI Gateway over HTTP REST.
 *
 * When running on Android with an offline Wi-Fi hotspot (no internet), binds sockets
 * directly to the active TRANSPORT_WIFI Network so mobile data does not hijack local
 * LAN requests.
 */
class LocalNetworkTransport(
    private var gatewayBaseUrl: String = "",
    private val appContext: Context? = null
) : TransportChannel {

    companion object {
        const val TAG = "LocalNetworkTransport"
        const val CONNECT_TIMEOUT_MS = 3000
        const val READ_TIMEOUT_MS = 6000
        const val TRANSFER_TIMEOUT_MS = 15000
        const val MAX_CHECKPOINT_BYTES = 5 * 1024 * 1024
        const val MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024

        fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun sha256Hex(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { input ->
                val buf = ByteArray(16384)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    digest.update(buf, 0, read)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }

    override val transportType: TransportType = TransportType.LOCAL_NETWORK

    @Volatile
    private var authDeviceId: String = ""

    @Volatile
    private var authDeviceToken: String = ""

    @Volatile
    private var explicitWifiNetwork: Network? = null

    fun setExplicitWifiNetwork(network: Network?) {
        explicitWifiNetwork = network
    }

    fun hasExplicitWifiNetwork(): Boolean = explicitWifiNetwork != null

    fun getGatewayUrl(): String = gatewayBaseUrl

    fun isConfigured(): Boolean = gatewayBaseUrl.isNotBlank()

    fun updateGatewayUrl(newUrl: String) {
        gatewayBaseUrl = newUrl.trim().trimEnd('/')
    }

    fun updateCredentials(deviceId: String, deviceToken: String?) {
        authDeviceId = deviceId.trim()
        authDeviceToken = deviceToken?.trim() ?: ""
    }

    fun hasCredentials(): Boolean = authDeviceId.isNotBlank() && authDeviceToken.isNotBlank()

    /**
     * Opens an HttpURLConnection bound to the Wi-Fi Network when available on Android.
     * Essential when connecting to an internet-less Windows Mobile Hotspot while
     * cellular mobile data remains enabled on the phone.
     */
    private fun openConnection(
        url: URL,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS
    ): HttpURLConnection {
        if (url.protocol.equals("http", ignoreCase = true)) {
            val port = if (url.port > 0) url.port else 80
            val check = GatewayAddressValidator.validate(url.host, port.toString(), forceHttps = false)
            if (check is GatewayValidationResult.Invalid) {
                throw SecurityException("Blocked plaintext HTTP to non-local host: ${url.host}")
            }
        }
        val wifiNetwork = findWifiNetwork()
        val conn = try {
            if (wifiNetwork != null) {
                wifiNetwork.openConnection(url) as HttpURLConnection
            } else {
                url.openConnection() as HttpURLConnection
            }
        } catch (_: Throwable) {
            url.openConnection() as HttpURLConnection
        }
        conn.connectTimeout = connectTimeoutMs
        conn.readTimeout = readTimeoutMs
        if (authDeviceId.isNotBlank()) {
            conn.setRequestProperty("X-Device-Id", authDeviceId)
        }
        if (authDeviceToken.isNotBlank()) {
            conn.setRequestProperty("X-Device-Token", authDeviceToken)
        }
        return conn
    }

    @Suppress("DEPRECATION")
    private fun findWifiNetwork(): Network? {
        explicitWifiNetwork?.let { return it }
        val ctx = appContext ?: return null
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
            val active = cm.activeNetwork
            if (active != null) {
                val activeCaps = cm.getNetworkCapabilities(active)
                if (activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    return active
                }
            }
            cm.allNetworks.firstOrNull { network ->
                val caps = cm.getNetworkCapabilities(network)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        } catch (_: Throwable) {
            null
        }
    }

    suspend fun testHealth(overrideBaseUrl: String? = null): GatewayHealthResult = withContext(Dispatchers.IO) {
        val targetBase = (overrideBaseUrl ?: gatewayBaseUrl).trim().trimEnd('/')
        if (targetBase.isBlank()) {
            return@withContext GatewayHealthResult(
                reachable = false,
                errorMessage = "Gateway IP not configured"
            )
        }

        val startMs = System.currentTimeMillis()
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$targetBase/api/health")
            conn = openConnection(url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val latency = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            if (code in 200..299) {
                val body = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val json = JSONObject(body)
                GatewayHealthResult(
                    reachable = json.optString("status") == "HEALTHY",
                    gatewayId = json.optString("gateway_id", "STRATUM-GW"),
                    protocolVersion = json.optString("protocol_version", "3.1"),
                    connectedDevices = json.optInt("connected_devices", 0),
                    registeredDevices = json.optInt("registered_devices", 0),
                    latestCheckpointVersion = json.optInt("latest_checkpoint_version", 0),
                    latencyMs = latency
                )
            } else {
                GatewayHealthResult(
                    reachable = false,
                    latencyMs = latency,
                    errorMessage = "Gateway returned HTTP $code"
                )
            }
        } catch (e: Exception) {
            GatewayHealthResult(
                reachable = false,
                latencyMs = System.currentTimeMillis() - startMs,
                errorMessage = e.message ?: "Unable to reach gateway"
            )
        } finally {
            conn?.disconnect()
        }
    }

    override suspend fun isAvailable(): Boolean {
        if (gatewayBaseUrl.isBlank()) return false
        return testHealth().reachable
    }

    suspend fun registerDevice(
        deviceId: String,
        workerId: String,
        workerName: String,
        deviceName: String,
        publicKeyBase64: String,
        keyFingerprint: String,
        adapterVersion: Int,
        adapterTimestamp: Long
    ): DeviceRegistrationResult = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank()) {
            return@withContext DeviceRegistrationResult(false, errorMessage = "Gateway URL not configured")
        }
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/devices/register")
            conn = openConnection(url).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            val body = JSONObject().apply {
                put("device_id", deviceId)
                put("worker_id", workerId)
                put("worker_name", workerName)
                put("device_name", deviceName)
                put("public_key", publicKeyBase64)
                put("key_fingerprint", keyFingerprint)
                put("adapter_version", adapterVersion)
                put("adapter_timestamp", adapterTimestamp)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(body.toString())
                it.flush()
            }
            val code = conn.responseCode
            if (code in 200..299) {
                val resText = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val json = JSONObject(resText)
                val token = json.optString("device_token", "").takeIf { it.isNotBlank() }
                if (token != null) {
                    updateCredentials(deviceId, token)
                }
                DeviceRegistrationResult(
                    success = token != null,
                    deviceToken = token,
                    gatewayId = json.optString("gateway_id", "")
                )
            } else {
                val err = conn.errorStream?.bufferedReader()?.use(BufferedReader::readText) ?: "HTTP $code"
                DeviceRegistrationResult(false, errorMessage = err)
            }
        } catch (e: Exception) {
            DeviceRegistrationResult(false, errorMessage = e.message)
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun sendHeartbeat(
        adapterVersion: Int,
        adapterTimestamp: Long,
        workerName: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank() || !hasCredentials()) return@withContext false
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/devices/heartbeat")
            conn = openConnection(url).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            val body = JSONObject().apply {
                put("adapter_version", adapterVersion)
                put("adapter_timestamp", adapterTimestamp)
                if (!workerName.isNullOrBlank()) put("worker_name", workerName)
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(body.toString())
                it.flush()
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchConnectedDevices(): List<ConnectedGatewayDevice> = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank()) return@withContext emptyList()
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/devices")
            conn = openConnection(url).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return@withContext emptyList()
            val text = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val json = JSONObject(text)
            val arr = json.optJSONArray("devices") ?: JSONArray()
            val result = mutableListOf<ConnectedGatewayDevice>()
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                result.add(
                    ConnectedGatewayDevice(
                        deviceId = d.getString("device_id"),
                        workerId = d.getString("worker_id"),
                        workerName = d.optString("worker_name", d.getString("worker_id")),
                        deviceName = d.optString("device_name", d.getString("device_id")),
                        adapterVersion = d.optInt("adapter_version", 0),
                        adapterTimestamp = d.optLong("adapter_timestamp", 0L),
                        lastSeenEpochMs = d.optLong("last_seen_epoch_ms", 0L),
                        status = d.optString("status", "OFFLINE")
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun uploadAttachment(
        file: File,
        recipientId: String = "GROUP_RIG_ALL",
        contentType: String = guessMimeType(file.name),
        expectedSha256: String? = null
    ): UploadedAttachmentInfo? = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank() || !file.exists() || !file.isFile) return@withContext null
        if (file.length() <= 0L || file.length() > MAX_ATTACHMENT_BYTES) return@withContext null

        val sha = expectedSha256?.takeIf { it.isNotBlank() } ?: sha256Hex(file)
        val boundary = "StratumBoundary-${UUID.randomUUID().toString().replace("-", "")}"
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/attachments/upload")
            conn = openConnection(url, CONNECT_TIMEOUT_MS, TRANSFER_TIMEOUT_MS).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Accept", "application/json")
            }

            BufferedOutputStream(conn.outputStream).use { out ->
                writeFormField(out, boundary, "recipient_id", recipientId)
                writeFormField(out, boundary, "expected_sha256", sha)
                writeFilePart(out, boundary, "file", file.name, contentType, file.readBytes())
                out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }

            if (conn.responseCode in 200..299) {
                val resText = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val json = JSONObject(resText)
                UploadedAttachmentInfo(
                    attachmentId = json.getString("attachment_id"),
                    filename = json.optString("filename", file.name),
                    contentType = json.optString("content_type", contentType),
                    sizeBytes = json.optLong("size_bytes", file.length()),
                    sha256 = json.optString("sha256", sha)
                )
            } else {
                Log.w(TAG, "Attachment upload failed with HTTP ${conn.responseCode}")
                null
            }
        } catch (e: Exception) {
            Log.w(TAG, "Attachment upload error: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadAttachment(
        attachmentId: String,
        destFile: File,
        expectedSha256: String? = null
    ): Boolean = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank() || attachmentId.isBlank()) return@withContext false
        var conn: HttpURLConnection? = null
        val tmpFile = File(destFile.parentFile, "${destFile.name}.tmp")
        try {
            destFile.parentFile?.mkdirs()
            val encodedId = URLEncoder.encode(attachmentId, "UTF-8")
            val url = URL("$gatewayBaseUrl/api/attachments/$encodedId")
            conn = openConnection(url, CONNECT_TIMEOUT_MS, TRANSFER_TIMEOUT_MS).apply {
                requestMethod = "GET"
            }
            if (conn.responseCode !in 200..299) return@withContext false

            val headerSha = conn.getHeaderField("X-Content-SHA256")?.trim()?.lowercase()
            val targetSha = expectedSha256?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: headerSha

            val digest = MessageDigest.getInstance("SHA-256")
            var totalBytes = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmpFile).use { output ->
                    val buffer = ByteArray(16384)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        totalBytes += read
                        if (totalBytes > MAX_ATTACHMENT_BYTES) {
                            throw IllegalStateException("Attachment download exceeded max size")
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
            }

            val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
            if (targetSha != null && actualSha != targetSha) {
                tmpFile.delete()
                Log.w(TAG, "Downloaded attachment SHA-256 mismatch for $attachmentId")
                return@withContext false
            }

            if (destFile.exists()) destFile.delete()
            tmpFile.renameTo(destFile)
        } catch (e: Exception) {
            tmpFile.delete()
            Log.w(TAG, "Attachment download error: ${e.message}")
            false
        } finally {
            conn?.disconnect()
        }
    }

    override suspend fun transmitBatch(envelopes: List<MessageEnvelope>): TransmissionResult = withContext(Dispatchers.IO) {
        if (envelopes.isEmpty()) {
            return@withContext TransmissionResult.Success(emptyList())
        }
        if (gatewayBaseUrl.isBlank()) {
            return@withContext TransmissionResult.ChannelUnavailable("Gateway IP not configured")
        }

        // Upload any local attachments (e.g. .m4a voice notes) before pushing message metadata
        for (env in envelopes) {
            val localPath = env.attachmentPath
            if (!localPath.isNullOrBlank() && env.attachmentId.isNullOrBlank()) {
                val file = File(localPath)
                if (file.exists() && file.isFile) {
                    val uploaded = uploadAttachment(
                        file = file,
                        recipientId = env.recipientId,
                        contentType = env.attachmentContentType ?: guessMimeType(file.name),
                        expectedSha256 = env.attachmentSha256
                    )
                    if (uploaded == null) {
                        return@withContext TransmissionResult.NetworkTimeout(
                            Exception("Failed uploading attachment for message ${env.id}")
                        )
                    }
                    env.attachmentId = uploaded.attachmentId
                }
            }
        }

        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/sync/push")
            conn = openConnection(url).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }

            val payloadArray = JSONArray()
            envelopes.forEach { env ->
                payloadArray.put(env.toJsonObject())
            }

            val body = JSONObject().apply {
                put("batch_size", envelopes.size)
                put("messages", payloadArray)
            }

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body.toString())
                writer.flush()
            }

            val responseCode = conn.responseCode
            if (responseCode in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val resJson = JSONObject(responseText)
                val acksArray = resJson.optJSONArray("acknowledgments") ?: JSONArray()
                val acks = mutableListOf<AckReceipt>()

                for (i in 0 until acksArray.length()) {
                    val ackObj = acksArray.getJSONObject(i)
                    acks.add(
                        AckReceipt(
                            messageId = ackObj.getString("message_id"),
                            status = ackObj.optString("status", "ACCEPTED"),
                            receivedAtEpochMs = ackObj.optLong("received_at_epoch_ms", System.currentTimeMillis()),
                            gatewayId = ackObj.optString("gateway_id", "STRATUM-LOCAL-WIFI-GW")
                        )
                    )
                }

                Log.d(TAG, "Batch transmitted successfully: ${acks.size} ACKs received")
                TransmissionResult.Success(acks)
            } else {
                val errText = conn.errorStream?.bufferedReader()?.use(BufferedReader::readText) ?: "HTTP $responseCode"
                Log.w(TAG, "Server error during push: $responseCode - $errText")
                TransmissionResult.ServerError(responseCode, errText)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Network timeout or connection failure: ${e.message}")
            TransmissionResult.NetworkTimeout(e)
        } finally {
            conn?.disconnect()
        }
    }

    override suspend fun pollIncoming(workerId: String, sinceEpochMs: Long): List<MessageEnvelope> {
        return pollIncoming(workerId, sinceEpochMs, authDeviceId.takeIf { it.isNotBlank() })
    }

    suspend fun pollIncoming(
        workerId: String,
        sinceEpochMs: Long,
        deviceId: String?
    ): List<MessageEnvelope> = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank()) return@withContext emptyList()
        var conn: HttpURLConnection? = null
        try {
            val encWorker = URLEncoder.encode(workerId, "UTF-8")
            val devQuery = if (!deviceId.isNullOrBlank()) {
                "&device_id=${URLEncoder.encode(deviceId, "UTF-8")}"
            } else ""
            val url = URL("$gatewayBaseUrl/api/sync/pull?worker_id=$encWorker&since=$sinceEpochMs$devQuery")
            conn = openConnection(url).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }

            if (conn.responseCode in 200..299) {
                val responseText = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val resJson = JSONObject(responseText)
                val msgArray = resJson.optJSONArray("incoming_messages") ?: JSONArray()
                val result = mutableListOf<MessageEnvelope>()

                for (i in 0 until msgArray.length()) {
                    val obj = msgArray.getJSONObject(i)
                    val priorityName = obj.optString("priority", "NORMAL")
                    val priority = runCatching { MessagePriority.valueOf(priorityName) }
                        .getOrDefault(MessagePriority.NORMAL)
                    val payloadObj = obj.optJSONObject("payload") ?: JSONObject()
                    val attObj = obj.optJSONObject("attachment") ?: payloadObj.optJSONObject("_attachment")
                    val attId = attObj?.optString("attachment_id", "")?.takeIf { it.isNotBlank() }
                    val attSha = attObj?.optString("sha256", "")?.takeIf { it.isNotBlank() }
                    val attType = attObj?.optString("content_type", "")?.takeIf { it.isNotBlank() }

                    result.add(
                        MessageEnvelope(
                            id = obj.getString("message_id"),
                            senderId = obj.getString("sender_id"),
                            senderName = obj.optString("sender_name", "Field Worker"),
                            recipientId = obj.optString("recipient_id", workerId),
                            timestampEpochMs = obj.getLong("timestamp_epoch_ms"),
                            messageType = obj.getString("message_type"),
                            priority = priority,
                            payloadJson = payloadObj.toString(),
                            attachmentSha256 = attSha,
                            deliveryStatus = DeliveryStatus.DELIVERED,
                            contentHash = obj.optString(
                                "content_hash",
                                MessageEnvelope.computeHash(
                                    obj.getString("message_id"),
                                    obj.getString("sender_id"),
                                    obj.getString("message_type"),
                                    payloadObj.toString()
                                )
                            ),
                            attachmentId = attId,
                            attachmentContentType = attType
                        )
                    )
                }
                result
            } else {
                emptyList()
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun acknowledgeIncoming(messageIds: List<String>): Boolean = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank() || messageIds.isEmpty() || !hasCredentials()) return@withContext false
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/sync/ack")
            conn = openConnection(url).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
            }
            val body = JSONObject().apply {
                put("message_ids", JSONArray(messageIds))
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use {
                it.write(body.toString())
                it.flush()
            }
            conn.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun fetchLatestCheckpointMetadata(): RemoteCheckpointMetadata? = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank()) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/checkpoints/latest")
            conn = openConnection(url).apply {
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val text = conn.inputStream.bufferedReader().use(BufferedReader::readText)
            val json = JSONObject(text)
            if (!json.optBoolean("has_checkpoint", false)) return@withContext null
            val cp = json.optJSONObject("checkpoint") ?: return@withContext null
            parseCheckpointMetadata(cp)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun uploadCheckpoint(
        weights: ByteArray,
        version: Int,
        timestampEpochMs: Long,
        correctionCount: Int,
        accuracyEstimate: Float?,
        sha256: String,
        signatureBase64: String?
    ): CheckpointUploadResponse? = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank() || weights.isEmpty()) return@withContext null
        val boundary = "StratumCp-${UUID.randomUUID().toString().replace("-", "")}"
        var conn: HttpURLConnection? = null
        try {
            val url = URL("$gatewayBaseUrl/api/checkpoints/upload")
            conn = openConnection(url, CONNECT_TIMEOUT_MS, TRANSFER_TIMEOUT_MS).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setRequestProperty("Accept", "application/json")
            }

            BufferedOutputStream(conn.outputStream).use { out ->
                writeFormField(out, boundary, "version", version.toString())
                writeFormField(out, boundary, "timestamp_epoch_ms", timestampEpochMs.toString())
                writeFormField(out, boundary, "correction_count", correctionCount.toString())
                if (accuracyEstimate != null) {
                    writeFormField(out, boundary, "accuracy_estimate", accuracyEstimate.toString())
                }
                writeFormField(out, boundary, "expected_sha256", sha256)
                if (!signatureBase64.isNullOrBlank()) {
                    writeFormField(out, boundary, "signature_base64", signatureBase64)
                }
                writeFilePart(out, boundary, "file", "adapter_v${version}.ckpt", "application/octet-stream", weights)
                out.write("--$boundary--\r\n".toByteArray(Charsets.UTF_8))
                out.flush()
            }

            if (conn.responseCode in 200..299) {
                val resText = conn.inputStream.bufferedReader().use(BufferedReader::readText)
                val json = JSONObject(resText)
                CheckpointUploadResponse(
                    accepted = json.optBoolean("accepted", false),
                    status = json.optString("status", "UNKNOWN"),
                    reason = json.optString("reason", "").takeIf { it.isNotBlank() },
                    checkpoint = json.optJSONObject("checkpoint")?.let(::parseCheckpointMetadata),
                    latestCheckpoint = json.optJSONObject("latest_checkpoint")?.let(::parseCheckpointMetadata)
                )
            } else {
                val err = conn.errorStream?.bufferedReader()?.use(BufferedReader::readText) ?: "HTTP ${conn.responseCode}"
                CheckpointUploadResponse(accepted = false, status = "ERROR", reason = err)
            }
        } catch (e: Exception) {
            CheckpointUploadResponse(accepted = false, status = "NETWORK_ERROR", reason = e.message)
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadCheckpoint(checkpointId: String): Pair<ByteArray, String>? = withContext(Dispatchers.IO) {
        if (gatewayBaseUrl.isBlank() || checkpointId.isBlank()) return@withContext null
        var conn: HttpURLConnection? = null
        try {
            val encoded = URLEncoder.encode(checkpointId, "UTF-8")
            val url = URL("$gatewayBaseUrl/api/checkpoints/$encoded/download")
            conn = openConnection(url, CONNECT_TIMEOUT_MS, TRANSFER_TIMEOUT_MS).apply {
                requestMethod = "GET"
            }
            if (conn.responseCode !in 200..299) return@withContext null

            val headerSha = conn.getHeaderField("X-Checkpoint-SHA256")?.trim()?.lowercase() ?: ""
            val baos = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(16384)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    if (baos.size() + read > MAX_CHECKPOINT_BYTES) {
                        throw IllegalStateException("Checkpoint download exceeded max allowed size")
                    }
                    baos.write(buf, 0, read)
                }
            }
            Pair(baos.toByteArray(), headerSha)
        } catch (e: Exception) {
            Log.w(TAG, "Checkpoint download error: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun parseCheckpointMetadata(cp: JSONObject): RemoteCheckpointMetadata {
        return RemoteCheckpointMetadata(
            checkpointId = cp.getString("checkpoint_id"),
            version = cp.getInt("version"),
            timestampEpochMs = cp.getLong("timestamp_epoch_ms"),
            sourceDeviceId = cp.optString("source_device_id", ""),
            sourceWorkerId = cp.optString("source_worker_id", ""),
            correctionCount = cp.optInt("correction_count", 0),
            accuracyEstimate = if (cp.isNull("accuracy_estimate")) null else cp.optDouble("accuracy_estimate").toFloat(),
            sizeBytes = cp.optLong("size_bytes", 0L),
            sha256 = cp.optString("sha256", ""),
            signatureBase64 = cp.optString("signature_base64", "").takeIf { it.isNotBlank() }
        )
    }

    private fun writeFormField(out: BufferedOutputStream, boundary: String, name: String, value: String) {
        val sb = StringBuilder()
        sb.append("--").append(boundary).append("\r\n")
        sb.append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
        sb.append(value).append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun writeFilePart(
        out: BufferedOutputStream,
        boundary: String,
        fieldName: String,
        filename: String,
        contentType: String,
        bytes: ByteArray
    ) {
        val safeName = filename.replace("\"", "_")
        val header = StringBuilder()
            .append("--").append(boundary).append("\r\n")
            .append("Content-Disposition: form-data; name=\"").append(fieldName)
            .append("\"; filename=\"").append(safeName).append("\"\r\n")
            .append("Content-Type: ").append(contentType).append("\r\n\r\n")
            .toString()
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.write("\r\n".toByteArray(Charsets.UTF_8))
    }

    private fun guessMimeType(filename: String): String {
        val lower = filename.lowercase()
        return when {
            lower.endsWith(".m4a") || lower.endsWith(".mp4") -> "audio/mp4"
            lower.endsWith(".aac") -> "audio/aac"
            lower.endsWith(".wav") -> "audio/wav"
            lower.endsWith(".ogg") -> "audio/ogg"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".csv") -> "text/csv"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            else -> "application/octet-stream"
        }
    }
}
