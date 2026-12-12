package com.rnnclip.rnndrive

// RnnDrive foreground service keeping transfers alive with a progress
// notification. Re-implementation of the surface Rust calls via JNI:
// startService(Context), stopService(Context),
// updateService(Context, active, progressPercent, speedBytesPerSec, paused).
// No method may throw across the JNI boundary.

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.annotation.Keep
import androidx.core.app.NotificationCompat

@Keep
class UploadForegroundService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val active = intent?.getIntExtra(EXTRA_ACTIVE, 0) ?: 0
            val progress = intent?.getIntExtra(EXTRA_PROGRESS, 0) ?: 0
            val speed = intent?.getLongExtra(EXTRA_SPEED, 0L) ?: 0L
            val paused = intent?.getBooleanExtra(EXTRA_PAUSED, false) ?: false
            val notification = buildNotification(this, active, progress, speed, paused)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (_: Throwable) {
            try {
                stopSelf()
            } catch (_: Throwable) {
            }
        }
        return START_STICKY
    }

    companion object {
        private const val CHANNEL_ID = "rnndrive_transfers"
        private const val NOTIFICATION_ID = 4201
        private const val EXTRA_ACTIVE = "active"
        private const val EXTRA_PROGRESS = "progress"
        private const val EXTRA_SPEED = "speed"
        private const val EXTRA_PAUSED = "paused"

        private fun ensureChannel(context: Context) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE)
                        as? NotificationManager ?: return
                    if (manager.getNotificationChannel(CHANNEL_ID) == null) {
                        manager.createNotificationChannel(
                            NotificationChannel(
                                CHANNEL_ID,
                                "Transfer RnnDrive",
                                NotificationManager.IMPORTANCE_LOW
                            ).apply {
                                description = "Progres upload dan download RnnDrive"
                            }
                        )
                    }
                }
            } catch (_: Throwable) {
            }
        }

        private fun formatSpeed(bytesPerSec: Long): String {
            return when {
                bytesPerSec <= 0 -> ""
                bytesPerSec < 1024 -> "$bytesPerSec B/dtk"
                bytesPerSec < 1024 * 1024 ->
                    String.format("%.1f KB/dtk", bytesPerSec / 1024.0)
                else -> String.format("%.1f MB/dtk", bytesPerSec / (1024.0 * 1024.0))
            }
        }

        private fun buildNotification(
            context: Context,
            active: Int,
            progress: Int,
            speed: Long,
            paused: Boolean,
        ): Notification {
            ensureChannel(context)
            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val pendingIntent = PendingIntent.getActivity(
                context, 0, launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val title = when {
                paused -> "Transfer dijeda"
                active > 1 -> "$active transfer berjalan"
                active == 1 -> "Transfer berjalan"
                else -> "RnnDrive"
            }
            val speedText = formatSpeed(speed)
            val text = buildString {
                append("$progress%")
                if (speedText.isNotEmpty() && !paused) append(" • $speedText")
            }
            return NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload)
                .setContentIntent(pendingIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setProgress(100, progress.coerceIn(0, 100), active == 0 && !paused)
                .build()
        }

        @JvmStatic
        fun startService(context: Context?) {
            try {
                if (context == null) return
                val intent = Intent(context, UploadForegroundService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        fun stopService(context: Context?) {
            try {
                if (context == null) return
                context.stopService(Intent(context, UploadForegroundService::class.java))
            } catch (_: Throwable) {
            }
        }

        @JvmStatic
        fun updateService(
            context: Context?,
            active: Int,
            progress: Int,
            speed: Long,
            paused: Boolean,
        ) {
            try {
                if (context == null) return
                if (active <= 0 && !paused) {
                    stopService(context)
                    return
                }
                val intent = Intent(context, UploadForegroundService::class.java).apply {
                    putExtra(EXTRA_ACTIVE, active)
                    putExtra(EXTRA_PROGRESS, progress)
                    putExtra(EXTRA_SPEED, speed)
                    putExtra(EXTRA_PAUSED, paused)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (_: Throwable) {
            }
        }
    }
}
