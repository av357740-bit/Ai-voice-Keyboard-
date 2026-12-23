package com.aivoicekeyboard.app.engine

import org.json.JSONObject

/**
 * Extracts clear, human-readable error details from Groq, Sarvam, OpenAI, and custom STT APIs.
 */
object ApiErrorParser {
    fun extractMessage(httpCode: Int, rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isNotEmpty()) {
            try {
                val json = JSONObject(trimmed)
                val errObj = json.optJSONObject("error")
                if (errObj != null) {
                    val msg = errObj.optString("message", "").trim()
                    if (msg.isNotEmpty()) return "HTTP $httpCode: $msg"
                }
                val detail = json.optString("detail", "").trim()
                if (detail.isNotEmpty()) return "HTTP $httpCode: $detail"
                val message = json.optString("message", "").trim()
                if (message.isNotEmpty()) return "HTTP $httpCode: $message"
            } catch (_: Throwable) {
                return "HTTP $httpCode: ${trimmed.take(120)}"
            }
        }
        return "HTTP $httpCode"
    }
}
