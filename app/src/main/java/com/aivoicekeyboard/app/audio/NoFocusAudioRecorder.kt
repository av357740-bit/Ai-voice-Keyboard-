package com.aivoicekeyboard.app.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Direct AudioRecord capture pipeline that NEVER calls requestAudioFocus()
 * and NEVER uses Android SpeechRecognizer — so background videos/music keep playing!
 *
 * Also handles:
 * - VOICE_RECOGNITION source with MIC fallback
 * - Headset / Bluetooth input device disconnect recovery (no crash)
 * - Safe partial WakeLock with bounded timeout
 */
class NoFocusAudioRecorder(
    private val context: Context,
    private val onFrame: (samples: ShortArray, count: Int, rms: Float) -> Unit,
    private val onError: (String) -> Unit
) {

    private val running = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)

    @Volatile
    private var audioRecord: AudioRecord? = null
    private var workerThread: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val audioManager =
        context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            if (!running.get()) return
            val hadInput = removedDevices.any { it.isSource }
            if (hadInput) {
                // Smoothly re-open AudioRecord on the phone's remaining mic after BT/headset drop.
                restartRequested.set(true)
            }
        }
    }

    fun isRunning(): Boolean = running.get()

    fun start(): Boolean {
        if (running.get()) return true

        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) {
            onError("Mic permission missing")
            return false
        }

        running.set(true)
        restartRequested.set(false)
        acquireWakeLock()
        try {
            audioManager?.registerAudioDeviceCallback(deviceCallback, mainHandler)
        } catch (_: Throwable) {
            // Non-fatal: continue recording even if callback registration is unsupported.
        }

        workerThread = Thread(::captureLoop, "AiVoice-AudioRecord").apply {
            priority = Thread.MAX_PRIORITY - 1
            start()
        }
        return true
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        restartRequested.set(false)
        try {
            audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        } catch (_: Throwable) {
        }
        workerThread?.interrupt()
        try {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
        } catch (_: Throwable) {
        }
        try {
            workerThread?.join(600L)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        workerThread = null
        safeReleaseRecorder()
        releaseWakeLock()
    }

    private fun captureLoop() {
        val frameBuffer = ShortArray(FRAME_SAMPLES)
        var recorder = createRecorder()
        if (recorder == null) {
            running.set(false)
            releaseWakeLock()
            onError("Unable to open microphone")
            return
        }
        audioRecord = recorder

        try {
            recorder.startRecording()
        } catch (t: Throwable) {
            safeReleaseRecorder()
            running.set(false)
            releaseWakeLock()
            onError("Mic start failed: ${t.message ?: "unknown"}")
            return
        }

        var consecutiveReadErrors = 0
        while (running.get() && !Thread.currentThread().isInterrupted) {
            if (restartRequested.getAndSet(false)) {
                safeReleaseRecorder()
                recorder = createRecorder()
                if (recorder == null) {
                    running.set(false)
                    onError("Mic disconnected")
                    break
                }
                audioRecord = recorder
                try {
                    recorder.startRecording()
                } catch (_: Throwable) {
                    running.set(false)
                    onError("Mic restart failed")
                    break
                }
            }

            val activeRec = recorder ?: break
            val read = try {
                activeRec.read(frameBuffer, 0, frameBuffer.size, AudioRecord.READ_BLOCKING)
            } catch (_: Throwable) {
                AudioRecord.ERROR_INVALID_OPERATION
            }

            if (read > 0) {
                consecutiveReadErrors = 0
                val rms = AdaptiveEnergyVad.computeRms(frameBuffer, read)
                onFrame(frameBuffer, read, rms)
            } else if (read < 0) {
                consecutiveReadErrors++
                if (consecutiveReadErrors >= MAX_CONSECUTIVE_ERRORS) {
                    restartRequested.set(true)
                    consecutiveReadErrors = 0
                    try {
                        Thread.sleep(150L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }

        safeReleaseRecorder()
        releaseWakeLock()
    }

    @SuppressLint("MissingPermission")
    private fun createRecorder(): AudioRecord? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val bufferSize = max(minBuf * 2, FRAME_SAMPLES * 4 * 2)

        // Prefer VOICE_RECOGNITION first (clean voice + minimal impact on video playback),
        // then fall back to MIC if a device ROM rejects VOICE_RECOGNITION.
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC
        )

        for (source in sources) {
            try {
                val candidate = AudioRecord(
                    source,
                    SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize
                )
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    return candidate
                }
                candidate.release()
            } catch (_: Throwable) {
                // Try next source
            }
        }
        return null
    }

    private fun safeReleaseRecorder() {
        val rec = audioRecord ?: return
        audioRecord = null
        try {
            if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                rec.stop()
            }
        } catch (_: Throwable) {
        }
        try {
            rec.release()
        } catch (_: Throwable) {
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "AiVoiceKeyboard:ContinuousMic"
        ).apply {
            setReferenceCounted(false)
            // Bounded safety timeout (35 minutes); refreshed safely on each start.
            acquire(MAX_WAKELOCK_MS)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Throwable) {
        }
        wakeLock = null
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 512 // 32ms frame @ 16kHz
        private const val MAX_CONSECUTIVE_ERRORS = 12
        private const val MAX_WAKELOCK_MS = 35L * 60L * 1000L
    }
}
