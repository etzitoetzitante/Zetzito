package com.etzito.zetzito.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts the local conversation JSON at rest with an AES-256-GCM key
 * generated and retained by Android Keystore. No key is exported or synced.
 */
class EncryptedLocalChatStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun read(): String? {
        val stored = preferences.getString(DATA_KEY, null) ?: return null
        if (!stored.startsWith(VERSION_PREFIX)) return null
        return try {
            val packed = Base64.decode(stored.removePrefix(VERSION_PREFIX), Base64.NO_WRAP)
            require(packed.size in (IV_LENGTH + GCM_TAG_LENGTH_BYTES)..MAX_STORED_BYTES)
            val iv = packed.copyOfRange(0, IV_LENGTH)
            val encrypted = packed.copyOfRange(IV_LENGTH, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        } catch (error: Exception) {
            throw IllegalStateException("Could not decrypt local conversation history", error)
        }
    }

    @Synchronized
    fun write(plainText: String) {
        val bytes = plainText.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_PLAINTEXT_BYTES) { "Local conversation history is too large" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(bytes)
        val packed = cipher.iv + encrypted
        val stored = VERSION_PREFIX + Base64.encodeToString(packed, Base64.NO_WRAP)
        check(preferences.edit().putString(DATA_KEY, stored).commit()) {
            "Could not save encrypted conversation history"
        }
    }

    @Synchronized
    fun clear() {
        preferences.edit().remove(DATA_KEY).commit()
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "com.etzito.zetzito.local_chats.aes.v1"
        private const val PREFS_NAME = "zetzito_encrypted_chats"
        private const val DATA_KEY = "payload_v1"
        private const val VERSION_PREFIX = "v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8
        private const val MAX_PLAINTEXT_BYTES = 4 * 1024 * 1024
        private const val MAX_STORED_BYTES = MAX_PLAINTEXT_BYTES + IV_LENGTH + GCM_TAG_LENGTH_BYTES
    }
}
