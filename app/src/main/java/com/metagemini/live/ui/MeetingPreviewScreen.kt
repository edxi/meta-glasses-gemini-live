package com.metagemini.live.ui

import android.graphics.Bitmap
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.meta.wearable.dat.camera.types.VideoQuality
import kotlinx.coroutines.delay

@Composable
fun MeetingPreviewScreen(
    uiState: LiveUiState,
    previewBitmap: Bitmap?,
    onSurfaceReady: (android.view.Surface?) -> Unit,
    onExit: () -> Unit,
    onToggleQuality: () -> Unit,
    onToggleUsbStream: () -> Unit,
) {
    var controlsVisible by remember { mutableStateOf(true) }
    var showBadge by remember { mutableStateOf(true) }

    LaunchedEffect(controlsVisible) {
        if (controlsVisible) {
            delay(3500)
            controlsVisible = false
        }
    }

    DisposableEffect(Unit) {
        onDispose { onSurfaceReady(null) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
            ) {
                controlsVisible = !controlsVisible
                showBadge = controlsVisible
            },
    ) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            onSurfaceReady(holder.surface)
                        }

                        override fun surfaceChanged(
                            holder: SurfaceHolder,
                            format: Int,
                            width: Int,
                            height: Int,
                        ) {
                            onSurfaceReady(holder.surface)
                        }

                        override fun surfaceDestroyed(holder: SurfaceHolder) {
                            onSurfaceReady(null)
                        }
                    })
                }
            },
        )

        if (previewBitmap != null) {
            Image(
                bitmap = previewBitmap.asImageBitmap(),
                contentDescription = "Meeting preview",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        AnimatedVisibility(
            visible = showBadge && uiState.glasses.frameWidth > 0,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = Color(0x99000000),
            ) {
                Text(
                    text = "${uiState.glasses.frameWidth}×${uiState.glasses.frameHeight} · ${uiState.glasses.measuredFps.toInt()} fps",
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = controlsVisible,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(20.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(22.dp),
                color = Color(0xCC111827),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ControlChip(label = "Exit", onClick = onExit)
                        ControlChip(
                            label = qualityLabel(uiState.meetingVideoQuality, uiState.meetingStreamFps),
                            onClick = onToggleQuality,
                        )
                        ControlChip(
                            label = if (uiState.usbStreamEnabled) "USB On" else "USB Stream",
                            highlighted = uiState.usbStreamEnabled,
                            onClick = onToggleUsbStream,
                        )
                    }
                    if (uiState.usbStreamEnabled) {
                        Text(
                            text = "adb forward tcp:${uiState.usbStream.port} tcp:${uiState.usbStream.port}  ·  ${uiState.usbStream.codecLabel}  ·  clients ${uiState.usbStream.clientCount}",
                            color = Color(0xFFD1D5DB),
                            fontSize = 11.sp,
                        )
                    }
                    val banner = uiState.bannerMessage ?: uiState.glasses.lastError
                    if (!banner.isNullOrBlank()) {
                        Text(text = banner, color = Color(0xFFFBBF24), fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun ControlChip(
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (highlighted) Color(0xFF0F766E) else Color(0xFF1F2937),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

private fun qualityLabel(quality: VideoQuality, fps: Int): String {
    return when (quality) {
        VideoQuality.HIGH -> "HIGH $fps"
        VideoQuality.LOW -> "LOW $fps"
        else -> "MED $fps"
    }
}
