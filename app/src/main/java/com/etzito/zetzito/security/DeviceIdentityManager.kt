package com.etzito.zetzito.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.security.MessageDigest

/**
 * Creates and manages a device-local cryptographic identity.
 *
 * The private key is generated inside Android Keystore and is never exported.
 * The public key may be shared with Zetzito services and other peers.
 *
 * This is a device identity, not yet a cross-device user account. Account
 * linking and recovery require a separate, explicit product/security design.
 */
class DeviceIdentityManager {

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "com.etzito.zetzito.device_identity.v1"
        private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
        private const val KEY_ALGORITHM = "EC"
        private const val CURVE = "secp256r1"

        /**
         * Verify a signature received from another device using its
         * advertised X.509-encoded EC public key.
         */
        fun verify(
            publicKeyBase64: String,
            message: ByteArray,
            signatureBase64: String
        ): Boolean {
            return try {
                val publicKeyBytes = Base64.decode(publicKeyBase64, Base64.URL_SAFE or Base64.NO_WRAP)
                val signatureBytes = Base64.decode(signatureBase64, Base64.URL_SAFE or Base64.NO_WRAP)
                val publicKey = KeyFactory.getInstance(KEY_ALGORITHM)
                    .generatePublic(X509EncodedKeySpec(publicKeyBytes))
                Signature.getInstance(SIGNATURE_ALGORITHM).run {
                    initVerify(publicKey)
                    update(message)
                    verify(signatureBytes)
                }
            } catch (_: Exception) {
                false
            }
        }
    }

    data class Identity(
        /** Stable, pseudonymous fingerprint derived from the public key. */
        val userId: String,
        /** URL-safe Base64 X.509-encoded public key. Safe to share. */
        val publicKeyBase64: String
    )

    /**
     * Returns the existing identity or creates one on first use.
     * The same Android Keystore key is reused across app launches.
     */
    @Synchronized
    fun getOrCreateIdentity(): Identity {
        val keyStore = loadKeyStore()
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            generateKeyPair()
        }

        val refreshedKeyStore = loadKeyStore()
        val certificate = refreshedKeyStore.getCertificate(KEY_ALIAS)
            ?: throw IllegalStateException("Device identity certificate is unavailable")
        val publicKeyBytes = certificate.publicKey.encoded
        val publicKeyBase64 = Base64.encodeToString(
            publicKeyBytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(publicKeyBytes)
        val userId = fingerprint.joinToString("") { byte ->
            "%02x".format(byte.toInt() and 0xff)
        }
        return Identity(userId = userId, publicKeyBase64 = publicKeyBase64)
    }

    /**
     * Signs a challenge or protocol message. The private key remains in
     * Android Keystore; only the signature leaves this method.
     */
    @Synchronized
    fun sign(message: ByteArray): String {
        val keyStore = loadKeyStore()
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            generateKeyPair()
        }
        val privateKey = loadKeyStore().getKey(KEY_ALIAS, null) as? PrivateKey
            ?: throw IllegalStateException("Device identity private key is unavailable")
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM).run {
            initSign(privateKey)
            update(message)
            sign()
        }
        return Base64.encodeToString(
            signature,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING
        )
    }

    private fun loadKeyStore(): KeyStore {
        return KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
    }

    private fun generateKeyPair() {
        val generator = KeyPairGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_EC,
            ANDROID_KEYSTORE
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY
        )
            .setAlgorithmParameterSpec(ECGenParameterSpec(CURVE))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(false)
            .build()
        generator.initialize(spec)
        generator.generateKeyPair()
    }
}
