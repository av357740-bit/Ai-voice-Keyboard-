package com.aivoicekeyboard.app.settings

enum class SttEngine(val id: String, val label: String) {
    OFFLINE("offline", "Offline"),
    GROQ("groq", "Groq"),
    SARVAM("sarvam", "Sarvam");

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

enum class MicUiState {
    IDLE,
    LISTENING,
    PROCESSING,
    PAUSED,
    OFFLINE_READY,
    ERROR
}
