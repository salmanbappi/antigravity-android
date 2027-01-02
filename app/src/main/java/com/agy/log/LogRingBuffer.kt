package com.agy.log

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.ArrayDeque

/** Thread-safe circular ring buffer for execution logs and telemetry. */
class LogRingBuffer @JvmOverloads constructor(
    capacity: Int = DEFAULT_CAPACITY,
) {
    class LogEntry(
        @JvmField val timestamp: Long,
        channel: String?,
        level: String?,
        text: String?,
    ) {
        @JvmField val channel: String = channel ?: "core"
        @JvmField val level: String = level ?: "INFO"
        @JvmField val text: String = text ?: ""

        fun toJson(): JSONObject {
            val obj = JSONObject()
            try {
                obj.put("time", timestamp)
                obj.put("channel", channel)
                obj.put("level", level)
                obj.put("msg", text)
            } catch (_: JSONException) {
            }
            return obj
        }
    }

    private val capacity: Int = capacity.coerceAtLeast(50)
    private val buffer: ArrayDeque<LogEntry> = ArrayDeque(this.capacity)

    @Synchronized
    fun append(channel: String?, level: String?, text: String?) {
        if (buffer.size >= capacity) {
            buffer.removeFirst()
        }
        buffer.addLast(LogEntry(System.currentTimeMillis(), channel, level, text))
    }

    @Synchronized
    fun appendLine(line: String?) {
        if (line == null || line.trim().isEmpty()) return
        val level = when {
            line.contains("[ERROR]") || line.contains("ERROR:") || line.startsWith("E ") -> "ERROR"
            line.contains("[WARN]") || line.contains("WARNING:") || line.startsWith("W ") -> "WARN"
            line.contains("[DEBUG]") || line.startsWith("D ") -> "DEBUG"
            else -> "INFO"
        }
        append("core", level, line)
    }

    @Synchronized
    fun getRecent(maxCount: Int): List<LogEntry> {
        val size = buffer.size
        if (size == 0) return ArrayList(0)
        val count = maxCount.coerceAtLeast(1).coerceAtMost(size)
        val skip = size - count
        val result = ArrayList<LogEntry>(count)
        var idx = 0
        for (entry in buffer) {
            if (idx++ >= skip) result.add(entry)
        }
        return result
    }

    @Synchronized
    fun getSince(sinceTimestamp: Long): List<LogEntry> =
        buffer.filter { it.timestamp > sinceTimestamp }

    companion object {
        const val DEFAULT_CAPACITY = 500

        @JvmStatic
        fun toJsonArray(entries: List<LogEntry>?): JSONArray {
            val arr = JSONArray()
            entries?.forEach { arr.put(it.toJson()) }
            return arr
        }
    }
}
