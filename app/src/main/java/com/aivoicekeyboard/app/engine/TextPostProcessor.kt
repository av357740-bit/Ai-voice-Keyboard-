package com.aivoicekeyboard.app.engine

import android.os.SystemClock
import java.util.Locale

/**
 * Cleans up raw STT transcripts before inserting into the active text box:
 * - Filters common Whisper silence hallucinations (English & Hindi)
 * - Suppresses immediate duplicate phrases
 * - Handles smart spacing and sentence capitalization
 */
class TextPostProcessor {

    private var lastCommittedNormalized = ""
    private var lastCommittedAtMs = 0L

    fun process(rawText: String, textBeforeCursor: CharSequence?): String? {
        var cleaned = rawText
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

        if (cleaned.isEmpty()) return null

        val normalized = normalizeForCompare(cleaned)
        if (normalized.isEmpty()) return null

        // Drop common Whisper hallucinations produced during silence/noise.
        if (normalized in HALLUCINATION_PHRASES) return null
        if (HALLUCINATION_SUBSTRINGS.any { normalized.contains(it) }) return null

        // Suppress accidental identical repeat within a short window.
        val now = SystemClock.uptimeMillis()
        if (normalized == lastCommittedNormalized && (now - lastCommittedAtMs) < DUPLICATE_WINDOW_MS) {
            return null
        }

        // Smart English capitalization at start of field or after sentence punctuation.
        val firstChar = cleaned.first()
        val shouldCapitalize = firstChar in 'a'..'z' && isStartOfSentence(textBeforeCursor)
        if (shouldCapitalize) {
            cleaned = cleaned.replaceFirstChar { it.titlecase(Locale.US) }
        }

        val needsLeadingSpace = !textBeforeCursor.isNullOrEmpty() &&
            !textBeforeCursor.last().isWhitespace() &&
            cleaned.first() !in NO_LEADING_SPACE_CHARS

        lastCommittedNormalized = normalized
        lastCommittedAtMs = now

        return if (needsLeadingSpace) " $cleaned" else cleaned
    }

    fun reset() {
        lastCommittedNormalized = ""
        lastCommittedAtMs = 0L
    }

    private fun isStartOfSentence(before: CharSequence?): Boolean {
        if (before.isNullOrEmpty()) return true
        val trimmed = before.toString().trimEnd()
        if (trimmed.isEmpty()) return true
        return trimmed.last() in SENTENCE_END_CHARS
    }

    private fun normalizeForCompare(text: String): String =
        text.lowercase(Locale.ROOT)
            .replace(PUNCT_STRIP_REGEX, "")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()

    companion object {
        private const val DUPLICATE_WINDOW_MS = 4_500L
        private val MULTI_SPACE_REGEX = Regex("\\s+")
        private val PUNCT_STRIP_REGEX = Regex("[.,!?।\"'`~…—–-]+")
        private val SENTENCE_END_CHARS = setOf('.', '?', '!', '।', '\n')
        private val NO_LEADING_SPACE_CHARS = setOf('.', ',', '?', '!', '।', ';', ':')

        private val HALLUCINATION_PHRASES = setOf(
            "thank you",
            "thanks",
            "thank you very much",
            "thanks for watching",
            "thank you for watching",
            "you",
            "bye",
            "subtitle",
            "subtitles",
            "धन्यवाद",
            "शुक्रिया",
            "थैंक यू",
            "आपका धन्यवाद",
            "देखने के लिए धन्यवाद",
            "सब्सक्राइब करें",
            "प्लीज सब्सक्राइब"
        )

        private val HALLUCINATION_SUBSTRINGS = listOf(
            "subtitles by",
            "transcribed by",
            "amara.org",
            "subscribe to my channel",
            "like share and subscribe"
        )
    }
}
