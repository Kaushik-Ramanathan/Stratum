package com.stratum.sync

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
import com.stratum.StratumApp
import com.stratum.alert.AlertManager
import com.stratum.chat.ChatManager
import com.stratum.data.db.StratumDatabase
import com.stratum.data.model.CheckpointEntity
import com.stratum.data.model.PeerDevice
import com.stratum.data.model.SyncDirection
import com.stratum.data.model.SyncRecordEntity
import com.stratum.data.model.SyncResult
import com.stratum.data.model.SyncStatus
import com.stratum.ml.ModelManager
import com.stratum.security.IdentityManager
import com.stratum.transport.ConnectedGatewayDevice
import com.stratum.transport.ConnectivityState
import com.stratum.transport.GatewayConfig
import com.stratum.transport.GatewayHealthResult
import com.stratum.transport.GatewaySettings
import com.stratum.transport.LocalNetworkTransport
import com.stratum.transport.MessageEnvelope
import com.stratum.transport.RemoteCheckpointMetadata
import com.stratum.transport.StoreAndForwardEngine
import com.stratum.transport.WifiNetworkManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Local Wi-Fi Gateway Sync Coordinator (replaces legacy BLE P2P SyncManager).
 *
 * Coordinates all three Stratum intelligence categories through the laptop-hosted
 * FastAPI gateway over a private local Wi-Fi network (Windows 11 Mobile Hotspot):
 * 1. Model Intelligence  — Verified model checkpoint upload/download with conflict resolution
 * 2. Human Intelligence  — Multi-device chat, voice-note attachments, and defect reports
 * 3. Safety Intelligence — Priority Emergency SOS and critical defect alert broadcasts
 */
