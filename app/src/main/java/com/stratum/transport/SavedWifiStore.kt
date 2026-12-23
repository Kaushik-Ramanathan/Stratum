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
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Persistent store of previously connected Wi-Fi networks and encrypted credentials.
 * Passphrases are encrypted with an AES-256-GCM key held in AndroidKeyStore so
 * one-tap reconnection works smoothly across Android 10-14 where configuredNetworks
 * is restricted.
 */
class SavedWifiStore private constructor(context: Context) {

    companion object {
        private const val TAG = "SavedWifiStore"
        private const val PREFS_NAME = "stratum_saved_wifi"
        private const val KEY_NETWORKS_JSON = "saved_networks_json"
        private const val KEY_CRED_PREFIX = "cred_"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val AES_KEY_ALIAS = "stratum_wifi_cred_key_v1"
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val MAX_SAVED_NETWORKS = 30

        @Volatile
        private var INSTANCE: SavedWifiStore? = null

        fun getInstance(context: Context): SavedWifiStore {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SavedWifiStore(context.applicationContext).also { INSTANCE = it }
            }
        }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _savedNetworks = MutableStateFlow(loadNetworks())
    val savedNetworks: StateFlow<List<SavedWifiNetwork>> = _savedNetworks.asStateFlow()

    @Synchronized
    fun getAll(): List<SavedWifiNetwork> = _savedNetworks.value

    @Synchronized
    fun findBySsid(ssid: String): SavedWifiNetwork? {
        val normalized = WifiScanUtils.normalizeSsid(ssid) ?: return null
        return _savedNetworks.value.firstOrNull { it.ssid == normalized }
    }

    @Synchronized
    fun recordConnected(
        ssid: String,
        security: WifiSecurity,
        password: String? = null,
        gatewayHost: String? = null,
        gatewayPort: Int = GatewayConfig.DEFAULT_PORT,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        val existing = _savedNetworks.value.firstOrNull { it.ssid == cleanSsid }

        var passwordStored = existing?.hasSavedPassword ?: false
        if (!security.isSecured) {
            removeEncryptedCredential(cleanSsid)
            passwordStored = false
        } else if (!password.isNullOrEmpty()) {
            passwordStored = saveEncryptedCredential(cleanSsid, password)
        }

        val effectiveSecurity = if (security == WifiSecurity.OPEN && existing != null && existing.security.isSecured && password.isNullOrEmpty()) {
            // Preserve previously known secured type if system info lacked security details
            existing.security
        } else {
            security
        }

        val updatedEntry = SavedWifiNetwork(
            ssid = cleanSsid,
            security = effectiveSecurity,
            lastConnectedEpochMs = timestampMs,
            hasSavedPassword = passwordStored,
            gatewayHost = gatewayHost?.takeIf { it.isNotBlank() } ?: existing?.gatewayHost,
            gatewayPort = if (!gatewayHost.isNullOrBlank()) gatewayPort else (existing?.gatewayPort ?: gatewayPort)
        )

        val updatedList = (_savedNetworks.value.filterNot { it.ssid == cleanSsid } + updatedEntry)
            .sortedByDescending { it.lastConnectedEpochMs }
            .take(MAX_SAVED_NETWORKS)

        persistNetworks(updatedList)
    }

