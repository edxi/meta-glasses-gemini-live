package com.metagemini.live.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.types.RegistrationState
import com.metagemini.live.gallery.RecordingAudioMode
import com.metagemini.live.gemini.GeminiLiveConfig
import com.metagemini.live.hermes.HermesBridgeUrls

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun GeminiSettingsSheet(
    config: GeminiLiveConfig,
    videoQuality: VideoQuality,
    glassesStreamFps: Int,
    recordingAudioMode: RecordingAudioMode,
    onSave: (GeminiLiveConfig, VideoQuality, Int, RecordingAudioMode) -> Unit,
    onDismiss: () -> Unit,
) {
    var apiKey by remember(config) { mutableStateOf(config.apiKey) }
    var showApiKey by remember { mutableStateOf(false) }
    var model by remember(config) { mutableStateOf(config.model) }
    var voice by remember(config) { mutableStateOf(config.voiceName) }
    var videoFps by remember(config) { mutableFloatStateOf(config.videoFps) }
    var jpegQuality by remember(config) { mutableStateOf(config.jpegQuality) }
    var mediaResolution by remember(config) { mutableStateOf(config.mediaResolution) }
    var customWakePhrase by remember(config) { mutableStateOf(config.customWakePhrase) }
    var systemInstruction by remember(config) { mutableStateOf(config.systemInstruction) }
    var hermesBridgeUrl by remember(config) { mutableStateOf(config.hermesBridgeUrl) }
    var hermesBridgeToken by remember(config) { mutableStateOf(config.hermesBridgeToken) }
    var hermesUrlError by remember { mutableStateOf<String?>(null) }
    var showHermesToken by remember { mutableStateOf(false) }
    var selectedQuality by remember(videoQuality) { mutableStateOf(videoQuality) }
    var selectedGlassesFps by remember(glassesStreamFps) { mutableStateOf(glassesStreamFps) }
    var selectedAudioMode by remember(recordingAudioMode) { mutableStateOf(recordingAudioMode) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF111520),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Gemini Live Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )

            OutlinedTextField(
                value = apiKey,
                onValueChange = { apiKey = it },
                label = { Text("Gemini API Key (Google AI Studio)") },
                placeholder = { Text("AIza...") },
                singleLine = true,
                visualTransformation = if (showApiKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "Toggle key visibility",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            Text("Model", color = Color(0xFFD1D5DB), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GeminiLiveConfig.MODEL_PRESETS.forEach { preset ->
                    FilterChip(
                        selected = model == preset,
                        onClick = { model = preset },
                        label = { Text(preset, fontSize = 12.sp) },
                    )
                }
            }
            OutlinedTextField(
                value = model,
                onValueChange = { model = it },
                label = { Text("Custom / Active Model ID") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (model.trim() == GeminiLiveConfig.SYNC_TOOL_CALL_MODEL) {
                Text(
                    "gemini-3.1-flash-live-preview handles tool calls synchronously, unlike gemini-live-1, gemini-4-live, and gemini-3.8-live. Long Hermes tasks can pause audio on this legacy preset.",
                    color = Color(0xFFFBBF24),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }

            Text("Gemini Voice", color = Color(0xFFD1D5DB), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                GeminiLiveConfig.VOICE_PRESETS.forEach { presetVoice ->
                    FilterChip(
                        selected = voice == presetVoice,
                        onClick = { voice = presetVoice },
                        label = { Text(presetVoice) },
                    )
                }
            }

            Text(
                "Gemini Vision Token Detail (mediaResolution)",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                com.metagemini.live.gemini.GeminiMediaResolution.entries.forEach { res ->
                    FilterChip(
                        selected = mediaResolution == res,
                        onClick = { mediaResolution = res },
                        label = { Text(res.label, fontSize = 12.sp) },
                    )
                }
            }

            Text(
                "Glasses Camera Stream Resolution",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    VideoQuality.HIGH to "HIGH 720×1280 (Best)",
                    VideoQuality.MEDIUM to "MEDIUM 504×896",
                    VideoQuality.LOW to "LOW 360×640",
                ).forEach { (quality, label) ->
                    FilterChip(
                        selected = selectedQuality == quality,
                        onClick = { selectedQuality = quality },
                        label = { Text(label, fontSize = 12.sp) },
                    )
                }
            }

            Text(
                "Gallery Recording Audio",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RecordingAudioMode.entries.forEach { mode ->
                    FilterChip(
                        selected = selectedAudioMode == mode,
                        onClick = { selectedAudioMode = mode },
                        label = { Text(mode.label, fontSize = 12.sp) },
                    )
                }
            }

            Text(
                "Glasses Bluetooth Capture Rate (Lower FPS = Sharper Frames)",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    7 to "7 FPS (Max Sharpness)",
                    15 to "15 FPS (Balanced HD)",
                    24 to "24 FPS (Smooth)",
                ).forEach { (fps, label) ->
                    FilterChip(
                        selected = selectedGlassesFps == fps,
                        onClick = { selectedGlassesFps = fps },
                        label = { Text(label, fontSize = 12.sp) },
                    )
                }
            }

            Text(
                "JPEG Quality Sent to Gemini (Single-Pass, Native Resolution)",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    85 to "85% (Light)",
                    92 to "92% (High Fidelity)",
                    96 to "96% (Max)",
                ).forEach { (q, label) ->
                    FilterChip(
                        selected = jpegQuality == q,
                        onClick = { jpegQuality = q },
                        label = { Text(label, fontSize = 12.sp) },
                    )
                }
            }

            Text(
                "Video Frame Rate Sent to Gemini",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0.5f to "0.5 FPS", 1.0f to "1 FPS (Recommended)", 2.0f to "2 FPS").forEach { (fps, label) ->
                    FilterChip(
                        selected = videoFps == fps,
                        onClick = { videoFps = fps },
                        label = { Text(label, fontSize = 12.sp) },
                    )
                }
            }

            OutlinedTextField(
                value = customWakePhrase,
                onValueChange = { customWakePhrase = it },
                label = { Text("Custom Hands-Free Wake Phrase (Optional)") },
                placeholder = { Text("e.g. Hey Jarvis (built-in: Hey Gemini / Go live)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(
                "Hermes Tool Bridge (Optional)",
                color = Color(0xFFD1D5DB),
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
            Text(
                "Leave the URL blank to keep Gemini Live standalone. When a valid http:// or https:// URL is saved, Gemini can delegate computer, file, and agent tasks to Hermes.",
                color = Color(0xFF9CA3AF),
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
            OutlinedTextField(
                value = hermesBridgeUrl,
                onValueChange = {
                    hermesBridgeUrl = it
                    hermesUrlError = HermesBridgeUrls.validationError(it)
                },
                label = { Text("Hermes Bridge URL") },
                placeholder = { Text("https://hermes-bridge.example") },
                singleLine = true,
                isError = hermesUrlError != null,
                modifier = Modifier.fillMaxWidth(),
            )
            if (hermesUrlError != null) {
                Text(
                    hermesUrlError ?: "",
                    color = Color(0xFFF87171),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            if (hermesBridgeUrl.trim().startsWith("http://", ignoreCase = true)) {
                Text(
                    if (hermesBridgeToken.isNotBlank()) {
                        "This HTTP URL sends bridge traffic and the Bearer token unencrypted. Use HTTP only on a trusted LAN or USB-forwarded connection."
                    } else {
                        "This HTTP URL sends bridge traffic unencrypted. Use HTTP only on a trusted LAN or USB-forwarded connection."
                    },
                    color = Color(0xFFFBBF24),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
            }
            OutlinedTextField(
                value = hermesBridgeToken,
                onValueChange = { hermesBridgeToken = it },
                label = { Text("Hermes Bridge Bearer Token (Optional)") },
                singleLine = true,
                visualTransformation = if (showHermesToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showHermesToken = !showHermesToken }) {
                        Icon(
                            imageVector = if (showHermesToken) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = "Toggle Hermes token visibility",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = systemInstruction,
                onValueChange = { systemInstruction = it },
                label = { Text("Assistant System Instruction") },
                minLines = 3,
                maxLines = 5,
                modifier = Modifier.fillMaxWidth(),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Cancel")
                }
                Button(
                    onClick = {
                        val urlError = HermesBridgeUrls.validationError(hermesBridgeUrl)
                        if (urlError != null) {
                            hermesUrlError = urlError
                        } else {
                            onSave(
                                config.copy(
                                    apiKey = apiKey.trim(),
                                    model = model.trim().ifBlank { GeminiLiveConfig.DEFAULT_MODEL },
                                    voiceName = voice,
                                    videoFps = videoFps,
                                    jpegQuality = jpegQuality,
                                    mediaResolution = mediaResolution,
                                    customWakePhrase = customWakePhrase.trim(),
                                    systemInstruction = systemInstruction.trim(),
                                    hermesBridgeUrl = HermesBridgeUrls.normalize(hermesBridgeUrl),
                                    hermesBridgeToken = hermesBridgeToken.trim(),
                                ),
                                selectedQuality,
                                selectedGlassesFps,
                                selectedAudioMode,
                            )
                            onDismiss()
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Save")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassesConnectionSheet(
    uiState: LiveUiState,
    onRegisterMetaAi: () -> Unit,
    onUnregisterMetaAi: () -> Unit,
    onRequestDatCameraPermission: () -> Unit,
    onEnableMockPhoneCamera: () -> Unit,
    onSimulateVoiceLaunch: () -> Unit,
    onDisableMockMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isRegistered = uiState.glasses.registrationState == RegistrationState.REGISTERED

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFF111520),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Meta Glasses Connection",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1A2234),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Registration: ${uiState.glasses.registrationState.name}",
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                    )
                    Text(
                        text = "Linked devices detected: ${uiState.glasses.connectedDeviceCount}",
                        color = Color(0xFFD1D5DB),
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "Glasses camera permission: ${
                            uiState.glasses.cameraPermissionState.displayLabel(uiState.glasses.connectedDeviceCount)
                        }",
                        color = when (uiState.glasses.cameraPermissionState) {
                            com.metagemini.live.glasses.CameraPermissionState.GRANTED -> Color(0xFF34D399)
                            com.metagemini.live.glasses.CameraPermissionState.DENIED -> Color(0xFFFBBF24)
                            com.metagemini.live.glasses.CameraPermissionState.UNKNOWN -> Color(0xFF93C5FD)
                        },
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "\"Hey Meta\" Voice Invocations: ${uiState.voiceInvocation.sessionState.name} (${uiState.voiceInvocation.invocationCount} received)",
                        color = Color(0xFF93C5FD),
                        fontSize = 13.sp,
                    )
                    Text(
                        text = "Tip: Native \"Hey Meta, open <App Name>\" requires a Beta release channel in Wearables Developer Center (not 0/0 Dev Mode). In Dev Mode, use the Hands-Free Voice Trigger bar on the HUD!",
                        color = Color(0xFF9CA3AF),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = onRegisterMetaAi,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (isRegistered) "Re-register" else "Register with Meta AI")
                }
                if (isRegistered) {
                    OutlinedButton(
                        onClick = onUnregisterMetaAi,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Unregister")
                    }
                }
            }

            OutlinedButton(
                onClick = onRequestDatCameraPermission,
                enabled = isRegistered,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Request Glasses Camera Permission")
            }

            HorizontalDivider(color = Color.White.copy(alpha = 0.1f))

            Text(
                text = "Test Without Physical Glasses (MockDeviceKit)",
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
            )
            Text(
                text = "Simulates paired Ray-Ban Meta glasses using your Android phone's back camera so you can test the full DAT → Gemini Live video & voice pipeline immediately.",
                color = Color(0xFF9CA3AF),
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )

            if (uiState.mockDevice.isPaired) {
                Button(
                    onClick = {
                        onSimulateVoiceLaunch()
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2563EB)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Simulate \"Hey Meta\" Voice Launch")
                }
                Button(
                    onClick = onDisableMockMode,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7F1D1D)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Disable Mock Ray-Ban Meta")
                }
            } else {
                Button(
                    onClick = onEnableMockPhoneCamera,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Enable Mock Ray-Ban Meta (Phone Camera)")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}
