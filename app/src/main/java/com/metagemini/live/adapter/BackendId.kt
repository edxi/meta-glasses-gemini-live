package com.metagemini.live.adapter

/**
 * Stable identifiers for registered AI backends. Wire values are persisted in settings
 * and credential storage; do not rename without a migration.
 */
enum class BackendId(val wireValue: String) {
    GEMINI_LIVE("gemini_live"),
    GROK_BOT("grok_bot"),
    OPENAI_REALTIME("openai_realtime"),
    QWEN_DOUBAO("qwen_doubao"),
    ;

    companion object {
        fun fromWireValue(value: String?): BackendId {
            return entries.firstOrNull { it.wireValue == value } ?: GEMINI_LIVE
        }
    }
}
