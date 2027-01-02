package com.agy.core

import android.util.Log
import com.agy.util.SensitiveDataRedactor
import java.io.BufferedWriter
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets

/** Buffered, in-session rotating log writer under `files/logs/`. */
object CoreLogWriter {
    private const val TAG = "CoreLogWriter"
    const val DEFAULT_MAX_BYTES = 1_500_000L
    const val STDERR_MAX_BYTES = 512_000L
    private const val BUFFER_CHARS = 8192
    private const val FLUSH_LINE_INTERVAL = 16
    private const val FLUSH_TIME_INTERVAL_MS = 1000L

    class RotatingWriter internal constructor(
        filesDir: File,
        private val filename: String,
        private val maxBytes: Long,
        private val capSingleSession: Boolean,
    ) : Closeable {
        private val dir = File(filesDir, "logs")
        private var writer: BufferedWriter? = null
        private var currentFileBytes = 0L
        private var sessionBytes = 0L
        private var pendingLines = 0
        private var lastFlushMs = System.currentTimeMillis()
        private var closed = false

        init {
            openUnderlying()
        }

        private fun openUnderlying() {
            try {
                if (!dir.exists()) dir.mkdirs()
                val logFile = File(dir, filename)
                if (logFile.exists() && logFile.length() >= maxBytes) rotateFile(logFile)
                currentFileBytes = if (logFile.exists()) logFile.length() else 0L
                writer = BufferedWriter(
                    OutputStreamWriter(FileOutputStream(logFile, true), StandardCharsets.UTF_8),
                    BUFFER_CHARS,
                )
            } catch (e: Exception) {
                Log.w(TAG, "cannot open log $filename", e)
                writer = null
            }
        }

        private fun rotateFile(logFile: File) {
            val oldLog = File(dir, "$filename.old")
            if (oldLog.exists()) oldLog.delete()
            logFile.renameTo(oldLog)
        }

        @Synchronized
        fun writeRedactedLine(safeLine: String?) {
            if (closed || writer == null || safeLine == null) return
            if (capSingleSession && sessionBytes >= maxBytes) return
            try {
                val lineLen = safeLine.length + 1L
                if (!capSingleSession && currentFileBytes + lineLen > maxBytes) {
                    writer?.flush()
                    writer?.close()
                    writer = null
                    rotateFile(File(dir, filename))
                    openUnderlying()
                    if (writer == null) return
                }
                val w = writer ?: return
                w.write(safeLine)
                w.write('\n'.code)
                currentFileBytes += lineLen
                sessionBytes += lineLen
                pendingLines++
                val now = System.currentTimeMillis()
                if (pendingLines >= FLUSH_LINE_INTERVAL || (now - lastFlushMs) >= FLUSH_TIME_INTERVAL_MS) {
                    w.flush()
                    pendingLines = 0
                    lastFlushMs = now
                }
            } catch (_: Exception) {
            }
        }

        fun writeLine(rawLine: String?) {
            rawLine ?: return
            writeRedactedLine(SensitiveDataRedactor.redactLine(rawLine))
            flushQuietly()
        }

        @Synchronized
        fun flushQuietly() {
            val w = writer ?: return
            if (!closed) {
                try {
                    w.flush()
                    pendingLines = 0
                    lastFlushMs = System.currentTimeMillis()
                } catch (_: IOException) {
                }
            }
        }

        @Synchronized
        override fun close() {
            if (closed) return
            closed = true
            writer?.let { w ->
                try {
                    w.flush()
                } catch (_: Exception) {
                }
                try {
                    w.close()
                } catch (_: Exception) {
                }
                writer = null
            }
        }
    }

    @JvmStatic
    fun open(filesDir: File): RotatingWriter = RotatingWriter(filesDir, "core.log", DEFAULT_MAX_BYTES, false)

    @JvmStatic
    fun open(filesDir: File, filename: String, maxBytes: Long): RotatingWriter =
        RotatingWriter(filesDir, filename, maxBytes, filename == "core_stderr.log")

    @JvmStatic
    fun writeLine(log: RotatingWriter?, line: String?) {
        log?.writeLine(line)
    }

    @JvmStatic
    fun writeRedactedLine(log: RotatingWriter?, safeLine: String?) {
        log?.writeRedactedLine(safeLine)
    }

    @JvmStatic
    fun closeQuietly(writer: Closeable?) {
        try {
            writer?.close()
        } catch (_: Exception) {
        }
    }
}
