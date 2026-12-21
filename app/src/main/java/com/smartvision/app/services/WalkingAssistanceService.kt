package com.smartvision.app.services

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
import androidx.core.app.NotificationCompat
import com.smartvision.app.MainActivity
import com.smartvision.app.R
import com.smartvision.app.guidance.GuidanceEngine
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Foreground service keeping local AI obstacle monitoring and Wi-Fi sensor sessions
 * active when the screen locks or the user switches apps, within Android OS rules.
 */
@AndroidEntryPoint
class WalkingAssistanceService : Service() {

    @Inject
    lateinit var guidanceEngine: GuidanceEngine

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            // SV-01 fix: shut down GuidanceEngine, fusion, camera, and audio when stopped via notification.
            guidanceEngine.stopWalkingAssistance(fromService = true)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        ensureNotificationChannel()
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // Idempotent cleanup if Android destroys the service directly
        guidanceEngine.stopWalkingAssistance(fromService = true)
        super.onDestroy()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "SmartVision Walking Assistance",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Active local AI and ToF obstacle awareness session"
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, WalkingAssistanceService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("SmartVision Walking Assistance Active")
            .setContentText("Monitoring surroundings locally. Supplements white cane or guide dog.")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    companion object {
        const val CHANNEL_ID = "smartvision_walking_assistance"
        const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.smartvision.app.ACTION_STOP_ASSISTANCE"
    }
}
