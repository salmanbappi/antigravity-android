package com.agy.gateway.handlers

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.agy.ui.MainActivity
import org.json.JSONObject

/** Handles native Android notifications (title, message, progress, channels, cancel). */
class NotificationHandler(context: Context) {
    private val context: Context = context.applicationContext
    private val manager: NotificationManager? =
        this.context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager

    init {
        initChannels(manager)
    }

    @Suppress("DEPRECATION")
    fun handle(payload: JSONObject): JSONObject {
        val resp = JSONObject()
        try {
            val action = payload.optString("action", "post")
            val tag = payload.optString("tag", "agy_task")
            val id = payload.optInt("id", (System.currentTimeMillis() % 100000).toInt())

            if (action.equals("cancel", ignoreCase = true)) {
                manager?.cancel(tag, id)
                resp.put("ok", true)
                resp.put("cancelled", true)
                return resp
            }

            val title = payload.optString("title", "Antigravity")
            val message = payload.optString("message", "")
            val progress = payload.optInt("progress", -1)
            val ongoing = payload.optBoolean("ongoing", false)
            val channel = payload.optString("channel", CHANNEL_TASKS)

            val nm = manager
            if (nm == null) {
                resp.put("ok", false)
                resp.put("error", "NotificationManager unavailable")
                return resp
            }

            var icon = context.resources.getIdentifier("ic_notification", "drawable", context.packageName)
            if (icon == 0) icon = android.R.drawable.ic_dialog_info

            val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Notification.Builder(context, channel)
            } else {
                Notification.Builder(context)
            }
            builder.setContentTitle(title)
                .setContentText(message)
                .setSmallIcon(icon)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .setContentIntent(createLaunchPendingIntent(context, id))

            if (progress >= 0) {
                builder.setProgress(100, progress.coerceIn(0, 100), false)
            } else if ("indeterminate".equals(payload.optString("progress_mode"), ignoreCase = true)) {
                builder.setProgress(0, 0, true)
            }

            nm.notify(tag, id, builder.build())
            resp.put("ok", true)
            resp.put("tag", tag)
            resp.put("id", id)
        } catch (e: Exception) {
            Log.w(TAG, "Notification error: ${e.message}")
            try {
                resp.put("ok", false)
                resp.put("error", e.message)
            } catch (_: Exception) {
            }
        }
        return resp
    }

    companion object {
        private const val TAG = "NotificationHandler"
        const val CHANNEL_TASKS = "agy_tasks"
        const val CHANNEL_ALERTS = "agy_alerts"
        const val EXTRA_CONVERSATION_ID = "com.agy.extra.CONVERSATION_ID"
        private const val ACTION_OPEN_CONVERSATION = "com.agy.action.OPEN_CONVERSATION"
        private const val AGENT_NOTIFY_ID = 45170

        @JvmStatic
        fun ensureChannels(context: Context?) {
            context ?: return
            try {
                val nm = context.applicationContext
                    .getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                initChannels(nm)
            } catch (e: Exception) {
                Log.w(TAG, "ensureChannels error: ${e.message}")
            }
        }

        private fun initChannels(manager: NotificationManager?) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && manager != null) {
                val tasks = NotificationChannel(
                    CHANNEL_TASKS,
                    "Antigravity Tasks",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = "Notifications for ongoing AI agent and environment tasks"
                }
                manager.createNotificationChannel(tasks)

                val alerts = NotificationChannel(
                    CHANNEL_ALERTS,
                    "Antigravity Alerts",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "High-priority alerts for agent replies, completions, and approvals"
                    enableVibration(true)
                    enableLights(true)
                    setShowBadge(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    try {
                        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                        if (soundUri != null) {
                            val attrs = AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build()
                            setSound(soundUri, attrs)
                        }
                    } catch (_: Exception) {
                    }
                }
                manager.createNotificationChannel(alerts)
            }
        }

        private fun createLaunchPendingIntent(
            ctx: Context,
            requestCode: Int,
            conversationId: String? = null,
        ): PendingIntent {
            val intent = Intent(ctx, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_NEW_TASK,
                )
                if (!conversationId.isNullOrBlank()) {
                    action = ACTION_OPEN_CONVERSATION
                    putExtra(EXTRA_CONVERSATION_ID, conversationId.trim())
                }
            }
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                flags = flags or PendingIntent.FLAG_IMMUTABLE
            }
            return PendingIntent.getActivity(ctx, requestCode, intent, flags)
        }

        @JvmStatic
        fun openNotificationSettings(context: Context?) {
            context ?: return
            val appCtx = context.applicationContext
            try {
                val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                        putExtra(Settings.EXTRA_APP_PACKAGE, appCtx.packageName)
                    }
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:${appCtx.packageName}")
                    }
                }.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appCtx.startActivity(intent)
            } catch (e: Exception) {
                Log.w(TAG, "openNotificationSettings error: ${e.message}")
            }
        }

        @JvmStatic
        @JvmOverloads
        @Suppress("DEPRECATION")
        fun postAgentAlert(
            context: Context?,
            tag: String?,
            title: String?,
            message: String?,
            conversationId: String? = null,
            silent: Boolean = false,
        ) {
            context ?: return
            try {
                val appCtx = context.applicationContext
                val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                initChannels(nm)
                var icon = appCtx.resources.getIdentifier("ic_notification", "drawable", appCtx.packageName)
                if (icon == 0) icon = android.R.drawable.ic_dialog_info

                val safeConv = conversationId?.trim()?.takeIf { it.isNotEmpty() }
                val safeTag = when {
                    safeConv != null -> "agy_agent_$safeConv"
                    !tag.isNullOrBlank() -> tag.trim()
                    else -> "agy_agent_event"
                }
                val notifyId = if (safeConv != null) {
                    AGENT_NOTIFY_ID + 1 + ((safeConv.hashCode() and 0x7fffffff) % 10000)
                } else {
                    AGENT_NOTIFY_ID
                }
                val safeTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: "Antigravity"
                val safeMsg = message?.trim()?.takeIf { it.isNotEmpty() } ?: "Agent update ready"

                val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Notification.Builder(appCtx, CHANNEL_ALERTS)
                } else {
                    Notification.Builder(appCtx)
                }
                builder.setContentTitle(safeTitle)
                    .setContentText(safeMsg)
                    .setSmallIcon(icon)
                    .setAutoCancel(true)
                    .setWhen(System.currentTimeMillis())
                    .setShowWhen(true)
                    .setOnlyAlertOnce(silent)
                    .setContentIntent(createLaunchPendingIntent(appCtx, notifyId, safeConv))
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    builder.setCategory(Notification.CATEGORY_MESSAGE)
                        .setVisibility(Notification.VISIBILITY_PUBLIC)
                }
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                    builder.setPriority(Notification.PRIORITY_HIGH)
                    if (!silent) builder.setDefaults(Notification.DEFAULT_ALL)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                    builder.setStyle(Notification.BigTextStyle().bigText(safeMsg))
                }
                nm.notify(safeTag, notifyId, builder.build())
            } catch (e: Exception) {
                Log.w(TAG, "postAgentAlert error: ${e.message}")
            }
        }
    }
}
