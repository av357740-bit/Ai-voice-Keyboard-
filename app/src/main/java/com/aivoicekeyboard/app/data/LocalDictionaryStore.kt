package com.aivoicekeyboard.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 100% local on-device Personal Dictionary store for custom names, brands, and technical terms.
 */
class LocalDictionaryStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun list(): List<DictionaryEntry> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val word = LocalDataHelpers.normalizeWord(obj.optString("word", ""))
                    if (word.isEmpty()) continue
                    add(
                        DictionaryEntry(
                            id = obj.optLong("id", i.toLong()),
                            word = word,
                            source = DictionarySource.fromId(obj.optString("source", "manual")),
                            createdAtMs = obj.optLong("createdAt", 0L)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    fun add(word: String, source: DictionarySource = DictionarySource.MANUAL): List<DictionaryEntry> {
        val now = System.currentTimeMillis()
        val updated = LocalDataHelpers.dedupeAndAddWord(
            existing = list(),
            rawWord = word,
            source = source,
            id = now,
            nowMs = now
        ).take(MAX_ENTRIES)
        save(updated)
        return updated
    }

    fun delete(id: Long) {
        save(list().filterNot { it.id == id })
    }

    fun clearAll() {
        prefs.edit().remove(KEY_ITEMS).apply()
    }

    fun buildPromptHint(maxChars: Int = 300): String =
        LocalDataHelpers.buildPromptHint(list(), maxChars)

    private fun save(items: List<DictionaryEntry>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("word", item.word)
                    put("source", item.source.id)
                    put("createdAt", item.createdAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "ow_local_dictionary_store"
        private const val KEY_ITEMS = "dictionary_json"
        private const val MAX_ENTRIES = 300
    }
}
