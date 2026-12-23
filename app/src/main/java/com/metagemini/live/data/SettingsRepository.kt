package com.metagemini.live.data

import android.content.Context
import com.meta.wearable.dat.camera.types.VideoQuality
import com.metagemini.live.BuildConfig
import com.metagemini.live.adapter.BackendCredentialStore
import com.metagemini.live.adapter.BackendId
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.gemini.GeminiMediaResolution

class SettingsRepository(
    context: Context,
    private val credentialStore: BackendCredentialStore = BackendCredentialStore(context),
) {

    private val prefs = context.getSharedPreferences("meta_gemini_settings", Context.MODE_PRIVATE)

    init {
        migrateLegacyGeminiApiKey()
    }

    fun loadConfig(): GeminiLiveConfig {
        val savedKey = credentialStore.getSecret(BackendId.GEMINI_LIVE)
        return GeminiLiveConfig(
            apiKey = if (savedKey.isNotBlank()) savedKey else BuildConfig.DEFAULT_GEMINI_API_KEY,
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
        )
    }

    fun saveConfig(config: GeminiLiveConfig) {
        credentialStore.putSecret(BackendId.GEMINI_LIVE, config.apiKey)
        prefs.edit()
            .remove(KEY_API_KEY)
            .putString(KEY_MODEL, config.model.trim().ifBlank { GeminiLiveConfig.DEFAULT_MODEL })
            .putString(KEY_VOICE, config.voiceName)
            .putFloat(KEY_VIDEO_FPS, config.videoFps)
            .putInt(KEY_JPEG_QUALITY, config.jpegQuality)
            .putInt(KEY_MAX_VIDEO_DIM, config.maxVideoDimension)
            .putString(KEY_MEDIA_RESOLUTION, config.mediaResolution.wireValue)
            .putString(KEY_CUSTOM_WAKE_PHRASE, config.customWakePhrase.trim())
            .putString(KEY_SYSTEM_INSTRUCTION, config.systemInstruction)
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

    fun loadActiveBackendId(): BackendId {
        return BackendId.fromWireValue(prefs.getString(KEY_ACTIVE_BACKEND, BackendId.GEMINI_LIVE.wireValue))
    }

    fun saveActiveBackendId(backendId: BackendId) {
        prefs.edit().putString(KEY_ACTIVE_BACKEND, backendId.wireValue).apply()
    }

    fun credentialStore(): BackendCredentialStore = credentialStore

    private fun migrateLegacyGeminiApiKey() {
        val legacy = prefs.getString(KEY_API_KEY, null)?.trim().orEmpty()
        if (legacy.isEmpty()) return
        if (credentialStore.getSecret(BackendId.GEMINI_LIVE).isBlank()) {
            credentialStore.putSecret(BackendId.GEMINI_LIVE, legacy)
        }
        prefs.edit().remove(KEY_API_KEY).apply()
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
        private const val KEY_ACTIVE_BACKEND = "active_ai_backend"
    }
}
