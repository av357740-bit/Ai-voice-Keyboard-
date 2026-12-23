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
 * Groq Whisper cloud STT engine.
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
        withContext(Dispatchers.IO) {
            val apiKey = securePrefs.groqApiKey
            if (apiKey.isBlank()) {
                return@withContext SttResult.Error("Groq API Key नहीं डाली गई", SttErrorKind.NO_API_KEY)
            }

            val wavBytes = WavEncoder.encode(pcm)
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
                        VoiceLanguage.HINDI -> addFormDataPart("language", "hi")
                        VoiceLanguage.ENGLISH -> addFormDataPart("language", "en")
                        VoiceLanguage.HINGLISH -> {
                            // Leave language auto for smooth Hinglish code-mixing with a short prompt.
                            addFormDataPart("prompt", "Hindi and English mixed conversation (Hinglish).")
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
                    quotaTracker?.increment()
                    val bodyStr = response.body?.string().orEmpty()
                    when (response.code) {
                        in 200..299 -> {
                            val text = try {
                                JSONObject(bodyStr).optString("text", "").trim()
                            } catch (_: Throwable) {
                                ""
                            }
                            SttResult.Success(text, SttEngine.GROQ)
                        }
                        401, 403 -> SttResult.Error("Groq Key गलत या अमान्य है", SttErrorKind.UNAUTHORIZED)
                        429 -> SttResult.Error("Groq की डेली/मिनट लिमिट भर गई", SttErrorKind.RATE_LIMITED)
                        in 500..599 -> SttResult.Error("Groq सर्वर व्यस्त (${response.code})", SttErrorKind.SERVER)
                        else -> SttResult.Error("Groq एरर (${response.code})", SttErrorKind.UNKNOWN)
                    }
                }
            } catch (_: IOException) {
                SttResult.Error("इंटरनेट कनेक्शन नहीं है", SttErrorKind.NETWORK)
            } catch (t: Throwable) {
                SttResult.Error(t.message ?: "Groq त्रुटि", SttErrorKind.UNKNOWN)
            }
        }

    /** Instant key check using GET /models (consumes zero audio quota). */
    suspend fun testApiKey(candidateKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val trimmed = candidateKey.trim()
        if (trimmed.isEmpty()) return@withContext false to "API Key खाली है"

        val request = Request.Builder()
            .url(MODELS_URL)
            .addHeader("Authorization", "Bearer $trimmed")
            .get()
            .build()

        try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    in 200..299 -> true to "Groq कनेक्ट हो गया ✅"
                    401, 403 -> false to "गलत API Key (HTTP ${response.code})"
                    429 -> true to "Key सही है (अभी rate limit)"
                    else -> false to "Groq HTTP ${response.code}"
                }
            }
        } catch (_: IOException) {
            false to "इंटरनेट चेक करें"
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
