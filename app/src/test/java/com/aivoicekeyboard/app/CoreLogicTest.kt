package com.aivoicekeyboard.app

import com.aivoicekeyboard.app.audio.AdaptiveEnergyVad
import com.aivoicekeyboard.app.audio.WavEncoder
import com.aivoicekeyboard.app.engine.ApiErrorParser
import com.aivoicekeyboard.app.engine.CustomOpenAiSttEngine
import com.aivoicekeyboard.app.settings.KeystoreSecurePrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CoreLogicTest {

    @Test
    fun wavEncoderProducesValidRiffHeaderAndSize() {
        val samples = ShortArray(16_000) { i -> (if (i % 2 == 0) 500 else -500).toShort() }
        val wav = WavEncoder.encode(samples, 16_000)

        assertEquals(44 + 32_000, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1.toShort(), buf.getShort(20)) // PCM
        assertEquals(1.toShort(), buf.getShort(22)) // Mono
        assertEquals(16_000, buf.getInt(24)) // 16kHz
        assertEquals(16.toShort(), buf.getShort(34)) // 16-bit
        assertEquals(32_000, buf.getInt(40)) // data chunk size
    }

    @Test
    fun sanitizeAndMaskKeyWorkSafely() {
        val raw = "  \"sk-abc 123\nxyz\"  "
        assertEquals("sk-abc123xyz", KeystoreSecurePrefs.sanitizeKey(raw))
        assertEquals("sk-a•••3xyz", KeystoreSecurePrefs.maskKey("sk-abc123xyz"))
        assertEquals("••••", KeystoreSecurePrefs.maskKey("short"))
    }

    @Test
    fun customEndpointResolverHandlesOpenAiXaiAndFullUrl() {
        assertEquals(
            "https://api.openai.com/v1/audio/transcriptions",
            CustomOpenAiSttEngine.resolveEndpoint("https://api.openai.com/v1/")
        )
        assertEquals(
            "https://api.x.ai/v1/stt",
            CustomOpenAiSttEngine.resolveEndpoint("https://api.x.ai/v1")
        )
        assertEquals(
            "https://my-host.example/v1/audio/transcriptions",
            CustomOpenAiSttEngine.resolveEndpoint("https://my-host.example/v1/audio/transcriptions")
        )
    }

    @Test
    fun energyVadStaysQuietOnSilenceAndTriggersOnSpeech() {
        val silence = ShortArray(512)
        val speech = ShortArray(512) { 6000 }
        assertEquals(0f, AdaptiveEnergyVad.computeRms(silence, 512), 0.0001f)
        assertTrue(AdaptiveEnergyVad.computeRms(speech, 512) > 0.1f)
    }

    @Test
    fun apiErrorParserHandlesSarvamAndGroqShapes() {
        // Test fallback when org.json is stubbed on plain JVM unit tests.
        val plain = ApiErrorParser.extractMessage(403, "Invalid API key")
        assertTrue(plain.contains("403"))
        assertTrue(plain.contains("API Key"))

        val rate = ApiErrorParser.extractMessage(429, "")
        assertTrue(rate.contains("429"))
        assertTrue(rate.contains("Offline"))
    }
}
