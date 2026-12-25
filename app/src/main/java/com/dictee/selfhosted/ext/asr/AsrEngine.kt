package com.dictee.selfhosted.ext.asr

enum class AsrEngineType(val id: String) {
    TINYASR("tinyasr"),
    PARAKEET("parakeet");

    companion object {
        fun fromId(id: String?): AsrEngineType {
            if (id.isNullOrBlank()) return TINYASR
            return values().firstOrNull { it.id.equals(id, ignoreCase = true) } ?: TINYASR
        }
    }
}

interface SpeechRecognizerEngine {
    val engineType: AsrEngineType
    fun isReady(): Boolean
    fun transcribe(audioData: ShortArray): String?
    fun release()
}
