package com.metagemini.live.voice

import android.content.Intent
import android.util.Log
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.voiceinvocations.VoiceInvocationsStream
import com.meta.wearable.dat.core.voiceinvocations.isVoiceInvocationsIntent
import com.meta.wearable.dat.core.voiceinvocations.startVoiceInvocationsStream
import com.meta.wearable.dat.core.voiceinvocations.types.SessionState
import com.meta.wearable.dat.core.voiceinvocations.types.actions.LaunchApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class VoiceInvocationStatus(
    val sessionState: SessionState = SessionState.STOPPED,
    val lastError: String? = null,
    val invocationCount: Int = 0,
    val launchedByVoiceIntent: Boolean = false,
)

/**
 * Application-scoped bridge for Meta Wearables Voice Invocations ("Hey Meta" launch).
 */
object VoiceInvocationCoordinator {

    private const val TAG = "VoiceInvocationCoord"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(VoiceInvocationStatus())
    val status: StateFlow<VoiceInvocationStatus> = _status.asStateFlow()

    @Volatile
    private var activeStream: VoiceInvocationsStream? = null
    private val observerJobs = mutableListOf<Job>()

    @Volatile
    var onLaunchAppRequested: (suspend () -> Result<String>)? = null

    @Volatile
    private var pendingIntentLaunch: Boolean = false

    fun ensureStreamStarted() {
        synchronized(this) {
            if (activeStream != null) return
            val created = runCatching {
                Wearables.startVoiceInvocationsStream(AutoDeviceSelector())
            }.onFailure { err ->
                Log.w(TAG, "VoiceInvocationsStream unavailable: ${err.message}")
                _status.value = _status.value.copy(
                    sessionState = SessionState.STOPPED,
                    lastError = err.message,
                )
            }.getOrNull() ?: return

            activeStream = created
            attachCollectors(created)
            Log.i(TAG, "Meta VoiceInvocationsStream opened")
        }
    }

    fun handleActivityIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val matched = runCatching { isVoiceInvocationsIntent(intent) }.getOrDefault(false)
        if (matched) {
            Log.i(TAG, "Received glasses voice launch intent")
            pendingIntentLaunch = true
            _status.value = _status.value.copy(launchedByVoiceIntent = true)
            ensureStreamStarted()
        }
        return matched
    }

    fun consumePendingVoiceIntentLaunch(): Boolean {
        val flag = pendingIntentLaunch
        pendingIntentLaunch = false
        return flag
    }

    private fun attachCollectors(stream: VoiceInvocationsStream) {
        observerJobs.forEach { it.cancel() }
        observerJobs.clear()

        observerJobs += scope.launch {
            stream.state.collect { state ->
                Log.i(TAG, "VoiceInvocations state: $state")
                _status.value = _status.value.copy(sessionState = state)
            }
        }

        observerJobs += scope.launch {
            stream.errors.collect { err ->
                Log.w(TAG, "VoiceInvocations error: ${err.description}")
                _status.value = _status.value.copy(lastError = err.description)
            }
        }

        observerJobs += scope.launch {
            stream.invocations.collect { action ->
                if (action is LaunchApp) {
                    processLaunchAction(action)
                }
            }
        }
    }

    private suspend fun processLaunchAction(action: LaunchApp) {
        val replied = AtomicBoolean(false)
        _status.value = _status.value.copy(
            invocationCount = _status.value.invocationCount + 1,
            lastError = null,
        )

        val callback = onLaunchAppRequested
        val result = if (callback != null) {
            runCatching { callback() }.getOrElse { Result.failure(it) }
        } else {
            Result.failure(IllegalStateException("App is still initializing."))
        }

        if (replied.compareAndSet(false, true)) {
            result.fold(
                onSuccess = { spokenReply ->
                    runCatching { action.responseHandle.sendSuccess(spokenReply) }
                        .onFailure { Log.w(TAG, "sendSuccess failed", it) }
                },
                onFailure = { err ->
                    runCatching {
                        action.responseHandle.sendFailure(err.message ?: "Unable to start live capture")
                    }.onFailure { Log.w(TAG, "sendFailure failed", it) }
                },
            )
        }
    }

    fun close() {
        synchronized(this) {
            observerJobs.forEach { it.cancel() }
            observerJobs.clear()
            runCatching { activeStream?.close() }
            activeStream = null
            _status.value = _status.value.copy(sessionState = SessionState.STOPPED)
        }
    }
}
