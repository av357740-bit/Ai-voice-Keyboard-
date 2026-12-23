package com.aivoicekeyboard.app.data

import android.content.Context

/**
 * 100% local on-device Style & AI Cleanup preferences store.
 */
class LocalStyleStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun load(): StyleProfile = StyleProfile(
        tone = StyleTone.fromId(prefs.getString(KEY_TONE, StyleTone.CLEAN.id)),
        customInstruction = prefs.getString(KEY_CUSTOM_INSTRUCTION, "") ?: "",
        aiCleanupEnabled = prefs.getBoolean(KEY_AI_CLEANUP, false),
        removeFillers = prefs.getBoolean(KEY_REMOVE_FILLERS, true),
        expandSnippets = prefs.getBoolean(KEY_EXPAND_SNIPPETS, true)
    )

    fun save(profile: StyleProfile) {
        prefs.edit()
            .putString(KEY_TONE, profile.tone.id)
            .putString(KEY_CUSTOM_INSTRUCTION, profile.customInstruction.trim())
            .putBoolean(KEY_AI_CLEANUP, profile.aiCleanupEnabled)
            .putBoolean(KEY_REMOVE_FILLERS, profile.removeFillers)
            .putBoolean(KEY_EXPAND_SNIPPETS, profile.expandSnippets)
            .apply()
    }

    fun reset() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val PREFS_NAME = "ow_local_style_store"
        private const val KEY_TONE = "tone"
        private const val KEY_CUSTOM_INSTRUCTION = "custom_instruction"
        private const val KEY_AI_CLEANUP = "ai_cleanup_enabled"
        private const val KEY_REMOVE_FILLERS = "remove_fillers"
        private const val KEY_EXPAND_SNIPPETS = "expand_snippets"
    }
}
