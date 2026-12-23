package com.aivoicekeyboard.app.engine

import org.json.JSONObject

/**
 * Extracts clear, human-readable error details from Groq, Sarvam, OpenAI, and custom STT APIs.
 */
object ApiErrorParser {
    fun extractMessage(httpCode: Int, rawBody: String): String {
        val hint = when (httpCode) {
            401, 403 -> " (API Key दोबारा जाँचें)"
            402 -> " (क्रेडिट ख़त्म)"
            429 -> " (थोड़ी देर बाद प्रयास करें या Offline चुनें)"
            else -> ""
        }
        val trimmed = rawBody.trim()
        if (trimmed.isNotEmpty()) {
            try {
                val json = JSONObject(trimmed)
                val errObj = json.optJSONObject("error")
                if (errObj != null) {
                    val msg = errObj.optString("message", "").trim()
                    if (msg.isNotEmpty()) return "HTTP $httpCode: $msg$hint"
                }
                val detail = json.optString("detail", "").trim()
                if (detail.isNotEmpty()) return "HTTP $httpCode: $detail$hint"
                val message = json.optString("message", "").trim()
                if (message.isNotEmpty()) return "HTTP $httpCode: $message$hint"
            } catch (_: Throwable) {
                return "HTTP $httpCode: ${trimmed.take(120)}$hint"
            }
        }
        return "HTTP $httpCode$hint"
    }
}
