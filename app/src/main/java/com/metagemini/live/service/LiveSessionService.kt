package com.metagemini.live.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.metagemini.live.MainActivity
import com.metagemini.live.glasses.DatSessionExitRegistry

class LiveSessionService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var sessionMode: String = MODE_GEMINI

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForegroundAndRelease()
            stopSelf()
            return START_NOT_STICKY
        }

        sessionMode = intent?.getStringExtra(EXTRA_MODE) ?: MODE_GEMINI
        val notification = buildNotification()
        if (!promoteToForeground(notification)) {
            Log.w(TAG, "Unable to promote LiveSessionService to foreground; stopping service")
            _foregroundStartError.value = "Could not keep Meeting Preview / Live session running in the foreground. Allow Bluetooth and notifications, then retry."
            releaseWakeLock()
            stopSelf()
            return START_NOT_STICKY
        }

        _foregroundStartError.value = null
        acquireWakeLock()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.i(TAG, "onTaskRemoved; tearing down DAT session before process death")
        DatSessionExitRegistry.teardown("task-removed")
        stopForegroundAndRelease()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        stopForegroundAndRelease()
        super.onDestroy()
    }

    private fun promoteToForeground(notification: Notification): Boolean {
        val wantsMicrophone = sessionMode != MODE_MEETING
        val hasMic = wantsMicrophone && ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED

        val hasBluetoothConnect = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val desiredType = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                var type = 0
                if (hasMic) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                if (hasBluetoothConnect) {
                    type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                }
                type
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                if (hasMic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
            }
            else -> 0
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && desiredType == 0) {
            Log.w(TAG, "Missing RECORD_AUDIO and BLUETOOTH_CONNECT; cannot start typed foreground service")
            return false
        }

        return try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, desiredType)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "startForeground failed with type=$desiredType, retrying microphone-only if available", e)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic) {
                try {
                    ServiceCompat.startForeground(
                        this,
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                    )
                    true
                } catch (fallbackError: SecurityException) {
                    Log.e(TAG, "Fallback microphone-only startForeground failed", fallbackError)
                    false
                }
            } else {
                false
            }
        }
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Gemini Live Session",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Keeps Meta Glasses sessions active when the screen is off"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val meeting = sessionMode == MODE_MEETING
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(if (meeting) "Meeting Preview Active" else "Gemini Live Session Active")
            .setContentText(
                if (meeting) {
                    "Glasses camera preview / USB stream stays up with screen off"
                } else {
                    "Voice & glasses connection active with screen off"
                },
            )
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun acquireWakeLock() {
        val existing = wakeLock
        if (existing != null && existing.isHeld) return

        val powerManager = getSystemService(PowerManager::class.java) ?: return
        val lock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            WAKE_LOCK_TAG,
        ).apply {
            setReferenceCounted(false)
        }
        runCatching {
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLock = lock
        }.onFailure { err ->
            Log.w(TAG, "Failed to acquire PARTIAL_WAKE_LOCK", err)
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock
        wakeLock = null
        if (lock != null && lock.isHeld) {
            runCatching { lock.release() }
        }
    }

    private fun stopForegroundAndRelease() {
        releaseWakeLock()
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    companion object {
        private const val TAG = "LiveSessionService"
        private const val CHANNEL_ID = "gemini_live_session"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START = "com.metagemini.live.action.START_LIVE_SESSION"
        private const val ACTION_STOP = "com.metagemini.live.action.STOP_LIVE_SESSION"
        private const val WAKE_LOCK_TAG = "MetaGeminiLive:LiveSessionWakeLock"
        private const val WAKE_LOCK_TIMEOUT_MS = 4L * 60L * 60L * 1000L
        const val EXTRA_MODE = "session_mode"
        const val MODE_GEMINI = "gemini"
        const val MODE_MEETING = "meeting"

        private val _foregroundStartError = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
        val foregroundStartError: kotlinx.coroutines.flow.StateFlow<String?> = _foregroundStartError

        fun start(context: Context, mode: String = MODE_GEMINI): Boolean {
            val appContext = context.applicationContext
            if (mode == MODE_MEETING &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.BLUETOOTH_CONNECT,
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                _foregroundStartError.value = "Bluetooth permission is required for Meeting Preview."
                return false
            }
            val intent = Intent(appContext, LiveSessionService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_MODE, mode)
            return runCatching {
                ContextCompat.startForegroundService(appContext, intent)
                true
            }.onFailure { err ->
                Log.e(TAG, "Failed to start LiveSessionService", err)
                _foregroundStartError.value = err.message ?: "Failed to start foreground service"
            }.getOrDefault(false)
        }

        fun stop(context: Context) {
            val appContext = context.applicationContext
            val intent = Intent(appContext, LiveSessionService::class.java)
            runCatching {
                appContext.stopService(intent)
            }.onFailure { err ->
                Log.w(TAG, "Failed to stop LiveSessionService", err)
            }
        }
    }
}
