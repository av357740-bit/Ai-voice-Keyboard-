package com.aivoicekeyboard.app.engine

import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.VoiceLanguage

enum class SttErrorKind {
    NO_API_KEY,
    UNAUTHORIZED,
    RATE_LIMITED,
    NETWORK,
    MODEL_MISSING,
    SERVER,
    OUT_OF_MEMORY,
    UNKNOWN
}

sealed class SttResult {
    data class Success(val text: String, val engine: SttEngine) : SttResult()
    data class Error(val message: String, val kind: SttErrorKind) : SttResult()
}

data class DispatchResult(
    val text: String?,
    val usedEngine: SttEngine,
    val fellBackFrom: SttEngine? = null,
    val errorMessage: String? = null
)

interface SttTranscriber {
    suspend fun transcribe(pcm: ShortArray, language: VoiceLanguage): SttResult
}

enum class OfflineModelSpec(
    val id: String,
    val displayName: String,
    val approxSizeMb: Int,
    val downloadUrl: String,
    val isDolphin: Boolean
) {
    WHISPER_TINY(
        id = "whisper-tiny",
        displayName = "Whisper Tiny (~111 MB • Fast)",
        approxSizeMb = 111,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
        isDolphin = false
    ),
    WHISPER_BASE(
        id = "whisper-base",
        displayName = "Whisper Base (~198 MB • Better)",
        approxSizeMb = 198,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-base.tar.bz2",
        isDolphin = false
    ),
    DOLPHIN_INDIC(
        id = "dolphin-small-int8",
        displayName = "Dolphin Indic (~183 MB • Hindi+)",
        approxSizeMb = 183,
        downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-dolphin-small-ctc-multi-lang-int8-2025-04-02.tar.bz2",
        isDolphin = true
    );

    companion object {
        const val SILERO_VAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.int8.onnx"
        const val SILERO_VAD_FILENAME = "silero_vad.int8.onnx"

        fun fromId(id: String?): OfflineModelSpec =
            entries.firstOrNull { it.id == id } ?: WHISPER_TINY
    }
}

data class ResolvedOfflineModel(
    val spec: OfflineModelSpec,
    val encoderPath: String = "",
    val decoderPath: String = "",
    val dolphinModelPath: String = "",
    val tokensPath: String
)

sealed class DownloadState {
    data object Idle : DownloadState()
    data class Progress(val percent: Int, val statusText: String) : DownloadState()
    data class Completed(val spec: OfflineModelSpec) : DownloadState()
    data class Failed(val message: String) : DownloadState()
}
