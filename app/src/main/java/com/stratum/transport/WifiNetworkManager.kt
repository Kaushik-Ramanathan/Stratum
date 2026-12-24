package com.stratum.transport

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.ScanResult
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.net.Inet4Address

data class WifiFeedbackMessage(
    val text: String,
    val isError: Boolean = false
)

/**
 * Simple, reliable Android Wi-Fi scanner and connector (API 26–34).
 *
 * - Scans nearby Wi-Fi networks via WifiManager
 * - Tracks currently connected Wi-Fi (both system Wi-Fi and app-requested Wi-Fi)
 * - Maintains previously connected networks via SavedWifiStore (works on Android 10–14)
 * - Connects to selected networks via WifiNetworkSpecifier (API 29+) or WifiConfiguration (API 26–28)
 * - Extracts the DHCP/LinkProperties default gateway IP so Stratum Sync can auto-discover
 *   a laptop hotspot gateway without asking the user for manual IP addresses.
 */
class WifiNetworkManager private constructor(context: Context) {

    companion object {
        private const val TAG = "WifiNetworkManager"
        private const val SCAN_TIMEOUT_MS = 5000L
        private const val SPECIFIER_TIMEOUT_MS = 30_000

        @Volatile
        private var INSTANCE: WifiNetworkManager? = null

        fun getInstance(context: Context): WifiNetworkManager {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: WifiNetworkManager(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val locationManager =
        appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    val savedStore = SavedWifiStore.getInstance(appContext)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var scanTimeoutJob: Job? = null
    private var legacyConnectJob: Job? = null

    private val _isWifiEnabled = MutableStateFlow(runCatching { wifiManager.isWifiEnabled }.getOrDefault(false))
    val isWifiEnabled: StateFlow<Boolean> = _isWifiEnabled.asStateFlow()

    private val _isLocationEnabled = MutableStateFlow(checkLocationEnabled())
    val isLocationEnabled: StateFlow<Boolean> = _isLocationEnabled.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _connectedSsid = MutableStateFlow<String?>(null)
    val connectedSsid: StateFlow<String?> = _connectedSsid.asStateFlow()

    private val _connectedRssi = MutableStateFlow<Int?>(null)
    val connectedRssi: StateFlow<Int?> = _connectedRssi.asStateFlow()

    private val _connectedGatewayIp = MutableStateFlow<String?>(null)
    val connectedGatewayIp: StateFlow<String?> = _connectedGatewayIp.asStateFlow()

    private val _isAppManagedConnection = MutableStateFlow(false)
    val isAppManagedConnection: StateFlow<Boolean> = _isAppManagedConnection.asStateFlow()

    private val _connectingSsid = MutableStateFlow<String?>(null)
    val connectingSsid: StateFlow<String?> = _connectingSsid.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<WifiFeedbackMessage?>(null)
    val feedbackMessage: StateFlow<WifiFeedbackMessage?> = _feedbackMessage.asStateFlow()

    /** Emitted when a saved password failed and UI should prompt the user to re-enter it. */
    private val _passwordPromptNeeded = MutableStateFlow<Pair<String, WifiSecurity>?>(null)
    val passwordPromptNeeded: StateFlow<Pair<String, WifiSecurity>?> = _passwordPromptNeeded.asStateFlow()

    private val _rawScanResults = MutableStateFlow<List<NearbyWifiNetwork>>(emptyList())

    val partitionedNetworks: StateFlow<WifiPartitionResult> = combine(
        _connectedSsid,
        savedStore.savedNetworks,
        _rawScanResults
    ) { connected, saved, scanned ->
        WifiScanUtils.partitionNetworks(connected, saved, scanned)
    }.stateIn(
        scope = scope,
        started = SharingStarted.Eagerly,
        initialValue = WifiPartitionResult(emptyList(), emptyList())
    )

    @Volatile
    private var activeSpecifierCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var activeSpecifierNetwork: Network? = null

    @Volatile
    private var activeSpecifierSsid: String? = null

    @Volatile
    private var passiveWifiCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var receiversRegistered = false

    @Volatile
    private var lastAutoDiscoveryKey: String? = null

    /**
     * Hook invoked by SyncManager when Wi-Fi connects or updates its gateway IP.
     * Arguments: (explicitAppNetworkOrNull, connectedSsidOrNull, dhcpGatewayIpOrNull)
     */
    @Volatile
    var onWifiLinkChanged: ((Network?, String?, String?) -> Unit)? = null

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiManager.SCAN_RESULTS_AVAILABLE_ACTION -> {
                    scanTimeoutJob?.cancel()
                    _isScanning.value = false
                    readCachedScanResults()
                }
                WifiManager.WIFI_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN)
                    val enabled = state == WifiManager.WIFI_STATE_ENABLED
                    _isWifiEnabled.value = enabled
                    if (enabled) {
                        refreshWifiState()
                        startScan()
                    } else {
                        _isScanning.value = false
                        _rawScanResults.value = emptyList()
                        if (!_isAppManagedConnection.value) {
                            _connectedSsid.value = null
                            _connectedRssi.value = null
                            _connectedGatewayIp.value = null
                        }
                    }
                }
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                    refreshActiveWifiConnection()
                }
                LocationManager.PROVIDERS_CHANGED_ACTION -> {
                    _isLocationEnabled.value = checkLocationEnabled()
                    if (_isLocationEnabled.value) {
                        refreshWifiState()
                        startScan()
                    }
                }
            }
        }
    }

    init {
        registerReceivers()
        registerPassiveWifiCallback()
        refreshWifiState()
    }

    fun hasScanPermission(): Boolean {
        val fineGranted = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fineGranted
    }

    fun checkLocationEnabled(): Boolean {
        val lm = locationManager ?: return true
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(true)
    }

    private fun registerReceivers() {
        if (receiversRegistered) return
        try {
            val filter = IntentFilter().apply {
                addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            }
            ContextCompat.registerReceiver(
                appContext,
                systemReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiversRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed registering Wi-Fi receivers: ${e.message}")
        }
    }

    private fun registerPassiveWifiCallback() {
        try {
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()

            val callback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
                    override fun onAvailable(network: Network) {
                        handlePassiveNetworkUpdate(network, connectivityManager.getNetworkCapabilities(network))
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        handlePassiveNetworkUpdate(network, caps)
                    }

                    override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                        if (activeSpecifierNetwork == null) {
                            val gw = extractGatewayIpv4(linkProperties) ?: readDhcpGatewayIp()
                            if (gw != null && gw != _connectedGatewayIp.value) {
                                _connectedGatewayIp.value = gw
                                notifyWifiLinkIfChanged(null, _connectedSsid.value, gw)
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        if (activeSpecifierNetwork == null) {
                            refreshActiveWifiConnection()
                        }
                    }
                }
            } else {
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handlePassiveNetworkUpdate(network, connectivityManager.getNetworkCapabilities(network))
                    }

                    override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                        if (activeSpecifierNetwork == null) {
                            val gw = extractGatewayIpv4(linkProperties) ?: readDhcpGatewayIp()
                            if (gw != null && gw != _connectedGatewayIp.value) {
                                _connectedGatewayIp.value = gw
                                notifyWifiLinkIfChanged(null, _connectedSsid.value, gw)
                            }
                        }
                    }

                    override fun onLost(network: Network) {
                        if (activeSpecifierNetwork == null) {
                            refreshActiveWifiConnection()
                        }
                    }
                }
            }

            connectivityManager.registerNetworkCallback(request, callback)
            passiveWifiCallback = callback
        } catch (e: Exception) {
            Log.w(TAG, "Passive Wi-Fi callback registration failed: ${e.message}")
        }
    }

    private fun handlePassiveNetworkUpdate(network: Network, caps: NetworkCapabilities?) {
        // Don't overwrite explicit app-managed WifiNetworkSpecifier connection
        if (activeSpecifierNetwork != null && activeSpecifierNetwork != network) return

        val wifiInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            caps?.transportInfo as? WifiInfo
        } else {
            null
        } ?: readLegacyWifiInfo()

        val ssid = WifiScanUtils.normalizeSsid(wifiInfo?.ssid) ?: activeSpecifierSsid
        val rssi = wifiInfo?.rssi?.takeIf { it in -127..-1 }
        val gw = extractGatewayIpv4(connectivityManager.getLinkProperties(network)) ?: readDhcpGatewayIp()

        if (ssid != null) {
            _connectedSsid.value = ssid
            _connectedRssi.value = rssi
            _connectedGatewayIp.value = gw

            val matchedScan = _rawScanResults.value.firstOrNull { it.ssid == ssid }
            val existing = savedStore.findBySsid(ssid)
            val security = matchedScan?.security ?: existing?.security ?: WifiSecurity.WPA_WPA2
            savedStore.recordConnected(
                ssid = ssid,
                security = security
            )
            notifyWifiLinkIfChanged(activeSpecifierNetwork, ssid, gw)
        } else if (gw != null) {
            _connectedGatewayIp.value = gw
            notifyWifiLinkIfChanged(activeSpecifierNetwork, _connectedSsid.value, gw)
        }
    }

    /** Refreshes Wi-Fi power, location toggle, active SSID, saved networks, and cached scans. */
    fun refreshWifiState() {
        _isWifiEnabled.value = runCatching { wifiManager.isWifiEnabled }.getOrDefault(false)
        _isLocationEnabled.value = checkLocationEnabled()
        seedLegacyConfiguredNetworksIfAvailable()
        readCachedScanResults()
        refreshActiveWifiConnection()
    }

    @Suppress("DEPRECATION")
    private fun seedLegacyConfiguredNetworksIfAvailable() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return
        if (!hasScanPermission()) return
        try {
            val configured = wifiManager.configuredNetworks ?: return
            for (cfg in configured) {
                val ssid = WifiScanUtils.normalizeSsid(cfg.SSID) ?: continue
                val isOpen = cfg.allowedKeyManagement.get(WifiConfiguration.KeyMgmt.NONE) &&
                    cfg.wepKeys?.all { it == null } != false
                savedStore.seedPreviousNetworkIfAbsent(
                    ssid = ssid,
                    security = if (isOpen) WifiSecurity.OPEN else WifiSecurity.WPA_WPA2
                )
            }
        } catch (_: SecurityException) {
            // The OS can revoke Wi-Fi access between the check and the read.
            return
        } catch (_: Throwable) {
            // Ignored on restricted devices
        }
    }

    @SuppressLint("MissingPermission")
    fun readCachedScanResults() {
        if (!_isWifiEnabled.value) {
            _rawScanResults.value = emptyList()
            return
        }
        if (!hasScanPermission()) {
            return
        }
        try {
            val raw: List<ScanResult> = wifiManager.scanResults ?: emptyList()
            val mapped = raw.mapNotNull { sr ->
                val ssid = extractScanSsid(sr) ?: return@mapNotNull null
                NearbyWifiNetwork(
                    ssid = ssid,
                    bssid = sr.BSSID.orEmpty(),
                    rssi = sr.level,
                    signalLevel = WifiScanUtils.rssiToLevel(sr.level),
                    security = WifiScanUtils.parseSecurity(sr.capabilities),
                    frequencyMhz = sr.frequency
                )
            }
            _rawScanResults.value = WifiScanUtils.deduplicateAndSortScans(mapped)
        } catch (e: SecurityException) {
            Log.w(TAG, "Missing permission reading scan results: ${e.message}")
        } catch (e: Exception) {
            Log.w(TAG, "Error reading scan results: ${e.message}")
        }
    }

    @Suppress("DEPRECATION")
    private fun extractScanSsid(sr: ScanResult): String? {
        val raw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            sr.wifiSsid?.bytes?.let { bytes ->
                runCatching { String(bytes, Charsets.UTF_8) }.getOrNull()
            } ?: sr.SSID
        } else {
            sr.SSID
        }
        return WifiScanUtils.normalizeSsid(raw)
    }

    /** Triggers an active nearby Wi-Fi scan (falls back gracefully to cached results if throttled). */
    @Suppress("DEPRECATION")
    fun startScan() {
        _isWifiEnabled.value = runCatching { wifiManager.isWifiEnabled }.getOrDefault(false)
        _isLocationEnabled.value = checkLocationEnabled()

        if (!_isWifiEnabled.value || !hasScanPermission()) {
            _isScanning.value = false
            return
        }

        // Populate immediately from latest cached scan results while new scan runs
        readCachedScanResults()

        _isScanning.value = true
        scanTimeoutJob?.cancel()
        val started = runCatching { wifiManager.startScan() }.getOrDefault(false)
        if (!started) {
            // Android throttles foreground apps to 4 scans per 2 minutes — cached results still work!
            scanTimeoutJob = scope.launch {
                delay(650L)
                readCachedScanResults()
                _isScanning.value = false
            }
        } else {
            scanTimeoutJob = scope.launch {
                delay(SCAN_TIMEOUT_MS)
                readCachedScanResults()
                _isScanning.value = false
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun readLegacyWifiInfo(): WifiInfo? {
        return try {
            wifiManager.connectionInfo
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun readDhcpGatewayIp(): String? {
        return try {
            WifiScanUtils.ipv4IntToString(wifiManager.dhcpInfo?.gateway ?: 0)
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractGatewayIpv4(linkProperties: LinkProperties?): String? {
        if (linkProperties == null) return null
        val defaultGw = linkProperties.routes
            .firstOrNull { route ->
                route.isDefaultRoute && route.gateway is Inet4Address && route.gateway?.isAnyLocalAddress == false
            }
            ?.gateway?.hostAddress
        if (!defaultGw.isNullOrBlank()) return defaultGw

        return linkProperties.routes
            .firstOrNull { route ->
                route.gateway is Inet4Address && route.gateway?.isAnyLocalAddress == false
            }
            ?.gateway?.hostAddress
    }

    @Suppress("DEPRECATION")
    fun refreshActiveWifiConnection() {
        if (activeSpecifierNetwork != null && activeSpecifierSsid != null) {
            _connectedSsid.value = activeSpecifierSsid
            _isAppManagedConnection.value = true
            val gw = extractGatewayIpv4(connectivityManager.getLinkProperties(activeSpecifierNetwork))
                ?: readDhcpGatewayIp()
            if (gw != null) _connectedGatewayIp.value = gw
            return
        }

        if (!_isWifiEnabled.value) {
            _connectedSsid.value = null
            _connectedRssi.value = null
            _connectedGatewayIp.value = null
            _isAppManagedConnection.value = false
            return
        }

        val wifiNetwork = findActiveSystemWifiNetwork()
        if (wifiNetwork == null) {
            _connectedSsid.value = null
            _connectedRssi.value = null
            _connectedGatewayIp.value = null
            _isAppManagedConnection.value = false
            return
        }

        val caps = runCatching { connectivityManager.getNetworkCapabilities(wifiNetwork) }.getOrNull()
        val info = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) caps?.transportInfo as? WifiInfo else null)
            ?: readLegacyWifiInfo()
        val ssid = WifiScanUtils.normalizeSsid(info?.ssid)
        val rssi = info?.rssi?.takeIf { it in -127..-1 }
        val gw = extractGatewayIpv4(runCatching { connectivityManager.getLinkProperties(wifiNetwork) }.getOrNull())
            ?: readDhcpGatewayIp()

        _connectedSsid.value = ssid
        _connectedRssi.value = rssi
        _connectedGatewayIp.value = gw
        _isAppManagedConnection.value = false

        if (ssid != null) {
            val matchedScan = _rawScanResults.value.firstOrNull { it.ssid == ssid }
            val existing = savedStore.findBySsid(ssid)
            savedStore.recordConnected(
                ssid = ssid,
                security = matchedScan?.security ?: existing?.security ?: WifiSecurity.WPA_WPA2
            )
            notifyWifiLinkIfChanged(null, ssid, gw)
        }
    }

    @Suppress("DEPRECATION")
    private fun findActiveSystemWifiNetwork(): Network? {
        return try {
            val active = connectivityManager.activeNetwork
            if (active != null &&
                connectivityManager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            ) {
                return active
            }
            connectivityManager.allNetworks.firstOrNull { nw ->
                connectivityManager.getNetworkCapabilities(nw)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun notifyWifiLinkIfChanged(explicitNetwork: Network?, ssid: String?, gatewayIp: String?) {
        val key = "${explicitNetwork != null}|${ssid.orEmpty()}|${gatewayIp.orEmpty()}"
        if (key == lastAutoDiscoveryKey) return
        lastAutoDiscoveryKey = key
        onWifiLinkChanged?.invoke(explicitNetwork, ssid, gatewayIp)
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }

    fun consumePasswordPromptNeeded() {
        _passwordPromptNeeded.value = null
    }

    fun setInfoMessage(message: String, isError: Boolean = false) {
        _feedbackMessage.value = WifiFeedbackMessage(message, isError)
    }

    /**
     * Connects to a Wi-Fi network (nearby or previously connected).
     * If `password` is null for a secured network, uses the stored encrypted password if available.
     */
    fun connectToNetwork(
        ssid: String,
        security: WifiSecurity,
        password: String? = null
    ) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        if (!_isWifiEnabled.value) {
            _feedbackMessage.value = WifiFeedbackMessage("Turn on Wi-Fi first.", isError = true)
            return
        }

        if (security.isSecured && !security.supportsDirectPassphrase) {
            _feedbackMessage.value = WifiFeedbackMessage(
                "${security.displayName} networks must be connected in System Wi-Fi Settings.",
                isError = false
            )
            openWifiPanel(appContext)
            return
        }

        val usedSavedPassword: Boolean
        val resolvedPassword: String?
        if (!security.isSecured) {
            resolvedPassword = null
            usedSavedPassword = false
        } else if (!password.isNullOrEmpty()) {
            resolvedPassword = password
            usedSavedPassword = false
        } else {
            val saved = savedStore.getSavedPassword(cleanSsid)
            if (saved.isNullOrEmpty()) {
                _passwordPromptNeeded.value = cleanSsid to security
                return
            }
            resolvedPassword = saved
            usedSavedPassword = true
        }

        if (security.isSecured) {
            val err = WifiScanUtils.validatePassphrase(security, resolvedPassword.orEmpty())
            if (err != null) {
                _feedbackMessage.value = WifiFeedbackMessage(err, isError = true)
                return
            }
        }

        _feedbackMessage.value = null
        _connectingSsid.value = cleanSsid

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            connectWithNetworkSpecifier(cleanSsid, security, resolvedPassword, usedSavedPassword)
        } else {
            connectLegacy(cleanSsid, security, resolvedPassword, usedSavedPassword)
        }
    }

    @SuppressLint("NewApi")
    private fun connectWithNetworkSpecifier(
        ssid: String,
        security: WifiSecurity,
        passphrase: String?,
        usedSavedPassword: Boolean
    ) {
        // Release any previous app-managed Wi-Fi request first
        releaseAppManagedConnection(notifyDisconnect = false)

        try {
            val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(ssid)
            if (security.isSecured && !passphrase.isNullOrEmpty()) {
                if (security.useWpa3OnlySpecifier) {
                    specifierBuilder.setWpa3Passphrase(passphrase)
                } else {
                    specifierBuilder.setWpa2Passphrase(passphrase)
                }
            }

            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .setNetworkSpecifier(specifierBuilder.build())
                .build()

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.i(TAG, "Connected to Wi-Fi via WifiNetworkSpecifier: $ssid")
                    activeSpecifierNetwork = network
                    activeSpecifierSsid = ssid
                    runCatching { connectivityManager.bindProcessToNetwork(network) }

                    val gw = extractGatewayIpv4(connectivityManager.getLinkProperties(network))
                        ?: readDhcpGatewayIp()
                    val matchedScan = _rawScanResults.value.firstOrNull { it.ssid == ssid }

                    _connectingSsid.value = null
                    _connectedSsid.value = ssid
                    _connectedRssi.value = matchedScan?.rssi
                    _connectedGatewayIp.value = gw
                    _isAppManagedConnection.value = true
                    _feedbackMessage.value = WifiFeedbackMessage("Connected to $ssid", isError = false)

                    savedStore.recordConnected(
                        ssid = ssid,
                        security = security,
                        password = passphrase
                    )

                    lastAutoDiscoveryKey = null
                    notifyWifiLinkIfChanged(network, ssid, gw)
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    if (network != activeSpecifierNetwork) return
                    val gw = extractGatewayIpv4(linkProperties) ?: readDhcpGatewayIp()
                    if (gw != null && gw != _connectedGatewayIp.value) {
                        _connectedGatewayIp.value = gw
                        notifyWifiLinkIfChanged(network, ssid, gw)
                    }
                }

                override fun onUnavailable() {
                    Log.w(TAG, "WifiNetworkSpecifier unavailable for $ssid")
                    if (activeSpecifierCallback === this) {
                        activeSpecifierCallback = null
                    }
                    _connectingSsid.value = null
                    if (usedSavedPassword) {
                        savedStore.clearSavedPassword(ssid)
                        _passwordPromptNeeded.value = ssid to security
                        _feedbackMessage.value = WifiFeedbackMessage(
                            "Saved password didn't connect to $ssid. Enter password to retry.",
                            isError = true
                        )
                    } else {
                        _feedbackMessage.value = WifiFeedbackMessage(
                            "Could not connect to $ssid. Check password or try again.",
                            isError = true
                        )
                    }
                }

                override fun onLost(network: Network) {
                    if (network == activeSpecifierNetwork) {
                        Log.i(TAG, "Lost app-managed Wi-Fi network: $ssid")
                        runCatching { connectivityManager.bindProcessToNetwork(null) }
                        activeSpecifierNetwork = null
                        activeSpecifierSsid = null
                        _isAppManagedConnection.value = false
                        lastAutoDiscoveryKey = null
                        onWifiLinkChanged?.invoke(null, null, null)
                        refreshActiveWifiConnection()
                    }
                }
            }

            activeSpecifierCallback = callback
            connectivityManager.requestNetwork(request, callback, SPECIFIER_TIMEOUT_MS)
        } catch (e: Exception) {
            Log.e(TAG, "Failed requesting Wi-Fi network $ssid: ${e.message}")
            _connectingSsid.value = null
            _feedbackMessage.value = WifiFeedbackMessage(
                "Unable to connect to $ssid (${e.message ?: "error"}).",
                isError = true
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun connectLegacy(
        ssid: String,
        security: WifiSecurity,
        passphrase: String?,
        usedSavedPassword: Boolean
    ) {
        legacyConnectJob?.cancel()
        legacyConnectJob = scope.launch {
            try {
                val config = WifiConfiguration().apply {
                    SSID = "\"$ssid\""
                    if (!security.isSecured) {
                        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
                    } else {
                        preSharedKey = "\"$passphrase\""
                        allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK)
                    }
                }
                val netId = wifiManager.addNetwork(config)
                if (netId == -1) {
                    _connectingSsid.value = null
                    _feedbackMessage.value = WifiFeedbackMessage("Could not add network $ssid.", isError = true)
                    return@launch
                }
                wifiManager.disconnect()
                val enabled = wifiManager.enableNetwork(netId, true)
                wifiManager.reconnect()
                if (!enabled) {
                    _connectingSsid.value = null
                    _feedbackMessage.value = WifiFeedbackMessage("Could not switch to $ssid.", isError = true)
                    return@launch
                }

                // Wait up to 12 seconds for connection to complete
                var connected = false
                repeat(24) {
                    delay(500L)
                    val curSsid = WifiScanUtils.normalizeSsid(readLegacyWifiInfo()?.ssid)
                    if (curSsid == ssid) {
                        connected = true
                        return@repeat
                    }
                }

                _connectingSsid.value = null
                if (connected) {
                    val gw = readDhcpGatewayIp()
                    _connectedSsid.value = ssid
                    _connectedGatewayIp.value = gw
                    savedStore.recordConnected(ssid = ssid, security = security, password = passphrase)
                    _feedbackMessage.value = WifiFeedbackMessage("Connected to $ssid", isError = false)
                    lastAutoDiscoveryKey = null
                    notifyWifiLinkIfChanged(null, ssid, gw)
                } else {
                    if (usedSavedPassword) {
                        savedStore.clearSavedPassword(ssid)
                        _passwordPromptNeeded.value = ssid to security
                    }
                    _feedbackMessage.value = WifiFeedbackMessage(
                        "Timed out connecting to $ssid. Check password and try again.",
                        isError = true
                    )
                }
            } catch (e: Exception) {
                _connectingSsid.value = null
                _feedbackMessage.value = WifiFeedbackMessage("Connection failed: ${e.message}", isError = true)
            }
        }
    }

    /** Disconnects from current Wi-Fi (or opens system Wi-Fi panel on Android 10+ for system-owned Wi-Fi). */
    @Suppress("DEPRECATION")
    fun disconnect(uiContext: Context) {
        if (activeSpecifierCallback != null) {
            val prevSsid = activeSpecifierSsid
            releaseAppManagedConnection(notifyDisconnect = true)
            refreshActiveWifiConnection()
            _feedbackMessage.value = WifiFeedbackMessage(
                if (prevSsid != null) "Disconnected from $prevSsid" else "Disconnected",
                isError = false
            )
            return
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            runCatching { wifiManager.disconnect() }
            _connectedSsid.value = null
            _connectedRssi.value = null
            _connectedGatewayIp.value = null
            lastAutoDiscoveryKey = null
            onWifiLinkChanged?.invoke(null, null, null)
            _feedbackMessage.value = WifiFeedbackMessage("Disconnected from Wi-Fi", isError = false)
        } else {
            // Android 10+ does not allow apps to disconnect system-managed Wi-Fi silently; open native panel.
            openWifiPanel(uiContext)
        }
    }

    private fun releaseAppManagedConnection(notifyDisconnect: Boolean) {
        val cb = activeSpecifierCallback
        activeSpecifierCallback = null
        activeSpecifierNetwork = null
        activeSpecifierSsid = null
        _isAppManagedConnection.value = false
        if (cb != null) {
            runCatching { connectivityManager.bindProcessToNetwork(null) }
            runCatching { connectivityManager.unregisterNetworkCallback(cb) }
        }
        if (notifyDisconnect) {
            lastAutoDiscoveryKey = null
            onWifiLinkChanged?.invoke(null, null, null)
        }
    }

    fun forgetNetwork(ssid: String) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        if (activeSpecifierSsid == cleanSsid) {
            releaseAppManagedConnection(notifyDisconnect = true)
            refreshActiveWifiConnection()
        }
        savedStore.forgetNetwork(cleanSsid)
        _feedbackMessage.value = WifiFeedbackMessage("Removed $cleanSsid from saved networks", isError = false)
    }

    @Suppress("DEPRECATION")
    fun requestEnableWifi(uiContext: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            val ok = runCatching { wifiManager.setWifiEnabled(true) }.getOrDefault(false)
            if (ok) {
                _isWifiEnabled.value = true
                startScan()
                return
            }
        }
        openWifiPanel(uiContext)
    }

    fun openWifiPanel(uiContext: Context) {
        val panelIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Intent(Settings.Panel.ACTION_WIFI)
        } else {
            Intent(Settings.ACTION_WIFI_SETTINGS)
        }
        val launched = launchSettingsIntent(uiContext, panelIntent)
        if (!launched) {
            launchSettingsIntent(uiContext, Intent(Settings.ACTION_WIFI_SETTINGS))
        }
    }

    fun openLocationSettings(uiContext: Context) {
        launchSettingsIntent(uiContext, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
    }

    private fun launchSettingsIntent(uiContext: Context, intent: Intent): Boolean {
        return try {
            if (uiContext !is android.app.Activity) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            uiContext.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to launch settings intent ${intent.action}: ${e.message}")
            false
        }
    }
}
