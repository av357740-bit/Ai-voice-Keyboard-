package com.aivoicekeyboard.app.engine

import android.content.Context
import com.aivoicekeyboard.app.settings.GroqQuotaTracker
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.VoiceLanguage

/**
 * Routes speech chunks to Offline (sherpa-onnx), Groq Whisper, Sarvam saaras:v4, or Custom AI,
 * and automatically falls back to Offline on network drops, missing keys, or 429/credit limits.
 */
class SttDispatcher(
    context: Context,
    private val securePrefs: KeystoreSecurePrefs
) {

    val quotaTracker = GroqQuotaTracker(context)
    val modelManager = OfflineModelManager(context)
    val offlineEngine = SherpaOfflineEngine(modelManager, securePrefs)
    val groqEngine = GroqSttEngine(securePrefs, quotaTracker)
    val sarvamEngine = SarvamSttEngine(securePrefs)
    val customEngine = CustomOpenAiSttEngine(securePrefs)

    suspend fun transcribeWithFallback(
        pcm: ShortArray,
        requestedEngine: SttEngine,
        language: VoiceLanguage
    ): DispatchResult {
        val primaryResult = when (requestedEngine) {
            SttEngine.OFFLINE -> offlineEngine.transcribe(pcm, language)
            SttEngine.GROQ -> groqEngine.transcribe(pcm, language)
            SttEngine.SARVAM -> sarvamEngine.transcribe(pcm, language)
            SttEngine.CUSTOM -> customEngine.transcribe(pcm, language)
        }

        if (primaryResult is SttResult.Success) {
            return DispatchResult(
                text = primaryResult.text,
                usedEngine = primaryResult.engine
            )
        }

        val err = primaryResult as SttResult.Error
        val shouldFallback = requestedEngine != SttEngine.OFFLINE &&
            securePrefs.autoFallbackToOffline &&
            offlineEngine.hasAnyReadyModel() &&
            err.kind in FALLBACK_ERROR_KINDS

        if (shouldFallback) {
            val fallbackResult = offlineEngine.transcribe(pcm, language)
            if (fallbackResult is SttResult.Success) {
                return DispatchResult(
                    text = fallbackResult.text,
                    usedEngine = SttEngine.OFFLINE,
                    fellBackFrom = requestedEngine,
                    errorMessage = err.message
                )
            }
        }

        return DispatchResult(
            text = null,
            usedEngine = requestedEngine,
            errorMessage = err.message
        )
    }

    suspend fun release() {
        offlineEngine.release()
    }

    companion object {
        private val FALLBACK_ERROR_KINDS = setOf(
            SttErrorKind.NO_API_KEY,
            SttErrorKind.UNAUTHORIZED,
            SttErrorKind.RATE_LIMITED,
            SttErrorKind.NETWORK,
            SttErrorKind.SERVER
        )
    }
}
