package com.stratum.transport

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Transport Router & Connectivity Monitor.
 *
 * Detects local Wi-Fi / LAN availability (including internet-less Windows Mobile Hotspot),
 * probes the configured laptop FastAPI gateway via /api/health, selects the optimal active
 * transport channel, and publishes ConnectivityState (CONNECTED, LIMITED_CONNECTIVITY, OFFLINE).
 */
class TransportRouter(
    private val context: Context?,
    val localTransport: LocalNetworkTransport = LocalNetworkTransport(appContext = context),
    val radioTransport: SimulatedRadioTransport = SimulatedRadioTransport(),
    private val autoStartProbing: Boolean = true
) {
    companion object {
        const val TAG = "TransportRouter"
        const val PROBE_INTERVAL_MS = 4000L

        fun createForTesting(
            localTransport: LocalNetworkTransport,
            radioTransport: SimulatedRadioTransport = SimulatedRadioTransport()
        ): TransportRouter {
            return TransportRouter(
                context = null,
                localTransport = localTransport,
                radioTransport = radioTransport,
                autoStartProbing = false
            )
        }
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val _connectivityState = MutableStateFlow(ConnectivityState.OFFLINE)
    val connectivityState: StateFlow<ConnectivityState> = _connectivityState.asStateFlow()

    private val _activeTransport = MutableStateFlow<TransportChannel?>(null)
    val activeTransport: StateFlow<TransportChannel?> = _activeTransport.asStateFlow()

    private val _isWifiConnected = MutableStateFlow(false)
    val isWifiConnected: StateFlow<Boolean> = _isWifiConnected.asStateFlow()

    private val _lastHealthResult = MutableStateFlow<GatewayHealthResult?>(null)
    val lastHealthResult: StateFlow<GatewayHealthResult?> = _lastHealthResult.asStateFlow()

    init {
        if (context != null) {
            val config = GatewayConfig.getInstance(context)
            val savedUrl = config.settings.value.baseUrl()
            if (savedUrl.isNotBlank() && !localTransport.isConfigured()) {
                localTransport.updateGatewayUrl(savedUrl)
            }
            scope.launch {
                config.settings.collect { settings ->
                    localTransport.updateGatewayUrl(settings.baseUrl())
                    if (autoStartProbing) {
                        checkConnectivity()
                    }
                }
            }
            if (autoStartProbing) {
                registerWifiNetworkCallback(context)
            }
        }
        if (autoStartProbing) {
            startProbing()
        }
    }

    private fun registerWifiNetworkCallback(ctx: Context) {
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _isWifiConnected.value = true
                    scope.launch { checkConnectivity() }
                }

                override fun onLost(network: Network) {
                    _isWifiConnected.value = detectLocalNetworkInterface()
                    scope.launch { checkConnectivity() }
                }
            })
        } catch (_: Throwable) {
            // Safe fallback to polling when callback registration is unavailable
        }
    }

    private fun startProbing() {
        scope.launch {
            while (isActive) {
                checkConnectivity()
                delay(PROBE_INTERVAL_MS)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun detectLocalNetworkInterface(): Boolean {
        if (localTransport.hasExplicitWifiNetwork()) return true
        val ctx = context ?: return true // JVM tests without Android Context probe directly
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val activeHasWifiOrLan = cm.activeNetwork?.let { nw ->
                val caps = cm.getNetworkCapabilities(nw)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true ||
                    caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            } ?: false
            if (activeHasWifiOrLan) return true

            // Important for offline Windows Mobile Hotspot: Wi-Fi may not be the default activeNetwork
            // if mobile data is also enabled, so scan allNetworks for TRANSPORT_WIFI / TRANSPORT_ETHERNET.
            cm.allNetworks.any { nw ->
                val caps = cm.getNetworkCapabilities(nw)
                caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
            }
        } catch (_: Throwable) {
            false
        }
    }

    /** Probes registered transport channels in priority order */
    suspend fun checkConnectivity(): ConnectivityState {
        val hasLocalInterface = detectLocalNetworkInterface()
        _isWifiConnected.value = hasLocalInterface

        // 1. Probe local Wi-Fi laptop gateway via /api/health
        if (hasLocalInterface && localTransport.isConfigured()) {
            val health = localTransport.testHealth()
            _lastHealthResult.value = health
            if (health.reachable) {
                _activeTransport.value = localTransport
                _connectivityState.value = ConnectivityState.CONNECTED
                return ConnectivityState.CONNECTED
            }
        } else if (!localTransport.isConfigured()) {
            _lastHealthResult.value = GatewayHealthResult(
                reachable = false,
                errorMessage = "Gateway IP not configured"
            )
        } else {
            _lastHealthResult.value = GatewayHealthResult(
                reachable = false,
                errorMessage = "Connect phone to laptop Wi-Fi hotspot"
            )
        }

        // 2. Probe simulated industrial radio fallback channel
        if (radioTransport.isAvailable()) {
            _activeTransport.value = radioTransport
            _connectivityState.value = ConnectivityState.LIMITED_CONNECTIVITY
            return ConnectivityState.LIMITED_CONNECTIVITY
        }

        // 3. Fallback to OFFLINE (app continues 100% locally)
        _activeTransport.value = null
        _connectivityState.value = ConnectivityState.OFFLINE
        return ConnectivityState.OFFLINE
    }

    fun forceState(state: ConnectivityState) {
        _connectivityState.value = state
        when (state) {
            ConnectivityState.OFFLINE -> _activeTransport.value = null
            ConnectivityState.CONNECTED -> _activeTransport.value = localTransport
            ConnectivityState.LIMITED_CONNECTIVITY -> _activeTransport.value = radioTransport
        }
    }
}
