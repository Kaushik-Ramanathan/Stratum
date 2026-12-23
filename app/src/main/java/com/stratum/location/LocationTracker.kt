package com.stratum.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class DeviceLocationSnapshot(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val timestampMs: Long? = null,
    val isLastKnown: Boolean = false,
    val permissionGranted: Boolean = false,
    val providerEnabled: Boolean = false
) {
    val hasFix: Boolean
        get() = latitude != null && longitude != null

    fun formattedCoords(): String? {
        val lat = latitude ?: return null
        val lon = longitude ?: return null
        return String.format(Locale.US, "%.4f, %.4f", lat, lon)
    }

    fun formattedLabel(fallback: String = "GPS unavailable"): String {
        val coords = formattedCoords()
        return when {
            coords != null -> if (isLastKnown) "GPS $coords (last known)" else "GPS $coords"
            !permissionGranted -> "Location permission denied"
            !providerEnabled -> "GPS disabled"
            else -> fallback
        }
    }
}

/**
 * Real device GPS tracker with graceful handling for denied permissions,
 * unavailable Play Services, or disabled location providers.
 * Never fabricates default/hardcoded coordinates.
 */
class LocationTracker private constructor(context: Context) {

    companion object {
        private const val TAG = "LocationTracker"
        private const val FRESH_FIX_MAX_AGE_MS = 120_000L

        @Volatile
        private var INSTANCE: LocationTracker? = null

        fun getInstance(context: Context): LocationTracker {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: LocationTracker(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val appContext = context.applicationContext
    private val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
    private val fusedClient = runCatching {
        LocationServices.getFusedLocationProviderClient(appContext)
    }.getOrNull()

    private val _locationState = MutableStateFlow(DeviceLocationSnapshot())
    val locationState: StateFlow<DeviceLocationSnapshot> = _locationState.asStateFlow()

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun isProviderEnabled(): Boolean {
        val lm = locationManager ?: return false
        return runCatching { LocationManagerCompat.isLocationEnabled(lm) }.getOrDefault(false)
    }

    fun currentSnapshot(): DeviceLocationSnapshot = _locationState.value

    /**
     * Refreshes the device's real GPS fix asynchronously when permission and provider allow.
     * Safely retains null coordinates if permission is denied or GPS is unavailable.
     */
    @SuppressLint("MissingPermission")
    fun refreshLocation() {
        val granted = hasLocationPermission()
        val enabled = isProviderEnabled()

        if (!granted) {
            _locationState.value = DeviceLocationSnapshot(
                permissionGranted = false,
                providerEnabled = enabled
            )
            return
        }

        if (!enabled) {
            // Keep any previously captured last-known fix flagged as isLastKnown, or null if none
            val prev = _locationState.value
            _locationState.value = prev.copy(
                permissionGranted = true,
                providerEnabled = false,
                isLastKnown = prev.hasFix
            )
            return
        }

        _locationState.value = _locationState.value.copy(
            permissionGranted = true,
            providerEnabled = true
        )

        // 1. Try cached LocationManager providers immediately (works offline without Play Services)
        readLocationManagerLastKnown()?.let { loc ->
            updateFromLocation(loc, isLastKnown = (System.currentTimeMillis() - loc.time) > FRESH_FIX_MAX_AGE_MS)
        }

        // 2. Query FusedLocationProviderClient (lastLocation + fresh currentLocation)
        val client = fusedClient ?: return
        try {
            client.lastLocation.addOnSuccessListener { loc ->
                if (loc != null) {
                    val age = System.currentTimeMillis() - loc.time
                    updateFromLocation(loc, isLastKnown = age > FRESH_FIX_MAX_AGE_MS)
                }
            }

            val cts = CancellationTokenSource()
            client.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, cts.token)
                .addOnSuccessListener { loc ->
                    if (loc != null) {
                        updateFromLocation(loc, isLastKnown = false)
                    }
                }
                .addOnFailureListener { err ->
                    Log.d(TAG, "Current GPS fix unavailable: ${err.message}")
                }
        } catch (e: Exception) {
            Log.d(TAG, "Fused location request skipped: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun readLocationManagerLastKnown(): Location? {
        val lm = locationManager ?: return null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        var best: Location? = null
        for (provider in providers) {
            val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
            if (best == null || loc.time > best.time) {
                best = loc
            }
        }
        return best
    }

    private fun updateFromLocation(loc: Location, isLastKnown: Boolean) {
        if (!loc.latitude.isFinite() || !loc.longitude.isFinite()) return
        _locationState.value = DeviceLocationSnapshot(
            latitude = loc.latitude,
            longitude = loc.longitude,
            accuracyMeters = if (loc.hasAccuracy()) loc.accuracy else null,
            timestampMs = loc.time,
            isLastKnown = isLastKnown,
            permissionGranted = true,
            providerEnabled = isProviderEnabled()
        )
    }
}
