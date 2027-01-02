package com.agy.gateway

import android.content.Context
import android.system.Os
import android.util.Log
import com.agy.core.WakeLockHolder
import com.agy.log.CommandHistory
import com.agy.log.CrashRecorder
import com.agy.log.LogRingBuffer
import com.agy.util.AtomicFileWriter
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Lightweight embedded HTTP Server listening strictly on 127.0.0.1:45160.
 * Zero external dependencies; exposes the authenticated Android System Gateway
 * to the local Linux/agent layer via a per-boot 0600 bearer token.
 */
class SystemGatewayServer @JvmOverloads constructor(
    private val context: Context,
    private val logBuffer: LogRingBuffer,
    private var port: Int = DEFAULT_PORT,
) {
    private val dispatcher = GatewayDispatcher(context, logBuffer)
    private val executor = Executors.newFixedThreadPool(6)

    @Volatile
    private var authToken: String? = null

    @Volatile
    private var running = false
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Synchronized
    fun start() {
        if (running) return
        running = true
        val token = generateToken()
        authToken = token
        writeTokenFile(token)

        acceptThread = Thread({
            try {
                serverSocket = try {
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 50)
                    }
                } catch (_: IOException) {
                    Log.w(TAG, "Port $port in use, trying fallback ${port + 2}")
                    port += 2
                    ServerSocket().apply {
                        reuseAddress = true
                        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 50)
                    }
                }
                Log.i(TAG, "System Gateway listening on http://127.0.0.1:$port/gateway")
                try {
                    val pFile = File(context.filesDir, "logs/gateway.port")
                    pFile.parentFile?.mkdirs()
                    AtomicFileWriter.writeText(pFile, "$port\n")
                } catch (_: Throwable) {
                }

                val ss = serverSocket
                while (running && ss != null && !ss.isClosed) {
                    try {
                        val client = ss.accept()
                        client.soTimeout = 3000
                        executor.submit { handleClient(client) }
                    } catch (_: Exception) {
                        if (!running) break
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Gateway server bind failed on port $port: ${e.message}")
            }
        }, "AgyGatewayServer").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        acceptThread?.interrupt()
        dispatcher.releaseResources()
        executor.shutdownNow()
        deleteQuietly(File(context.filesDir, "logs/gateway.token"))
        deleteQuietly(File(context.filesDir, "logs/gateway.port"))
        authToken = null
        Log.i(TAG, "System Gateway stopped.")
    }

    private fun handleClient(client: Socket) {
        try {
            client.use { sock ->
                BufferedInputStream(sock.getInputStream(), 8192).use { input ->
                    sock.getOutputStream().use { out ->
                        val reqLine = readHeaderLine(input) ?: return
                        val parts = reqLine.split(" ")
                        if (parts.size < 2) return
                        val method = parts[0].uppercase(Locale.US)
                        val path = parts[1]

                        var contentLength = 0
                        var headerToken: String? = null
                        while (true) {
                            val line = readHeaderLine(input) ?: break
                            if (line.isEmpty()) break
                            val lower = line.lowercase(Locale.US)
                            when {
                                lower.startsWith("content-length:") ->
                                    contentLength = line.substring(15).trim().toInt()
                                lower.startsWith("x-agy-token:") ->
                                    headerToken = line.substring(12).trim()
                                lower.startsWith("authorization:") && headerToken == null -> {
                                    val value = line.substring(14).trim()
                                    if (value.regionMatches(0, "Bearer ", 0, 7, ignoreCase = true)) {
                                        headerToken = value.substring(7).trim()
                                    }
                                }
                            }
                        }

                        if (contentLength < 0) {
                            writeError(out, 400, "Bad Request", "invalid content-length")
                            return
                        }
                        if (contentLength > MAX_BODY_BYTES) {
                            writeError(out, 413, "Payload Too Large", "payload too large")
                            return
                        }
                        if (!isAuthorized(headerToken)) {
                            writeError(out, 401, "Unauthorized", "unauthorized")
                            return
                        }

                        var statusCode = 200
                        var statusReason = "OK"
                        val responseJson: JSONObject = when {
                            path.startsWith("/gateway/status") -> JSONObject().apply {
                                put("ok", true)
                                put("status", "online")
                                put("port", port)
                            }
                            path.startsWith("/gateway/logs") -> JSONObject().apply {
                                put("ok", true)
                                put("logs", LogRingBuffer.toJsonArray(logBuffer.getRecent(50)))
                            }
                            path.startsWith("/gateway/commands") -> JSONObject().apply {
                                put("ok", true)
                                put("commands", CommandHistory.toJsonArray(dispatcher.commandHistory.getRecent(20)))
                            }
                            path.startsWith("/gateway/crash") -> JSONObject().apply {
                                put("ok", true)
                                put("crash", CrashRecorder.getLatestCrash() ?: JSONObject.NULL)
                            }
                            method == "POST" && path.startsWith("/gateway") -> {
                                val bodyStr = readFixedBody(input, contentLength)
                                val req = if (bodyStr.isNotEmpty()) JSONObject(bodyStr) else JSONObject()
                                val cmd = req.optString("command", "")
                                val payload = req.optJSONObject("payload")
                                WakeLockHolder.getShared().acquireRef(context, "gateway")
                                try {
                                    dispatcher.dispatch(cmd, payload)
                                } finally {
                                    WakeLockHolder.getShared().releaseRef("gateway")
                                }
                            }
                            else -> {
                                statusCode = 404
                                statusReason = "Not Found"
                                JSONObject().apply {
                                    put("ok", false)
                                    put("error", "not found")
                                }
                            }
                        }
                        writeJsonResponse(out, statusCode, statusReason, responseJson)
                    }
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "client error: ${e.message}")
        }
    }

    @Throws(IOException::class)
    private fun readFixedBody(input: InputStream, contentLength: Int): String {
        if (contentLength <= 0) return ""
        val payloadBytes = ByteArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val r = input.read(payloadBytes, read, contentLength - read)
            if (r == -1) break
            read += r
        }
        if (read < contentLength) {
            throw IOException("Unexpected EOF while reading body: expected $contentLength, got $read")
        }
        return String(payloadBytes, StandardCharsets.UTF_8)
    }

    private fun isAuthorized(candidate: String?): Boolean {
        val expected = authToken
        if (expected.isNullOrEmpty() || candidate.isNullOrEmpty()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(StandardCharsets.UTF_8),
            candidate.toByteArray(StandardCharsets.UTF_8),
        )
    }

    private fun writeTokenFile(token: String) {
        val tokenFile = File(context.filesDir, "logs/gateway.token")
        val dir = tokenFile.parentFile
        if (dir != null && !dir.exists()) dir.mkdirs()
        val tmpFile = File(dir, "gateway.token.tmp")
        try {
            deleteQuietly(tmpFile)
            if (!tmpFile.createNewFile()) deleteQuietly(tmpFile)
            enforceOwnerOnlyPermissions(tmpFile)
            FileOutputStream(tmpFile).use { fos ->
                fos.write("$token\n".toByteArray(StandardCharsets.UTF_8))
                fos.flush()
                fos.fd.sync()
            }
            enforceOwnerOnlyPermissions(tmpFile)
            if (!tmpFile.renameTo(tokenFile)) {
                deleteQuietly(tokenFile)
                if (!tmpFile.renameTo(tokenFile)) {
                    FileOutputStream(tokenFile).use { fos ->
                        fos.write("$token\n".toByteArray(StandardCharsets.UTF_8))
                        fos.flush()
                    }
                    deleteQuietly(tmpFile)
                }
            }
            enforceOwnerOnlyPermissions(tokenFile)
        } catch (t: Throwable) {
            deleteQuietly(tmpFile)
            Log.w(TAG, "failed to write gateway token file: ${t.message}")
        }
    }

    companion object {
        private const val TAG = "SystemGateway"
        const val DEFAULT_PORT = 45160
        private const val MAX_HEADER_LINE_BYTES = 8192
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024

        private fun enforceOwnerOnlyPermissions(file: File?) {
            if (file == null || !file.exists()) return
            try {
                Os.chmod(file.absolutePath, 384) // 0600
            } catch (_: Throwable) {
            }
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }

        private fun generateToken(): String {
            val random = ByteArray(32)
            SecureRandom().nextBytes(random)
            val hex = "0123456789abcdef".toCharArray()
            val out = CharArray(random.size * 2)
            for (i in random.indices) {
                val v = random[i].toInt() and 0xff
                out[i * 2] = hex[v ushr 4]
                out[i * 2 + 1] = hex[v and 0x0f]
            }
            return String(out)
        }

        @Throws(IOException::class)
        private fun writeError(out: OutputStream, code: Int, reason: String, message: String) {
            val err = JSONObject().apply {
                try {
                    put("ok", false)
                    put("error", message)
                } catch (_: Exception) {
                }
            }
            writeJsonResponse(out, code, reason, err)
        }

        @Throws(IOException::class)
        private fun writeJsonResponse(out: OutputStream, code: Int, reason: String, body: JSONObject) {
            val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
            val header = "HTTP/1.1 $code $reason\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            out.write(header.toByteArray(StandardCharsets.UTF_8))
            out.write(bytes)
            out.flush()
        }

        private fun deleteQuietly(f: File?) {
            if (f != null && f.exists()) f.delete()
        }

        @Throws(IOException::class)
        private fun readHeaderLine(input: InputStream): String? {
            val baos = ByteArrayOutputStream()
            var b: Int
            while (input.read().also { b = it } != -1) {
                if (b == '\r'.code) continue
                if (b == '\n'.code) break
                if (baos.size() >= MAX_HEADER_LINE_BYTES) {
                    throw IOException("HTTP header line exceeded limit of $MAX_HEADER_LINE_BYTES bytes")
                }
                baos.write(b)
            }
            if (b == -1 && baos.size() == 0) return null
            return baos.toString("UTF-8")
        }
    }
}
