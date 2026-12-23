package com.stratum.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature

/**
 * Local Cryptographic Identity Manager.
 * Stores hardware-backed asymmetric keys in AndroidKeyStore.
 * Provides digital signatures for inspection sessions, corrections, and model checkpoints.
 */
class IdentityManager private constructor(private val context: Context) {
    companion object {
        const val TAG = "IdentityManager"
        private const val KEY_ALIAS = "stratum_worker_identity_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val SIGN_ALGORITHM = "SHA256withECDSA"

        @Volatile
        private var instance: IdentityManager? = null

        fun getInstance(context: Context): IdentityManager {
            return instance ?: synchronized(this) {
                instance ?: IdentityManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    init {
        ensureKeyPairExists()
    }

    private fun ensureKeyPairExists() {
        try {
            if (!keyStore.containsAlias(KEY_ALIAS)) {
                Log.i(TAG, "Generating new hardware-backed ECDSA keypair in AndroidKeyStore...")
                val kpg = KeyPairGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_EC,
                    ANDROID_KEYSTORE
                )
                val spec = KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
                )
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                    .build()

                kpg.initialize(spec)
                kpg.generateKeyPair()
                Log.i(TAG, "Cryptographic keypair generated successfully.")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize cryptographic KeyStore: ${e.message}", e)
        }
    }

    fun getPublicKey(): PublicKey? {
        return keyStore.getCertificate(KEY_ALIAS)?.publicKey
    }

    fun getPublicKeyBase64(): String {
        val pub = getPublicKey() ?: return "UNAVAILABLE"
        return Base64.encodeToString(pub.encoded, Base64.NO_WRAP)
    }

    /** Returns short SHA-256 fingerprint of the worker's public key */
    fun getFingerprint(): String {
        val pub = getPublicKey() ?: return "UNKNOWN"
        val md = MessageDigest.getInstance("SHA-256")
        val digest = md.digest(pub.encoded)
        return digest.take(8).joinToString(":") { "%02X".format(it) }
    }

    /** Sign a data payload with worker's on-device private key */
    fun sign(data: ByteArray): ByteArray? {
        return try {
            val privateKey = keyStore.getKey(KEY_ALIAS, null) as? PrivateKey ?: return null
            val signature = Signature.getInstance(SIGN_ALGORITHM).apply {
                initSign(privateKey)
                update(data)
            }
            signature.sign()
        } catch (e: Exception) {
            Log.e(TAG, "Digital signing failed: ${e.message}", e)
            null
        }
    }

    /** Verify signature against public key */
    fun verify(data: ByteArray, signatureBytes: ByteArray, publicKey: PublicKey): Boolean {
        return try {
            val signature = Signature.getInstance(SIGN_ALGORITHM).apply {
                initVerify(publicKey)
                update(data)
            }
            signature.verify(signatureBytes)
        } catch (e: Exception) {
            Log.e(TAG, "Signature verification error: ${e.message}", e)
            false
        }
    }
}
