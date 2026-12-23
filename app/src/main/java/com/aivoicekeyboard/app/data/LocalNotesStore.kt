package com.aivoicekeyboard.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 100% local on-device Notes store (no login, no cloud sync).
 */
class LocalNotesStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun list(query: String = ""): List<NoteItem> {
        val raw = prefs.getString(KEY_ITEMS, null) ?: return emptyList()
        val parsed = try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val content = obj.optString("content", "")
                    val title = obj.optString("title", "").ifBlank {
                        LocalDataHelpers.extractAutoTitle(content)
                    }
                    add(
                        NoteItem(
                            id = obj.optLong("id", i.toLong()),
                            title = title,
                            content = content,
                            enhancedContent = obj.optString("enhanced", "").takeIf { it.isNotBlank() },
                            engineLabel = obj.optString("engine", "Offline"),
                            pinned = obj.optBoolean("pinned", false),
                            createdAtMs = obj.optLong("createdAt", 0L),
                            updatedAtMs = obj.optLong("updatedAt", 0L)
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
        return LocalDataHelpers.searchNotes(parsed, query)
    }

    fun add(
        content: String,
        title: String? = null,
        engineLabel: String = "Offline",
        enhancedContent: String? = null
    ): NoteItem {
        val now = System.currentTimeMillis()
        val cleanContent = content.trim()
        val cleanTitle = title?.trim().orEmpty().ifBlank {
            LocalDataHelpers.extractAutoTitle(cleanContent)
        }
        val item = NoteItem(
            id = now,
            title = cleanTitle,
            content = cleanContent,
            enhancedContent = enhancedContent?.trim()?.takeIf { it.isNotEmpty() },
            engineLabel = engineLabel,
            pinned = false,
            createdAtMs = now,
            updatedAtMs = now
        )
        val updated = (listOf(item) + list()).take(MAX_NOTES)
        save(updated)
        return item
    }

    fun update(
        id: Long,
        title: String,
        content: String,
        enhancedContent: String? = null,
        pinned: Boolean? = null
    ): NoteItem? {
        val now = System.currentTimeMillis()
        var modified: NoteItem? = null
        val updated = list().map { note ->
            if (note.id == id) {
                val next = note.copy(
                    title = title.trim().ifBlank { LocalDataHelpers.extractAutoTitle(content) },
                    content = content.trim(),
                    enhancedContent = enhancedContent ?: note.enhancedContent,
                    pinned = pinned ?: note.pinned,
                    updatedAtMs = now
                )
                modified = next
                next
            } else {
                note
            }
        }
        if (modified != null) save(updated)
        return modified
    }

    fun delete(id: Long) {
        save(list().filterNot { it.id == id })
    }

    fun clearAll() {
        prefs.edit().remove(KEY_ITEMS).apply()
    }

    private fun save(items: List<NoteItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject().apply {
                    put("id", item.id)
                    put("title", item.title)
                    put("content", item.content)
                    if (!item.enhancedContent.isNullOrBlank()) {
                        put("enhanced", item.enhancedContent)
                    }
                    put("engine", item.engineLabel)
                    put("pinned", item.pinned)
                    put("createdAt", item.createdAtMs)
                    put("updatedAt", item.updatedAtMs)
                }
            )
        }
        prefs.edit().putString(KEY_ITEMS, arr.toString()).apply()
    }

    companion object {
        private const val PREFS_NAME = "ow_local_notes_store"
        private const val KEY_ITEMS = "notes_json"
        private const val MAX_NOTES = 200
    }
}
