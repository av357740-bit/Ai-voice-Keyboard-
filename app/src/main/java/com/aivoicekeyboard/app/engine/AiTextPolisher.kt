package com.aivoicekeyboard.app.engine

import com.aivoicekeyboard.app.data.LocalDataHelpers
import com.aivoicekeyboard.app.data.StyleProfile
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class PolishResult(
    val text: String,
    val usedAi: Boolean,
    val providerLabel: String,
    val warningMessage: String? = null
)

/**
 * Optional transcript cleanup / polishing engine inspired by openwhispr-mobile's ReasoningService.
 * Uses the user's existing Groq API key (llama-3.1-8b-instant) or Custom OpenAI-compatible endpoint.
 * Never throws or drops user text: falls back cleanly to local text on error or missing key.
 */
class AiTextPolisher(
    private val securePrefs: KeystoreSecurePrefs
) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun polish(
        rawText: String,
        profile: StyleProfile,
        dictionaryWords: List<String>
    ): PolishResult = withContext(Dispatchers.IO) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return@withContext PolishResult("", usedAi = false, providerLabel = "Local")
        }

        val target = resolveChatTarget(
            groqKey = KeystoreSecurePrefs.sanitizeKey(securePrefs.groqApiKey),
            customBaseUrl = securePrefs.customBaseUrl.trim(),
            customKey = KeystoreSecurePrefs.sanitizeKey(securePrefs.customApiKey)
        ) ?: return@withContext PolishResult(
            text = trimmed,
            usedAi = false,
            providerLabel = "Local",
            warningMessage = "AI Polish के लिए Groq या Any AI Key सेव करें"
        )

        val systemPrompt = LocalDataHelpers.buildCleanupSystemPrompt(profile, dictionaryWords)
        val userPayload = wrapTranscript(trimmed)

        val bodyJson = JSONObject().apply {
            put("model", target.model)
            put("temperature", 0.1)
            put(
                "messages",
                JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                    put(JSONObject().put("role", "user").put("content", userPayload))
                }
            )
        }.toString()

        val request = Request.Builder()
            .url(target.endpoint)
            .addHeader("Authorization", "Bearer ${target.apiKey}")
            .addHeader("Content-Type", "application/json")
            .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val respBody = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext PolishResult(
                        text = trimmed,
                        usedAi = false,
                        providerLabel = target.label,
                        warningMessage = ApiErrorParser.extractMessage(response.code, respBody)
                    )
                }
                val polished = parseChatCompletion(respBody)
                if (polished.isNullOrBlank()) {
                    PolishResult(
                        text = trimmed,
                        usedAi = false,
                        providerLabel = target.label,
                        warningMessage = "AI ने खाली जवाब दिया"
                    )
                } else {
                    PolishResult(
                        text = polished,
                        usedAi = true,
                        providerLabel = target.label
                    )
                }
            }
        } catch (_: IOException) {
            PolishResult(
                text = trimmed,
                usedAi = false,
                providerLabel = target.label,
                warningMessage = "इंटरनेट नहीं है — लोकल टेक्स्ट रखा गया"
            )
        } catch (t: Throwable) {
            PolishResult(
                text = trimmed,
                usedAi = false,
                providerLabel = target.label,
                warningMessage = t.message ?: "AI Polish विफल"
            )
        }
    }

    data class ChatTarget(
        val endpoint: String,
        val apiKey: String,
        val model: String,
        val label: String
    )

    companion object {
        const val GROQ_CHAT_URL = "https://api.groq.com/openai/v1/chat/completions"
        const val GROQ_POLISH_MODEL = "llama-3.1-8b-instant"
        const val DEFAULT_CUSTOM_CHAT_MODEL = "gpt-4o-mini"

        fun wrapTranscript(rawText: String): String =
            "<transcript>\n${rawText.trim()}\n</transcript>"

        fun resolveChatTarget(
            groqKey: String,
            customBaseUrl: String,
            customKey: String
        ): ChatTarget? {
            if (groqKey.isNotBlank()) {
                return ChatTarget(
                    endpoint = GROQ_CHAT_URL,
                    apiKey = groqKey,
                    model = GROQ_POLISH_MODEL,
                    label = "Groq AI"
                )
            }
            val cleanBase = customBaseUrl.trim().trimEnd('/')
            if (cleanBase.startsWith("https://") && customKey.isNotBlank()) {
                val root = cleanBase
                    .removeSuffix("/audio/transcriptions")
                    .removeSuffix("/stt")
                    .removeSuffix("/chat/completions")
                return ChatTarget(
                    endpoint = "$root/chat/completions",
                    apiKey = customKey,
                    model = DEFAULT_CUSTOM_CHAT_MODEL,
                    label = "Custom AI"
                )
            }
            return null
        }

        private fun parseChatCompletion(jsonBody: String): String? = try {
            val obj = JSONObject(jsonBody)
            val choices = obj.optJSONArray("choices") ?: return null
            val first = choices.optJSONObject(0) ?: return null
            val msg = first.optJSONObject("message") ?: return null
            msg.optString("content", "")
                .replace("<transcript>", "")
                .replace("</transcript>", "")
                .trim()
                .takeIf { it.isNotEmpty() }
        } catch (_: Throwable) {
            null
        }
    }
}
