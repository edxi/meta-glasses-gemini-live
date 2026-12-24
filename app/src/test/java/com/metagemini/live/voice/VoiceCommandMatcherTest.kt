package com.metagemini.live.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceCommandMatcherTest {

    @Test
    fun `matches built-in start live capture phrases case-insensitively with punctuation`() {
        assertEquals(
            VoiceTriggerAction.START_LIVE_CAPTURE,
            VoiceCommandMatcher.match(listOf("Hey, Gemini! Can you see this?")),
        )
        assertEquals(
            VoiceTriggerAction.START_LIVE_CAPTURE,
            VoiceCommandMatcher.match(listOf("Please start live capture now")),
        )
        assertEquals(
            VoiceTriggerAction.START_LIVE_CAPTURE,
            VoiceCommandMatcher.match(listOf("Go live")),
        )
    }

    @Test
    fun `matches custom wake phrase when configured`() {
        assertEquals(
            VoiceTriggerAction.START_LIVE_CAPTURE,
            VoiceCommandMatcher.match(
                hypotheses = listOf("Hey Jarvis, what is on my desk"),
                customWakePhrase = "Hey Jarvis",
            ),
        )
    }

    @Test
    fun `matches high-res photo and stop phrases`() {
        assertEquals(
            VoiceTriggerAction.CAPTURE_HIGH_RES_PHOTO,
            VoiceCommandMatcher.match(listOf("Take a photo of that label")),
        )
        assertEquals(
            VoiceTriggerAction.STOP_LIVE_CAPTURE,
            VoiceCommandMatcher.match(listOf("Okay stop live capture")),
        )
        assertEquals(
            VoiceTriggerAction.START_VIDEO_RECORDING,
            VoiceCommandMatcher.match(listOf("Please start recording now")),
        )
        assertEquals(
            VoiceTriggerAction.STOP_VIDEO_RECORDING,
            VoiceCommandMatcher.match(listOf("Stop recording")),
        )
    }

    @Test
    fun `ignores unrelated speech and partial word collisions`() {
        assertNull(VoiceCommandMatcher.match(listOf("I am going to live downtown")))
        assertNull(VoiceCommandMatcher.match(listOf("Just having a normal conversation")))
        assertNull(VoiceCommandMatcher.match(emptyList()))
    }
}
