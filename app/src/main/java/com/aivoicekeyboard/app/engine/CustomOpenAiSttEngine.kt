package com.aivoicekeyboard.app.engine

import com.aivoicekeyboard.app.audio.WavEncoder
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.VoiceLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Universal STT engine for ANY OpenAI-compatible transcription API
 * (OpenAI, OpenRouter, Together, DeepInfra, xAI, self-hosted Whisper server, etc.).
 *
 * Calls `{baseUrl}/audio/transcriptions` (or `{baseUrl}/stt` if baseUrl ends with `/stt` or is xAI).
 */
class CustomOpenAiSttEngine(
    private val securePrefs: KeystoreSecurePrefs
) : SttTranscriber {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    override suspend fun transcribe(pcm: ShortArray, language: VoiceLanguage): SttResult =
        transcribe(pcm, language, dictionaryHint = "")

    suspend fun transcribe(
        pcm: ShortArray,
        language: VoiceLanguage,
        dictionaryHint: String
    ): SttResult =
        withContext(Dispatchers.IO) {
            val apiKey = KeystoreSecurePrefs.sanitizeKey(securePrefs.customApiKey)
            val baseUrl = securePrefs.customBaseUrl.trim().trimEnd('/')
            val model = securePrefs.customModel.trim().ifEmpty { KeystoreSecurePrefs.DEFAULT_CUSTOM_MODEL }

            if (baseUrl.isBlank() || !baseUrl.startsWith("https://")) {
                return@withContext SttResult.Error(
                    "Base URL https:// से शुरू होना चाहिए",
                    SttErrorKind.UNKNOWN
                )
            }
            if (apiKey.isBlank()) {
                return@withContext SttResult.Error("Custom API Key सेव नहीं है", SttErrorKind.NO_API_KEY)
            }

            val endpoint = resolveEndpoint(baseUrl)
            val wavBytes = WavEncoder.encode(pcm)
            val cleanHint = dictionaryHint.trim()
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "speech.wav",
                    wavBytes.toRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("model", model)
                .addFormDataPart("response_format", "json")
                .apply {
                    when (language) {
                        VoiceLanguage.HINDI -> addFormDataPart("language", "hi")
                        VoiceLanguage.ENGLISH -> addFormDataPart("language", "en")
                        VoiceLanguage.HINGLISH -> Unit
                    }
                    if (cleanHint.isNotEmpty() && !endpoint.endsWith("/stt")) {
                        addFormDataPart("prompt", cleanHint)
                    }
                }
                .build()

            val request = Request.Builder()
                .url(endpoint)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(multipart)
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    when (response.code) {
                        in 200..299 -> {
                            val text = parseTranscriptJson(bodyStr)
                            SttResult.Success(text, SttEngine.CUSTOM)
                        }
                        401, 403 -> SttResult.Error(
                            ApiErrorParser.extractMessage(response.code, bodyStr),
                            SttErrorKind.UNAUTHORIZED
                        )
                        402, 429 -> SttResult.Error(
                            ApiErrorParser.extractMessage(response.code, bodyStr),
                            SttErrorKind.RATE_LIMITED
                        )
                        in 500..599 -> SttResult.Error(
                            ApiErrorParser.extractMessage(response.code, bodyStr),
                            SttErrorKind.SERVER
                        )
                        else -> SttResult.Error(
                            ApiErrorParser.extractMessage(response.code, bodyStr),
                            SttErrorKind.UNKNOWN
                        )
                    }
                }
            } catch (_: IOException) {
                SttResult.Error("इंटरनेट कनेक्शन नहीं है", SttErrorKind.NETWORK)
            } catch (t: Throwable) {
                SttResult.Error(t.message ?: "Custom AI त्रुटि", SttErrorKind.UNKNOWN)
            }
        }

    suspend fun testApiKey(
        candidateBaseUrl: String,
        candidateKey: String,
        candidateModel: String
    ): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val baseUrl = candidateBaseUrl.trim().trimEnd('/')
        val apiKey = KeystoreSecurePrefs.sanitizeKey(candidateKey)
        if (!baseUrl.startsWith("https://")) {
            return@withContext false to "Base URL https:// से शुरू करें"
        }
        if (apiKey.isEmpty()) {
            return@withContext false to "API Key खाली है"
        }

        // First try lightweight GET /models; if host returns 404/405, test transcription endpoint directly.
        val modelsUrl = baseUrl.removeSuffix("/audio/transcriptions").removeSuffix("/stt") + "/models"
        val request = Request.Builder()
            .url(modelsUrl)
            .addHeader("Authorization", "Bearer $apiKey")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                when (response.code) {
                    in 200..299 -> true to "Custom AI कनेक्ट हो गया ✅"
                    401, 403 -> false to ApiErrorParser.extractMessage(response.code, body)
                    429 -> true to "Key सही है (अभी rate limit)"
                    404, 405 -> {
                        val endpoint = resolveEndpoint(baseUrl)
                        val wav = WavEncoder.encode(ShortArray(8_000))
                        val mp = MultipartBody.Builder()
                            .setType(MultipartBody.FORM)
                            .addFormDataPart("file", "t.wav", wav.toRequestBody("audio/wav".toMediaType()))
                            .addFormDataPart("model", candidateModel.trim().ifEmpty { "whisper-1" })
                            .build()
                        client.newCall(
                            Request.Builder()
                                .url(endpoint)
                                .addHeader("Authorization", "Bearer $apiKey")
                                .post(mp)
                                .build()
                        ).execute().use { r2 ->
                            val b2 = r2.body?.string().orEmpty()
                            if (r2.isSuccessful) true to "Custom AI कनेक्ट हो गया ✅"
                            else false to ApiErrorParser.extractMessage(r2.code, b2)
                        }
                    }
                    else -> false to ApiErrorParser.extractMessage(response.code, body)
                }
            }
        } catch (_: IOException) {
            false to "इंटरनेट या URL चेक करें"
        } catch (t: Throwable) {
            false to (t.message ?: "टेस्ट विफल")
        }
    }

    companion object {
        fun resolveEndpoint(baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/')
            return when {
                clean.endsWith("/audio/transcriptions") || clean.endsWith("/stt") -> clean
                clean.contains("api.x.ai") -> "$clean/stt"
                else -> "$clean/audio/transcriptions"
            }
        }

        private fun parseTranscriptJson(bodyStr: String): String = try {
            val obj = JSONObject(bodyStr)
            obj.optString("text", "").ifBlank { obj.optString("transcript", "") }.trim()
        } catch (_: Throwable) {
            bodyStr.trim()
        }
    }
}
