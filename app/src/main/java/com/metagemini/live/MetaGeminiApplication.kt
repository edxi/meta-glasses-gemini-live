package com.metagemini.live

import android.app.Application
import android.util.Log
import com.meta.wearable.dat.core.Wearables
import com.metagemini.live.voice.VoiceInvocationCoordinator

class MetaGeminiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Wearables.initialize(this)
            .onSuccess {
                // Keep one app-scoped Meta DAT Voice Invocations stream alive for "Hey Meta" launches
                VoiceInvocationCoordinator.ensureStreamStarted()
            }
            .onFailure { error, _ ->
                Log.e(TAG, "Failed to initialize Meta Wearables DAT SDK: ${error.description}")
            }
    }

    companion object {
        private const val TAG = "MetaGeminiApp"
    }
}
