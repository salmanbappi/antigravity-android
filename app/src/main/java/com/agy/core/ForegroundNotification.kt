package com.agy.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import com.agy.ui.MainActivity

/** Builds and updates the low-importance ongoing core notification. */
object ForegroundNotification {
    const val NOTIFICATION_ID = 1001
    const val CHANNEL_ID = "core_channel"

    @JvmStatic
    fun start(service: Service) {
        val manager = service.getSystemService(Service.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
            val channel = NotificationChannel(CHANNEL_ID, "Core", NotificationManager.IMPORTANCE_LOW)
            manager.createNotificationChannel(channel)
        }
        val notification = build(service, "Core running")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            service.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            service.startForeground(NOTIFICATION_ID, notification)
        }
    }

    @JvmStatic
    fun update(service: Service, status: String) {
        val manager = service.getSystemService(Service.NOTIFICATION_SERVICE) as? NotificationManager
        manager?.notify(NOTIFICATION_ID, build(service, status))
    }

    private fun createLaunchIntent(service: Service): PendingIntent {
        val intent = Intent(service, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_NEW_TASK,
            )
        }
        var flags = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) flags = flags or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(service, NOTIFICATION_ID, intent, flags)
    }

    @Suppress("DEPRECATION")
    private fun build(service: Service, status: String): Notification {
        var icon = service.resources.getIdentifier("ic_notification", "drawable", service.packageName)
        if (icon == 0) icon = android.R.drawable.stat_notify_sync
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(service, CHANNEL_ID)
        } else {
            Notification.Builder(service)
        }
        return builder
            .setContentTitle("Antigravity")
            .setContentText(status)
            .setSmallIcon(icon)
            .setContentIntent(createLaunchIntent(service))
            .setOngoing(true)
            .build()
    }
}
