package com.stratum.transport

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class GatewaySettings(
    val host: String = "",
    val port: Int = GatewayConfig.DEFAULT_PORT,
    val workerDisplayName: String = "",
    val useHttps: Boolean = false
) {
    val isConfigured: Boolean
        get() = host.isNotBlank() && port in 1..65535

    fun baseUrl(): String {
        if (!isConfigured) return ""
        val scheme = if (useHttps) "https" else "http"
        return "$scheme://${host.trim()}:$port"
    }
}

sealed class GatewayValidationResult {
    data class Valid(val normalizedHost: String, val port: Int, val useHttps: Boolean) : GatewayValidationResult() {
        fun baseUrl(): String = "${if (useHttps) "https" else "http"}://$normalizedHost:$port"
    }
    data class Invalid(val reason: String) : GatewayValidationResult()
}

/**
 * Pure validation utilities for local Wi-Fi gateway addresses.
 * Enforces that plaintext HTTP is restricted strictly to private local-network
 * addresses (RFC1918, link-local, loopback, or .local hostnames) so Stratum
 * never accidentally exposes gateway traffic over public networks.
 */
object GatewayAddressValidator {

    private val IPV4_REGEX = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
    private val HOSTNAME_REGEX = Regex("^[a-zA-Z0-9.-]+$")

    fun validate(rawHost: String, rawPort: String, forceHttps: Boolean = false): GatewayValidationResult {
        val trimmed = rawHost.trim()
        if (trimmed.isEmpty()) {
            return GatewayValidationResult.Invalid("Enter the laptop's local Wi-Fi IP address (e.g. from ipconfig).")
        }

        var useHttps = forceHttps
        var cleaned = trimmed
        when {
            cleaned.startsWith("https://", ignoreCase = true) -> {
                useHttps = true
                cleaned = cleaned.substring(8)
            }
            cleaned.startsWith("http://", ignoreCase = true) -> {
                cleaned = cleaned.substring(7)
            }
        }
        cleaned = cleaned.substringBefore("/").trim()

        var portText = rawPort.trim()
        if (cleaned.contains(":")) {
            val parts = cleaned.split(":", limit = 2)
            cleaned = parts[0].trim()
            if (portText.isEmpty() && parts.size == 2) {
                portText = parts[1].trim()
            }
        }

        val port = portText.toIntOrNull()
        if (port == null || port !in 1..65535) {
            return GatewayValidationResult.Invalid("Port must be a number between 1 and 65535 (default: 8000).")
        }

        if (cleaned.isEmpty() || !HOSTNAME_REGEX.matches(cleaned)) {
            return GatewayValidationResult.Invalid("Invalid host or IP address format.")
        }

        // Validate IPv4 octets if numeric IP
        val ipMatch = IPV4_REGEX.matchEntire(cleaned)
        if (ipMatch != null) {
            val octets = (1..4).map { ipMatch.groupValues[it].toIntOrNull() ?: -1 }
            if (octets.any { it !in 0..255 }) {
                return GatewayValidationResult.Invalid("Each IPv4 octet must be between 0 and 255.")
            }
            if (octets[0] == 0 && octets[1] == 0 && octets[2] == 0 && octets[3] == 0) {
                return GatewayValidationResult.Invalid("0.0.0.0 is a server bind address, not a reachable device IP.")
            }
            if (!useHttps && !isPrivateLocalIpv4(octets)) {
                return GatewayValidationResult.Invalid(
                    "Plaintext HTTP is restricted to private local Wi-Fi networks (192.168.x.x, 10.x.x.x, 172.16-31.x.x)."
                )
            }
            return GatewayValidationResult.Valid(cleaned, port, useHttps)
        }

        val lower = cleaned.lowercase(Locale.US)
        val isLocalHost = lower == "localhost" || lower.endsWith(".local") || !lower.contains(".")
        if (!useHttps && !isLocalHost) {
            return GatewayValidationResult.Invalid(
                "Plaintext HTTP is restricted to local network hosts. Use a private Wi-Fi IP or HTTPS."
            )
        }

        return GatewayValidationResult.Valid(cleaned, port, useHttps)
    }

