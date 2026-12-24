package com.metagemini.live.voice

enum class VoiceTriggerAction {
    START_LIVE_CAPTURE,
    CAPTURE_HIGH_RES_PHOTO,
    START_VIDEO_RECORDING,
    STOP_VIDEO_RECORDING,
    STOP_LIVE_CAPTURE,
}

/**
 * Pure JVM-testable matcher for hands-free voice commands spoken through the glasses
 * microphone while in standby mode.
 */
object VoiceCommandMatcher {

    val DEFAULT_START_PHRASES = listOf(
        "hey gemini",
        "start live capture",
        "start live",
        "go live",
        "start capture",
        "start gemini",
        "look at this",
        "gemini live",
    )

    val DEFAULT_CAPTURE_PHOTO_PHRASES = listOf(
        "take a photo",
        "take photo",
        "capture photo",
        "take a picture",
        "take snapshot",
        "closer look",
    )

    val DEFAULT_START_RECORDING_PHRASES = listOf(
        "start recording",
        "start video recording",
        "record video",
        "start filming",
    )

    val DEFAULT_STOP_RECORDING_PHRASES = listOf(
        "stop recording",
        "stop video recording",
        "stop filming",
    )

    val DEFAULT_STOP_PHRASES = listOf(
        "stop live capture",
        "stop live",
        "end live",
        "stop capture",
        "stop gemini",
    )

    fun normalize(raw: String): String {
        return raw
            .lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Evaluates a list of speech recognition hypotheses (partial or final) against
     * built-in phrases plus an optional user-configured [customWakePhrase].
     */
    fun match(
        hypotheses: List<String>,
        customWakePhrase: String = "",
    ): VoiceTriggerAction? {
        val normalizedCustom = normalize(customWakePhrase)
        val startPhrases = if (normalizedCustom.isNotEmpty()) {
            listOf(normalizedCustom) + DEFAULT_START_PHRASES
        } else {
            DEFAULT_START_PHRASES
        }

        for (raw in hypotheses) {
            val text = normalize(raw)
            if (text.isEmpty()) continue

            if (DEFAULT_STOP_PHRASES.any { phrase -> containsWholePhrase(text, phrase) }) {
                return VoiceTriggerAction.STOP_LIVE_CAPTURE
            }
            if (DEFAULT_STOP_RECORDING_PHRASES.any { phrase -> containsWholePhrase(text, phrase) }) {
                return VoiceTriggerAction.STOP_VIDEO_RECORDING
            }
            if (startPhrases.any { phrase -> containsWholePhrase(text, phrase) }) {
                return VoiceTriggerAction.START_LIVE_CAPTURE
            }
            if (DEFAULT_START_RECORDING_PHRASES.any { phrase -> containsWholePhrase(text, phrase) }) {
                return VoiceTriggerAction.START_VIDEO_RECORDING
            }
            if (DEFAULT_CAPTURE_PHOTO_PHRASES.any { phrase -> containsWholePhrase(text, phrase) }) {
                return VoiceTriggerAction.CAPTURE_HIGH_RES_PHOTO
            }
        }
        return null
    }

    private fun containsWholePhrase(normalizedText: String, phrase: String): Boolean {
        if (normalizedText == phrase) return true
        val idx = normalizedText.indexOf(phrase)
        if (idx < 0) return false
        val beforeOk = idx == 0 || normalizedText[idx - 1] == ' '
        val endIdx = idx + phrase.length
        val afterOk = endIdx == normalizedText.length || normalizedText[endIdx] == ' '
        return beforeOk && afterOk
    }
}
