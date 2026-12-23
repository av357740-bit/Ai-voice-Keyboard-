package com.aivoicekeyboard.app.engine

import com.aivoicekeyboard.app.audio.NoFocusAudioRecorder
import com.aivoicekeyboard.app.audio.SpeechActivityDetector
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.VoiceLanguage
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineDolphinModelConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min

/**
 * Offline on-device STT engine powered by sherpa-onnx v2.0.4.
 * Supports Whisper Tiny/Base (multilingual Hindi/English) and Dolphin Small Indic Int8.
 *
 * Includes safe OOM/native-error guards and lazy loading for low-RAM phones.
 */
class SherpaOfflineEngine(
    private val modelManager: OfflineModelManager,
    private val securePrefs: KeystoreSecurePrefs
) : SttTranscriber {

    private val lock = Mutex()
    private var recognizer: OfflineRecognizer? = null
    private var loadedModelId: String? = null
    private var loadedWhisperLang: String? = null

    fun hasAnyReadyModel(): Boolean =
        OfflineModelSpec.entries.any { modelManager.isModelReady(it) }

    fun getActiveReadySpec(): OfflineModelSpec? {
        val preferred = OfflineModelSpec.fromId(securePrefs.selectedOfflineModelId)
        if (modelManager.isModelReady(preferred)) return preferred
        return OfflineModelSpec.entries.firstOrNull { modelManager.isModelReady(it) }
    }

    override suspend fun transcribe(pcm: ShortArray, language: VoiceLanguage): SttResult =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val spec = getActiveReadySpec()
                    ?: return@withContext SttResult.Error(
                        "Offline मॉडल डाउनलोड नहीं है",
                        SttErrorKind.MODEL_MISSING
                    )
                val resolved = modelManager.resolveModelFiles(spec)
                    ?: return@withContext SttResult.Error(
                        "Offline मॉडल फ़ाइलें नहीं मिलीं",
                        SttErrorKind.MODEL_MISSING
                    )

                val whisperLang = when (language) {
                    VoiceLanguage.ENGLISH -> "en"
                    VoiceLanguage.HINDI, VoiceLanguage.HINGLISH -> "hi"
                }

                try {
                    val rec = ensureLoaded(resolved, whisperLang)
                    val floats = FloatArray(pcm.size) { i -> pcm[i] / 32768.0f }
                    val stream = rec.createStream()
                    try {
                        stream.acceptWaveform(floats, NoFocusAudioRecorder.SAMPLE_RATE)
                        rec.decode(stream)
                        val text = rec.getResult(stream).text.trim()
                        SttResult.Success(text, SttEngine.OFFLINE)
                    } finally {
                        stream.release()
                    }
                } catch (_: OutOfMemoryError) {
                    releaseInternal()
                    SttResult.Error("फ़ोन RAM कम पड़ गई (Whisper Tiny चुनें)", SttErrorKind.OUT_OF_MEMORY)
                } catch (t: Throwable) {
                    releaseInternal()
                    SttResult.Error(
                        t.message ?: "Offline इंजन त्रुटि",
                        SttErrorKind.UNKNOWN
                    )
                }
            }
        }

    private fun ensureLoaded(
        resolved: ResolvedOfflineModel,
        whisperLang: String
    ): OfflineRecognizer {
        val needsReload = recognizer == null ||
            loadedModelId != resolved.spec.id ||
            (!resolved.spec.isDolphin && loadedWhisperLang != whisperLang)

        if (!needsReload) {
            return recognizer!!
        }

        releaseInternal()
        val threads = min(4, max(1, Runtime.getRuntime().availableProcessors() / 2))

        val modelConfig = if (resolved.spec.isDolphin) {
            OfflineModelConfig(
                dolphin = OfflineDolphinModelConfig(model = resolved.dolphinModelPath),
                tokens = resolved.tokensPath,
                numThreads = threads,
                provider = "cpu",
                debug = false
            )
        } else {
            OfflineModelConfig(
                whisper = OfflineWhisperModelConfig(
                    encoder = resolved.encoderPath,
                    decoder = resolved.decoderPath,
                    language = whisperLang,
                    task = "transcribe"
                ),
                tokens = resolved.tokensPath,
                numThreads = threads,
                provider = "cpu",
                debug = false
            )
        }

        val config = OfflineRecognizerConfig(
            featConfig = FeatureConfig(
                sampleRate = NoFocusAudioRecorder.SAMPLE_RATE,
                featureDim = 80
            ),
            modelConfig = modelConfig,
            decodingMethod = "greedy_search"
        )

        val created = OfflineRecognizer(assetManager = null, config = config)
        recognizer = created
        loadedModelId = resolved.spec.id
        loadedWhisperLang = if (resolved.spec.isDolphin) null else whisperLang
        return created
    }

    suspend fun release() = withContext(Dispatchers.IO) {
        lock.withLock { releaseInternal() }
    }

    private fun releaseInternal() {
        try {
            recognizer?.release()
        } catch (_: Throwable) {
        }
        recognizer = null
        loadedModelId = null
        loadedWhisperLang = null
    }
}

/**
 * Optional Silero VAD wrapper (silero_vad.int8.onnx via sherpa-onnx v2.0.4)
 * that plugs cleanly into ContinuousVoiceController's SpeechActivityDetector interface.
 */
class SileroVadDetector private constructor(
    private val vad: Vad,
    private val speechThreshold: Float = 0.5f
) : SpeechActivityDetector {

    private val floatScratch = FloatArray(NoFocusAudioRecorder.FRAME_SAMPLES)

    override fun isSpeech(frame: ShortArray, sampleCount: Int, normalizedRms: Float): Boolean {
        val len = min(sampleCount, floatScratch.size)
        for (i in 0 until len) {
            floatScratch[i] = frame[i] / 32768.0f
        }
        for (i in len until floatScratch.size) {
            floatScratch[i] = 0f
        }
        return try {
            vad.compute(floatScratch) >= speechThreshold
        } catch (_: Throwable) {
            false
        }
    }

    override fun reset() {
        try {
            vad.reset()
        } catch (_: Throwable) {
        }
    }

    fun release() {
        try {
            vad.release()
        } catch (_: Throwable) {
        }
    }

    companion object {
        fun tryCreate(modelPath: String, threshold: Float = 0.5f): SileroVadDetector? = try {
            val cfg = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = modelPath,
                    threshold = threshold,
                    minSilenceDuration = 0.5f,
                    minSpeechDuration = 0.1f,
                    windowSize = NoFocusAudioRecorder.FRAME_SAMPLES
                ),
                sampleRate = NoFocusAudioRecorder.SAMPLE_RATE,
                numThreads = 1,
                provider = "cpu",
                debug = false
            )
            SileroVadDetector(Vad(assetManager = null, config = cfg), threshold)
        } catch (_: Throwable) {
            null
        }
    }
}
