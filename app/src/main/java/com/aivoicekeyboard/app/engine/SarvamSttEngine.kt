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
 * Sarvam AI Speech-to-Text client using latest `saaras:v4` model.
 * Endpoint: POST https://api.sarvam.ai/speech-to-text
 * Modes: `transcribe` (Hindi/English), `codemix` (Hinglish).
 */
class SarvamSttEngine(
    private val securePrefs: KeystoreSecurePrefs
) : SttTranscriber {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .build()

    override suspend fun transcribe(pcm: ShortArray, language: VoiceLanguage): SttResult =
        withContext(Dispatchers.IO) {
            val apiKey = securePrefs.sarvamApiKey
            if (apiKey.isBlank()) {
                return@withContext SttResult.Error("Sarvam API Key नहीं डाली गई", SttErrorKind.NO_API_KEY)
            }

            val wavBytes = WavEncoder.encode(pcm)
            val (langCode, mode) = when (language) {
                VoiceLanguage.HINDI -> "hi-IN" to "transcribe"
                VoiceLanguage.ENGLISH -> "en-IN" to "transcribe"
                VoiceLanguage.HINGLISH -> "hi-IN" to "codemix"
            }

            val multipart = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "speech.wav",
                    wavBytes.toRequestBody("audio/wav".toMediaType())
                )
                .addFormDataPart("model", MODEL_SAARAS_V4)
                .addFormDataPart("mode", mode)
                .addFormDataPart("language_code", langCode)
                .build()

            val request = Request.Builder()
                .url(STT_URL)
                .addHeader("api-subscription-key", apiKey)
                .post(multipart)
                .build()

            try {
                client.newCall(request).execute().use { response ->
                    val bodyStr = response.body?.string().orEmpty()
                    when (response.code) {
                        in 200..299 -> {
                            val text = try {
                                JSONObject(bodyStr).optString("transcript", "").trim()
                            } catch (_: Throwable) {
                                ""
                            }
                            SttResult.Success(text, SttEngine.SARVAM)
                        }
                        401, 403 -> SttResult.Error("Sarvam Key गलत या अमान्य है", SttErrorKind.UNAUTHORIZED)
                        402, 429 -> SttResult.Error("Sarvam क्रेडिट या लिमिट ख़त्म", SttErrorKind.RATE_LIMITED)
                        in 500..599 -> SttResult.Error("Sarvam सर्वर व्यस्त (${response.code})", SttErrorKind.SERVER)
                        else -> SttResult.Error("Sarvam एरर (${response.code})", SttErrorKind.UNKNOWN)
                    }
                }
            } catch (_: IOException) {
                SttResult.Error("इंटरनेट कनेक्शन नहीं है", SttErrorKind.NETWORK)
            } catch (t: Throwable) {
                SttResult.Error(t.message ?: "Sarvam त्रुटि", SttErrorKind.UNKNOWN)
            }
        }

    /**
     * Quick key validation with a tiny 0.3s silent WAV.
     * Any 2xx (or 400 validation) confirms auth succeeded; 401/403 rejects invalid keys.
     */
    suspend fun testApiKey(candidateKey: String): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        val trimmed = candidateKey.trim()
        if (trimmed.isEmpty()) return@withContext false to "API Key खाली है"

        val silentWav = WavEncoder.encode(ShortArray(4800))
        val multipart = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart(
                "file",
                "test.wav",
                silentWav.toRequestBody("audio/wav".toMediaType())
            )
            .addFormDataPart("model", MODEL_SAARAS_V4)
            .addFormDataPart("mode", "codemix")
            .addFormDataPart("language_code", "hi-IN")
            .build()

        val request = Request.Builder()
            .url(STT_URL)
            .addHeader("api-subscription-key", trimmed)
            .post(multipart)
            .build()

        try {
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    in 200..299 -> true to "Sarvam saaras:v4 कनेक्ट हो गया ✅"
                    401, 403 -> false to "गलत API Key (HTTP ${response.code})"
                    402 -> false to "Sarvam क्रेडिट ख़त्म (402)"
                    429 -> true to "Key सही है (अभी rate limit)"
                    400 -> true to "Key सही है (ऑडियो छोटा था)"
                    else -> false to "Sarvam HTTP ${response.code}"
                }
            }
        } catch (_: IOException) {
            false to "इंटरनेट चेक करें"
        } catch (t: Throwable) {
            false to (t.message ?: "टेस्ट विफल")
        }
    }

    companion object {
        const val DASHBOARD_URL = "https://dashboard.sarvam.ai/"
        private const val STT_URL = "https://api.sarvam.ai/speech-to-text"
        private const val MODEL_SAARAS_V4 = "saaras:v4"
    }
}
