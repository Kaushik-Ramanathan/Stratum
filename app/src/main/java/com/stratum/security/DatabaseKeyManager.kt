package com.stratum.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import net.sqlcipher.database.SQLiteDatabase
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore key manager for SQLCipher database encryption.
 *
 * - Generates a 256-bit cryptographically random database passphrase (hex-encoded)
 *   protected at rest by an AES-256-GCM master key in AndroidKeyStore.
 * - Safely migrates existing databases encrypted with the legacy SHA-256(deviceId)
 *   key using SQLCipher PRAGMA rekey without losing persisted user data.
 */
object DatabaseKeyManager {

    private const val TAG = "DatabaseKeyManager"
    private const val PREFS_NAME = "stratum_db_keystore_prefs"
    private const val KEY_WRAPPED_PASSPHRASE = "wrapped_sqlcipher_key_v1"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val MASTER_KEY_ALIAS = "stratum_sqlcipher_master_key_v1"
    private const val GCM_TAG_BITS = 128

    /** Pure helper: generates a 64-character hex string representing 256 random bits. */
    fun generateRandomHexKey(random: SecureRandom = SecureRandom()): String {
        val raw = ByteArray(32)
        random.nextBytes(raw)
        return raw.joinToString("") { "%02x".format(it) }
    }

    /** Legacy SHA-256(deviceId) key derivation used ONLY for non-destructive migration of existing DBs. */
    fun computeLegacyKeyBytes(legacyDeviceId: String): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(legacyDeviceId.toByteArray(Charsets.UTF_8))
    }

    @Synchronized
    fun getOrCreateDatabasePassphrase(
        context: Context,
        dbFile: File,
        legacyDeviceId: String
    ): ByteArray {
        val appCtx = context.applicationContext
        val prefs = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 1. Existing Keystore-protected random key -> unwrap & return immediately
        val existingWrapped = prefs.getString(KEY_WRAPPED_PASSPHRASE, null)
        if (!existingWrapped.isNullOrBlank()) {
            val unwrapped = unwrapWithKeystore(existingWrapped)
            if (!unwrapped.isNullOrBlank()) {
                return unwrapped.toByteArray(Charsets.UTF_8)
            }
            Log.e(TAG, "Failed unwrapping persisted SQLCipher key from AndroidKeyStore")
        }

        // 2. Generate a fresh 256-bit cryptographically random key
        val newHexKey = generateRandomHexKey()
        val wrapped = wrapWithKeystore(newHexKey)
            ?: throw IllegalStateException("AndroidKeyStore unavailable to protect database key")

        // 3. If an existing legacy DB file is present on disk, non-destructively rekey it in place
        if (dbFile.exists() && dbFile.length() > 0L) {
            val migrated = migrateLegacyEncryptedDatabase(appCtx, dbFile, legacyDeviceId, newHexKey)
            if (!migrated) {
                // Preserve existing encrypted DB rather than breaking access if rekey failed
                Log.w(TAG, "Legacy SQLCipher rekey did not complete; retaining legacy key to preserve user data")
                return computeLegacyKeyBytes(legacyDeviceId)
            }
            Log.i(TAG, "Successfully rekeyed existing SQLCipher DB to Keystore-protected random key")
        }

        prefs.edit().putString(KEY_WRAPPED_PASSPHRASE, wrapped).apply()
        return newHexKey.toByteArray(Charsets.UTF_8)
    }

    private fun migrateLegacyEncryptedDatabase(
        context: Context,
        dbFile: File,
        legacyDeviceId: String,
        newHexKey: String
    ): Boolean {
        var db: SQLiteDatabase? = null
        return try {
            SQLiteDatabase.loadLibs(context)
            val legacyBytes = computeLegacyKeyBytes(legacyDeviceId)
            val opened = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                legacyBytes,
                null,
                SQLiteDatabase.OPEN_READWRITE,
                null,
                null
            )
            db = opened
            // Verify the legacy key successfully decrypts the database before rekeying
            opened.rawQuery("SELECT count(*) FROM sqlite_master;", null).use { cursor ->
                if (!cursor.moveToFirst()) return false
            }
            // SQLCipher changePassword() executes PRAGMA rekey atomically in place (UTF-8 bytes)
            opened.changePassword(newHexKey)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Legacy database migration check failed: ${e.message}")
            false
        } finally {
            runCatching { db?.close() }
        }
    }

    private fun getOrCreateMasterKey(): SecretKey? {
        return try {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(MASTER_KEY_ALIAS, null) as? SecretKey
            if (existing != null) return existing

            val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                MASTER_KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGen.init(spec)
            keyGen.generateKey()
        } catch (e: Exception) {
            Log.e(TAG, "AndroidKeyStore master key error: ${e.message}", e)
            null
        }
    }

    private fun wrapWithKeystore(plain: String): String? {
        return try {
            val key = getOrCreateMasterKey() ?: return null
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            val ct = Base64.encodeToString(cipher.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
            "v1:$iv:$ct"
        } catch (e: Exception) {
            Log.e(TAG, "Failed wrapping DB key: ${e.message}", e)
            null
        }
    }

    private fun unwrapWithKeystore(encoded: String): String? {
        return try {
            val parts = encoded.split(":")
            if (parts.size != 3 || parts[0] != "v1") return null
            val key = getOrCreateMasterKey() ?: return null
            val iv = Base64.decode(parts[1], Base64.NO_WRAP)
            val ct = Base64.decode(parts[2], Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Failed unwrapping DB key: ${e.message}", e)
            null
        }
    }
}
