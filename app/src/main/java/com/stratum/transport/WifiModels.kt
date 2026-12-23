package com.stratum.transport

import java.util.Locale

enum class WifiSecurity(
    val displayName: String,
    val isSecured: Boolean,
    val supportsDirectPassphrase: Boolean
) {
    OPEN("Open", isSecured = false, supportsDirectPassphrase = false),
    WEP("WEP", isSecured = true, supportsDirectPassphrase = false),
    WPA_WPA2("WPA/WPA2", isSecured = true, supportsDirectPassphrase = true),
    WPA2_WPA3("WPA2/WPA3", isSecured = true, supportsDirectPassphrase = true),
    WPA3("WPA3", isSecured = true, supportsDirectPassphrase = true),
    EAP("Enterprise", isSecured = true, supportsDirectPassphrase = false);

    /** Only pure WPA3 networks should use setWpa3Passphrase; mixed WPA2/WPA3 uses WPA2 passphrase API. */
    val useWpa3OnlySpecifier: Boolean
        get() = this == WPA3
}

data class NearbyWifiNetwork(
    val ssid: String,
    val bssid: String = "",
    val rssi: Int = -65,
    val signalLevel: Int = WifiScanUtils.rssiToLevel(rssi),
    val security: WifiSecurity = WifiSecurity.WPA_WPA2,
    val frequencyMhz: Int = 2412
)

data class SavedWifiNetwork(
    val ssid: String,
    val security: WifiSecurity = WifiSecurity.WPA_WPA2,
    val lastConnectedEpochMs: Long = System.currentTimeMillis(),
    val hasSavedPassword: Boolean = false,
    val gatewayHost: String? = null,
    val gatewayPort: Int = GatewayConfig.DEFAULT_PORT
)

data class PreviousWifiDisplayItem(
    val saved: SavedWifiNetwork,
    val isConnected: Boolean,
    val inRange: Boolean,
    val signalLevel: Int,
    val effectiveSecurity: WifiSecurity
)

data class WifiPartitionResult(
    val previousNetworks: List<PreviousWifiDisplayItem>,
    val nearbyNetworks: List<NearbyWifiNetwork>
)

/**
 * Pure, JVM-testable utilities for Wi-Fi SSID normalization, security parsing,
 * RSSI signal bars, scan deduplication, and partitioning into Previous vs Nearby lists.
 */
object WifiScanUtils {

    fun normalizeSsid(raw: String?): String? {
        if (raw == null) return null
        val cleaned = raw.trim().removeSurrounding("\"").trim()
        if (cleaned.isEmpty()) return null
        val lower = cleaned.lowercase(Locale.US)
        if (lower == "<unknown ssid>" || lower == "0x") return null
        return cleaned
    }

    fun parseSecurity(capabilities: String?): WifiSecurity {
        val caps = capabilities?.uppercase(Locale.US).orEmpty()
        if (caps.isBlank()) return WifiSecurity.OPEN
        if (caps.contains("EAP") || caps.contains("IEEE8021X")) {
            return WifiSecurity.EAP
        }
        val hasSae = caps.contains("SAE")
        val hasPsk = caps.contains("PSK")
        val hasWpaLegacy = caps.contains("WPA-") || caps.contains("WPA2-")
        return when {
            hasSae && (hasPsk || hasWpaLegacy) -> WifiSecurity.WPA2_WPA3
            hasSae -> WifiSecurity.WPA3
            hasPsk || hasWpaLegacy -> WifiSecurity.WPA_WPA2
            caps.contains("WEP") -> WifiSecurity.WEP
            else -> WifiSecurity.OPEN
        }
    }

