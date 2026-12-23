package com.aivoicekeyboard.app.audio

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Encodes 16kHz mono 16-bit PCM samples into standard RIFF WAV bytes
 * for upload to Groq Whisper and Sarvam AI STT APIs (Step 4).
 */
object WavEncoder {

    const val DEFAULT_SAMPLE_RATE = 16_000
    private const val CHANNELS = 1
    private const val BITS_PER_SAMPLE = 16

    fun encode(samples: ShortArray, sampleRate: Int = DEFAULT_SAMPLE_RATE): ByteArray {
        val pcmBytes = samples.size * 2
        val byteRate = sampleRate * CHANNELS * (BITS_PER_SAMPLE / 8)
        val blockAlign = CHANNELS * (BITS_PER_SAMPLE / 8)

        val out = ByteArrayOutputStream(44 + pcmBytes)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(36 + pcmBytes)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16) // PCM chunk size
            putShort(1) // Audio format = PCM
            putShort(CHANNELS.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(BITS_PER_SAMPLE.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(pcmBytes)
        }
        out.write(header.array())

        val dataBuf = ByteBuffer.allocate(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in samples) {
            dataBuf.putShort(sample)
        }
        out.write(dataBuf.array())
        return out.toByteArray()
    }
}
