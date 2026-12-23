package com.aivoicekeyboard.app.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * Lightweight store for non-secret UI, overlay position, and audio preferences.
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

    var showOnlyWithKeyboard: Boolean
        get() = prefs.getBoolean(KEY_SHOW_ONLY_WITH_KEYBOARD, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SHOW_ONLY_WITH_KEYBOARD, value).apply()
        }

    var autoStopWhenBubbleHides: Boolean
        get() = prefs.getBoolean(KEY_AUTO_STOP_HIDE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_STOP_HIDE, value).apply()
        }

    var overlayEnabled: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_ENABLED, true)
        set(value) {
            prefs.edit().putBoolean(KEY_OVERLAY_ENABLED, value).apply()
        }

    var introSeen: Boolean
        get() = prefs.getBoolean(KEY_INTRO_SEEN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_INTRO_SEEN, value).apply()
        }

    var smartPhraseMerge: Boolean
        get() = prefs.getBoolean(KEY_SMART_PHRASE_MERGE, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SMART_PHRASE_MERGE, value).apply()
        }

    var bubbleX: Int
        get() = prefs.getInt(KEY_BUBBLE_X, -1)
        set(value) {
            prefs.edit().putInt(KEY_BUBBLE_X, value).apply()
        }

    var bubbleY: Int
        get() = prefs.getInt(KEY_BUBBLE_Y, -1)
        set(value) {
            prefs.edit().putInt(KEY_BUBBLE_Y, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "ai_voice_assistant_ui_prefs"
        private const val KEY_ENGINE = "selected_engine"
        private const val KEY_LANGUAGE = "selected_language"
        private const val KEY_IDLE_TIMEOUT = "idle_timeout"
        private const val KEY_NOISE_GATE = "noise_gate"
        private const val KEY_PAUSE_DURATION = "pause_duration"
        private const val KEY_SHOW_ONLY_WITH_KEYBOARD = "show_only_with_keyboard"
        private const val KEY_AUTO_STOP_HIDE = "auto_stop_when_bubble_hides"
        private const val KEY_OVERLAY_ENABLED = "overlay_enabled"
        private const val KEY_INTRO_SEEN = "intro_seen"
        private const val KEY_SMART_PHRASE_MERGE = "smart_phrase_merge"
        private const val KEY_BUBBLE_X = "bubble_x"
        private const val KEY_BUBBLE_Y = "bubble_y"
    }
}