    /** Maps Wi-Fi RSSI (dBm) to 0..4 signal bars. */
    fun rssiToLevel(rssi: Int): Int = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -77 -> 2
        rssi >= -87 -> 1
        else -> 0
    }

    /** Converts Android DhcpInfo little-endian IPv4 int to dotted-quad string. */
    fun ipv4IntToString(littleEndianIp: Int): String? {
        if (littleEndianIp == 0) return null
        val b1 = littleEndianIp and 0xFF
        val b2 = (littleEndianIp shr 8) and 0xFF
        val b3 = (littleEndianIp shr 16) and 0xFF
        val b4 = (littleEndianIp shr 24) and 0xFF
        if (b1 == 0 && b2 == 0 && b3 == 0 && b4 == 0) return null
        return "$b1.$b2.$b3.$b4"
    }

    /** Validates a Wi-Fi passphrase before attempting connection. Returns null when valid. */
    fun validatePassphrase(security: WifiSecurity, passphrase: String): String? {
        if (!security.isSecured) return null
        if (!security.supportsDirectPassphrase) {
            return "${security.displayName} networks must be connected from System Wi-Fi Settings."
        }
        if (passphrase.length < 8) {
            return "Password must be at least 8 characters."
        }
        if (passphrase.length > 63) {
            return "Password must be 63 characters or fewer."
        }
        return null
    }

    /** Deduplicates scan results by SSID (keeping strongest RSSI) and sorts strongest first. */
    fun deduplicateAndSortScans(raw: List<NearbyWifiNetwork>): List<NearbyWifiNetwork> {
        val bestBySsid = LinkedHashMap<String, NearbyWifiNetwork>()
        for (item in raw) {
            val ssid = normalizeSsid(item.ssid) ?: continue
            val normalized = item.copy(
                ssid = ssid,
                signalLevel = rssiToLevel(item.rssi)
            )
            val existing = bestBySsid[ssid]
            if (existing == null || normalized.rssi > existing.rssi) {
                bestBySsid[ssid] = normalized
            }
        }
        return bestBySsid.values.sortedWith(
            compareByDescending<NearbyWifiNetwork> { it.rssi }
                .thenBy { it.ssid.lowercase(Locale.US) }
        )
    }

    /**
     * Partitions scanned and saved networks into:
     * 1. Previously connected networks (connected first, then in-range by recency, then out-of-range by recency)
     * 2. Nearby available networks not already in previously connected or currently connected
     */
    fun partitionNetworks(
        connectedSsid: String?,
        saved: List<SavedWifiNetwork>,
        scanned: List<NearbyWifiNetwork>
    ): WifiPartitionResult {
        val activeSsid = normalizeSsid(connectedSsid)
        val dedupedScans = deduplicateAndSortScans(scanned)
        val scanBySsid = dedupedScans.associateBy { it.ssid }

        val savedBySsid = LinkedHashMap<String, SavedWifiNetwork>()
        for (entry in saved.sortedByDescending { it.lastConnectedEpochMs }) {
            val ssid = normalizeSsid(entry.ssid) ?: continue
            if (!savedBySsid.containsKey(ssid)) {
                savedBySsid[ssid] = entry.copy(ssid = ssid)
            }
        }

        val previousItems = savedBySsid.values.map { entry ->
            val live = scanBySsid[entry.ssid]
            val isConnected = activeSsid != null && activeSsid == entry.ssid
            PreviousWifiDisplayItem(
                saved = entry,
                isConnected = isConnected,
                inRange = isConnected || live != null,
                signalLevel = live?.signalLevel ?: if (isConnected) 4 else 0,
                effectiveSecurity = live?.security ?: entry.security
            )
        }.sortedWith(
            compareByDescending<PreviousWifiDisplayItem> { it.isConnected }
                .thenByDescending { it.inRange }
                .thenByDescending { it.saved.lastConnectedEpochMs }
        )

        val excludedSsids = HashSet<String>(savedBySsid.keys).apply {
            if (activeSsid != null) add(activeSsid)
        }

        val nearbyOnly = dedupedScans.filter { it.ssid !in excludedSsids }

        return WifiPartitionResult(
            previousNetworks = previousItems,
            nearbyNetworks = nearbyOnly
        )
    }
}
