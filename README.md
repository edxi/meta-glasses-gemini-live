# Meta Glasses Gemini Live (Android)

An Android companion app (Kotlin + Jetpack Compose) for **Meta non-display AI glasses** (Ray-Ban Meta Gen 1 & Gen 2, Oakley Meta, etc.) built on the **Meta Wearables Device Access Toolkit (DAT) SDK 1.1.1** and the **Google Gemini Live API** (`BidiGenerateContent` over WebSockets).

## What It Does

- **High-Fidelity Live Glasses Camera Feed**: Connects to paired Meta AI glasses via the Meta Wearables DAT SDK (`mwdat-core` + `mwdat-camera`) at **HIGH (`720×1280`)** resolution and **15 FPS** default (configurable down to 7 FPS for maximum Bluetooth bitrate per frame). Encodes raw YUV directly to a **single-pass 92% JPEG at native resolution** (zero double-JPEG compression or downscaling), configures Gemini Live with **`MEDIA_RESOLUTION_HIGH`** + sliding-window `contextWindowCompression` (removing the 2-minute video session cutoff), and supports full-resolution Bitmap/HEIC snapshot capture at 95% JPEG.
- **Real-Time Voice Conversation**: Full-duplex 16 kHz PCM microphone capture (with hardware AEC/NS) and 24 kHz PCM voice playback with instant barge-in interruption handling (`interrupted` flushes queued playback immediately).
- **Automatic Glasses Bluetooth Audio Routing**: Routes voice input/output through the Meta glasses' microphone array and open-ear speakers via Bluetooth HFP/SCO or BLE Audio when connected, with automatic phone fallback.
- **Live Conversation HUD**: Translucent real-time transcript overlay displaying both user input transcription and Gemini spoken output transcription, plus optional text follow-ups and on-demand high-resolution photo capture (`camera.stream.capturePhoto()`).
- **Zero-Backend Direct Connection**: Connects directly from your phone to the Gemini Live WebSocket endpoint using your Google AI Studio API key.
- **Test Without Physical Glasses (MockDeviceKit)**: Built-in `mwdat-mockdevice` controller lets you simulate paired Ray-Ban Meta glasses using your Android phone's back camera.

## Architecture

```text
app/src/main/java/com/metagemini/live/
├── MetaGeminiApplication.kt        # Initializes Meta Wearables DAT SDK on startup
├── MainActivity.kt                 # Edge-to-edge Compose host, runtime + DAT permission launchers
├── glasses/
│   ├── GlassesSessionManager.kt    # DAT DeviceSession, Camera attach, Stream lifecycle & capturePhoto
│   ├── MockGlassesController.kt    # MockDeviceKit helper (simulates Ray-Ban Meta with phone camera)
│   └── VideoFrameConverter.kt      # I420 -> NV21 -> Bitmap & downscaled JPEG for Gemini Live
├── audio/
│   ├── BluetoothAudioRouter.kt     # Routes communication audio to Meta glasses over Bluetooth SCO/BLE
│   └── VoiceAudioEngine.kt         # 16kHz PCM capture + 24kHz PCM playback + AEC/NS + barge-in flush
├── gemini/
│   ├── GeminiLiveConfig.kt         # Model presets, voice presets, FPS & smart-glasses system prompt
│   ├── GeminiLiveProtocol.kt       # Pure BidiGenerateContent v1beta WebSocket JSON encoder/parser
│   └── GeminiLiveClient.kt         # OkHttp WebSocket client with setup-before-media ordering
├── data/
│   └── SettingsRepository.kt       # Persists API key, model, voice, FPS, and prompt locally
└── ui/
    ├── MainViewModel.kt            # Orchestrates glasses stream, audio engine, and Gemini Live session
    ├── LiveHudScreen.kt            # Full-screen camera HUD, telemetry pills, transcript & control dock
    ├── SettingsSheets.kt           # Gemini Live settings sheet & Meta Glasses / MockDeviceKit sheet
    ├── TranscriptEntry.kt          # Conversation transcript models
    └── theme/Theme.kt              # Dark HUD Material 3 color palette
```

