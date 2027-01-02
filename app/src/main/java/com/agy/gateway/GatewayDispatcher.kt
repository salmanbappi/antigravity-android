package com.agy.gateway

import android.content.Context
import com.agy.gateway.handlers.BrowserHandler
import com.agy.gateway.handlers.ClipboardHandler
import com.agy.gateway.handlers.DeviceHandler
import com.agy.gateway.handlers.ExecHandler
import com.agy.gateway.handlers.NotificationHandler
import com.agy.gateway.handlers.PowerHandler
import com.agy.log.CommandHistory
import com.agy.log.CrashRecorder
import com.agy.log.LogRingBuffer
import com.agy.shell.RootBridge
import com.agy.shell.ShizukuBridge
import org.json.JSONObject

/** Dispatches incoming JSON commands from the environment layer to specialized handlers. */
class GatewayDispatcher(context: Context, private val logBuffer: LogRingBuffer) {
    private val notificationHandler = NotificationHandler(context)
    private val browserHandler = BrowserHandler(context)
    private val powerHandler = PowerHandler(context)
    private val clipboardHandler = ClipboardHandler(context)
    private val deviceHandler = DeviceHandler(context)
    val commandHistory = CommandHistory()
    private val rootBridge = RootBridge.getShared(context)
    private val shizukuBridge = ShizukuBridge(context)
    private val execHandler = ExecHandler(context, commandHistory, logBuffer)

    fun dispatch(command: String, payload: JSONObject?): JSONObject {
        val body = payload ?: JSONObject()
        return when (command) {
            "notify" -> notificationHandler.handle(body)
            "open_url" -> browserHandler.handle(body)
            "wakelock" -> powerHandler.handle(body)
            "clipboard", "clipboard_set" -> clipboardHandler.handle(body)
            "system_info" -> deviceHandler.handleSystemInfo()
            "vibrate" -> deviceHandler.handleVibrate(body)
            "toast" -> deviceHandler.handleToast(body)
            "logs" -> JSONObject().apply {
                try {
                    val tail = body.optInt("tail", 50)
                    put("ok", true)
                    put("logs", LogRingBuffer.toJsonArray(logBuffer.getRecent(tail)))
                } catch (_: Exception) {
                }
            }
            "exec" -> execHandler.handle(body)
            "root_status" -> JSONObject().apply {
                try {
                    val refresh = body.optBoolean("refresh", false)
                    val info = rootBridge.probe(refresh)
                    put("ok", true)
                    put("root", info.toJson())
                    put("shizukuAvailable", shizukuBridge.isAvailable())
                } catch (e: Exception) {
                    try {
                        put("ok", false)
                        put("error", e.message)
                    } catch (_: Exception) {
                    }
                }
            }
            "commands" -> JSONObject().apply {
                try {
                    val limit = body.optInt("limit", 20)
                    put("ok", true)
                    put("commands", CommandHistory.toJsonArray(commandHistory.getRecent(limit)))
                } catch (_: Exception) {
                }
            }
            "command_get" -> JSONObject().apply {
                try {
                    val id = body.optString("id", "")
                    val rec = commandHistory.getById(id)
                    put("ok", rec != null)
                    put("command", rec?.toJson() ?: JSONObject.NULL)
                } catch (_: Exception) {
                }
            }
            "crash" -> JSONObject().apply {
                try {
                    put("ok", true)
                    put("crash", CrashRecorder.getLatestCrash() ?: JSONObject.NULL)
                } catch (_: Exception) {
                }
            }
            else -> JSONObject().apply {
                try {
                    put("ok", false)
                    put("error", "unknown command: $command")
                } catch (_: Exception) {
                }
            }
        }
    }

    fun releaseResources() {
        powerHandler.releaseAll()
    }
}
