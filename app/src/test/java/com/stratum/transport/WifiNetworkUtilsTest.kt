package com.stratum.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiNetworkUtilsTest {

    @Test
    fun testNormalizeSsidStripsQuotesAndFiltersInvalid() {
        assertEquals("Stratum-Local", WifiScanUtils.normalizeSsid("\"Stratum-Local\""))
        assertEquals("Office_5G", WifiScanUtils.normalizeSsid("  Office_5G  "))
        assertNull(WifiScanUtils.normalizeSsid(null))
        assertNull(WifiScanUtils.normalizeSsid(""))
        assertNull(WifiScanUtils.normalizeSsid("\"\""))
        assertNull(WifiScanUtils.normalizeSsid("<unknown ssid>"))
        assertNull(WifiScanUtils.normalizeSsid("\"<unknown ssid>\""))
        assertNull(WifiScanUtils.normalizeSsid("0x"))
    }

    @Test
    fun testParseSecurityClassifiesCommonWifiCapabilities() {
        assertEquals(WifiSecurity.OPEN, WifiScanUtils.parseSecurity("[ESS]"))
        assertEquals(WifiSecurity.OPEN, WifiScanUtils.parseSecurity("[RSN-OWE-CCMP][ESS]"))
        assertEquals(WifiSecurity.OPEN, WifiScanUtils.parseSecurity(""))
        assertEquals(WifiSecurity.WPA_WPA2, WifiScanUtils.parseSecurity("[WPA2-PSK-CCMP][ESS]"))
        assertEquals(WifiSecurity.WPA2_WPA3, WifiScanUtils.parseSecurity("[WPA2-PSK+SAE-CCMP][RSN-PSK+SAE-CCMP][ESS]"))
        assertEquals(WifiSecurity.WPA3, WifiScanUtils.parseSecurity("[RSN-SAE-CCMP][ESS]"))
        assertEquals(WifiSecurity.WEP, WifiScanUtils.parseSecurity("[WEP][ESS]"))
        assertEquals(WifiSecurity.EAP, WifiScanUtils.parseSecurity("[WPA2-EAP-CCMP][ESS]"))

        assertTrue(WifiSecurity.WPA3.useWpa3OnlySpecifier)
        assertFalse(WifiSecurity.WPA2_WPA3.useWpa3OnlySpecifier)
        assertFalse(WifiSecurity.WPA_WPA2.useWpa3OnlySpecifier)
        assertFalse(WifiSecurity.OPEN.isSecured)
    }

    @Test
    fun testValidatePassphraseRules() {
        assertNull(WifiScanUtils.validatePassphrase(WifiSecurity.OPEN, ""))
        assertNotNull(WifiScanUtils.validatePassphrase(WifiSecurity.WPA_WPA2, "short"))
        assertNull(WifiScanUtils.validatePassphrase(WifiSecurity.WPA_WPA2, "12345678"))
        assertNull(WifiScanUtils.validatePassphrase(WifiSecurity.WPA2_WPA3, "Stratum2026!"))
        assertNotNull(WifiScanUtils.validatePassphrase(WifiSecurity.WPA3, "a".repeat(64)))
        assertNotNull(WifiScanUtils.validatePassphrase(WifiSecurity.EAP, "enterprise123"))
    }

    @Test
    fun testIpv4LittleEndianConversionMatchesWindowsHotspotGateway() {
        // 192.168.137.1 in little-endian: (1 << 24) | (137 << 16) | (168 << 8) | 192
        val hotspotGatewayInt = (1 shl 24) or (137 shl 16) or (168 shl 8) or 192
        assertEquals("192.168.137.1", WifiScanUtils.ipv4IntToString(hotspotGatewayInt))
        assertNull(WifiScanUtils.ipv4IntToString(0))
    }

    @Test
    fun testDeduplicateAndSortScansKeepsStrongestBand() {
        val raw = listOf(
            NearbyWifiNetwork(ssid = "Stratum-Local", bssid = "aa:bb:1", rssi = -72, frequencyMhz = 5180),
            NearbyWifiNetwork(ssid = "Stratum-Local", bssid = "aa:bb:2", rssi = -48, frequencyMhz = 2437),
            NearbyWifiNetwork(ssid = "LabWiFi", bssid = "cc:dd:1", rssi = -60, frequencyMhz = 2412),
            NearbyWifiNetwork(ssid = "", bssid = "ee:ff:1", rssi = -40),
            NearbyWifiNetwork(ssid = "<unknown ssid>", bssid = "11:22:3", rssi = -35)
        )

        val result = WifiScanUtils.deduplicateAndSortScans(raw)
        assertEquals(2, result.size)
        assertEquals("Stratum-Local", result[0].ssid)
        assertEquals(-48, result[0].rssi)
        assertEquals(4, result[0].signalLevel)
        assertEquals("LabWiFi", result[1].ssid)
        assertEquals(3, result[1].signalLevel)
    }

    @Test
    fun testPartitionNetworksSeparatesPreviousAndNearbyWithoutDuplicates() {
        val saved = listOf(
            SavedWifiNetwork(ssid = "OldSiteWiFi", lastConnectedEpochMs = 100L, hasSavedPassword = true),
            SavedWifiNetwork(ssid = "Stratum-Local", lastConnectedEpochMs = 300L, hasSavedPassword = true),
            SavedWifiNetwork(ssid = "BackupHotspot", lastConnectedEpochMs = 200L, hasSavedPassword = false)
        )
        val scanned = listOf(
            NearbyWifiNetwork(ssid = "Stratum-Local", rssi = -50, security = WifiSecurity.WPA2_WPA3),
            NearbyWifiNetwork(ssid = "BackupHotspot", rssi = -62, security = WifiSecurity.WPA_WPA2),
            NearbyWifiNetwork(ssid = "NewNearbyGuest", rssi = -58, security = WifiSecurity.OPEN),
            NearbyWifiNetwork(ssid = "NeighborNet", rssi = -80, security = WifiSecurity.WPA_WPA2)
        )

        val partitioned = WifiScanUtils.partitionNetworks(
            connectedSsid = "Stratum-Local",
            saved = saved,
            scanned = scanned
        )

        // Previously connected: connected first, then in-range saved, then out-of-range saved
        assertEquals(3, partitioned.previousNetworks.size)
        assertEquals("Stratum-Local", partitioned.previousNetworks[0].saved.ssid)
        assertTrue(partitioned.previousNetworks[0].isConnected)
        assertTrue(partitioned.previousNetworks[0].inRange)

        assertEquals("BackupHotspot", partitioned.previousNetworks[1].saved.ssid)
        assertFalse(partitioned.previousNetworks[1].isConnected)
        assertTrue(partitioned.previousNetworks[1].inRange)

        assertEquals("OldSiteWiFi", partitioned.previousNetworks[2].saved.ssid)
        assertFalse(partitioned.previousNetworks[2].isConnected)
        assertFalse(partitioned.previousNetworks[2].inRange)

        // Nearby excludes any network already in Previously Connected
        assertEquals(2, partitioned.nearbyNetworks.size)
        assertEquals("NewNearbyGuest", partitioned.nearbyNetworks[0].ssid)
        assertEquals("NeighborNet", partitioned.nearbyNetworks[1].ssid)
    }
}
