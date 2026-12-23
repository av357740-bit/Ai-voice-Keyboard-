package com.aivoicekeyboard.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 100% local on-device Snippets store (spoken trigger -> expanded replacement text).
 */
class LocalSnippetsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun list(): List<SnippetItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val trigger = obj.optString("trigger", "").trim()
                    if (trigger.isEmpty()) continue
                    add(
                        SnippetItem(
                            id = obj.optLong("id", i.toLong()),
                            trigger = trigger,
                            replacement = obj.optString("replacement", ""),
                            createdAtMs = obj.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun upsert(trigger: String, replacement: String): List<SnippetItem> {
        val cleanTrigger = trigger.trim()
        if (cleanTrigger.isEmpty()) return list()
        val now = System.currentTimeMillis()
        val filtered = list().filterNot { it.trigger.equals(cleanTrigger, ignoreCase = true) }
        val updated = (listOf(
            SnippetItem(
                id = now,
                trigger = cleanTrigger,
                replacement = replacement,
                createdAtMs = now
            )
        ) + filtered).take(MAX_SNIPPETS)
        save(updated)
        return updated
    }

    fun delete(id: Long) {
        save(list().filterNot { it.id == id })
    }

    fun clearAll() {
        prefs.edit().remove(KEY_ITEMS).apply()
    }

    fun applyTo(text: String): String = LocalDataHelpers.applySnippets(text, list())

    private fun save(items: List<SnippetItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("trigger", item.trigger)
                    put("replacement", item.replacement)
                    put("createdAt", item.createdAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "ow_local_snippets_store"
        private const val KEY_ITEMS = "snippets_json"
        private const val MAX_SNIPPETS = 150
    }
}
