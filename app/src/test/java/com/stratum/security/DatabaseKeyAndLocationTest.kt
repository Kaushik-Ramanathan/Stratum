package com.stratum.security

import com.stratum.location.DeviceLocationSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DatabaseKeyAndLocationTest {

    @Test
    fun testGeneratedDatabaseKeyIs256BitRandomHex() {
        val k1 = DatabaseKeyManager.generateRandomHexKey()
        val k2 = DatabaseKeyManager.generateRandomHexKey()
        assertEquals(64, k1.length)
        assertEquals(64, k2.length)
        assertTrue(k1.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals("Each generated database key must be cryptographically random", k1, k2)
    }

    @Test
    fun testLegacyKeyDerivationMatchesSha256ForSafeMigration() {
        val bytes1 = DatabaseKeyManager.computeLegacyKeyBytes("device-test-001")
        val bytes2 = DatabaseKeyManager.computeLegacyKeyBytes("device-test-001")
        val bytesOther = DatabaseKeyManager.computeLegacyKeyBytes("device-test-002")
        assertEquals(32, bytes1.size)
        assertTrue(bytes1.contentEquals(bytes2))
        assertFalse(bytes1.contentEquals(bytesOther))
    }

    @Test
    fun testLocationSnapshotNeverFabricatesDefaultCoordinates() {
        val denied = DeviceLocationSnapshot(permissionGranted = false, providerEnabled = true)
        assertFalse(denied.hasFix)
        assertNull(denied.formattedCoords())
        assertEquals("Location permission denied", denied.formattedLabel())

        val gpsOff = DeviceLocationSnapshot(permissionGranted = true, providerEnabled = false)
        assertFalse(gpsOff.hasFix)
        assertEquals("GPS disabled", gpsOff.formattedLabel())

        val acquiring = DeviceLocationSnapshot(permissionGranted = true, providerEnabled = true)
        assertFalse(acquiring.hasFix)
        assertEquals("GPS unavailable", acquiring.formattedLabel())

        val liveFix = DeviceLocationSnapshot(
            latitude = 12.9716,
            longitude = 77.5946,
            isLastKnown = false,
            permissionGranted = true,
            providerEnabled = true
        )
        assertTrue(liveFix.hasFix)
        assertEquals("12.9716, 77.5946", liveFix.formattedCoords())
        assertEquals("GPS 12.9716, 77.5946", liveFix.formattedLabel())

        val cachedFix = liveFix.copy(isLastKnown = true)
        assertEquals("GPS 12.9716, 77.5946 (last known)", cachedFix.formattedLabel())
    }
}
