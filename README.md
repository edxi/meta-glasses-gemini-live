# Meta Glasses Gemini Live (Android)

An Android companion app (Kotlin + Jetpack Compose) for **Meta non-display AI glasses** (Ray-Ban Meta Gen 1 & Gen 2, Oakley Meta, etc.) built on the **Meta Wearables Device Access Toolkit (DAT) SDK 1.2.0** and the **Google Gemini Live API** (`BidiGenerateContent` over WebSockets).

## What It Does

- **High-Fidelity Live Glasses Camera Feed**: Connects to paired Meta AI glasses via the Meta Wearables DAT SDK (`mwdat-core` + `mwdat-camera`) at **HIGH (`720×1280`)** resolution and **15 FPS** default (configurable down to 7 FPS for maximum Bluetooth bitrate per frame). Encodes raw YUV directly to a **single-pass 92% JPEG at native resolution** (zero double-JPEG compression or downscaling), configures Gemini Live with **`MEDIA_RESOLUTION_HIGH`** + sliding-window `contextWindowCompression` (removing the 2-minute video session cutoff), and supports full-resolution Bitmap/HEIC snapshot capture at 95% JPEG.
- **Real-Time Voice Conversation**: Full-duplex 16 kHz PCM microphone capture (with hardware AEC/NS) and 24 kHz PCM voice playback with instant barge-in interruption handling (`interrupted` flushes queued playback immediately).
- **Automatic Glasses Bluetooth Audio Routing**: Routes voice input/output through the Meta glasses' microphone array and open-ear speakers via Bluetooth HFP/SCO or BLE Audio when connected, with automatic phone fallback.
- **Live Conversation HUD**: Translucent real-time transcript overlay displaying both user input transcription and Gemini spoken output transcription, plus optional text follow-ups and on-demand high-resolution photo capture (`camera.stream.capturePhoto()`). Captured stills are also saved to the phone Gallery under `Pictures/MetaGlasses`.
- **Gallery Photo & MP4 Recording**: High-res snapshots keep flowing to Gemini Live and are written to MediaStore (`IMG_yyyyMMdd_HHmmss.jpg` / `.heic`). Voice tools `start_video_recording` and `stop_video_recording` mux the live glasses stream into `Movies/MetaGlasses/VID_yyyyMMdd_HHmmss.mp4`. Settings choose recording audio: Off (video only), Mic & Ambient, or Full Conversation (mic + AI voice, default). Audio is tapped in-process from the existing 16 kHz capture and 24 kHz playback paths so Bluetooth HFP stays exclusive. Mid-recording DAT resolution changes are scaled to the locked MP4 track size.
- **True Camera Pause**: `set_video_streaming(false)` (and the HUD camera toggle) now fully releases the Meta DAT camera session while Gemini Live voice stays connected, so the native glasses shutter can take photos/videos. `set_video_streaming(true)` re-acquires the camera and resumes frames.
- **Zero-Backend Direct Connection**: Connects directly from your phone to the Gemini Live WebSocket endpoint using your Google AI Studio API key.
- **Test Without Physical Glasses (MockDeviceKit)**: Built-in `mwdat-mockdevice` controller lets you simulate paired Ray-Ban Meta glasses using your Android phone's back camera.
- **Meeting Preview (macOS video meetings)**: One-tap camera-only mode that skips Gemini Live, Bluetooth HFP/SCO, and JPEG uploads so Bluetooth Classic stays available for glasses video. Fullscreen HUD-free preview for `scrcpy` window sharing, plus an optional localhost USB elementary stream for `ffplay` / OBS.

## Architecture

