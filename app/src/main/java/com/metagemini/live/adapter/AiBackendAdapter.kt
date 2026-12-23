package com.metagemini.live.adapter

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Vendor-neutral contract for a realtime AI backend. Implementations own their
 * sockets, auth, and protocol mapping. Glasses capture, USB streaming, and audio
 * routing stay outside this interface so a backend switch cannot tear down DAT.
 */
interface AiBackendAdapter {
    val backendId: BackendId
    val displayName: String
    val capabilities: BackendCapabilities
    val implemented: Boolean

    val events: Flow<AdapterEvent>
    val connectionState: StateFlow<AdapterConnectionState>
    val lastError: StateFlow<String?>
    val stats: StateFlow<AdapterStreamStats>

    val isReady: Boolean
        get() = connectionState.value == AdapterConnectionState.READY

    suspend fun connect(credentials: BackendCredentials)

    suspend fun disconnect()

    fun pushVideoFrame(frame: VideoFramePayload): Boolean

    fun pushAudioChunk(chunk: AudioChunkPayload): Boolean

    fun sendTextPrompt(text: String): Boolean

    suspend fun exportContextSummary(): SessionContext

    fun submitToolResult(result: ToolResult): Boolean

    /** Optional end-of-utterance hint used when the mic is muted. Default is a no-op. */
    fun sendAudioStreamEnd(): Boolean = false

    fun release()
}
