package com.metagemini.live.gemini

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class GeminiConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONFIGURING,
    READY,
    RECONNECTING,
    ERROR,
}

data class GeminiStreamStats(
    val audioChunksSent: Long = 0,
    val videoFramesSent: Long = 0,
    val audioChunksReceived: Long = 0,
)

class GeminiLiveClient(
    private val onAudioOutputPcm24k: (ByteArray) -> Unit,
    private val onInterrupted: () -> Unit,
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Required for persistent WebSockets
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val reconnectExecutor: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "GeminiReconnect").apply { isDaemon = true }
        }

    private val _connectionState = MutableStateFlow(GeminiConnectionState.DISCONNECTED)
    val connectionState: StateFlow<GeminiConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _events = MutableSharedFlow<GeminiServerEvent>(extraBufferCapacity = 128)
    val events: SharedFlow<GeminiServerEvent> = _events.asSharedFlow()

    private val _stats = MutableStateFlow(GeminiStreamStats())
    val stats: StateFlow<GeminiStreamStats> = _stats.asStateFlow()

    @Volatile
    private var webSocket: WebSocket? = null

    @Volatile
    private var activeConfig: GeminiLiveConfig? = null

    @Volatile
    private var pendingReconnect: ScheduledFuture<*>? = null

    private val setupComplete = AtomicBoolean(false)
    private val isClosingIntentionally = AtomicBoolean(false)
    private val reconnectAttempt = AtomicInteger(0)
    private val audioSentCount = AtomicLong(0)
    private val videoSentCount = AtomicLong(0)
    private val audioRecvCount = AtomicLong(0)

    val isReady: Boolean
        get() = setupComplete.get() && _connectionState.value == GeminiConnectionState.READY

    fun connect(config: GeminiLiveConfig) {
        val trimmedKey = config.apiKey.trim()
        if (trimmedKey.isEmpty()) {
            _lastError.value = "Enter a Gemini API key in Settings before starting."
            _connectionState.value = GeminiConnectionState.ERROR
            return
        }

        disconnect()
        activeConfig = config
        isClosingIntentionally.set(false)
        reconnectAttempt.set(0)
        setupComplete.set(false)
        audioSentCount.set(0)
        videoSentCount.set(0)
        audioRecvCount.set(0)
        _stats.value = GeminiStreamStats()
        _lastError.value = null

        openWebSocket(config)
    }

    private fun openWebSocket(config: GeminiLiveConfig) {
        if (isClosingIntentionally.get()) return
        val trimmedKey = config.apiKey.trim()
        if (trimmedKey.isEmpty()) return

        cancelPendingReconnect()
        setupComplete.set(false)
        _connectionState.value = if (reconnectAttempt.get() > 0) {
            GeminiConnectionState.RECONNECTING
        } else {
            GeminiConnectionState.CONNECTING
        }

        val url = GeminiLiveProtocol.buildWebSocketUrl(trimmedKey)
        val request = Request.Builder().url(url).build()

        webSocket = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(ws: WebSocket, response: Response) {
                    if (ws !== webSocket) return
                    Log.i(TAG, "WebSocket opened; sending setup for ${config.normalizedModelResource}")
                    _connectionState.value = GeminiConnectionState.CONFIGURING
                    val setupPayload = GeminiLiveProtocol.buildSetupMessage(config)
                    ws.send(setupPayload)
                }

                override fun onMessage(ws: WebSocket, text: String) {
                    if (ws !== webSocket) return
                    handleIncomingJson(text)
                }

                override fun onMessage(ws: WebSocket, bytes: ByteString) {
                    if (ws !== webSocket) return
                    handleIncomingJson(bytes.string(StandardCharsets.UTF_8))
                }

                override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                    if (ws !== webSocket) return
                    Log.i(TAG, "WebSocket closing: code=$code reason=$reason")
                    ws.close(1000, null)
                }

                override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                    if (ws !== webSocket) return
                    Log.i(TAG, "WebSocket closed: code=$code reason=$reason")
                    setupComplete.set(false)
                    webSocket = null
                    if (!isClosingIntentionally.get() && code != 1000) {
                        scheduleReconnectOrFail(
                            "Gemini session closed ($code): ${reason.ifBlank { "connection ended" }}",
                        )
                    } else {
                        _connectionState.value = GeminiConnectionState.DISCONNECTED
                    }
                }

                override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                    if (ws !== webSocket) return
                    setupComplete.set(false)
                    webSocket = null
                    if (isClosingIntentionally.get()) {
                        _connectionState.value = GeminiConnectionState.DISCONNECTED
                        return
                    }
                    val httpCode = response?.code
                    val detail = buildString {
                        if (httpCode != null) append("HTTP $httpCode: ")
                        append(t.message ?: t.javaClass.simpleName)
                    }
                    Log.e(TAG, "WebSocket failure: $detail", t)
                    val isNonRetryableClientError = httpCode != null &&
                        httpCode in 400..499 &&
                        httpCode != 408 &&
                        httpCode != 429
                    if (isNonRetryableClientError) {
                        _lastError.value = "Gemini connection failed: $detail"
                        _connectionState.value = GeminiConnectionState.ERROR
                    } else {
                        scheduleReconnectOrFail("Gemini connection failed: $detail")
                    }
                }
            },
        )
    }

    private fun scheduleReconnectOrFail(errorMessage: String) {
        val config = activeConfig
        if (isClosingIntentionally.get() || config == null) {
            _connectionState.value = GeminiConnectionState.DISCONNECTED
            return
        }

        val attempt = reconnectAttempt.incrementAndGet()
        if (attempt > MAX_RECONNECT_ATTEMPTS) {
            Log.e(TAG, "Exhausted $MAX_RECONNECT_ATTEMPTS reconnect attempts: $errorMessage")
            _lastError.value = errorMessage
            _connectionState.value = GeminiConnectionState.ERROR
            return
        }

        val delayMs = 1000L shl (attempt - 1).coerceAtMost(4)
        Log.w(TAG, "Scheduling Gemini reconnect attempt $attempt/$MAX_RECONNECT_ATTEMPTS in ${delayMs}ms ($errorMessage)")
        _lastError.value = "Reconnecting ($attempt/$MAX_RECONNECT_ATTEMPTS)..."
        _connectionState.value = GeminiConnectionState.RECONNECTING

        cancelPendingReconnect()
        if (!reconnectExecutor.isShutdown) {
            pendingReconnect = reconnectExecutor.schedule(
                {
                    if (!isClosingIntentionally.get() && activeConfig === config) {
                        openWebSocket(config)
                    }
                },
                delayMs,
                TimeUnit.MILLISECONDS,
            )
        }
    }

    private fun cancelPendingReconnect() {
        val pending = pendingReconnect
        pendingReconnect = null
        pending?.cancel(false)
    }

    private fun handleIncomingJson(rawJson: String) {
        val parsedEvents = runCatching { GeminiLiveProtocol.parseServerMessage(rawJson) }
            .onFailure { Log.w(TAG, "Failed to parse Gemini server message", it) }
            .getOrDefault(emptyList())

        for (event in parsedEvents) {
            when (event) {
                is GeminiServerEvent.SetupComplete -> {
                    setupComplete.set(true)
                    reconnectAttempt.set(0)
                    _lastError.value = null
                    _connectionState.value = GeminiConnectionState.READY
                    Log.i(TAG, "Gemini Live setup complete; ready for real-time audio & video")
                }

                is GeminiServerEvent.AudioOutput -> {
                    val pcmBytes = runCatching {
                        Base64.decode(event.pcm24kBase64, Base64.DEFAULT)
                    }.getOrNull()
                    if (pcmBytes != null && pcmBytes.isNotEmpty()) {
                        onAudioOutputPcm24k(pcmBytes)
                        audioRecvCount.incrementAndGet()
                        publishStats()
                    }
                }

                is GeminiServerEvent.Interrupted -> {
                    onInterrupted()
                }

                else -> Unit
            }
            _events.tryEmit(event)
        }
    }

    fun sendAudioChunk(pcm16kBytes: ByteArray): Boolean {
        val ws = webSocket ?: return false
        if (!setupComplete.get() || pcm16kBytes.isEmpty()) return false
        val encoded = Base64.encodeToString(pcm16kBytes, Base64.NO_WRAP)
        val sent = ws.send(GeminiLiveProtocol.buildAudioInputMessage(encoded, 16000))
        if (sent) {
            audioSentCount.incrementAndGet()
            publishStats()
        }
        return sent
    }

    fun sendVideoFrameJpeg(jpegBytes: ByteArray): Boolean {
        val ws = webSocket ?: return false
        if (!setupComplete.get() || jpegBytes.isEmpty()) return false
        val encoded = Base64.encodeToString(jpegBytes, Base64.NO_WRAP)
        val sent = ws.send(GeminiLiveProtocol.buildVideoFrameMessage(encoded, "image/jpeg"))
        if (sent) {
            videoSentCount.incrementAndGet()
            publishStats()
        }
        return sent
    }

    fun sendTextPrompt(text: String): Boolean {
        val ws = webSocket ?: return false
        if (!setupComplete.get() || text.isBlank()) return false
        return ws.send(GeminiLiveProtocol.buildTextInputMessage(text.trim()))
    }

    fun sendAudioStreamEnd(): Boolean {
        val ws = webSocket ?: return false
        if (!setupComplete.get()) return false
        return ws.send(GeminiLiveProtocol.buildAudioStreamEndMessage())
    }

    fun sendToolResponse(
        callId: String,
        toolName: String,
        status: String,
        message: String,
    ): Boolean {
        val ws = webSocket ?: return false
        if (!setupComplete.get()) return false
        return sendToolResponse(
            callId = callId,
            toolName = toolName,
            response = JSONObject()
                .put("status", status)
                .put("message", message),
        )
    }

    fun sendToolResponse(
        callId: String,
        toolName: String,
        response: JSONObject,
    ): Boolean {
        val ws = webSocket ?: return false
        if (!setupComplete.get()) return false
        return ws.send(
            GeminiLiveProtocol.buildToolResponseMessage(
                callId = callId,
                toolName = toolName,
                response = response,
            ),
        )
    }

    fun disconnect() {
        isClosingIntentionally.set(true)
        cancelPendingReconnect()
        activeConfig = null
        reconnectAttempt.set(0)
        setupComplete.set(false)
        val existing = webSocket
        webSocket = null
        existing?.close(1000, "Client disconnected")
        _connectionState.value = GeminiConnectionState.DISCONNECTED
    }

    fun release() {
        disconnect()
        reconnectExecutor.shutdownNow()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }

    private fun publishStats() {
        _stats.value = GeminiStreamStats(
            audioChunksSent = audioSentCount.get(),
            videoFramesSent = videoSentCount.get(),
            audioChunksReceived = audioRecvCount.get(),
        )
    }

    companion object {
        private const val TAG = "GeminiLiveClient"
        private const val MAX_RECONNECT_ATTEMPTS = 5
    }
}
