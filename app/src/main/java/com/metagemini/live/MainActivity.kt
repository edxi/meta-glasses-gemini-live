package com.metagemini.live

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.metagemini.live.ui.GeminiSettingsSheet
import com.metagemini.live.ui.GlassesConnectionSheet
import com.metagemini.live.ui.LiveHudScreen
import com.metagemini.live.ui.MainViewModel
import com.metagemini.live.ui.MeetingPreviewScreen
import com.metagemini.live.ui.theme.MetaGeminiTheme
import com.meta.wearable.dat.camera.types.VideoQuality
import com.metagemini.live.voice.VoiceInvocationCoordinator

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        // Validate incoming Meta DAT Voice Invocations intent ("Hey Meta, open <App>")
        VoiceInvocationCoordinator.handleActivityIntent(intent)

        setContent {
            MetaGeminiTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val previewBitmap by viewModel.previewBitmap.collectAsStateWithLifecycle()

                var showSettingsSheet by remember { mutableStateOf(false) }
                var showGlassesSheet by remember { mutableStateOf(false) }

                // Keep screen awake while live view or voice standby is active
                DisposableEffect(uiState.isSessionActive, uiState.voiceStandby.isEnabled) {
                    if (uiState.isSessionActive || uiState.voiceStandby.isEnabled) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    onDispose {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }

                // Runtime permissions launcher for live audio & Bluetooth glasses connection
                val livePermissionsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { results ->
                    val audioGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                        hasPermission(Manifest.permission.RECORD_AUDIO)
                    if (audioGranted) {
                        viewModel.startLiveSession()
                    }
                }

                val meetingPermissionsLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { results ->
                    val bluetoothGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                        results[Manifest.permission.BLUETOOTH_CONNECT] == true ||
                        hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                    if (bluetoothGranted) {
                        viewModel.startMeetingPreview()
                    } else {
                        viewModel.dismissBanner()
                        viewModel.reportMeetingPreviewPermissionDenied()
                    }
                }

                // Runtime permissions launcher for Hands-Free Voice Standby mode
                val voiceStandbyPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions(),
                ) { results ->
                    val audioGranted = results[Manifest.permission.RECORD_AUDIO] == true ||
                        hasPermission(Manifest.permission.RECORD_AUDIO)
                    if (audioGranted) {
                        viewModel.toggleHandsFreeVoiceStandby()
                    }
                }

                // Auto-start live capture if launched via Meta glasses Voice Invocation intent
                LaunchedEffect(Unit) {
                    if (VoiceInvocationCoordinator.consumePendingVoiceIntentLaunch()) {
                        val needed = missingAudioAndBluetoothPermissions()
                        if (needed.isEmpty()) {
                            viewModel.startLiveSession()
                        } else {
                            livePermissionsLauncher.launch(needed.toTypedArray())
                        }
                    }
                }

                // Optional phone CAMERA permission (only required when using MockDeviceKit phone feed)
                val mockCameraPermissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                ) { granted ->
                    if (granted) {
                        viewModel.enableMockModeWithPhoneCamera()
                    }
                }

                // Meta Wearables DAT camera permission launcher (routed through Meta AI app)
                val datPermissionLauncher = rememberLauncherForActivityResult(
                    contract = Wearables.RequestPermissionContract(),
                ) { result ->
                    result.onSuccess { status ->
                        viewModel.onDatCameraPermissionResult(
                            granted = status == PermissionStatus.Granted,
                        )
                    }.onFailure { error, _ ->
                        viewModel.onDatCameraPermissionRequestFailed(error)
                    }
                }

                if (uiState.meetingPreviewActive) {
                    MeetingPreviewScreen(
                        uiState = uiState,
                        previewBitmap = previewBitmap,
                        onSurfaceReady = { viewModel.attachMeetingPreviewSurface(it) },
                        onExit = { viewModel.stopMeetingPreview() },
                        onToggleQuality = {
                            val nextHigh = uiState.meetingVideoQuality != VideoQuality.HIGH
                            if (nextHigh) {
                                viewModel.setMeetingPreviewPreset(VideoQuality.HIGH, 30)
                            } else {
                                viewModel.setMeetingPreviewPreset(VideoQuality.MEDIUM, 24)
                            }
                        },
                        onToggleUsbStream = { viewModel.toggleUsbStream() },
                    )
                } else LiveHudScreen(
                    uiState = uiState,
                    previewBitmap = previewBitmap,
                    onStartLive = {
                        val needed = missingAudioAndBluetoothPermissions()
                        if (needed.isEmpty()) {
                            viewModel.startLiveSession()
                        } else {
                            livePermissionsLauncher.launch(needed.toTypedArray())
                        }
                    },
                    onStartMeetingPreview = {
                        val needed = missingMeetingPreviewPermissions()
                        if (needed.isEmpty()) {
                            viewModel.startMeetingPreview()
                        } else {
                            meetingPermissionsLauncher.launch(needed.toTypedArray())
                        }
                    },
                    onStopLive = { viewModel.stopLiveSession() },
                    onToggleVoiceStandby = {
                        if (uiState.voiceStandby.isEnabled) {
                            viewModel.toggleHandsFreeVoiceStandby()
                        } else {
                            val needed = missingAudioAndBluetoothPermissions()
                            if (needed.isEmpty()) {
                                viewModel.toggleHandsFreeVoiceStandby()
                            } else {
                                voiceStandbyPermissionLauncher.launch(needed.toTypedArray())
                            }
                        }
                    },
                    onToggleMute = { viewModel.toggleMute() },
                    onToggleVideoToGemini = { viewModel.toggleVideoToGemini() },
                    onToggleVideoRecording = { viewModel.toggleVideoRecording() },
                    onCaptureHdSnapshot = { viewModel.captureAndAskAboutView() },
                    onSendTextPrompt = { viewModel.sendTextPrompt(it) },
                    onOpenGlassesSheet = { showGlassesSheet = true },
                    onOpenSettingsSheet = { showSettingsSheet = true },
                    onDismissBanner = { viewModel.dismissBanner() },
                    onClearTranscript = { viewModel.clearTranscript() },
                )

                if (showSettingsSheet) {
                    GeminiSettingsSheet(
                        config = uiState.config,
                        videoQuality = uiState.videoQuality,
                        glassesStreamFps = uiState.glassesStreamFps,
                        recordingAudioMode = uiState.recordingAudioMode,
                        onSave = { newConfig, quality, streamFps, audioMode ->
                            viewModel.setGlassesStreamSettings(quality, streamFps)
                            viewModel.setRecordingAudioMode(audioMode)
                            viewModel.updateConfig(newConfig)
                        },
                        onDismiss = { showSettingsSheet = false },
                    )
                }

                if (showGlassesSheet) {
                    GlassesConnectionSheet(
                        uiState = uiState,
                        onRegisterMetaAi = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                                !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
                            ) {
                                livePermissionsLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
                            } else {
                                viewModel.registerWithMetaAi(this)
                            }
                        },
                        onUnregisterMetaAi = { viewModel.unregisterFromMetaAi(this) },
                        onRequestDatCameraPermission = {
                            datPermissionLauncher.launch(Permission.CAMERA)
                        },
                        onEnableMockPhoneCamera = {
                            if (hasPermission(Manifest.permission.CAMERA)) {
                                viewModel.enableMockModeWithPhoneCamera()
                            } else {
                                mockCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                            }
                        },
                        onSimulateVoiceLaunch = { viewModel.simulateMetaVoiceLaunch() },
                        onDisableMockMode = { viewModel.disableMockMode() },
                        onDismiss = { showGlassesSheet = false },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppForegrounded()
    }

    override fun onDestroy() {
        if (isFinishing) {
            Log.i(TAG, "MainActivity finishing; tearing down DAT session")
            viewModel.teardownForProcessExit("activity-destroy")
        }
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (VoiceInvocationCoordinator.handleActivityIntent(intent)) {
            if (missingAudioAndBluetoothPermissions().isEmpty() && !viewModel.uiState.value.isSessionActive) {
                viewModel.startLiveSession()
            }
        }
    }

    private fun missingMeetingPreviewPermissions(): List<String> {
        return buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
            ) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun missingAudioAndBluetoothPermissions(): List<String> {
        return buildList {
            if (!hasPermission(Manifest.permission.RECORD_AUDIO)) {
                add(Manifest.permission.RECORD_AUDIO)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
            ) {
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                !hasPermission(Manifest.permission.POST_NOTIFICATIONS)
            ) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun hasPermission(permission: String): Boolean {
        return ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
