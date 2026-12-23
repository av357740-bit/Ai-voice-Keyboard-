package com.aivoicekeyboard.app.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight store for non-secret UI & audio preferences.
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

    var idleTimeout: IdleTimeoutOption
        get() = IdleTimeoutOption.fromId(prefs.getString(KEY_IDLE_TIMEOUT, IdleTimeoutOption.TEN_MIN.id))
        set(value) {
            prefs.edit().putString(KEY_IDLE_TIMEOUT, value.id).apply()
        }

    var noiseGate: NoiseGateLevel
        get() = NoiseGateLevel.fromId(prefs.getString(KEY_NOISE_GATE, NoiseGateLevel.MEDIUM.id))
        set(value) {
            prefs.edit().putString(KEY_NOISE_GATE, value.id).apply()
        }

    var pauseDuration: PauseDurationOption
        get() = PauseDurationOption.fromId(
            prefs.getString(KEY_PAUSE_DURATION, PauseDurationOption.BALANCED.id)
        )
        set(value) {
            prefs.edit().putString(KEY_PAUSE_DURATION, value.id).apply()
        }

    var autoStopOnKeyboardClose: Boolean
        get() = prefs.getBoolean(KEY_AUTO_STOP_ON_CLOSE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_STOP_ON_CLOSE, value).apply()
        }

    var introSeen: Boolean
        get() = prefs.getBoolean(KEY_INTRO_SEEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_INTRO_SEEN, value).apply()
        }

    var floatingPopupEnabled: Boolean
        get() = prefs.getBoolean(KEY_FLOATING_POPUP, false)
        set(value) {
            prefs.edit().putBoolean(KEY_FLOATING_POPUP, value).apply()
        }

    var smartPhraseMerge: Boolean
        get() = prefs.getBoolean(KEY_SMART_PHRASE_MERGE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SMART_PHRASE_MERGE, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "ai_voice_keyboard_ui_prefs"
        private const val KEY_ENGINE = "selected_engine"
        private const val KEY_LANGUAGE = "selected_language"
        private const val KEY_IDLE_TIMEOUT = "idle_timeout"
        private const val KEY_NOISE_GATE = "noise_gate"
        private const val KEY_PAUSE_DURATION = "pause_duration"
        private const val KEY_AUTO_STOP_ON_CLOSE = "auto_stop_on_close"
        private const val KEY_INTRO_SEEN = "intro_seen"
        private const val KEY_FLOATING_POPUP = "floating_popup_enabled"
        private const val KEY_SMART_PHRASE_MERGE = "smart_phrase_merge"
    }
}
