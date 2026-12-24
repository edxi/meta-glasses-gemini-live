package com.metagemini.live.ui

import android.graphics.Bitmap
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BluetoothAudio
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Videocam
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.wearable.dat.core.types.RegistrationState
import com.metagemini.live.gemini.GeminiConnectionState

@Composable
fun LiveHudScreen(
    uiState: LiveUiState,
    previewBitmap: Bitmap?,
    onStartLive: () -> Unit,
    onStartMeetingPreview: () -> Unit,
    onStopLive: () -> Unit,
    onToggleVoiceStandby: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleVideoToGemini: () -> Unit,
    onToggleVideoRecording: () -> Unit,
    onCaptureHdSnapshot: () -> Unit,
    onSendTextPrompt: (String) -> Unit,
    onOpenGlassesSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit,
    onDismissBanner: () -> Unit,
    onClearTranscript: () -> Unit,
) {
    var textDraft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(uiState.transcript.size, uiState.transcript.lastOrNull()?.text) {
        if (uiState.transcript.isNotEmpty()) {
            listState.animateScrollToItem(uiState.transcript.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF07090F)),
    ) {
        // 1. Full-bleed live camera feed from Meta non-display glasses
        LiveCameraBackdrop(
            previewBitmap = previewBitmap,
            uiState = uiState,
            onOpenGlassesSheet = onOpenGlassesSheet,
            onOpenSettingsSheet = onOpenSettingsSheet,
        )

        // Subtle top and bottom scrims so HUD text stays crisp over bright scenes
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(170.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color(0xD907090F), Color.Transparent),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(340.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color(0xE607090F), Color(0xFA07090F)),
                    ),
                ),
        )

        // 2. Top Status HUD Bar
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .align(Alignment.TopCenter),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    LiveStreamBadge(uiState = uiState)
                    GeminiStatusPill(
                        geminiState = uiState.geminiState,
                        isModelSpeaking = uiState.isModelSpeaking,
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalIconButton(
                        onClick = onOpenGlassesSheet,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color(0xAA161D2C),
                            contentColor = if (uiState.glasses.isStreaming || uiState.mockDevice.isPaired) {
                                Color(0xFF34D399)
                            } else {
                                Color(0xFFE5E7EB)
                            },
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Visibility,
                            contentDescription = "Meta Glasses & Mock Device",
                        )
                    }
                    FilledTonalIconButton(
                        onClick = onOpenSettingsSheet,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color(0xAA161D2C),
                            contentColor = Color(0xFFE5E7EB),
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Gemini Settings",
                        )
                    }
                }
            }

            // Secondary telemetry row (Audio Route + Frame Stats)
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TelemetryChip(
                    icon = if (uiState.audioRoute.isBluetoothRouted) {
                        Icons.Rounded.BluetoothAudio
                    } else {
                        Icons.Rounded.PhoneAndroid
                    },
                    text = uiState.audioRoute.activeDeviceLabel,
                    tint = if (uiState.audioRoute.isBluetoothRouted) Color(0xFF60A5FA) else Color(0xFF9CA3AF),
                )

                if (uiState.glasses.frameWidth > 0) {
                    TelemetryChip(
                        icon = Icons.Rounded.Videocam,
                        text = "${uiState.glasses.frameWidth}×${uiState.glasses.frameHeight} · ${uiState.glasses.measuredFps.toInt()} fps",
                        tint = Color(0xFF34D399),
                    )
                }

                if (uiState.geminiStats.videoFramesSent > 0) {
                    val kbSuffix = if (uiState.glasses.lastSentFrameKb > 0) {
                        " · ${uiState.glasses.lastSentFrameKb} KB"
                    } else {
                        ""
                    }
                    TelemetryChip(
                        icon = Icons.Rounded.AutoAwesome,
                        text = "${uiState.geminiStats.videoFramesSent} HD$kbSuffix",
                        tint = Color(0xFFA78BFA),
                    )
                }

                if (uiState.isCameraReleased) {
                    TelemetryChip(
                        icon = Icons.Rounded.VideocamOff,
                        text = "CAM RELEASED",
                        tint = Color(0xFFFDE68A),
                    )
                }

                if (uiState.isVideoRecording) {
                    val seconds = (uiState.recordingElapsedMs / 1000L).coerceAtLeast(0L)
                    TelemetryChip(
                        icon = Icons.Rounded.FiberManualRecord,
                        text = "REC ${seconds}s",
                        tint = Color(0xFFEF4444),
                    )
                }
            }

            // Hands-Free Voice Trigger Pill (tap to arm/disarm wake-phrase listener)
            VoiceTriggerStandbyBar(
                uiState = uiState,
                onToggleVoiceStandby = onToggleVoiceStandby,
            )

            // Error / Info Banner
            val bannerText = uiState.bannerMessage ?: uiState.geminiError ?: uiState.glasses.lastError
            if (!bannerText.isNullOrBlank()) {
                val isError = uiState.geminiError != null || uiState.glasses.lastError != null
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (isError) Color(0xDD451219) else Color(0xDD172236),
                    border = BorderStroke(
                        1.dp,
                        if (isError) Color(0xFFF87171) else Color(0xFF60A5FA),
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = bannerText,
                            color = Color.White,
                            fontSize = 13.sp,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = onDismissBanner,
                            modifier = Modifier.size(28.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss",
                                tint = Color.White.copy(alpha = 0.8f),
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }

        // 3. Bottom Conversation Overlay + Controls Dock
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Live Transcript Stream
            if (uiState.transcript.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xB80E1420),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.1f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = if (uiState.isModelSpeaking) Color(0xFFA78BFA) else Color(0xFF60A5FA),
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = if (uiState.isModelSpeaking) "Gemini speaking..." else "Live Conversation",
                                    color = Color(0xFFD1D5DB),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            Text(
                                text = "Clear",
                                color = Color(0xFF9CA3AF),
                                fontSize = 12.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClick = onClearTranscript)
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }

                        Spacer(modifier = Modifier.height(6.dp))

                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 190.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(uiState.transcript, key = { it.id }) { entry ->
                                TranscriptBubble(entry)
                            }
                        }
                    }
                }
            }

            // Optional quick text prompt input when Gemini Live is ready
            if (uiState.geminiState == GeminiConnectionState.READY) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedTextField(
                        value = textDraft,
                        onValueChange = { textDraft = it },
                        placeholder = {
                            Text(
                                "Ask Gemini about what you see...",
                                fontSize = 13.sp,
                                color = Color(0xFF9CA3AF),
                            )
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(24.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = Color(0xCC111827),
                            unfocusedContainerColor = Color(0xAA111827),
                            focusedBorderColor = Color(0xFF60A5FA),
                            unfocusedBorderColor = Color.White.copy(alpha = 0.14f),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                        ),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalIconButton(
                        onClick = {
                            if (textDraft.isNotBlank()) {
                                onSendTextPrompt(textDraft)
                                textDraft = ""
                            }
                        },
                        enabled = textDraft.isNotBlank(),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color(0xFF2563EB),
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Send,
                            contentDescription = "Send prompt",
                        )
                    }
                }
            }

            // Tactile Primary Controls Dock
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = Color(0xDD111827),
                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Mic Mute Toggle with live voice activity ring
                    val micScale = 1f + (uiState.micLevel * 0.22f)
                    Box(contentAlignment = Alignment.Center) {
                        if (uiState.isAudioRunning && !uiState.isMicMuted && uiState.micLevel > 0.05f) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .scale(micScale)
                                    .clip(CircleShape)
                                    .background(Color(0xFF60A5FA).copy(alpha = 0.28f)),
                            )
                        }
                        FilledTonalIconButton(
                            onClick = onToggleMute,
                            enabled = uiState.isAudioRunning,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (uiState.isMicMuted) Color(0xFF7F1D1D) else Color(0xFF1F2937),
                                contentColor = if (uiState.isMicMuted) Color(0xFFFCA5A5) else Color.White,
                            ),
                        ) {
                            Icon(
                                imageVector = if (uiState.isMicMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                                contentDescription = if (uiState.isMicMuted) "Unmute Mic" else "Mute Mic",
                            )
                        }
                    }

                    // Video-to-Gemini / DAT camera release toggle
                    FilledTonalIconButton(
                        onClick = onToggleVideoToGemini,
                        enabled = uiState.isSessionActive && !uiState.meetingPreviewActive,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (uiState.isVideoToGeminiEnabled) Color(0xFF1F2937) else Color(0xFF78350F),
                            contentColor = if (uiState.isVideoToGeminiEnabled) Color(0xFF34D399) else Color(0xFFFDE68A),
                        ),
                    ) {
                        Icon(
                            imageVector = if (uiState.isVideoToGeminiEnabled) {
                                Icons.Rounded.Videocam
                            } else {
                                Icons.Rounded.VideocamOff
                            },
                            contentDescription = if (uiState.isCameraReleased) {
                                "Resume glasses camera"
                            } else {
                                "Release glasses camera"
                            },
                        )
                    }

                    if (uiState.isSessionActive && !uiState.meetingPreviewActive) {
                        FilledTonalIconButton(
                            onClick = onToggleVideoRecording,
                            enabled = uiState.isVideoRecording || uiState.glasses.isStreaming,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (uiState.isVideoRecording) Color(0xFF7F1D1D) else Color(0xFF1F2937),
                                contentColor = if (uiState.isVideoRecording) Color(0xFFFCA5A5) else Color.White,
                            ),
                        ) {
                            Icon(
                                imageVector = if (uiState.isVideoRecording) {
                                    Icons.Rounded.Stop
                                } else {
                                    Icons.Rounded.FiberManualRecord
                                },
                                contentDescription = if (uiState.isVideoRecording) {
                                    "Stop Gallery recording"
                                } else {
                                    "Record video to Gallery"
                                },
                            )
                        }
                    }

                    // Primary Start / Stop Live Button
                    val primaryBg by animateColorAsState(
                        targetValue = if (uiState.isSessionActive) Color(0xFFDC2626) else Color(0xFF2563EB),
                        label = "primaryBtnBg",
                    )
                    Button(
                        onClick = if (uiState.isSessionActive) onStopLive else onStartLive,
                        shape = RoundedCornerShape(24.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = primaryBg,
                            contentColor = Color.White,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Icon(
                            imageVector = if (uiState.isSessionActive) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (uiState.isSessionActive) "End Live" else "Go Live",
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }

                    if (!uiState.isSessionActive) {
                        Button(
                            onClick = onStartMeetingPreview,
                            shape = RoundedCornerShape(24.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFF0F766E),
                                contentColor = Color.White,
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                        ) {
                            Text(
                                text = "Meet",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                            )
                        }
                    }

                    // High-Res Snapshot to Gemini + Gallery
                    FilledTonalIconButton(
                        onClick = onCaptureHdSnapshot,
                        enabled = uiState.glasses.isStreaming,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = Color(0xFF1F2937),
                            contentColor = Color.White,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CameraAlt,
                            contentDescription = "Capture photo to Gemini and Gallery",
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveCameraBackdrop(
    previewBitmap: Bitmap?,
    uiState: LiveUiState,
    onOpenGlassesSheet: () -> Unit,
    onOpenSettingsSheet: () -> Unit,
) {
    if (previewBitmap != null) {
        Image(
            bitmap = previewBitmap.asImageBitmap(),
            contentDescription = "Live Meta Glasses Camera Feed",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    } else {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(Color(0xFF13203B), Color(0xFF07090F)),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(horizontal = 32.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(76.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1E293B))
                        .border(1.dp, Color(0xFF60A5FA).copy(alpha = 0.4f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Visibility,
                        contentDescription = null,
                        tint = Color(0xFF60A5FA),
                        modifier = Modifier.size(36.dp),
                    )
                }

                Text(
                    text = "Meta Glasses → Gemini Live",
                    color = Color.White,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                )

                val isRegistered = uiState.glasses.registrationState == RegistrationState.REGISTERED ||
                    uiState.mockDevice.isPaired
                val statusHint = when {
                    uiState.isCameraReleased ->
                        "Camera released for native glasses capture. Voice conversation stays active. Tap the camera icon to resume live video."
                    uiState.config.apiKey.isBlank() ->
                        "Step 1: Add your Gemini API key in Settings (top-right)."
                    !isRegistered ->
                        "Pair & register your Ray-Ban Meta glasses via Meta AI — or tap the Glasses icon to test with MockDeviceKit."
                    else ->
                        "Glasses ready. Tap Go Live below to stream first-person video & voice to Gemini."
                }
                Text(
                    text = statusHint,
                    color = Color(0xFF9CA3AF),
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (uiState.config.apiKey.isBlank()) {
                        Button(onClick = onOpenSettingsSheet) {
                            Text("Set Gemini API Key")
                        }
                    }
                    if (!isRegistered) {
                        Button(
                            onClick = onOpenGlassesSheet,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1F2937)),
                        ) {
                            Text("Connect / Mock Glasses")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LiveStreamBadge(uiState: LiveUiState) {
    val pulse = rememberInfiniteTransition(label = "livePulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(750), RepeatMode.Reverse),
        label = "dotAlpha",
    )

    val (label, dotColor) = when {
        uiState.glasses.isStreaming -> {
            val tag = if (uiState.mockDevice.isPaired) "MOCK LIVE" else "GLASSES LIVE"
            tag to Color(0xFFEF4444)
        }
        uiState.mockDevice.isPaired -> "MOCK READY" to Color(0xFF34D399)
        uiState.glasses.registrationState == RegistrationState.REGISTERED -> "GLASSES READY" to Color(0xFF34D399)
        else -> "NOT LINKED" to Color(0xFF9CA3AF)
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = Color(0xBB111827),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(
                        if (uiState.glasses.isStreaming) dotColor.copy(alpha = dotAlpha) else dotColor,
                    ),
            )
            Text(
                text = label,
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.6.sp,
            )
        }
    }
}

@Composable
private fun GeminiStatusPill(
    geminiState: GeminiConnectionState,
    isModelSpeaking: Boolean,
) {
    val (label, color) = when {
        isModelSpeaking -> "Gemini Speaking" to Color(0xFFA78BFA)
        geminiState == GeminiConnectionState.READY -> "Gemini Live" to Color(0xFF60A5FA)
        geminiState == GeminiConnectionState.RECONNECTING -> "Reconnecting..." to Color(0xFFFBBF24)
        geminiState == GeminiConnectionState.CONNECTING ||
            geminiState == GeminiConnectionState.CONFIGURING -> "Connecting..." to Color(0xFFFBBF24)
        geminiState == GeminiConnectionState.ERROR -> "Gemini Error" to Color(0xFFF87171)
        else -> "Gemini Idle" to Color(0xFF9CA3AF)
    }

    Surface(
        shape = RoundedCornerShape(50),
        color = Color(0xBB111827),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                color = color,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TelemetryChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String,
    tint: Color,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = Color(0x990D1320),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = text,
                color = Color(0xFFD1D5DB),
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun TranscriptBubble(entry: TranscriptEntry) {
    val (prefix, textColor) = when (entry.role) {
        SpeakerRole.USER -> "You" to Color(0xFF93C5FD)
        SpeakerRole.GEMINI -> "Gemini" to Color(0xFFE9D5FF)
        SpeakerRole.SYSTEM -> "Status" to Color(0xFF9CA3AF)
    }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = "$prefix:",
            color = textColor,
            fontWeight = FontWeight.Bold,
            fontSize = 12.sp,
        )
        Text(
            text = entry.text + if (entry.isPartial) "…" else "",
            color = if (entry.role == SpeakerRole.SYSTEM) Color(0xFF9CA3AF) else Color.White,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun VoiceTriggerStandbyBar(
    uiState: LiveUiState,
    onToggleVoiceStandby: () -> Unit,
) {
    val enabled = uiState.voiceStandby.isEnabled
    val listening = uiState.voiceStandby.isListening
    val wakeHint = uiState.config.customWakePhrase.takeIf { it.isNotBlank() } ?: "Hey Gemini"

    val label = when {
        uiState.isSessionActive ->
            "Voice active · Say \"Take a photo\", \"Start recording\", or \"Stop live capture\""
        enabled && listening ->
            "Voice Trigger Armed · Say \"$wakeHint\" or \"Start live capture\""
        enabled ->
            "Voice Trigger Standby (re-arming...)"
        else ->
            "Tap to arm Hands-Free Voice Trigger (\"$wakeHint\")"
    }

    val accent = when {
        uiState.isSessionActive -> Color(0xFFA78BFA)
        enabled -> Color(0xFF34D399)
        else -> Color(0xFF9CA3AF)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (enabled) Color(0xCC0D2622) else Color(0x990D1320),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.4f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onToggleVoiceStandby),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (enabled || uiState.isSessionActive) Icons.Rounded.GraphicEq else Icons.Rounded.Mic,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (enabled) "ON" else "OFF",
                color = accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
