package com.aivoicekeyboard.app.engine

import com.aivoicekeyboard.app.audio.WavEncoder
import com.aivoicekeyboard.app.settings.GroqQuotaTracker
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
 * Groq Whisper cloud STT engine with detailed API error reporting.
 * Endpoint: POST https://api.groq.com/openai/v1/audio/transcriptions
 */
class GroqSttEngine(
    private val securePrefs: KeystoreSecurePrefs,
    private val quotaTracker: GroqQuotaTracker? = null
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
            val apiKey = KeystoreSecurePrefs.sanitizeKey(securePrefs.groqApiKey)
            if (apiKey.isBlank()) {
                return@withContext SttResult.Error("Groq API Key सेव नहीं है", SttErrorKind.NO_API_KEY)
            }

            val wavBytes = WavEncoder.encode(pcm)
            val cleanHint = dictionaryHint.trim()
            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "speech.wav",
                    wavBytes.toRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("model", securePrefs.groqModel)
                .addFormDataPart("response_format", "json")
                .apply {
                    when (language) {
                        VoiceLanguage.HINDI -> {
                            addFormDataPart("language", "hi")
                            if (cleanHint.isNotEmpty()) addFormDataPart("prompt", cleanHint)
                        }
                        VoiceLanguage.ENGLISH -> {
                            addFormDataPart("language", "en")
                            if (cleanHint.isNotEmpty()) addFormDataPart("prompt", cleanHint)
                        }
                        VoiceLanguage.HINGLISH -> {
                            val combined = if (cleanHint.isNotEmpty()) {
                                "Hindi and English mixed conversation (Hinglish). Terms: $cleanHint"
                            } else {
                                "Hindi and English mixed conversation (Hinglish)."
                            }
                            addFormDataPart("prompt", combined)
                        }
                    }
                }
                .build()

            val request = Request.Builder()
                .url(TRANSCRIPTION_URL)
                .addHeader("Authorization", "Bearer $apiKey")
                .post(multipart)
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    when (response.code) {
                        in 200..299 -> {
                            quotaTracker?.increment()
                            val text = try {
                                JSONObject(bodyStr).optString("text", "").trim()
                            } catch (_: Throwable) {
                                ""
                            }
                            SttResult.Success(text, SttEngine.GROQ)
                        }
                        401, 403 -> SttResult.Error(
                            ApiErrorParser.extractMessage(response.code, bodyStr),
                            SttErrorKind.UNAUTHORIZED
                        )
                        429 -> SttResult.Error(
                            "Groq लिमिट भर गई (${ApiErrorParser.extractMessage(response.code, bodyStr)})",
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
                SttResult.Error(t.message ?: "Groq त्रुटि", SttErrorKind.UNKNOWN)
            }
        }

    /** Instant key check using GET /models (zero audio quota used). */
    suspend fun testApiKey(candidateKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val trimmed = KeystoreSecurePrefs.sanitizeKey(candidateKey)
        if (trimmed.isEmpty()) return@withContext false to "API Key खाली है"

        val request = Request.Builder()
            .url(MODELS_URL)
            .addHeader("Authorization", "Bearer $trimmed")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                val body = response.body?.string().orEmpty()
                when (response.code) {
                    in 200..299 -> true to "Groq कनेक्ट हो गया ✅"
                    401, 403 -> false to ApiErrorParser.extractMessage(response.code, body)
                    429 -> true to "Key सही है (अभी rate limit)"
                    else -> false to ApiErrorParser.extractMessage(response.code, body)
                }
            }
        } catch (_: IOException) {
            false to "इंटरनेट चेक करें (No network)"
        } catch (t: Throwable) {
            false to (t.message ?: "टेस्ट विफल")
        }
    }

    companion object {
        const val CONSOLE_URL = "https://console.groq.com/keys"
        private const val TRANSCRIPTION_URL = "https://api.groq.com/openai/v1/audio/transcriptions"
        private const val MODELS_URL = "https://api.groq.com/openai/v1/models"
    }
}