class SyncManager private constructor(private val context: Context) {
    companion object {
        const val TAG = "SyncManager"
        private const val POLL_INTERVAL_MS = 3500L
        private const val HEARTBEAT_INTERVAL_MS = 12000L
        private const val CHECKPOINT_POLL_INTERVAL_MS = 20000L

        @Volatile
        private var instance: SyncManager? = null

        fun getInstance(context: Context): SyncManager {
            return instance ?: synchronized(this) {
                instance ?: SyncManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val app = context.applicationContext as StratumApp
    private val modelManager = ModelManager.getInstance()
    private val gatewayConfig = GatewayConfig.getInstance(context)
    val storeAndForwardEngine = StoreAndForwardEngine.getInstance(context)
    val localTransport: LocalNetworkTransport = storeAndForwardEngine.router.localTransport
    val wifiNetworkManager: WifiNetworkManager = WifiNetworkManager.getInstance(context)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val registerMutex = Mutex()
    private val syncMutex = Mutex()
    private val discoveryMutex = Mutex()
    private val processedIncomingIds = ConcurrentHashMap.newKeySet<String>()

    private var syncLoopJob: Job? = null
    private var lastHeartbeatMs: Long = 0L
    private var lastCheckpointPollMs: Long = 0L

    val gatewaySettings: StateFlow<GatewaySettings> = gatewayConfig.settings
    val connectivityState: StateFlow<ConnectivityState> = storeAndForwardEngine.router.connectivityState
    val lastHealthResult: StateFlow<GatewayHealthResult?> = storeAndForwardEngine.router.lastHealthResult
    val pendingQueueCount: StateFlow<Int> = storeAndForwardEngine.pendingCount
    val lastSuccessfulSyncEpochMs: StateFlow<Long?> = storeAndForwardEngine.lastSuccessfulSyncEpochMs

    private val _syncStatus = MutableStateFlow(SyncStatus.IDLE)
    val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    private val _connectedDevices = MutableStateFlow<List<ConnectedGatewayDevice>>(emptyList())
    val connectedDevices: StateFlow<List<ConnectedGatewayDevice>> = _connectedDevices.asStateFlow()

    /** Other Stratum devices connected to the same laptop gateway (replaces BLE peer list). */
    private val _peers = MutableStateFlow<List<PeerDevice>>(emptyList())
    val peers: StateFlow<List<PeerDevice>> = _peers.asStateFlow()

    private val _lastSyncResult = MutableStateFlow<SyncResult?>(null)
    val lastSyncResult: StateFlow<SyncResult?> = _lastSyncResult.asStateFlow()

    private val _latestGatewayCheckpoint = MutableStateFlow<RemoteCheckpointMetadata?>(null)
    val latestGatewayCheckpoint: StateFlow<RemoteCheckpointMetadata?> = _latestGatewayCheckpoint.asStateFlow()

    private val _checkpointStatusMessage = MutableStateFlow<String?>(null)
    val checkpointStatusMessage: StateFlow<String?> = _checkpointStatusMessage.asStateFlow()

    private val _isDeviceRegistered = MutableStateFlow(false)
    val isDeviceRegistered: StateFlow<Boolean> = _isDeviceRegistered.asStateFlow()

    init {
        initialize()
    }

    fun initialize() {
        val savedSettings = gatewayConfig.settings.value
        val baseUrl = savedSettings.baseUrl()
        if (baseUrl.isNotBlank()) {
            localTransport.updateGatewayUrl(baseUrl)
            val token = gatewayConfig.getDeviceToken(baseUrl)
            if (!token.isNullOrBlank()) {
                localTransport.updateCredentials(app.deviceId, token)
            }
        }

        // Allow StoreAndForwardEngine to trigger seamless device re-registration on HTTP 401
        storeAndForwardEngine.onAuthRequired = {
            ensureDeviceRegistered(forceRefresh = true)
        }

        // Keep LocalNetworkTransport bound to the active Wi-Fi link & auto-discover hotspot gateways
        wifiNetworkManager.onWifiLinkChanged = { explicitNetwork, ssid, dhcpGatewayIp ->
            localTransport.setExplicitWifiNetwork(explicitNetwork)
            scope.launch {
                if (ssid != null || dhcpGatewayIp != null) {
                    autoDiscoverGatewayOnWifi(ssid, dhcpGatewayIp)
                } else {
                    storeAndForwardEngine.router.checkConnectivity()
                }
            }
        }
        val initialSsid = wifiNetworkManager.connectedSsid.value
        val initialGw = wifiNetworkManager.connectedGatewayIp.value
        if (initialSsid != null || initialGw != null) {
            scope.launch { autoDiscoverGatewayOnWifi(initialSsid, initialGw) }
        }

        // React immediately when gateway connectivity comes online
        scope.launch {
            var prev = connectivityState.value
            connectivityState.collect { current ->
                if (prev != ConnectivityState.CONNECTED && current == ConnectivityState.CONNECTED) {
                    syncCycle(includeCheckpointSync = true)
                } else if (current == ConnectivityState.OFFLINE) {
                    _isDeviceRegistered.value = false
                    if (_syncStatus.value != SyncStatus.FAILED) {
                        _syncStatus.value = SyncStatus.IDLE
                    }
                }
                prev = current
            }
        }
    }

    fun isGatewayConnected(): Boolean = connectivityState.value == ConnectivityState.CONNECTED

    fun getWorkerDisplayName(): String {
        return gatewayConfig.settings.value.workerDisplayName.ifBlank {
            "Worker ${app.workerId.takeLast(4)}"
        }
    }

    /** Start periodic background Wi-Fi gateway synchronization (safe to call repeatedly). */
    fun startSync() {
        if (syncLoopJob?.isActive == true) return
        syncLoopJob = scope.launch {
            Log.i(TAG, "Local Wi-Fi gateway sync loop started")
            while (isActive) {
                try {
                    if (gatewayConfig.settings.value.isConfigured) {
                        val state = storeAndForwardEngine.router.connectivityState.value
                        if (state == ConnectivityState.CONNECTED) {
                            val now = System.currentTimeMillis()
                            val shouldCheckCp = (now - lastCheckpointPollMs) >= CHECKPOINT_POLL_INTERVAL_MS
                            syncCycle(includeCheckpointSync = shouldCheckCp)
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Gateway sync cycle error: ${e.message}")
                }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    fun stopSync() {
        syncLoopJob?.cancel()
        syncLoopJob = null
        _syncStatus.value = SyncStatus.IDLE
        Log.i(TAG, "Local Wi-Fi gateway sync loop paused")
    }

    /** Test reachability of a candidate laptop IP and port via GET /api/health. */
    suspend fun testGatewayConnection(
        host: String,
        port: Int,
        useHttps: Boolean = false
    ): GatewayHealthResult {
        val scheme = if (useHttps) "https" else "http"
        val candidateUrl = "$scheme://${host.trim()}:$port"
        return localTransport.testHealth(overrideBaseUrl = candidateUrl)
    }

    /** Save gateway address & worker label, update transport, probe health, and sync immediately. */
    suspend fun saveGatewayConfig(
        host: String,
        port: Int,
        workerName: String,
        useHttps: Boolean = false
    ): GatewayHealthResult {
        val saved = gatewayConfig.saveGateway(host, port, workerName, useHttps)
        val baseUrl = saved.baseUrl()
        localTransport.updateGatewayUrl(baseUrl)
        val savedToken = gatewayConfig.getDeviceToken(baseUrl)
        localTransport.updateCredentials(app.deviceId, savedToken)
        _isDeviceRegistered.value = false

        wifiNetworkManager.connectedSsid.value?.let { activeSsid ->
            wifiNetworkManager.savedStore.updateGatewayForSsid(activeSsid, saved.host, saved.port)
        }

        val health = localTransport.testHealth()
        storeAndForwardEngine.router.checkConnectivity()
        if (health.reachable) {
            startSync()
            syncNow()
        }
        return health
    }

    /**
     * Automatically discovers a reachable Stratum gateway on the active Wi-Fi network
     * by probing: (1) any remembered gateway for this SSID, (2) currently configured host,
     * and (3) the Wi-Fi DHCP default gateway IP (e.g. Windows 11 Hotspot 192.168.137.1:8000).
     */
    suspend fun autoDiscoverGatewayOnWifi(
        ssid: String? = wifiNetworkManager.connectedSsid.value,
        dhcpGatewayIp: String? = wifiNetworkManager.connectedGatewayIp.value
    ): Boolean = discoveryMutex.withLock {
        val candidates = LinkedHashSet<Pair<String, Int>>()
        val currentSettings = gatewayConfig.settings.value

        if (!ssid.isNullOrBlank()) {
            val savedWifi = wifiNetworkManager.savedStore.findBySsid(ssid)
            if (!savedWifi?.gatewayHost.isNullOrBlank()) {
                candidates.add(savedWifi!!.gatewayHost!! to savedWifi.gatewayPort)
            }
        }
        if (currentSettings.isConfigured) {
            candidates.add(currentSettings.host to currentSettings.port)
        }
        if (!dhcpGatewayIp.isNullOrBlank()) {
            candidates.add(dhcpGatewayIp to GatewayConfig.DEFAULT_PORT)
            if (currentSettings.port != GatewayConfig.DEFAULT_PORT) {
                candidates.add(dhcpGatewayIp to currentSettings.port)
            }
        }

        for ((host, port) in candidates) {
            val health = testGatewayConnection(host, port, useHttps = false)
            if (health.reachable) {
                val settingsChanged = !currentSettings.isConfigured ||
                    currentSettings.host != host ||
                    currentSettings.port != port
                if (settingsChanged) {
                    val saved = gatewayConfig.saveGateway(
                        host = host,
                        port = port,
                        workerDisplayName = currentSettings.workerDisplayName,
                        useHttps = false
                    )
                    val baseUrl = saved.baseUrl()
                    localTransport.updateGatewayUrl(baseUrl)
                    localTransport.updateCredentials(app.deviceId, gatewayConfig.getDeviceToken(baseUrl))
                    _isDeviceRegistered.value = false
                }
                if (!ssid.isNullOrBlank()) {
                    wifiNetworkManager.savedStore.updateGatewayForSsid(ssid, host, port)
                }
                storeAndForwardEngine.router.checkConnectivity()
                startSync()
                syncCycle(includeCheckpointSync = true)
                Log.i(TAG, "Auto-discovered Stratum gateway on Wi-Fi ($ssid): $host:$port")
                return true
            }
        }

        storeAndForwardEngine.router.checkConnectivity()
        false
    }

    /** Runs a full immediate sync: probe/discover -> register -> flush outbox -> pull incoming -> sync checkpoints. */
    suspend fun syncNow(): Boolean {
        var state = storeAndForwardEngine.router.checkConnectivity()
        if (state != ConnectivityState.CONNECTED) {
            val discovered = autoDiscoverGatewayOnWifi()
            if (discovered) {
                return true
            }
            state = storeAndForwardEngine.router.checkConnectivity()
        }
        if (state != ConnectivityState.CONNECTED) {
            _syncStatus.value = SyncStatus.IDLE
            return false
        }
        return syncCycle(includeCheckpointSync = true)
    }

    suspend fun retryFailedQueueItems() {
        storeAndForwardEngine.retryFailedMessages()
        syncNow()
    }

    private suspend fun syncCycle(includeCheckpointSync: Boolean): Boolean = syncMutex.withLock {
        if (!localTransport.isConfigured()) return false

        val registered = ensureDeviceRegistered(forceRefresh = false)
        if (!registered) {
            return false
        }

        val now = System.currentTimeMillis()
        if (now - lastHeartbeatMs >= HEARTBEAT_INTERVAL_MS) {
            localTransport.sendHeartbeat(
                adapterVersion = modelManager.adapterVersion,
                adapterTimestamp = modelManager.lastAdapterTimestamp,
                workerName = getWorkerDisplayName()
            )
            lastHeartbeatMs = now
        }

        // 1. Flush pending DTN outbox (SOS preempts routine messages)
        storeAndForwardEngine.processOutboxQueue()

        // 2. Pull pending messages addressed to this worker / broadcast & send receiver ACKs
        pullAndProcessIncoming()

        // 3. Refresh connected devices roster on the laptop gateway
        refreshConnectedDevices()

        // 4. Synchronize model checkpoints when requested or on interval
        if (includeCheckpointSync) {
            lastCheckpointPollMs = System.currentTimeMillis()
            syncCheckpointsInternal()
        }

        storeAndForwardEngine.markExternalSyncSuccess()
        true
    }

    suspend fun ensureDeviceRegistered(forceRefresh: Boolean = false): Boolean = registerMutex.withLock {
        val baseUrl = localTransport.getGatewayUrl()
        if (baseUrl.isBlank()) return false

        if (!forceRefresh && _isDeviceRegistered.value && localTransport.hasCredentials()) {
            return true
        }

        if (forceRefresh) {
            gatewayConfig.clearDeviceToken(baseUrl)
            localTransport.updateCredentials(app.deviceId, null)
            _isDeviceRegistered.value = false
        } else {
            val cached = gatewayConfig.getDeviceToken(baseUrl)
            if (!cached.isNullOrBlank()) {
                localTransport.updateCredentials(app.deviceId, cached)
            }
        }

        val identity = runCatching { IdentityManager.getInstance(context) }.getOrNull()
        val pubKey = identity?.getPublicKeyBase64() ?: "UNAVAILABLE"
        val fingerprint = identity?.getFingerprint() ?: app.deviceId.take(16)
        val deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "Android Device" }

        val reg = localTransport.registerDevice(
            deviceId = app.deviceId,
            workerId = app.workerId,
            workerName = getWorkerDisplayName(),
            deviceName = deviceModel,
            publicKeyBase64 = pubKey,
            keyFingerprint = fingerprint,
            adapterVersion = modelManager.adapterVersion,
            adapterTimestamp = modelManager.lastAdapterTimestamp
        )

        if (reg.success && !reg.deviceToken.isNullOrBlank()) {
            gatewayConfig.saveDeviceToken(baseUrl, reg.deviceToken)
            localTransport.updateCredentials(app.deviceId, reg.deviceToken)
            _isDeviceRegistered.value = true
            Log.i(TAG, "Device registered with gateway (${reg.gatewayId}): ${app.workerId}")
            return true
        } else {
            Log.w(TAG, "Device registration failed: ${reg.errorMessage}")
            _isDeviceRegistered.value = false
            return false
        }
    }

    private suspend fun refreshConnectedDevices() {
        val devices = localTransport.fetchConnectedDevices()
        _connectedDevices.value = devices
        _peers.value = devices
            .filter { it.deviceId != app.deviceId }
            .map { dev ->
                PeerDevice(
                    deviceId = dev.workerId,
                    deviceName = "${dev.workerName} (${dev.deviceName})",
                    rssi = if (dev.status == "LIVE") -45 else -80,
                    lastSeen = dev.lastSeenEpochMs,
                    isStratumPeer = true,
                    distanceMeters = 0f
                )
            }
    }

    private suspend fun pullAndProcessIncoming() {
        val incoming = localTransport.pollIncoming(
            workerId = app.workerId,
            sinceEpochMs = 0L,
            deviceId = app.deviceId
        )
        if (incoming.isEmpty()) return

        val ackIds = mutableListOf<String>()
        val chatManager = ChatManager.getInstance(context)
        val alertManager = AlertManager.getInstance(context)

        for (envelope in incoming) {
            // Skip own messages as an extra safety guard
            if (envelope.senderId == app.workerId || envelope.senderId == app.deviceId) {
                ackIds.add(envelope.id)
                continue
            }

            if (!processedIncomingIds.add(envelope.id)) {
                // Already processed locally — still acknowledge on gateway so it stops resending
                ackIds.add(envelope.id)
                continue
            }

            val handled = try {
                when (envelope.messageType) {
                    "EMERGENCY_SOS", "CRITICAL_ALERT" -> {
                        alertManager.onRemoteAlertEnvelope(envelope)
                        true
                    }
                    "VOICE_NOTE" -> {
                        val localAudio = downloadVoiceAttachmentIfPresent(envelope)
                        chatManager.receiveIncomingEnvelope(envelope, localAudio)
                        true
                    }
                    else -> {
                        chatManager.receiveIncomingEnvelope(envelope, null)
                        true
                    }
                }
            } catch (e: Exception) {
                processedIncomingIds.remove(envelope.id)
                Log.e(TAG, "Failed handling incoming envelope ${envelope.id}: ${e.message}")
                false
            }

            if (handled) {
                ackIds.add(envelope.id)
            }
        }

        if (ackIds.isNotEmpty()) {
            localTransport.acknowledgeIncoming(ackIds)
            Log.i(TAG, "Pulled & acknowledged ${ackIds.size} incoming gateway message(s)")
        }
    }

    private suspend fun downloadVoiceAttachmentIfPresent(envelope: MessageEnvelope): String? {
        val attId = envelope.attachmentId ?: return null
        val voiceDir = File(context.cacheDir, "voice_notes").apply { mkdirs() }
        val target = File(voiceDir, "rx_${attId}.m4a")
        if (target.exists() && target.length() > 0L) {
            return target.absolutePath
        }
        val ok = localTransport.downloadAttachment(
            attachmentId = attId,
            destFile = target,
            expectedSha256 = envelope.attachmentSha256
        )
        return if (ok && target.exists()) target.absolutePath else null
    }

    /** Public trigger for model adapter checkpoint synchronization (Payload 1: Model Intelligence). */
    suspend fun syncCheckpointsNow(): SyncResult = syncMutex.withLock {
        val state = storeAndForwardEngine.router.checkConnectivity()
        if (state != ConnectivityState.CONNECTED || !ensureDeviceRegistered(false)) {
            return SyncResult(
                success = false,
                peerDeviceId = "GATEWAY",
                direction = SyncDirection.SENT,
                checkpointVersion = modelManager.adapterVersion,
                bytesTransferred = 0L,
                durationMs = 0L,
                errorMessage = "Gateway offline — checkpoint sync deferred"
            )
        }
        syncCheckpointsInternal()
    }

    private suspend fun syncCheckpointsInternal(): SyncResult {
        val startTime = System.currentTimeMillis()
        _syncStatus.value = SyncStatus.TRANSFERRING

        val localVersion = modelManager.adapterVersion
        val localTimestamp = modelManager.lastAdapterTimestamp
        val remote = localTransport.fetchLatestCheckpointMetadata()
        _latestGatewayCheckpoint.value = remote

        val decision = if (remote == null) {
            ConflictDecision.LOCAL_NEWER
        } else {
            CheckpointVerifier.resolveConflict(
                localVersion = localVersion,
                localTimestamp = localTimestamp,
                remoteVersion = remote.version,
                remoteTimestamp = remote.timestampEpochMs
            )
        }

        val result = when (decision) {
            ConflictDecision.LOCAL_NEWER -> {
                val weights = modelManager.getCheckpointData()
                val verifyLocal = CheckpointVerifier.verify(weights)
                if (verifyLocal !is CheckpointVerificationResult.Valid) {
                    val reason = (verifyLocal as CheckpointVerificationResult.Invalid).reason
                    _checkpointStatusMessage.value = "Local checkpoint invalid: $reason"
                    _syncStatus.value = SyncStatus.FAILED
                    return SyncResult(false, "GATEWAY", SyncDirection.SENT, localVersion, 0L, System.currentTimeMillis() - startTime, reason)
                }

                val sigBase64 = runCatching {
                    val sig = IdentityManager.getInstance(context).sign(weights)
                    if (sig != null) Base64.encodeToString(sig, Base64.NO_WRAP) else null
                }.getOrNull()

                val activeCp = runCatching {
                    StratumDatabase.getInstance(context).checkpointDao().getActiveCheckpoint()
                }.getOrNull()

                val uploadResp = localTransport.uploadCheckpoint(
                    weights = weights,
                    version = localVersion,
                    timestampEpochMs = localTimestamp,
                    correctionCount = activeCp?.correctionCount ?: 0,
                    accuracyEstimate = activeCp?.accuracyEstimate,
                    sha256 = verifyLocal.sha256,
                    signatureBase64 = sigBase64
                )

                val duration = System.currentTimeMillis() - startTime
                if (uploadResp != null && uploadResp.accepted) {
                    _latestGatewayCheckpoint.value = uploadResp.checkpoint
                    _checkpointStatusMessage.value = "Uploaded adapter v$localVersion to gateway (${weights.size}B)"
                    recordSyncHistory("GATEWAY", "Local Wi-Fi Gateway", "SENT", uploadResp.checkpoint?.checkpointId ?: "cp-v$localVersion", localVersion, true, weights.size.toLong())
                    _syncStatus.value = SyncStatus.COMPLETE
                    SyncResult(true, "GATEWAY", SyncDirection.SENT, localVersion, weights.size.toLong(), duration)
                } else {
                    val err = uploadResp?.reason ?: "Checkpoint upload failed"
                    _checkpointStatusMessage.value = err
                    _syncStatus.value = SyncStatus.FAILED
                    SyncResult(false, "GATEWAY", SyncDirection.SENT, localVersion, 0L, duration, err)
                }
            }

            ConflictDecision.REMOTE_NEWER -> {
                val targetRemote = remote!!
                val downloaded = localTransport.downloadCheckpoint(targetRemote.checkpointId)
                val duration = System.currentTimeMillis() - startTime
                if (downloaded == null) {
                    _checkpointStatusMessage.value = "Failed downloading adapter v${targetRemote.version}"
                    _syncStatus.value = SyncStatus.FAILED
                    return SyncResult(false, targetRemote.sourceWorkerId, SyncDirection.RECEIVED, targetRemote.version, 0L, duration, "Download failed")
                }

                val (bytes, headerSha) = downloaded
                val expectedSha = targetRemote.sha256.ifBlank { headerSha }
                val verification = CheckpointVerifier.verify(bytes, expectedSha)
                if (verification !is CheckpointVerificationResult.Valid) {
                    val reason = (verification as CheckpointVerificationResult.Invalid).reason
                    Log.e(TAG, "Refused to load unverified checkpoint ${targetRemote.checkpointId}: $reason")
                    _checkpointStatusMessage.value = "Rejected corrupt checkpoint: $reason"
                    recordSyncHistory(targetRemote.sourceDeviceId, targetRemote.sourceWorkerId, "RECEIVED", targetRemote.checkpointId, targetRemote.version, false, bytes.size.toLong())
                    _syncStatus.value = SyncStatus.FAILED
                    return SyncResult(false, targetRemote.sourceWorkerId, SyncDirection.RECEIVED, targetRemote.version, 0L, duration, reason)
                }

                // Verified! Load into ModelManager and persist to encrypted Room DB
                val loaded = modelManager.loadCheckpoint(bytes, targetRemote.version, targetRemote.timestampEpochMs)
                if (!loaded) {
                    _checkpointStatusMessage.value = "Rejected checkpoint v${targetRemote.version} during staging"
                    recordSyncHistory(targetRemote.sourceDeviceId, targetRemote.sourceWorkerId, "RECEIVED", targetRemote.checkpointId, targetRemote.version, false, bytes.size.toLong())
                    _syncStatus.value = SyncStatus.FAILED
                    return SyncResult(false, targetRemote.sourceWorkerId, SyncDirection.RECEIVED, targetRemote.version, bytes.size.toLong(), duration, "ModelManager rejected checkpoint")
                }
                try {
                    val db = StratumDatabase.getInstance(context)
                    db.checkpointDao().deactivateAllCheckpoints()
                    db.checkpointDao().insert(
                        CheckpointEntity(
                            id = targetRemote.checkpointId,
                            version = targetRemote.version,
                            timestamp = targetRemote.timestampEpochMs,
                            sourceDeviceId = targetRemote.sourceDeviceId,
                            correctionCount = targetRemote.correctionCount,
                            accuracyEstimate = targetRemote.accuracyEstimate,
                            adapterWeights = bytes,
                            isActive = true
                        )
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "Failed saving downloaded checkpoint to Room: ${e.message}")
                }

                recordSyncHistory(targetRemote.sourceDeviceId, targetRemote.sourceWorkerId, "RECEIVED", targetRemote.checkpointId, targetRemote.version, true, bytes.size.toLong())
                _checkpointStatusMessage.value = "Verified & loaded adapter v${targetRemote.version} from ${targetRemote.sourceWorkerId}"
                _syncStatus.value = SyncStatus.COMPLETE
                SyncResult(true, targetRemote.sourceWorkerId, SyncDirection.RECEIVED, targetRemote.version, bytes.size.toLong(), duration)
            }

            ConflictDecision.EQUAL -> {
                val duration = System.currentTimeMillis() - startTime
                _checkpointStatusMessage.value = "Adapter v$localVersion up to date with gateway"
                _syncStatus.value = SyncStatus.COMPLETE
                SyncResult(true, "GATEWAY", SyncDirection.RECEIVED, localVersion, 0L, duration)
            }
        }

        _lastSyncResult.value = result
        return result
    }

    private suspend fun recordSyncHistory(
        peerDeviceId: String,
        peerDeviceName: String?,
        direction: String,
        checkpointId: String,
        version: Int,
        success: Boolean,
        bytes: Long
    ) {
        try {
            val db = StratumDatabase.getInstance(context)
            db.syncRecordDao().insert(
                SyncRecordEntity(
                    id = UUID.randomUUID().toString(),
                    peerDeviceId = peerDeviceId,
                    peerDeviceName = peerDeviceName,
                    direction = direction,
                    checkpointId = checkpointId,
                    checkpointVersion = version,
                    timestamp = System.currentTimeMillis(),
                    success = success,
                    bytesTransferred = bytes
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed recording sync history: ${e.message}")
        }
    }

    fun cleanup() {
        stopSync()
    }
}
