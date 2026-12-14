package com.metagemini.live.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

data class HandsFreeTriggerState(
    val isEnabled: Boolean = false,
    val isListening: Boolean = false,
    val isAvailable: Boolean = true,
    val lastHeardText: String = "",
    val lastError: String? = null,
)

/**
 * Hands-free wake-phrase listener powered by Android's [SpeechRecognizer].
 * Runs while the app is in standby (idle) so the user can say "Hey Gemini" or
 * "Start live capture" through their Bluetooth glasses microphone without touching the phone.
 *
 * Automatically stops and releases the microphone before [VoiceAudioEngine] begins full-duplex
 * Gemini Live streaming so there is never an audio-capture conflict.
 */
class HandsFreeVoiceTrigger(
    private val context: Context,
    private val onCommandMatched: (VoiceTriggerAction) -> Unit,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(
        HandsFreeTriggerState(
            isAvailable = SpeechRecognizer.isRecognitionAvailable(appContext),
        ),
    )
    val state: StateFlow<HandsFreeTriggerState> = _state.asStateFlow()

    @Volatile
    var customWakePhrase: String = ""

    private var recognizer: SpeechRecognizer? = null
    private var desiredActive = false
    private var restartScheduled = false
    private var cooldownUntilMs = 0L

    private val restartRunnable = Runnable {
        restartScheduled = false
        if (desiredActive) {
            beginListeningOnMain()
        }
    }

    fun startStandbyListening() {
        mainHandler.post {
            if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
                _state.value = _state.value.copy(
                    isEnabled = false,
                    isListening = false,
                    isAvailable = false,
                    lastError = "Speech recognition service is not available on this device.",
                )
                return@post
            }
            desiredActive = true
            _state.value = _state.value.copy(isEnabled = true, lastError = null)
            beginListeningOnMain()
        }
    }

    fun stopStandbyListening() {
        mainHandler.post {
            desiredActive = false
            restartScheduled = false
            mainHandler.removeCallbacks(restartRunnable)
            teardownRecognizerOnMain()
            _state.value = _state.value.copy(
                isEnabled = false,
                isListening = false,
            )
        }
    }

    /**
     * Temporarily suspends recognition while Gemini Live owns the microphone,
     * keeping [HandsFreeTriggerState.isEnabled] so standby can auto-resume afterward.
     */
    fun pauseForActiveSession() {
        mainHandler.post {
            desiredActive = false
            restartScheduled = false
            mainHandler.removeCallbacks(restartRunnable)
            teardownRecognizerOnMain()
            _state.value = _state.value.copy(isListening = false)
        }
    }

    fun resumeAfterSessionIfEnabled() {
        mainHandler.post {
            if (_state.value.isEnabled) {
                desiredActive = true
                scheduleRestartOnMain(600L)
            }
        }
    }

    private fun beginListeningOnMain() {
        if (!desiredActive) return
        teardownRecognizerOnMain()

        val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
        sr.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _state.value = _state.value.copy(isListening = true, lastError = null)
                }

                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() {
                    _state.value = _state.value.copy(isListening = false)
                }

                override fun onError(error: Int) {
                    _state.value = _state.value.copy(isListening = false)
                    val fatal = error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ||
                        error == SpeechRecognizer.ERROR_CLIENT
                    if (fatal) {
                        desiredActive = false
                        _state.value = _state.value.copy(
                            isEnabled = false,
                            lastError = "Voice standby stopped (error $error).",
                        )
                        teardownRecognizerOnMain()
                    } else if (desiredActive) {
                        val delay = if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) 900L else 350L
                        scheduleRestartOnMain(delay)
                    }
                }

                override fun onResults(results: Bundle?) {
                    handleHypotheses(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
                    if (desiredActive) {
                        scheduleRestartOnMain(300L)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    handleHypotheses(
                        partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION),
                    )
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )

        recognizer = sr

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
        }

        runCatching { sr.startListening(intent) }
            .onFailure { err ->
                Log.w(TAG, "SpeechRecognizer.startListening failed: ${err.message}")
                scheduleRestartOnMain(1000L)
            }
    }

    private fun handleHypotheses(hypotheses: List<String>?) {
        if (hypotheses.isNullOrEmpty()) return
        val topText = hypotheses.firstOrNull().orEmpty()
        if (topText.isNotBlank()) {
            _state.value = _state.value.copy(lastHeardText = topText)
        }

        val now = System.currentTimeMillis()
        if (now < cooldownUntilMs) return

        val action = VoiceCommandMatcher.match(hypotheses, customWakePhrase) ?: return
        cooldownUntilMs = now + 2500L
        Log.i(TAG, "Matched voice trigger: $action from '$topText'")

        // Release mic immediately before notifying ViewModel to start full-duplex audio
        if (action == VoiceTriggerAction.START_LIVE_CAPTURE) {
            pauseForActiveSession()
        }
        playConfirmationChime()
        onCommandMatched(action)
    }

    private fun scheduleRestartOnMain(delayMs: Long) {
        if (!desiredActive || restartScheduled) return
        restartScheduled = true
        mainHandler.postDelayed(restartRunnable, delayMs)
    }

    private fun teardownRecognizerOnMain() {
        val current = recognizer
        recognizer = null
        if (current != null) {
            runCatching { current.cancel() }
            runCatching { current.destroy() }
        }
    }

    private fun playConfirmationChime() {
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 130)
            mainHandler.postDelayed({ runCatching { tone.release() } }, 250L)
        }
    }

    fun release() {
        stopStandbyListening()
    }

    companion object {
        private const val TAG = "HandsFreeVoiceTrigger"
    }
}
