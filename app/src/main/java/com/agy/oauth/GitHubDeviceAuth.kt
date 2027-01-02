package com.agy.oauth

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.agy.util.SensitiveDataRedactor
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/** Direct GitHub OAuth 2.0 Device Authorization Grant (RFC 8628) client. */
object GitHubDeviceAuth {
    private const val TAG = "GitHubDeviceAuth"

    const val DEVICE_CODE_URL = "https://github.com/login/device/code"
    const val ACCESS_TOKEN_URL = "https://github.com/login/oauth/access_token"
    const val DEFAULT_VERIFICATION_URI = "https://github.com/login/device"

    const val DEFAULT_CLIENT_ID = "178c6fc778ccc68e1d6a"
    const val DEFAULT_SCOPE = "repo read:org gist workflow"
    private const val GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code"

    private const val USER_AGENT = "Antigravity-Android/GitHubDeviceAuth"
    private const val CONNECT_TIMEOUT_MS = 15000
    private const val READ_TIMEOUT_MS = 15000
    private const val MAX_RESPONSE_BYTES = 64 * 1024
    private const val MAX_DEVICE_CODE_LEN = 512
    private const val MAX_USER_CODE_LEN = 32

    private class HttpJsonResult(val statusCode: Int, val json: JSONObject?)

    @JvmStatic
    fun startDeviceFlow(scope: String?): JSONObject {
        val effectiveScope = sanitizeScope(scope)
        return try {
            val form = "client_id=${urlEncode(DEFAULT_CLIENT_ID)}&scope=${urlEncode(effectiveScope)}"
            val res = postForm(DEVICE_CODE_URL, form)
            val body = res.json
                ?: return errorJson("network_error", "Unexpected response from GitHub (HTTP ${res.statusCode})")

            val apiError = body.optString("error", "").trim()
            if (apiError.isNotEmpty()) {
                Log.w(TAG, "startDeviceFlow error=$apiError http=${res.statusCode}")
                return errorJson(apiError, body.optString("error_description", "GitHub rejected device code request"))
            }

            val deviceCode = body.optString("device_code", "").trim()
            val userCode = body.optString("user_code", "").trim()
            if (deviceCode.isEmpty() || userCode.isEmpty()) {
                Log.w(TAG, "startDeviceFlow missing fields http=${res.statusCode}")
                return errorJson("invalid_response", "GitHub did not return a device code")
            }

            val verificationUri = sanitizeVerificationUri(body.optString("verification_uri", DEFAULT_VERIFICATION_URI))
            val expiresIn = body.optInt("expires_in", 900).let { if (it <= 0) 900 else it }
            val interval = body.optInt("interval", 5).coerceAtLeast(1)

            Log.i(TAG, "startDeviceFlow started (expires_in=${expiresIn}s interval=${interval}s)")
            JSONObject().apply {
                put("ok", true)
                put("device_code", deviceCode)
                put("user_code", userCode)
                put("verification_uri", verificationUri)
                put("expires_in", expiresIn)
                put("interval", interval)
            }
        } catch (e: Exception) {
            Log.w(TAG, "startDeviceFlow failed: ${e.javaClass.simpleName}")
            errorJson("network_error", safeExceptionMessage(e))
        }
    }

