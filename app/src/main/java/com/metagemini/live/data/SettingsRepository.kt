package com.metagemini.live.data

import android.content.Context
import android.content.SharedPreferences
import com.meta.wearable.dat.camera.types.VideoQuality
import com.metagemini.live.BuildConfig
import com.metagemini.live.gallery.RecordingAudioMode
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.gemini.GeminiMediaResolution
import com.metagemini.live.hermes.HermesBridgeUrls

class SettingsRepository internal constructor(
    private val prefs: SharedPreferences,
    private val defaultApiKey: String,
) {
    constructor(context: Context) : this(
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        defaultApiKey = BuildConfig.DEFAULT_GEMINI_API_KEY,
    )

    fun loadConfig(): GeminiLiveConfig {
        val savedKey = prefs.getString(KEY_API_KEY, null)
        return GeminiLiveConfig(
            apiKey = if (!savedKey.isNullOrBlank()) savedKey else defaultApiKey,
            model = prefs.getString(KEY_MODEL, GeminiLiveConfig.DEFAULT_MODEL)
                ?: GeminiLiveConfig.DEFAULT_MODEL,
            voiceName = prefs.getString(KEY_VOICE, GeminiLiveConfig.DEFAULT_VOICE)
                ?: GeminiLiveConfig.DEFAULT_VOICE,
            videoFps = prefs.getFloat(KEY_VIDEO_FPS, 1.0f),
            jpegQuality = prefs.getInt(KEY_JPEG_QUALITY, GeminiLiveConfig.DEFAULT_JPEG_QUALITY),
            maxVideoDimension = prefs.getInt(
                KEY_MAX_VIDEO_DIM,
                GeminiLiveConfig.DEFAULT_MAX_VIDEO_DIMENSION,
            ),
            mediaResolution = GeminiMediaResolution.fromWireValue(
                prefs.getString(KEY_MEDIA_RESOLUTION, GeminiMediaResolution.HIGH.wireValue),
            ),
            customWakePhrase = prefs.getString(KEY_CUSTOM_WAKE_PHRASE, "") ?: "",
            systemInstruction = prefs.getString(
                KEY_SYSTEM_INSTRUCTION,
                GeminiLiveConfig.DEFAULT_SYSTEM_INSTRUCTION,
            ) ?: GeminiLiveConfig.DEFAULT_SYSTEM_INSTRUCTION,
            hermesBridgeUrl = HermesBridgeUrls.normalize(prefs.getString(KEY_HERMES_BRIDGE_URL, "")),
            hermesBridgeToken = prefs.getString(KEY_HERMES_BRIDGE_TOKEN, "") ?: "",
        )
    }

    fun saveConfig(config: GeminiLiveConfig) {
        prefs.edit()
            .putString(KEY_API_KEY, config.apiKey.trim())
            .putString(KEY_MODEL, config.model.trim().ifBlank { GeminiLiveConfig.DEFAULT_MODEL })
            .putString(KEY_VOICE, config.voiceName)
            .putFloat(KEY_VIDEO_FPS, config.videoFps)
            .putInt(KEY_JPEG_QUALITY, config.jpegQuality)
            .putInt(KEY_MAX_VIDEO_DIM, config.maxVideoDimension)
            .putString(KEY_MEDIA_RESOLUTION, config.mediaResolution.wireValue)
            .putString(KEY_CUSTOM_WAKE_PHRASE, config.customWakePhrase.trim())
            .putString(KEY_SYSTEM_INSTRUCTION, config.systemInstruction)
            .putString(KEY_HERMES_BRIDGE_URL, HermesBridgeUrls.normalize(config.hermesBridgeUrl))
            .putString(KEY_HERMES_BRIDGE_TOKEN, config.hermesBridgeToken.trim())
            .apply()
    }

    fun loadGlassesVideoQuality(): VideoQuality {
        val name = prefs.getString(KEY_GLASSES_QUALITY, VideoQuality.HIGH.name)
        return VideoQuality.entries.firstOrNull { it.name == name } ?: VideoQuality.HIGH
    }

    fun saveGlassesVideoQuality(quality: VideoQuality) {
        prefs.edit().putString(KEY_GLASSES_QUALITY, quality.name).apply()
    }

    fun loadGlassesStreamFps(): Int {
        return prefs.getInt(KEY_GLASSES_FPS, DEFAULT_GLASSES_STREAM_FPS)
    }

    fun saveGlassesStreamFps(fps: Int) {
        prefs.edit().putInt(KEY_GLASSES_FPS, fps).apply()
    }

    fun loadMeetingVideoQuality(): VideoQuality {
        val name = prefs.getString(KEY_MEETING_QUALITY, VideoQuality.MEDIUM.name)
        return VideoQuality.entries.firstOrNull { it.name == name } ?: VideoQuality.MEDIUM
    }

    fun saveMeetingVideoQuality(quality: VideoQuality) {
        prefs.edit().putString(KEY_MEETING_QUALITY, quality.name).apply()
    }

    fun loadMeetingStreamFps(): Int {
        return prefs.getInt(KEY_MEETING_FPS, DEFAULT_MEETING_STREAM_FPS)
    }

    fun saveMeetingStreamFps(fps: Int) {
        prefs.edit().putInt(KEY_MEETING_FPS, fps).apply()
    }

    fun loadUsbStreamPort(): Int {
        return prefs.getInt(KEY_USB_STREAM_PORT, DEFAULT_USB_STREAM_PORT)
    }

    fun loadRecordingAudioMode(): RecordingAudioMode {
        return RecordingAudioMode.fromStorage(prefs.getString(KEY_RECORDING_AUDIO_MODE, RecordingAudioMode.DEFAULT.storageValue))
    }

    fun saveRecordingAudioMode(mode: RecordingAudioMode) {
        prefs.edit().putString(KEY_RECORDING_AUDIO_MODE, mode.storageValue).apply()
    }

    companion object {
        const val DEFAULT_GLASSES_STREAM_FPS = 15
        const val DEFAULT_MEETING_STREAM_FPS = 24
        const val DEFAULT_USB_STREAM_PORT = 18554

        private const val KEY_API_KEY = "gemini_api_key"
        private const val KEY_MODEL = "gemini_model"
        private const val KEY_VOICE = "gemini_voice"
        private const val KEY_VIDEO_FPS = "video_fps"
        private const val KEY_JPEG_QUALITY = "jpeg_quality"
        private const val KEY_MAX_VIDEO_DIM = "max_video_dim"
        private const val KEY_MEDIA_RESOLUTION = "media_resolution"
        private const val KEY_CUSTOM_WAKE_PHRASE = "custom_wake_phrase"
        private const val KEY_SYSTEM_INSTRUCTION = "system_instruction"
        private const val KEY_GLASSES_QUALITY = "glasses_video_quality"
        private const val KEY_GLASSES_FPS = "glasses_stream_fps"
        private const val KEY_MEETING_QUALITY = "meeting_video_quality"
        private const val KEY_MEETING_FPS = "meeting_stream_fps"
        private const val KEY_USB_STREAM_PORT = "usb_stream_port"
        private const val KEY_HERMES_BRIDGE_URL = "hermes_bridge_url"
        private const val KEY_HERMES_BRIDGE_TOKEN = "hermes_bridge_token"
        private const val KEY_RECORDING_AUDIO_MODE = "recording_audio_mode"
        internal const val PREFS_NAME = "meta_gemini_settings"
    }
}
