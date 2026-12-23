package com.aivoicekeyboard.app.audio

import com.aivoicekeyboard.app.settings.NoiseGateLevel
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Pluggable voice-activity detector interface.
 * Uses [AdaptiveEnergyVad] immediately with zero dependencies; Step 4 can plug in
 * Silero VAD (`silero_vad.int8.onnx` via sherpa-onnx) behind the same interface.
 */
interface SpeechActivityDetector {
    /** Returns true if the current frame contains speech. */
    fun isSpeech(frame: ShortArray, sampleCount: Int, normalizedRms: Float): Boolean
    fun reset()
}

/**
 * Adaptive RMS energy VAD with noise-floor tracking and user-configurable Noise Gate.
 * Works completely offline, zero native crash risk, and filters quiet background hum.
 */
class AdaptiveEnergyVad(
    private var noiseGate: NoiseGateLevel = NoiseGateLevel.MEDIUM
) : SpeechActivityDetector {

    private var ambientFloor = 0.008f
    private var initialized = false

    fun updateNoiseGate(level: NoiseGateLevel) {
        noiseGate = level
    }

    override fun isSpeech(frame: ShortArray, sampleCount: Int, normalizedRms: Float): Boolean {
        if (!initialized) {
            ambientFloor = normalizedRms.coerceIn(0.004f, 0.04f)
            initialized = true
        }

        val threshold = max(
            noiseGate.rmsThreshold,
            ambientFloor + noiseGate.minDeltaAboveNoise
        )
        val speech = normalizedRms >= threshold

        // Slowly adapt noise floor only during non-speech frames so loud speech doesn't raise it.
        if (!speech) {
            val alpha = if (normalizedRms < ambientFloor) 0.15f else 0.02f
            ambientFloor = (ambientFloor * (1f - alpha)) + (normalizedRms * alpha)
            ambientFloor = ambientFloor.coerceIn(0.003f, 0.06f)
        }

        return speech
    }

    override fun reset() {
        ambientFloor = 0.008f
        initialized = false
    }

    companion object {
        /** Computes normalized RMS amplitude in [0f..1f] for 16-bit PCM samples. */
        fun computeRms(frame: ShortArray, sampleCount: Int): Float {
            if (sampleCount <= 0) return 0f
            var sumSq = 0.0
            for (i in 0 until sampleCount) {
                val norm = frame[i] / 32768.0
                sumSq += norm * norm
            }
            return sqrt(sumSq / sampleCount).toFloat().coerceIn(0f, 1f)
        }
    }
}
