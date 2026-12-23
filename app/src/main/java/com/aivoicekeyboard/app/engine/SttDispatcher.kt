package com.aivoicekeyboard.app.engine

import android.content.Context
import com.aivoicekeyboard.app.data.LocalDataHelpers
import com.aivoicekeyboard.app.data.LocalDictionaryStore
import com.aivoicekeyboard.app.data.LocalSnippetsStore
import com.aivoicekeyboard.app.data.LocalStyleStore
import com.aivoicekeyboard.app.settings.GroqQuotaTracker
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.VoiceLanguage

/**
 * Routes speech chunks to Offline (sherpa-onnx), Groq Whisper, Sarvam saaras:v4, or Custom AI,
 * feeds Personal Dictionary hints into Whisper-compatible APIs, applies local filler cleanup
 * + Snippets expansion + optional AI Polishing, and falls back to Offline seamlessly.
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
    val dictionaryStore = LocalDictionaryStore(context)
    val snippetsStore = LocalSnippetsStore(context)
    val styleStore = LocalStyleStore(context)
    val polisher = AiTextPolisher(securePrefs)

    suspend fun transcribeWithFallback(
        pcm: ShortArray,
        requestedEngine: SttEngine,
        language: VoiceLanguage
    ): DispatchResult {
        val dictHint = dictionaryStore.buildPromptHint()
        val primaryResult = when (requestedEngine) {
            SttEngine.OFFLINE -> offlineEngine.transcribe(pcm, language)
            SttEngine.GROQ -> groqEngine.transcribe(pcm, language, dictHint)
            SttEngine.SARVAM -> sarvamEngine.transcribe(pcm, language)
            SttEngine.CUSTOM -> customEngine.transcribe(pcm, language, dictHint)
        }

        if (primaryResult is SttResult.Success) {
            val smartText = applySmartPipeline(primaryResult.text)
            return DispatchResult(
                text = smartText,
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
                val smartText = applySmartPipeline(fallbackResult.text)
                return DispatchResult(
                    text = smartText,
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

    /**
     * Runs offline filler removal, snippet expansion, and optional AI Polishing
     * according to the user's saved My Style preferences.
     */
    suspend fun applySmartPipeline(rawText: String, forceAiPolish: Boolean = false): String {
        return polishText(rawText, forceAiPolish).text
    }

    suspend fun polishText(rawText: String, forceAiPolish: Boolean = false): PolishResult {
        val profile = styleStore.load()
        var current = rawText.trim()
        if (current.isEmpty()) {
            return PolishResult("", usedAi = false, providerLabel = "Local")
        }

        if (profile.removeFillers) {
            current = LocalDataHelpers.removeSimpleFillers(current)
        }

        if (profile.expandSnippets) {
            current = snippetsStore.applyTo(current)
        }

        if (forceAiPolish || profile.aiCleanupEnabled) {
            val dictWords = dictionaryStore.list().map { it.word }
            val aiResult = polisher.polish(current, profile, dictWords)
            // Keep snippets respected even if AI rephrased a word close to a trigger
            val finalText = if (profile.expandSnippets && aiResult.usedAi) {
                snippetsStore.applyTo(aiResult.text)
            } else {
                aiResult.text
            }
            return aiResult.copy(text = finalText)
        }

        return PolishResult(current, usedAi = false, providerLabel = "Local")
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
