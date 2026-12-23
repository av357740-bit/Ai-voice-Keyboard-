package com.aivoicekeyboard.app.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class VoiceHistoryItem(
    val id: Long,
    val text: String,
    val engineLabel: String,
    val timestampMs: Long
)

/**
 * Keeps the last 50 spoken transcripts locally on-device for instant 1-tap Copy.
 */
class VoiceHistoryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun list(): List<VoiceHistoryItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val text = obj.optString("text", "").trim()
                    if (text.isEmpty()) continue
                    add(
                        VoiceHistoryItem(
                            id = obj.optLong("id", i.toLong()),
                            text = text,
                            engineLabel = obj.optString("engine", "AI"),
                            timestampMs = obj.optLong("ts", 0L)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun add(text: String, engineLabel: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val current = list().toMutableList()
        val now = System.currentTimeMillis()
        current.add(
            0,
            VoiceHistoryItem(
                id = now,
                text = clean,
                engineLabel = engineLabel,
                timestampMs = now
            )
        )
        while (current.size > MAX_ITEMS) {
            current.removeAt(current.lastIndex)
        }
        save(current)
    }

    fun delete(id: Long) {
        save(list().filterNot { it.id == id })
    }

    fun clearAll() {
        prefs.edit().remove(KEY_ITEMS).apply()
    }

    private fun save(items: List<VoiceHistoryItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("text", item.text)
                    put("engine", item.engineLabel)
                    put("ts", item.timestampMs)
                }
            )
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "ai_voice_history_store"
        private const val KEY_ITEMS = "items_json"
        private const val MAX_ITEMS = 50
    }
}
