package com.aivoicekeyboard.app.audio

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.aivoicekeyboard.app.ime.AiVoiceImeService
import com.aivoicekeyboard.app.settings.MicUiState
import com.aivoicekeyboard.app.settings.SttEngine
import com.aivoicekeyboard.app.settings.UiPrefs
import com.aivoicekeyboard.app.settings.VoiceLanguage
import kotlin.math.min

/**
 * Coordinates continuous no-AudioFocus voice capture, pre-roll ring buffering,
 * VAD utterance chunking, Smart Idle Auto-OFF timer, and permission-less call pause.
 *
 * Step 4 attaches the STT engine dispatcher to [onUtteranceReady].
 */
class ContinuousVoiceController(
    context: Context,
    private val uiPrefs: UiPrefs,
    private val callbacks: Callbacks
) : AiVoiceImeService.VoiceSessionHook {

    interface Callbacks {
        fun onMicStateChanged(state: MicUiState, message: String? = null)
        fun onAudioLevel(normalized: Float)
        fun onUtteranceReady(pcm: ShortArray, engine: SttEngine, language: VoiceLanguage)
        fun onIdleAutoOff()
    }

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val energyVad = AdaptiveEnergyVad(uiPrefs.noiseGate)
    private var activeVad: SpeechActivityDetector = energyVad

    private var currentEngine: SttEngine = uiPrefs.selectedEngine
    private var currentLanguage: VoiceLanguage = uiPrefs.selectedLanguage

    private var active = false
    private var pausedForCall = false

    // VAD state (accessed on AudioRecord thread inside lock)
    private val vadLock = Any()
    private var isSpeaking = false
    private var consecutiveSpeechFrames = 0
    private var lastSpeechMs = 0L
    private var utteranceStartMs = 0L

    // Pre-roll buffer preserves ~320ms before speech onset so first syllables aren't clipped.
    private val preRollSamples = ShortArray(PRE_ROLL_CAPACITY)
    private var preRollWritePos = 0
    private var preRollFilled = 0

    // Growing utterance PCM buffer (reset per utterance, capped at MAX_CHUNK_SAMPLES)
    private var utteranceBuf = ShortArray(MAX_CHUNK_SAMPLES)
    private var utteranceLen = 0

    private var lastLevelPostMs = 0L

    private val recorder = NoFocusAudioRecorder(
        context = appContext,
        onFrame = ::handleAudioFrame,
        onError = { msg ->
            mainHandler.post {
                active = false
                callbacks.onMicStateChanged(MicUiState.ERROR, msg)
                callbacks.onAudioLevel(0f)
            }
        }
    )

    private val callMonitorRunnable = object : Runnable {
        override fun run() {
            if (!active) return

            val mode = audioManager?.mode ?: AudioManager.MODE_NORMAL
            val inCall = mode == AudioManager.MODE_RINGTONE ||
                mode == AudioManager.MODE_IN_CALL ||
                mode == AudioManager.MODE_IN_COMMUNICATION

            if (inCall && !pausedForCall) {
                pausedForCall = true
                recorder.stop()
                resetVadState()
                callbacks.onAudioLevel(0f)
                callbacks.onMicStateChanged(MicUiState.PAUSED, "Paused (Call)")
            } else if (!inCall && pausedForCall) {
                pausedForCall = false
                if (recorder.start()) {
                    synchronized(vadLock) {
                        lastSpeechMs = SystemClock.uptimeMillis()
                    }
                    callbacks.onMicStateChanged(MicUiState.LISTENING, "Listening…")
                } else {
                    active = false
                    callbacks.onMicStateChanged(MicUiState.ERROR, "Mic resume failed")
                    return
                }
            }

            // Check Smart Idle Auto-OFF timer even during silence.
            if (!pausedForCall && checkIdleTimeoutReached()) {
                stopInternal(autoOff = true)
                return
            }

            mainHandler.postDelayed(this, MONITOR_INTERVAL_MS)
        }
    }

    /** Optional hook for Step 4 to plug in Silero VAD (`silero_vad.int8.onnx`). */
    fun setCustomVad(detector: SpeechActivityDetector?) {
        synchronized(vadLock) {
            activeVad = detector ?: energyVad
            activeVad.reset()
        }
    }

    override fun onStartListening(engine: SttEngine, language: VoiceLanguage) {
        currentEngine = engine
        currentLanguage = language
        energyVad.updateNoiseGate(uiPrefs.noiseGate)
        pausedForCall = false

        if (active) return
        active = true
        resetVadState()
        synchronized(vadLock) {
            lastSpeechMs = SystemClock.uptimeMillis()
        }

        if (!recorder.start()) {
            active = false
            callbacks.onMicStateChanged(MicUiState.ERROR, "Mic failed")
            return
        }

        callbacks.onMicStateChanged(MicUiState.LISTENING, "Listening…")
        mainHandler.removeCallbacks(callMonitorRunnable)
        mainHandler.postDelayed(callMonitorRunnable, MONITOR_INTERVAL_MS)
    }

    override fun onStopListening() {
        stopInternal(autoOff = false)
    }

    override fun onConfigChanged(engine: SttEngine, language: VoiceLanguage) {
        currentEngine = engine
        currentLanguage = language
        energyVad.updateNoiseGate(uiPrefs.noiseGate)
    }

    /** Refresh audio settings (Noise Gate / Idle Timeout / Pause) while active. */
    fun refreshSettings() {
        energyVad.updateNoiseGate(uiPrefs.noiseGate)
    }

    private fun stopInternal(autoOff: Boolean) {
        mainHandler.removeCallbacks(callMonitorRunnable)
        val pendingChunk = flushPendingSpeechIfValid()
        active = false
        pausedForCall = false
        recorder.stop()
        resetVadState()
        callbacks.onAudioLevel(0f)

        if (pendingChunk != null && !autoOff) {
            dispatchUtterance(pendingChunk)
        }

        if (autoOff) {
            callbacks.onMicStateChanged(MicUiState.IDLE, "Auto-Off (Idle)")
            callbacks.onIdleAutoOff()
        } else {
            callbacks.onMicStateChanged(MicUiState.IDLE)
        }
    }

    private fun handleAudioFrame(samples: ShortArray, count: Int, rms: Float) {
        val now = SystemClock.uptimeMillis()

        // Throttle UI waveform updates (~30fps max) to avoid flooding the main thread.
        if (now - lastLevelPostMs >= LEVEL_POST_INTERVAL_MS) {
            lastLevelPostMs = now
            val visualLevel = (rms * 10f).coerceIn(0f, 1f)
            mainHandler.post { callbacks.onAudioLevel(visualLevel) }
        }

        var emitted: ShortArray? = null
        synchronized(vadLock) {
            val isSpeechFrame = activeVad.isSpeech(samples, count, rms)

            if (!isSpeaking) {
                appendPreRoll(samples, count)
                if (isSpeechFrame) {
                    consecutiveSpeechFrames++
                    if (consecutiveSpeechFrames >= SPEECH_ONSET_FRAMES) {
                        isSpeaking = true
                        utteranceStartMs = now
                        lastSpeechMs = now
                        utteranceLen = 0
                        copyPreRollIntoUtterance()
                        appendUtterance(samples, count)
                    }
                } else {
                    consecutiveSpeechFrames = 0
                }
            } else {
                appendUtterance(samples, count)
                if (isSpeechFrame) {
                    lastSpeechMs = now
                }

                val silenceMs = now - lastSpeechMs
                val basePauseMs = uiPrefs.pauseDuration.pauseMs
                val pauseMs = if (uiPrefs.smartPhraseMerge && currentEngine == SttEngine.GROQ) {
                    basePauseMs + 450L
                } else {
                    basePauseMs
                }
                val durationMs = now - utteranceStartMs

                when {
                    durationMs >= MAX_CHUNK_MS || utteranceLen >= MAX_CHUNK_SAMPLES -> {
                        emitted = takeUtterance()
                        // Stay seamlessly in speaking mode for continuous long speech.
                        utteranceStartMs = now
                    }
                    silenceMs >= pauseMs -> {
                        if (durationMs >= MIN_UTTERANCE_MS) {
                            emitted = takeUtterance()
                        } else {
                            utteranceLen = 0
                        }
                        isSpeaking = false
                        consecutiveSpeechFrames = 0
                        preRollFilled = 0
                        preRollWritePos = 0
                    }
                }
            }

            lastActivityCheckMs = now
        }

        emitted?.let(::dispatchUtterance)
    }

    private fun checkIdleTimeoutReached(): Boolean {
        val timeoutMs = uiPrefs.idleTimeout.timeoutMs
        if (timeoutMs <= 0L) return false // Never auto-off
        val idleForMs = synchronized(vadLock) {
            if (isSpeaking) 0L else SystemClock.uptimeMillis() - lastSpeechMs
        }
        return idleForMs >= timeoutMs
    }

    private fun dispatchUtterance(pcm: ShortArray) {
        val engine = currentEngine
        val language = currentLanguage
        mainHandler.post {
            callbacks.onUtteranceReady(pcm, engine, language)
        }
    }

    private fun flushPendingSpeechIfValid(): ShortArray? {
        synchronized(vadLock) {
            if (!isSpeaking || utteranceLen < MIN_FLUSH_SAMPLES) return null
            return takeUtterance()
        }
    }

    private fun resetVadState() {
        synchronized(vadLock) {
            isSpeaking = false
            consecutiveSpeechFrames = 0
            utteranceLen = 0
            preRollWritePos = 0
            preRollFilled = 0
            activeVad.reset()
        }
    }

    private fun appendPreRoll(src: ShortArray, count: Int) {
        for (i in 0 until count) {
            preRollSamples[preRollWritePos] = src[i]
            preRollWritePos = (preRollWritePos + 1) % PRE_ROLL_CAPACITY
            if (preRollFilled < PRE_ROLL_CAPACITY) preRollFilled++
        }
    }

    private fun copyPreRollIntoUtterance() {
        if (preRollFilled <= 0) return
        val start = if (preRollFilled == PRE_ROLL_CAPACITY) preRollWritePos else 0
        for (i in 0 until preRollFilled) {
            if (utteranceLen >= MAX_CHUNK_SAMPLES) break
            utteranceBuf[utteranceLen++] = preRollSamples[(start + i) % PRE_ROLL_CAPACITY]
        }
    }

    private fun appendUtterance(src: ShortArray, count: Int) {
        val copyCount = min(count, MAX_CHUNK_SAMPLES - utteranceLen)
        if (copyCount <= 0) return
        System.arraycopy(src, 0, utteranceBuf, utteranceLen, copyCount)
        utteranceLen += copyCount
    }

    private fun takeUtterance(): ShortArray {
        val out = utteranceBuf.copyOf(utteranceLen)
        utteranceLen = 0
        return out
    }

    companion object {
        private const val SAMPLE_RATE = NoFocusAudioRecorder.SAMPLE_RATE
        private const val PRE_ROLL_CAPACITY = 5_120 // ~320ms @ 16kHz
        private const val MAX_CHUNK_MS = 28_000L
        private const val MAX_CHUNK_SAMPLES = (SAMPLE_RATE * 28) // 28s safety chunk
        private const val MIN_UTTERANCE_MS = 350L
        private const val MIN_FLUSH_SAMPLES = SAMPLE_RATE / 3 // ~333ms
        private const val SPEECH_ONSET_FRAMES = 2 // ~64ms consecutive speech
        private const val LEVEL_POST_INTERVAL_MS = 33L
        private const val MONITOR_INTERVAL_MS = 1_000L
    }
}