    /** Seeds an SSID without overwriting a newer timestamp if already recorded. */
    @Synchronized
    fun seedPreviousNetworkIfAbsent(ssid: String, security: WifiSecurity = WifiSecurity.WPA_WPA2) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        if (_savedNetworks.value.any { it.ssid == cleanSsid }) return
        val entry = SavedWifiNetwork(
            ssid = cleanSsid,
            security = security,
            lastConnectedEpochMs = 0L,
            hasSavedPassword = false
        )
        val updatedList = (_savedNetworks.value + entry)
            .sortedByDescending { it.lastConnectedEpochMs }
            .take(MAX_SAVED_NETWORKS)
        persistNetworks(updatedList)
    }

    @Synchronized
    fun updateGatewayForSsid(ssid: String, host: String, port: Int) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        val cleanHost = host.trim()
        if (cleanHost.isEmpty()) return

        val existing = _savedNetworks.value.firstOrNull { it.ssid == cleanSsid }
        if (existing == null) {
            recordConnected(
                ssid = cleanSsid,
                security = WifiSecurity.WPA_WPA2,
                gatewayHost = cleanHost,
                gatewayPort = port
            )
            return
        }

        val updatedList = _savedNetworks.value.map { item ->
            if (item.ssid == cleanSsid) {
                item.copy(gatewayHost = cleanHost, gatewayPort = port)
            } else {
                item
            }
        }
        persistNetworks(updatedList)
    }

    @Synchronized
    fun getSavedPassword(ssid: String): String? {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return null
        val encoded = prefs.getString(credKey(cleanSsid), null) ?: return null
        return decryptString(encoded)
    }

    @Synchronized
    fun clearSavedPassword(ssid: String) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        removeEncryptedCredential(cleanSsid)
        val updatedList = _savedNetworks.value.map { item ->
            if (item.ssid == cleanSsid) item.copy(hasSavedPassword = false) else item
        }
        persistNetworks(updatedList)
    }

    @Synchronized
    fun forgetNetwork(ssid: String) {
        val cleanSsid = WifiScanUtils.normalizeSsid(ssid) ?: return
        removeEncryptedCredential(cleanSsid)
        val updatedList = _savedNetworks.value.filterNot { it.ssid == cleanSsid }
        persistNetworks(updatedList)
    }

    private fun loadNetworks(): List<SavedWifiNetwork> {
        val raw = prefs.getString(KEY_NETWORKS_JSON, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = mutableListOf<SavedWifiNetwork>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val ssid = WifiScanUtils.normalizeSsid(obj.optString("ssid", "")) ?: continue
                val secName = obj.optString("security", WifiSecurity.WPA_WPA2.name)
                val security = runCatching { WifiSecurity.valueOf(secName) }
                    .getOrDefault(WifiSecurity.WPA_WPA2)
                val hasSaved = obj.optBoolean("has_saved_password", false) &&
                    prefs.contains(credKey(ssid))
                result.add(
                    SavedWifiNetwork(
                        ssid = ssid,
                        security = security,
                        lastConnectedEpochMs = obj.optLong("last_connected_ms", 0L),
                        hasSavedPassword = hasSaved,
                        gatewayHost = obj.optString("gateway_host", "").takeIf { it.isNotBlank() },
                        gatewayPort = obj.optInt("gateway_port", GatewayConfig.DEFAULT_PORT)
                    )
                )
            }
            result.sortedByDescending { it.lastConnectedEpochMs }
        } catch (e: Exception) {
            Log.w(TAG, "Failed loading saved Wi-Fi networks: ${e.message}")
            emptyList()
        }
    }

    private fun persistNetworks(list: List<SavedWifiNetwork>) {
        val arr = JSONArray()
        for (item in list) {
            arr.put(
                JSONObject().apply {
                    put("ssid", item.ssid)
                    put("security", item.security.name)
                    put("last_connected_ms", item.lastConnectedEpochMs)
                    put("has_saved_password", item.hasSavedPassword)
                    if (!item.gatewayHost.isNullOrBlank()) {
                        put("gateway_host", item.gatewayHost)
                        put("gateway_port", item.gatewayPort)
                    }
                }
            )
        }
        prefs.edit().putString(KEY_NETWORKS_JSON, arr.toString()).apply()
        _savedNetworks.value = list
    }

    private fun credKey(ssid: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(ssid.toByteArray(Charsets.UTF_8))
        val hex = digest.joinToString("") { "%02x".format(it) }.take(24)
        return "$KEY_CRED_PREFIX$hex"
    }

    private fun saveEncryptedCredential(ssid: String, secret: String): Boolean {
        val encrypted = encryptString(secret) ?: return false
        prefs.edit().putString(credKey(ssid), encrypted).apply()
        return true
    }

    private fun removeEncryptedCredential(ssid: String) {
        prefs.edit().remove(credKey(ssid)).apply()
    }

    private fun getOrCreateSecretKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(AES_KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                AES_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (e: Exception) {
            Log.w(TAG, "KeyStore unavailable for Wi-Fi credential encryption: ${e.message}")
            null
        }
    }

    private fun encryptString(plain: String): String? {
        return try {
            val key = getOrCreateSecretKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            "v1:$iv:$ct"
        } catch (e: Exception) {
            Log.w(TAG, "Failed encrypting Wi-Fi credential: ${e.message}")
            null
        }
    }

    private fun decryptString(encoded: String): String? {
        return try {
            val parts = encoded.split(":")
            if (parts.size != 3 || parts[0] != "v1") return null
            val key = getOrCreateSecretKey() ?: return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Failed decrypting Wi-Fi credential: ${e.message}")
            null
        }
    }
}
