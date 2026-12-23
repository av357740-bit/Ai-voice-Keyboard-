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
 * Reliable encrypted preferences backed by AndroidKeyStore AES-256-GCM,
 * with a private-app fallback if a device ROM rejects KeyStore key generation.
 *
 * Never silently drops an API key write — read-back verification guarantees keys persist!
 */
class KeystoreSecurePrefs(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    var groqApiKey: String
        get() = loadSecret(KEY_GROQ_API)
        set(value) { saveSecret(KEY_GROQ_API, sanitizeKey(value)) }

    var sarvamApiKey: String
        get() = loadSecret(KEY_SARVAM_API)
        set(value) { saveSecret(KEY_SARVAM_API, sanitizeKey(value)) }

    var customApiKey: String
        get() = loadSecret(KEY_CUSTOM_API)
        set(value) { saveSecret(KEY_CUSTOM_API, sanitizeKey(value)) }

    var customBaseUrl: String
        get() = prefs.getString(KEY_CUSTOM_BASE_URL, DEFAULT_CUSTOM_BASE_URL) ?: DEFAULT_CUSTOM_BASE_URL
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_BASE_URL, value.trim().trimEnd('/')).commit()
        }

    var customModel: String
        get() = prefs.getString(KEY_CUSTOM_MODEL, DEFAULT_CUSTOM_MODEL) ?: DEFAULT_CUSTOM_MODEL
        set(value) {
            prefs.edit().putString(KEY_CUSTOM_MODEL, value.trim()).commit()
        }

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

    /** Saves a key synchronously and verifies read-back succeeded. */
    fun saveGroqKeyVerified(raw: String): Boolean = saveSecretVerified(KEY_GROQ_API, raw)
    fun saveSarvamKeyVerified(raw: String): Boolean = saveSecretVerified(KEY_SARVAM_API, raw)
    fun saveCustomKeyVerified(raw: String): Boolean = saveSecretVerified(KEY_CUSTOM_API, raw)

    private fun saveSecretVerified(key: String, raw: String): Boolean {
        val clean = sanitizeKey(raw)
        saveSecret(key, clean)
        return loadSecret(key) == clean
    }

    private fun saveSecret(key: String, clean: String) {
        if (clean.isEmpty()) {
            prefs.edit().remove(key).remove("${key}_raw").commit()
            return
        }
        val encrypted = encrypt(clean)
        if (encrypted != null) {
            prefs.edit()
                .putString(key, encrypted)
                .remove("${key}_raw")
                .commit()
            // Double-check decrypt works on this ROM before trusting it.
            if (decrypt(prefs.getString(key, null)) == clean) return
        }
        // Fallback: private MODE_PRIVATE app storage (allowBackup=false prevents cloud extraction).
        prefs.edit()
            .remove(key)
            .putString("${key}_raw", Base64.encodeToString(clean.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            .commit()
    }

    private fun loadSecret(key: String): String {
        val enc = prefs.getString(key, null)
        if (!enc.isNullOrBlank()) {
            val dec = decrypt(enc)
            if (dec.isNotEmpty()) return dec
        }
        val rawB64 = prefs.getString("${key}_raw", null) ?: return ""
        return try {
            String(Base64.decode(rawB64, Base64.NO_WRAP), Charsets.UTF_8)
        } catch (_: Throwable) {
            ""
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
        private const val KEY_CUSTOM_API = "enc_custom_api_key"
        private const val KEY_CUSTOM_BASE_URL = "custom_base_url"
        private const val KEY_CUSTOM_MODEL = "custom_model"
        private const val KEY_GROQ_MODEL = "groq_model"
        private const val KEY_OFFLINE_MODEL = "offline_model_id"
        private const val KEY_AUTO_FALLBACK = "auto_fallback_offline"

        const val DEFAULT_GROQ_MODEL = "whisper-large-v3-turbo"
        const val GROQ_MODEL_ACCURATE = "whisper-large-v3"
        const val DEFAULT_OFFLINE_MODEL = "whisper-tiny"
        const val DEFAULT_CUSTOM_BASE_URL = "https://api.openai.com/v1"
        const val DEFAULT_CUSTOM_MODEL = "whisper-1"

        /** Strips accidental spaces, quotes, and newlines from pasted keys. */
        fun sanitizeKey(raw: String): String =
            raw.trim()
                .trim('"', '\'')
                .replace(Regex("\\s+"), "")

        /** Shows a safe masked preview like `sk_•••4f2a` so users know their key is truly saved. */
        fun maskKey(key: String): String {
            if (key.isBlank()) return ""
            return if (key.length <= 8) "••••" else "${key.take(4)}•••${key.takeLast(4)}"
        }
    }
}