    @JvmStatic
    fun pollDeviceFlow(deviceCode: String?): JSONObject {
        val trimmed = deviceCode?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_DEVICE_CODE_LEN ||
            trimmed.indexOf('\r') >= 0 || trimmed.indexOf('\n') >= 0
        ) {
            return errorJson("invalid_request", "Missing or invalid device code")
        }
        return try {
            val form = "client_id=${urlEncode(DEFAULT_CLIENT_ID)}" +
                "&device_code=${urlEncode(trimmed)}" +
                "&grant_type=${urlEncode(GRANT_TYPE)}"
            val res = postForm(ACCESS_TOKEN_URL, form)
            val body = res.json
                ?: return networkPollError("Unexpected response from GitHub (HTTP ${res.statusCode})")

            val accessToken = body.optString("access_token", "").trim()
            if (accessToken.isNotEmpty()) {
                Log.i(TAG, "pollDeviceFlow completed (token acquired)")
                return JSONObject().apply {
                    put("ok", true)
                    put("status", "complete")
                    put("access_token", accessToken)
                    put("token_type", body.optString("token_type", "bearer"))
                    put("scope", body.optString("scope", ""))
                }
            }

            val apiError = body.optString("error", "").trim()
            val errorDesc = body.optString("error_description", "").trim()
            when (apiError) {
                "authorization_pending" -> JSONObject().apply {
                    put("ok", true)
                    put("status", "pending")
                    put("error", apiError)
                }
                "slow_down" -> {
                    val nextInterval = body.optInt("interval", 0)
                    Log.i(TAG, "pollDeviceFlow slow_down${if (nextInterval > 0) " interval=${nextInterval}s" else ""}")
                    JSONObject().apply {
                        put("ok", true)
                        put("status", "slow_down")
                        put("error", apiError)
                        if (nextInterval > 0) put("interval", nextInterval)
                    }
                }
                "" -> networkPollError("Empty response from GitHub (HTTP ${res.statusCode})")
                else -> {
                    Log.i(TAG, "pollDeviceFlow terminal error=$apiError")
                    JSONObject().apply {
                        put("ok", true)
                        put("status", "error")
                        put("error", apiError)
                        put("error_description", errorDesc)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "pollDeviceFlow network failure: ${e.javaClass.simpleName}")
            networkPollError(safeExceptionMessage(e))
        }
    }

    @JvmStatic
    fun openVerificationUrl(context: Context?, verificationUri: String?): Boolean {
        context ?: return false
        return CustomTabLauncher().openInBrowser(context, sanitizeVerificationUri(verificationUri))
    }

    @JvmStatic
    fun copyUserCode(context: Context?, userCode: String?): Boolean {
        if (context == null || userCode == null) return false
        val trimmed = userCode.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_USER_CODE_LEN ||
            trimmed.indexOf('\r') >= 0 || trimmed.indexOf('\n') >= 0
        ) {
            return false
        }
        val appCtx = context.applicationContext
        Handler(Looper.getMainLooper()).post {
            try {
                val cm = appCtx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("GitHub Device Code", trimmed))
            } catch (t: Throwable) {
                Log.w(TAG, "copyUserCode failed: ${t.javaClass.simpleName}")
            }
        }
        return true
    }

    internal fun sanitizeVerificationUri(candidate: String?): String {
        candidate ?: return DEFAULT_VERIFICATION_URI
        val trimmed = candidate.trim()
        if (trimmed == DEFAULT_VERIFICATION_URI) return trimmed
        if (trimmed.startsWith("$DEFAULT_VERIFICATION_URI?")) {
            for (c in trimmed) {
                if (c.code <= 0x20 || c.code >= 0x7f || c == '@') {
                    return DEFAULT_VERIFICATION_URI
                }
            }
            return trimmed
        }
        return DEFAULT_VERIFICATION_URI
    }

    private fun sanitizeScope(scope: String?): String {
        scope ?: return DEFAULT_SCOPE
        val cleaned = scope.replace('\r', ' ').replace('\n', ' ').trim()
        return cleaned.ifEmpty { DEFAULT_SCOPE }
    }

    @Throws(IOException::class)
    private fun postForm(urlStr: String, formBody: String): HttpJsonResult {
        if (urlStr != DEVICE_CODE_URL && urlStr != ACCESS_TOKEN_URL) {
            throw IOException("Disallowed endpoint")
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = false
                doOutput = true
                useCaches = false
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val payload = formBody.toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { out ->
                out.write(payload)
                out.flush()
            }
            val status = conn.responseCode
            val stream = if (status in 200..399) conn.inputStream else conn.errorStream
            val body = readBoundedUtf8(stream, MAX_RESPONSE_BYTES)
            return HttpJsonResult(status, parseResponseBody(body))
        } finally {
            conn?.disconnect()
        }
    }

    @Throws(IOException::class)
    private fun readBoundedUtf8(stream: InputStream?, maxBytes: Int): String {
        stream ?: return ""
        stream.use { input ->
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                val allowed = read.coerceAtMost(maxBytes - total)
                if (allowed > 0) {
                    baos.write(buf, 0, allowed)
                    total += allowed
                }
                if (total >= maxBytes) break
            }
            return String(baos.toByteArray(), StandardCharsets.UTF_8)
        }
    }

    private fun parseResponseBody(body: String?): JSONObject? {
        val trimmed = body?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (trimmed.startsWith("{")) {
            return try {
                JSONObject(trimmed)
            } catch (_: Exception) {
                null
            }
        }
        if (trimmed.indexOf('=') >= 0 && !trimmed.startsWith("<")) {
            val obj = JSONObject()
            for (pair in trimmed.split("&")) {
                val eq = pair.indexOf('=')
                if (eq <= 0) continue
                try {
                    val k = URLDecoder.decode(pair.substring(0, eq), "UTF-8")
                    val v = URLDecoder.decode(pair.substring(eq + 1), "UTF-8")
                    obj.put(k, v)
                } catch (_: Exception) {
                }
            }
            return if (obj.length() > 0) obj else null
        }
        return null
    }

    @Throws(IOException::class)
    private fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun errorJson(error: String?, description: String?): JSONObject = JSONObject().apply {
        try {
            put("ok", false)
            put("error", error ?: "error")
            put("error_description", description ?: "")
        } catch (_: Exception) {
        }
    }

    private fun networkPollError(description: String?): JSONObject = JSONObject().apply {
        try {
            put("ok", false)
            put("status", "network_error")
            put("error", "network_error")
            put("error_description", description ?: "Network error")
        } catch (_: Exception) {
        }
    }

    private fun safeExceptionMessage(e: Exception?): String {
        val msg = e?.message
        if (msg.isNullOrBlank()) return "Unable to reach github.com"
        return SensitiveDataRedactor.redactLine(msg) ?: "Unable to reach github.com"
    }
}