## Prerequisites

1. **Android 10+ (API 29+)** device with the **Meta AI** app installed and paired with your Ray-Ban Meta glasses.
2. **Developer Mode enabled** in the Meta AI app for your glasses (required for local dev builds where `mwdat.application.id=0` and `mwdat.client.token=0`).
3. A **Gemini API key** from [Google AI Studio](https://aistudio.google.com/apikey).

## Quick Start

1. Open `/home/antigravity/MetaGlassesGeminiLive` in Android Studio, or build from the command line:
   ```bash
   ./gradlew assembleDebug
   ./gradlew testDebugUnitTest
   ```
   The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
2. *(Optional)* Pre-fill `gemini.api.key`, `mwdat.application.id`, and `mwdat.client.token` in `local.properties` (defaults to `0`/`0` for Meta Developer Mode).
3. Install on your Android phone (`./gradlew installDebug`), open the app:
   - Tap the **Settings** icon (top-right) and paste your **Gemini API Key** (choose model `gemini-2.5-flash-native-audio-preview-12-2025`, `gemini-3.1-flash-live-preview`, or `gemini-3.8-live`).
   - Tap the **Glasses** icon (top-right) -> **Register with Meta AI** -> **Request Glasses Camera Permission** (or tap **Enable Mock Ray-Ban Meta (Phone Camera)** to test immediately without physical glasses).
   - Tap **Go Live** and start talking to Gemini about what you see!

## Voice-Triggered Live Capture (3 Ways)

1. **Native Meta Glasses `"Hey Meta, open <App Name>"` (DAT `1.1.1` Voice Invocations)**
   - [`VoiceInvocationCoordinator`](app/src/main/java/com/metagemini/live/voice/VoiceInvocationCoordinator.kt) keeps one app-scoped `Wearables.startVoiceInvocationsStream(AutoDeviceSelector())` alive, validates incoming intents in `MainActivity.onCreate` / `onNewIntent` via `intent.isVoiceInvocationsIntent()`, handles `LaunchApp`, auto-starts live glasses capture + Gemini Live, and replies once via `ResponseHandle.sendSuccess(...)`.
   - **Meta Setup Note**: Native `"Hey Meta"` voice launches require a real `mwdat.application.id` and `mwdat.client.token` from Wearables Developer Center assigned to a Beta release channel (with **Launch with "Hey Meta"** enabled in the Meta AI app; it does not fire in `0/0` Developer Mode). You can test this flow immediately using **Simulate "Hey Meta" Voice Launch** in the Glasses menu while Mock Mode is active.
2. **Hands-Free Standby Wake-Phrase Listener (Works Immediately in Developer Mode)**
   - Tap the **Voice Trigger** bar at the top of the HUD to arm [`HandsFreeVoiceTrigger`](app/src/main/java/com/metagemini/live/voice/HandsFreeVoiceTrigger.kt) over your glasses' Bluetooth microphone.
   - Say **"Hey Gemini"**, **"Start live capture"**, **"Go live"**, **"Look at this"**, or your own custom wake phrase from Settings — the app chimes, cleanly hands off the mic to `VoiceAudioEngine`, and starts high-fidelity live glasses streaming + Gemini Live automatically.
3. **In-Conversation Voice Commands (Gemini Live Function Calling)**
   - While live with Gemini, say naturally: *"Take a closer high-res photo"* (`capture_high_res_photo`), *"Pause the camera"* / *"Turn the camera back on"* (`set_video_streaming`), or *"Stop live capture"* (`stop_live_session`).

## Production / Release Attestation

For production builds outside Meta Developer Mode, create an app in the [Meta Wearables Developer Center](https://wearables.developer.meta.com/) and place your assigned `mwdat.application.id` and `mwdat.client.token` into `local.properties`.
