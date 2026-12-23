package com.aivoicekeyboard.app.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Lightweight, zero-dependency AES-256-GCM encrypted preferences backed by AndroidKeyStore.
 * Replaces the deprecated androidx.security:security-crypto library.
 *
 * API keys stay encrypted on-device and are never logged or backed up.
 */
class KeystoreSecurePrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    var groqApiKey: String
        get() = decrypt(prefs.getString(KEY_GROQ_API, null))
        set(value) = saveEncrypted(KEY_GROQ_API, value.trim())

    var sarvamApiKey: String
        get() = decrypt(prefs.getString(KEY_SARVAM_API, null))
        set(value) = saveEncrypted(KEY_SARVAM_API, value.trim())

    var groqModel: String
        get() = prefs.getString(KEY_GROQ_MODEL, DEFAULT_GROQ_MODEL) ?: DEFAULT_GROQ_MODEL
        set(value) {
            prefs.edit().putString(KEY_GROQ_MODEL, value).apply()
        }

    var selectedOfflineModelId: String
        get() = prefs.getString(KEY_OFFLINE_MODEL, DEFAULT_OFFLINE_MODEL) ?: DEFAULT_OFFLINE_MODEL
        set(value) {
            prefs.edit().putString(KEY_OFFLINE_MODEL, value).apply()
        }

    var autoFallbackToOffline: Boolean
        get() = prefs.getBoolean(KEY_AUTO_FALLBACK, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_FALLBACK, value).apply()
        }

    private fun saveEncrypted(key: String, plain: String) {
        if (plain.isEmpty()) {
            prefs.edit().remove(key).apply()
            return
        }
        val encrypted = encrypt(plain)
        if (encrypted != null) {
            prefs.edit().putString(key, encrypted).apply()
        }
    }

    private fun encrypt(plain: String): String? = try {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val combined = ByteArray(1 + iv.size + ct.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(ct, 0, combined, 1 + iv.size, ct.size)
        Base64.encodeToString(combined, Base64.NO_WRAP)
    } catch (_: Throwable) {
        null
    }

    private fun decrypt(encoded: String?): String {
        if (encoded.isNullOrBlank()) return ""
        return try {
            val combined = Base64.decode(encoded, Base64.NO_WRAP)
            if (combined.size < 2) return ""
            val ivLen = combined[0].toInt() and 0xFF
            if (combined.size <= 1 + ivLen) return ""
            val iv = combined.copyOfRange(1, 1 + ivLen)
            val ct = combined.copyOfRange(1 + ivLen, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Throwable) {
            ""
        }
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE_PROVIDER
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        private const val PREFS_NAME = "ai_voice_keyboard_secure_prefs"
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val KEY_ALIAS = "ai_voice_keyboard_api_key_master"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"

        private const val KEY_GROQ_API = "enc_groq_api_key"
        private const val KEY_SARVAM_API = "enc_sarvam_api_key"
        private const val KEY_GROQ_MODEL = "groq_model"
        private const val KEY_OFFLINE_MODEL = "offline_model_id"
        private const val KEY_AUTO_FALLBACK = "auto_fallback_offline"

        const val DEFAULT_GROQ_MODEL = "whisper-large-v3-turbo"
        const val GROQ_MODEL_ACCURATE = "whisper-large-v3"
        const val DEFAULT_OFFLINE_MODEL = "whisper-tiny"
    }
}
