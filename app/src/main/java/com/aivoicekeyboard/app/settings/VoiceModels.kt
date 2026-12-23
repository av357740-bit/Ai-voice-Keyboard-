package com.aivoicekeyboard.app.settings

enum class SttEngine(val id: String, val label: String) {
    OFFLINE("offline", "Offline"),
    GROQ("groq", "Groq"),
    SARVAM("sarvam", "Sarvam"),
    CUSTOM("custom", "Custom AI");

    companion object {
        fun fromId(id: String?): SttEngine =
            entries.firstOrNull { it.id == id } ?: OFFLINE
    }
}

enum class VoiceLanguage(
    val id: String,
    val label: String,
    val langCode: String
) {
    HINDI("hindi", "हिंदी", "hi"),
    ENGLISH("english", "English", "en"),
    HINGLISH("hinglish", "Hinglish", "hi-IN");

    companion object {
        fun fromId(id: String?): VoiceLanguage =
            entries.firstOrNull { it.id == id } ?: HINGLISH
    }
}

enum class IdleTimeoutOption(
    val id: String,
    val label: String,
    val timeoutMs: Long
) {
    FIVE_MIN("5m", "5m", 5L * 60L * 1000L),
    TEN_MIN("10m", "10m", 10L * 60L * 1000L),
    TWENTY_MIN("20m", "20m", 20L * 60L * 1000L),
    NEVER("never", "Never", 0L);

    companion object {
        fun fromId(id: String?): IdleTimeoutOption =
            entries.firstOrNull { it.id == id } ?: TEN_MIN
    }
}

enum class NoiseGateLevel(
    val id: String,
    val label: String,
    val rmsThreshold: Float,
    val minDeltaAboveNoise: Float
) {
    LOW("low", "Low", 0.014f, 0.010f),
    MEDIUM("medium", "Med", 0.026f, 0.018f),
    HIGH("high", "High", 0.048f, 0.032f);

    companion object {
        fun fromId(id: String?): NoiseGateLevel =
            entries.firstOrNull { it.id == id } ?: MEDIUM
    }
}

enum class PauseDurationOption(
    val id: String,
    val label: String,
    val pauseMs: Long
) {
    FAST("fast", "Fast", 900L),
    BALANCED("balanced", "Normal", 1350L),
    PATIENT("patient", "Slow", 1800L);

    companion object {
        fun fromId(id: String?): PauseDurationOption =
            entries.firstOrNull { it.id == id } ?: BALANCED
    }
}

enum class MicUiState {
    IDLE,
    LISTENING,
    PROCESSING,
    PAUSED,
    OFFLINE_READY,
    ERROR
}
