package com.metagemini.live.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

/**
 * Full-duplex PCM audio engine matching Gemini Live API specifications:
 * - Mic capture: 16 kHz, 16-bit signed little-endian mono PCM (~100 ms chunks = 3,200 bytes)
 * - Speaker playback: 24 kHz, 16-bit signed little-endian mono PCM
 * Includes hardware AEC/NS and instant flush on user barge-in.
 */
class VoiceAudioEngine(
    private val onMicPcm16kChunk: (ByteArray) -> Unit,
) {
    @Volatile
    var onRecordingMicPcm16k: ((ByteArray) -> Unit)? = null

    @Volatile
    var onRecordingAiPcm24k: ((ByteArray) -> Unit)? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()

    private val _isModelSpeaking = MutableStateFlow(false)
    val isModelSpeaking: StateFlow<Boolean> = _isModelSpeaking.asStateFlow()

    private val mutedFlag = AtomicBoolean(false)
    private var captureJob: Job? = null
    private var playbackJob: Job? = null
    private var playbackChannel: Channel<ByteArray>? = null

    @Volatile
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioTrack: AudioTrack? = null

    private var echoCanceler: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    @SuppressLint("MissingPermission")
    fun start(): Result<Unit> {
        if (_isRunning.value) return Result.success(Unit)

        return runCatching {
            val minRecordBuf = AudioRecord.getMinBufferSize(
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(CAPTURE_CHUNK_BYTES * 2)

            val record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                INPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minRecordBuf * 2,
            )
            check(record.state == AudioRecord.STATE_INITIALIZED) {
                "AudioRecord failed to initialize (check RECORD_AUDIO permission)"
            }

            if (AcousticEchoCanceler.isAvailable()) {
                echoCanceler = AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                    enabled = true
                }
            }
            if (NoiseSuppressor.isAvailable()) {
                noiseSuppressor = NoiseSuppressor.create(record.audioSessionId)?.apply {
                    enabled = true
                }
            }

            val minTrackBuf = AudioTrack.getMinBufferSize(
                OUTPUT_SAMPLE_RATE,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(4800)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(OUTPUT_SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(minTrackBuf * 2)
                .build()

            check(track.state == AudioTrack.STATE_INITIALIZED) {
                "AudioTrack failed to initialize"
            }

            audioRecord = record
            audioTrack = track
            val channel = Channel<ByteArray>(capacity = 256)
            playbackChannel = channel

            record.startRecording()
            track.play()
            _isRunning.value = true

            captureJob = scope.launch {
                val buffer = ByteArray(CAPTURE_CHUNK_BYTES)
                while (isActive && _isRunning.value) {
                    val bytesRead = record.read(buffer, 0, buffer.size, AudioRecord.READ_BLOCKING)
                    if (bytesRead > 0) {
                        val captured = buffer.copyOf(bytesRead)
                        onRecordingMicPcm16k?.invoke(captured)
                        if (mutedFlag.get()) {
                            _micLevel.value = 0f
                        } else {
                            _micLevel.value = computeNormalizedRms(captured)
                            onMicPcm16kChunk(captured)
                        }
                    } else if (bytesRead < 0) {
                        Log.w(TAG, "AudioRecord.read returned error code: $bytesRead")
                    }
                }
            }

            playbackJob = scope.launch {
                for (pcmBytes in channel) {
                    if (!isActive || !_isRunning.value) break
                    _isModelSpeaking.value = true
                    var offset = 0
                    while (offset < pcmBytes.size && isActive && _isRunning.value) {
                        val written = track.write(
                            pcmBytes,
                            offset,
                            pcmBytes.size - offset,
                            AudioTrack.WRITE_BLOCKING,
                        )
                        if (written <= 0) break
                        onRecordingAiPcm24k?.invoke(pcmBytes.copyOfRange(offset, offset + written))
                        offset += written
                    }
                    if (channel.isEmpty) {
                        _isModelSpeaking.value = false
                    }
                }
                _isModelSpeaking.value = false
            }
        }.onFailure { error ->
            Log.e(TAG, "Failed to start VoiceAudioEngine", error)
            stop()
        }
    }

    fun enqueuePlaybackPcm24k(pcmBytes: ByteArray) {
        if (!_isRunning.value || pcmBytes.isEmpty()) return
        playbackChannel?.trySend(pcmBytes)
    }

    fun flushPlayback() {
        val ch = playbackChannel
        if (ch != null) {
            while (ch.tryReceive().isSuccess) {
                // Drain queued audio chunks immediately on barge-in
            }
        }
        audioTrack?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.play()
                }
            }
        }
        _isModelSpeaking.value = false
    }

    fun setMuted(muted: Boolean) {
        mutedFlag.set(muted)
        _isMuted.value = muted
        if (muted) {
            _micLevel.value = 0f
        }
    }

    fun stop() {
        _isRunning.value = false
        _micLevel.value = 0f
        _isModelSpeaking.value = false

        captureJob?.cancel()
        captureJob = null

        playbackChannel?.close()
        playbackChannel = null
        playbackJob?.cancel()
        playbackJob = null

        echoCanceler?.release()
        echoCanceler = null
        noiseSuppressor?.release()
        noiseSuppressor = null

        audioRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
            rec.release()
        }
        audioRecord = null

        audioTrack?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                    track.stop()
                }
            }
            track.release()
        }
        audioTrack = null
    }

    fun release() {
        stop()
        scope.cancel()
    }

    companion object {
        private const val TAG = "VoiceAudioEngine"
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        // 100ms of 16kHz 16-bit mono PCM = 1600 samples * 2 bytes = 3200 bytes
        const val CAPTURE_CHUNK_BYTES = 3_200

        fun computeNormalizedRms(pcm16Le: ByteArray): Float {
            if (pcm16Le.size < 2) return 0f
            var sumSq = 0.0
            val sampleCount = pcm16Le.size / 2
            for (i in 0 until sampleCount) {
                val lo = pcm16Le[i * 2].toInt() and 0xFF
                val hi = pcm16Le[i * 2 + 1].toInt()
                val sample = (hi shl 8) or lo
                sumSq += sample * sample.toDouble()
            }
            val rms = sqrt(sumSq / sampleCount)
            return (rms / 8000.0).toFloat().coerceIn(0f, 1f)
        }
    }
}
