package com.aivoicekeyboard.app.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight store for non-secret UI preferences (engine, language, etc.).
 * API keys will be stored separately in AndroidKeyStore AES-GCM storage (Step 4/5).
 */
class UiPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var selectedEngine: SttEngine
        get() = SttEngine.fromId(prefs.getString(KEY_ENGINE, SttEngine.OFFLINE.id))
        set(value) {
            prefs.edit().putString(KEY_ENGINE, value.id).apply()
        }

    var selectedLanguage: VoiceLanguage
        get() = VoiceLanguage.fromId(prefs.getString(KEY_LANGUAGE, VoiceLanguage.HINGLISH.id))
        set(value) {
            prefs.edit().putString(KEY_LANGUAGE, value.id).apply()
        }

    companion object {
        private const val PREFS_NAME = "ai_voice_keyboard_ui_prefs"
        private const val KEY_ENGINE = "selected_engine"
        private const val KEY_LANGUAGE = "selected_language"
    }
}