```text
app/src/main/java/com/metagemini/live/
├── MetaGeminiApplication.kt        # Initializes Meta Wearables DAT SDK on startup
├── MainActivity.kt                 # Edge-to-edge Compose host, runtime + DAT permission launchers
├── glasses/
│   ├── GlassesSessionManager.kt    # DAT DeviceSession, Camera attach, Stream lifecycle & capturePhoto
│   ├── LiveCameraStreamingController.kt # Pause/resume DAT camera without dropping Gemini Live voice
│   ├── MockGlassesController.kt    # MockDeviceKit helper (simulates Ray-Ban Meta with phone camera)
│   └── VideoFrameConverter.kt      # I420 -> NV21 -> Bitmap & downscaled JPEG for Gemini Live
├── gallery/
│   ├── GalleryMediaStore.kt        # MediaStore photo/video publish into Pictures|Movies/MetaGlasses
│   └── GalleryVideoRecorder.kt     # YUV/HEVC -> MP4 recording for Go Live
├── audio/
│   ├── BluetoothAudioRouter.kt     # Routes communication audio to Meta glasses over Bluetooth SCO/BLE
│   └── VoiceAudioEngine.kt         # 16kHz PCM capture + 24kHz PCM playback + AEC/NS + barge-in flush
├── gemini/
│   ├── GeminiLiveConfig.kt         # Model presets, voice presets, FPS & smart-glasses system prompt
│   ├── GeminiLiveProtocol.kt       # Pure BidiGenerateContent v1beta WebSocket JSON encoder/parser
│   └── GeminiLiveClient.kt         # OkHttp WebSocket client with setup-before-media ordering
├── hermes/
│   ├── HermesBridgeUrls.kt         # Normalize/validate optional Hermes Tool Bridge base URLs
│   └── HermesBridgeClient.kt       # POST ask/steer/cancel to the user-configured Hermes Bridge
├── data/
│   └── SettingsRepository.kt       # Persists API key, model, voice, FPS, prompt, and Hermes Bridge locally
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
2. *(Optional)* Pre-fill `gemini.api.key`, `mwdat.application.id`, and `mwdat.client.token` in `local.properties` (defaults to `0`/`0` for Meta Developer Mode). These IDs are written into string resources so Android does not coerce `"0"` to an Integer and `MetaWearablesConfig` can read them.
3. Install on your Android phone (`./gradlew installDebug`), open the app:
   - Tap the **Settings** icon (top-right) and paste your **Gemini API Key** (default model `gemini-live-1`; presets also include `gemini-4-live`, `gemini-2.5-flash-native-audio-preview-12-2025`, `gemini-3.1-flash-live-preview`, and `gemini-3.8-live`). `gemini-3.1-flash-live-preview` is a legacy synchronous-only tool-call model, so long Hermes tasks can pause audio on that preset. Prefer `gemini-live-1`, `gemini-4-live`, or `gemini-3.8-live` for Hermes delegation.
   - Tap the **Glasses** icon (top-right) -> **Register with Meta AI** -> **Request Glasses Camera Permission** (or tap **Enable Mock Ray-Ban Meta (Phone Camera)** to test immediately without physical glasses).
   - Tap **Go Live** and start talking to Gemini about what you see, or tap **Meet** for camera-only Meeting Preview.

## Voice-Triggered Live Capture (3 Ways)

1. **Native Meta Glasses `"Hey Meta, open <App Name>"` (DAT `1.1.1` Voice Invocations)**
   - [`VoiceInvocationCoordinator`](app/src/main/java/com/metagemini/live/voice/VoiceInvocationCoordinator.kt) keeps one app-scoped `Wearables.startVoiceInvocationsStream(AutoDeviceSelector())` alive, validates incoming intents in `MainActivity.onCreate` / `onNewIntent` via `intent.isVoiceInvocationsIntent()`, handles `LaunchApp`, auto-starts live glasses capture + Gemini Live, and replies once via `ResponseHandle.sendSuccess(...)`.
   - **Meta Setup Note**: Native `"Hey Meta"` voice launches require a real `mwdat.application.id` and `mwdat.client.token` from Wearables Developer Center assigned to a Beta release channel (with **Launch with "Hey Meta"** enabled in the Meta AI app; it does not fire in `0/0` Developer Mode). You can test this flow immediately using **Simulate "Hey Meta" Voice Launch** in the Glasses menu while Mock Mode is active.
2. **Hands-Free Standby Wake-Phrase Listener (Works Immediately in Developer Mode)**
   - Tap the **Voice Trigger** bar at the top of the HUD to arm [`HandsFreeVoiceTrigger`](app/src/main/java/com/metagemini/live/voice/HandsFreeVoiceTrigger.kt) over your glasses' Bluetooth microphone.
   - Say **"Hey Gemini"**, **"Start live capture"**, **"Go live"**, **"Look at this"**, or your own custom wake phrase from Settings — the app chimes, cleanly hands off the mic to `VoiceAudioEngine`, and starts high-fidelity live glasses streaming + Gemini Live automatically.
3. **In-Conversation Voice Commands (Gemini Live Function Calling)**
   - While live with Gemini, say naturally: *"Take a closer high-res photo"* (`capture_high_res_photo`), *"Start recording"* / *"Stop recording"* (`start_video_recording` / `stop_video_recording`), *"Pause the camera"* / *"Turn the camera back on"* (`set_video_streaming`), or *"Stop live capture"* (`stop_live_session`).

## Optional Hermes Tool Bridge

Gemini Live stays the low-latency voice + ~1 FPS glasses video frontend. If you run a companion **Hermes Tool Bridge** HTTP server, paste its base URL in Settings. Leave the URL blank to keep the original glasses-only tool setup.

When a valid `http://` or `https://` URL is configured, the Live session also declares:

- `ask_hermes` — hand a complete user request to Hermes
- `steer_hermes` — change or extend the task Hermes is already running
- `cancel_hermes` — stop the current Hermes task

The app POSTs to `<baseUrl>/tools/ask_hermes`, `/tools/steer_hermes`, and `/tools/cancel_hermes`. An optional Bearer token is stored locally and sent as `Authorization: Bearer <token>`. Direct conversational and visual questions stay on the live audio/video stream; computer, server, file, command, and complex agent work is delegated to Hermes.

Use a valid `http://` or `https://` base URL with no query, fragment, or user info. `http://` is intended only for trusted LAN or USB-forwarded connections because traffic and any Bearer token are sent unencrypted. Stopping a Live session while Hermes is working sends a best-effort `cancel_hermes` so the host task does not keep running unattended.

## Meeting Preview on macOS (Mode A + Mode B)

Use this path when you want to share the glasses POV in Zoom / Meet / Teams with lower latency than the Gemini Live HUD.

1. Pair the phone to the Mac over USB and enable USB debugging.
2. On the phone, tap **Meet**. Meeting Preview starts **only** the glasses camera:
   - no Gemini Live connection
   - no Bluetooth HFP/SCO microphone routing (use Mac audio for the meeting)
   - no Gemini JPEG encode / upload
3. Default preset is **MEDIUM 504×896 @ 24 FPS**. Tap the screen, then the quality chip to switch to **HIGH 720×1280 @ 30 FPS**.

### Mode A — share the phone preview window

```bash
./scripts/mac-rayban-view.sh --scrcpy
# optional: keep the phone panel dark
./scripts/mac-rayban-view.sh --scrcpy --turn-screen-off
```

Share the `Ray-Ban Meeting Preview` window in the meeting app.

### Mode B — USB elementary stream (`adb forward` + `ffplay` / OBS)

DAT SDK 1.2.0 can deliver the glasses camera as compressed HEVC (`StreamConfiguration.compressVideo = true`). Meeting Preview requests that path and **passthrough-forwards Annex-B HEVC** to `127.0.0.1:18554` with no phone-side re-encode. That is the lowest-latency USB option that `ffplay` and OBS can open directly. If the stream falls back to decoded YUV (MockDeviceKit), the phone encodes low-latency H.264 instead and the overlay shows `H.264`.

On the phone: Meeting Preview → tap screen → **USB Stream**. The foreground service + WakeLock keep the camera and localhost server running if the app backgrounds or the screen turns off.

```bash
./scripts/mac-rayban-view.sh --stream
# Mock / H.264 fallback:
./scripts/mac-rayban-view.sh --stream --h264
```

Manual equivalent:

```bash
adb forward tcp:18554 tcp:18554
ffplay -fflags nobuffer -flags low_delay -framedrop -probesize 32 -analyzeduration 0 -f hevc -i tcp://127.0.0.1:18554
```

OBS Studio: add a **Media Source**, uncheck **Local File**, set Input to `tcp://127.0.0.1:18554`, and set Input Format to `hevc` (or `h264` for the YUV fallback).

The server binds to localhost only. macOS reaches it through USB `adb forward`, not Wi-Fi.

## Production / Release Attestation

For production builds outside Meta Developer Mode, create an app in the [Meta Wearables Developer Center](https://wearables.developer.meta.com/) and place your assigned `mwdat.application.id` and `mwdat.client.token` into `local.properties`.
