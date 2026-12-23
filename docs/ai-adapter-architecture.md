# Universal AI Backend Adapter Layer

The glasses capture stack (Meta Wearables DAT 1.2.0, Meeting Preview, USB HEVC on `127.0.0.1:18554`) is independent of any vendor AI SDK. Realtime model traffic goes through `com.metagemini.live.adapter.*`.

## Pipeline

```text
Meta DAT DeviceSession + Camera stream
        │
        ├─ Meeting Preview (Mode A) ── HEVC/YUV preview + optional USB server :18554
        │
        └─ Live AI session
                │
                ▼
        GlassesSessionManager  (raw I420 + HUD preview; no vendor JPEG)
                │
                ▼
        MediaFrameSampler      (throttle / keyframe JPEG per BackendCapabilities)
                │
                ▼
        SessionRouter          (active AiBackendAdapter only)
                │
                ▼
        GeminiLiveAdapter      (today)  |  GrokBot / OpenAI Realtime / Qwen stubs
                │
                ▼
        Flow<AdapterEvent>     AudioChunk, Transcript, ToolCall, Interrupted, Error, StateChanged
```

`VoiceAudioEngine` still owns 16 kHz capture and 24 kHz playback. Mic PCM is pushed with `pushAudioChunk`. Playback is driven only by `AdapterEvent.AudioChunk`. Glasses Bluetooth routing, the foreground service, and the USB server are owned by `MainViewModel` and are not restarted on a backend switch.

## Adapter interface

`AiBackendAdapter` is the vendor-neutral contract:

| Area | API |
| --- | --- |
| Lifecycle | `connect` / `disconnect` / `release` |
| Capabilities | `BackendCapabilities` — max video FPS, resolution, audio, tool calling, sampling mode |
| Media in | `pushVideoFrame`, `pushAudioChunk`, `sendTextPrompt` |
| Context | `exportContextSummary` → `SessionContext` |
| Tools | `submitToolResult` |
| Media out | `Flow<AdapterEvent>` |

`GeminiLiveAdapter` wraps the existing `GeminiLiveClient` / `GeminiLiveProtocol` path: setup-before-media WebSocket ordering, 1 FPS HD JPEG, `MEDIA_RESOLUTION_HIGH`, sliding-window compression, barge-in, and glasses tools (`capture_high_res_photo`, `set_video_streaming`, `stop_live_session`).

## Registry, credentials, routing

- `AdapterRegistry` holds one adapter instance per `BackendId` plus HUD/Settings descriptors.
- Gemini Live is implemented. GrokBot, OpenAI Realtime, and Qwen/Doubao are registered `StubBackendAdapter`s (`implemented = false`).
- `BackendCredentialStore` keeps per-backend secrets in private SharedPreferences as AES-GCM ciphertext. The AES key stays in Android Keystore. Legacy plaintext `gemini_api_key` is migrated once, then removed.
- `SessionRouter` forwards mic, sampled frames, text, and tool results to the active adapter and multiplexes `AdapterEvent`s to the UI.

## Hot-switch flow

A backend switch must not tear down DAT or USB:

1. Export `SessionContext` from the current adapter (recent transcript summary).
2. `disconnect()` the current AI socket only.
3. Point `SessionRouter` and `MediaFrameSampler` at the destination adapter and its capabilities.
4. If a live AI session is in progress, `connect()` the destination with that backend's credentials.
5. Inject `SessionContext.asHandoffPrompt()` once the destination reports `READY`.
6. Leave `GlassesSessionManager`, Meeting Preview, and `UsbVideoStreamServer` (`127.0.0.1:18554`) running.

Selecting an unimplemented stub shows a banner and leaves Gemini Live active.

## MediaFrameSampler

`GlassesSessionManager` emits copied I420 frames. The sampler:

- Honors `BackendCapabilities.videoSamplingMode`:
  - `THROTTLED_JPEG` — Gemini Live default, interval from `maxVideoFps` (minimum 250 ms).
  - `ON_DEMAND_KEYFRAMES` — encode only after `requestKeyframe()`.
  - `NONE` — drop video.
- Encodes a single-pass JPEG with the backend's max dimension and quality.
- HD snapshots (`capturePhoto`) bypass the throttle and are pushed as keyframes.

Meeting Preview disables backend video (`sendVideoToBackendEnabled = false`) so Mode A / Mode B stay camera-only.

## Add a new backend

1. Implement `AiBackendAdapter` in `com.metagemini.live.adapter` (or a child package). Map vendor events onto `AdapterEvent`. Do not reference `GlassesSessionManager` or `UsbVideoStreamServer`.
2. Declare accurate `BackendCapabilities` so the sampler can change FPS, JPEG size, or keyframe mode without DAT changes.
3. Store secrets with `BackendCredentialStore.putSecret(backendId, apiKey)`. Never log keys or put them in UI state beyond the Settings field.
4. Register the adapter and a `BackendDescriptor` (`implemented = true`) in `MainViewModel` next to `GeminiLiveAdapter`.
5. Keep `SessionRouter.switchTo` as the only switch path so DAT / USB stay up.
6. Add JVM unit tests for protocol mapping, sampler policy, and registry metadata. Run `./gradlew testDebugUnitTest` and `./gradlew assembleDebug`.

Until a backend is ready, register a `StubBackendAdapter` and `implemented = false` metadata so Settings can list it without connecting.