    fun isPrivateLocalIpv4(octets: List<Int>): Boolean {
        if (octets.size != 4) return false
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 10 -> true                           // 10.0.0.0/8
            a == 172 && b in 16..31 -> true           // 172.16.0.0/12
            a == 192 && b == 168 -> true              // 192.168.0.0/16 (incl. Windows Hotspot 192.168.137.x)
            a == 169 && b == 254 -> true              // 169.254.0.0/16 link-local
            a == 127 -> true                          // 127.0.0.0/8 loopback (tests)
            else -> false
        }
    }
}

/**
 * Persistent local Wi-Fi gateway configuration and per-gateway device auth token store.
 * Never defaults to Android emulator loopback (10.0.2.2) or a hardcoded hotspot IP.
 */
class GatewayConfig private constructor(context: Context) {

    companion object {
        const val PREFS_NAME = "stratum_gateway_config"
        const val DEFAULT_PORT = 8000
        private const val KEY_HOST = "gateway_host"
        private const val KEY_PORT = "gateway_port"
        private const val KEY_HTTPS = "gateway_https"
        private const val KEY_WORKER_NAME = "worker_display_name"
        private const val KEY_TOKEN_PREFIX = "device_token_"

        @Volatile
        private var INSTANCE: GatewayConfig? = null

        fun getInstance(context: Context): GatewayConfig {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: GatewayConfig(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<GatewaySettings> = _settings.asStateFlow()

    private fun loadSettings(): GatewaySettings {
        return GatewaySettings(
            host = prefs.getString(KEY_HOST, "") ?: "",
            port = prefs.getInt(KEY_PORT, DEFAULT_PORT),
            workerDisplayName = prefs.getString(KEY_WORKER_NAME, "") ?: "",
            useHttps = prefs.getBoolean(KEY_HTTPS, false)
        )
    }

    fun saveGateway(host: String, port: Int, workerDisplayName: String = _settings.value.workerDisplayName, useHttps: Boolean = false): GatewaySettings {
        val updated = GatewaySettings(
            host = host.trim(),
            port = port,
            workerDisplayName = workerDisplayName.trim(),
            useHttps = useHttps
        )
        prefs.edit()
            .putString(KEY_HOST, updated.host)
            .putInt(KEY_PORT, updated.port)
            .putBoolean(KEY_HTTPS, updated.useHttps)
            .putString(KEY_WORKER_NAME, updated.workerDisplayName)
            .apply()
        _settings.value = updated
        return updated
    }

    fun getDeviceToken(baseUrl: String = _settings.value.baseUrl()): String? {
        if (baseUrl.isBlank()) return null
        val stored = prefs.getString("$KEY_TOKEN_PREFIX$baseUrl", null) ?: return null
        return if (stored.startsWith("enc1:")) {
            decryptToken(stored)
        } else {
            // Seamlessly upgrade any legacy plaintext token to AndroidKeyStore encryption
            saveDeviceToken(baseUrl, stored)
            stored
        }
    }

    fun saveDeviceToken(baseUrl: String, token: String) {
        if (baseUrl.isBlank() || token.isBlank()) return
        val encrypted = encryptToken(token)
        if (encrypted != null) {
            prefs.edit().putString("$KEY_TOKEN_PREFIX$baseUrl", encrypted).apply()
        } else {
            Log.w("GatewayConfig", "KeyStore unavailable; storing token in private app prefs")
            prefs.edit().putString("$KEY_TOKEN_PREFIX$baseUrl", token).apply()
        }
    }

    fun clearDeviceToken(baseUrl: String = _settings.value.baseUrl()) {
        if (baseUrl.isBlank()) return
        prefs.edit().remove("$KEY_TOKEN_PREFIX$baseUrl").apply()
    }

    private fun getOrCreateTokenKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            val existing = ks.getKey("stratum_gateway_token_key_v1", null) as? SecretKey
            if (existing != null) return existing
            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(
                "stratum_gateway_token_key_v1",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (_: Exception) {
            null
        }
    }

    private fun encryptToken(plain: String): String? {
        return try {
            val key = getOrCreateTokenKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            "enc1:$iv:$ct"
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptToken(encoded: String): String? {
        return try {
            val parts = encoded.split(":")
            if (parts.size != 3 || parts[0] != "enc1") return null
            val key = getOrCreateTokenKey() ?: return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}
