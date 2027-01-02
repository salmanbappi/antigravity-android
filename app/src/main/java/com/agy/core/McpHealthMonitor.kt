package com.agy.core

import android.content.Context
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** Native background recovery helper for MCP servers after Android Doze or network drops. */
object McpHealthMonitor {
    private const val TAG = "McpHealthMonitor"
    private const val SERVICE_BASE = "/exa.language_server_pb.LanguageServerService/"
    private const val CONNECT_TIMEOUT_MS = 3000
    private const val READ_TIMEOUT_MS = 10000
    private const val MIN_TRIGGER_GAP_MS = 4000L
    private const val RECOVERY_LEASE_MS = 20000L
    private const val CLAIM_TTL_MS = 20000L
    private const val MAX_BACKOFF_AGE_MS = 600000L
    private const val MAX_BACKOFF_ENTRIES = 128
    private val BACKOFF_MS = longArrayOf(15000L, 30000L, 60000L, 120000L)

    private val EXECUTOR = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AgyMcpRecovery").apply { isDaemon = true }
    }
    private val IN_FLIGHT = AtomicBoolean(false)
    private val PENDING_RUN = AtomicBoolean(false)
    private val PENDING_RESET = AtomicBoolean(false)
    private val STATE_LOCK = Any()
    private val BACKOFF = ConcurrentHashMap<String, BackoffState>()
    private val IN_FLIGHT_CLAIMS = ConcurrentHashMap<String, Long>()

    @Volatile
    private var lastTriggerMs = 0L

    @Volatile
    private var lastReadyGeneration = -1

    private class BackoffState(
        val attempts: Int,
        val nextRetryAtMs: Long,
        val updatedAtMs: Long,
    )

    @JvmStatic
    fun triggerRecovery(context: Context?, resetBackoff: Boolean) {
        context ?: return
        val appContext = context.applicationContext
        val now = SystemClock.elapsedRealtime()
        if (!resetBackoff && (now - lastTriggerMs) < MIN_TRIGGER_GAP_MS && !IN_FLIGHT.get()) return
        if (CoreRuntimeState.serverUrl == null || CoreRuntimeState.csrfToken == null) return
        lastTriggerMs = now
        if (resetBackoff) PENDING_RESET.set(true)
        PENDING_RUN.set(true)
        if (!IN_FLIGHT.compareAndSet(false, true)) return
        EXECUTOR.execute { drainQueue(appContext) }
    }

    private fun drainQueue(appContext: Context) {
        try {
            while (PENDING_RUN.getAndSet(false)) {
                if (PENDING_RESET.getAndSet(false)) resetAllBackoff()
                try {
                    runRecovery(appContext)
                } catch (t: Throwable) {
                    Log.w(TAG, "MCP recovery failed: ${t.message}")
                }
            }
        } finally {
            IN_FLIGHT.set(false)
            if (PENDING_RUN.get() && IN_FLIGHT.compareAndSet(false, true)) {
                EXECUTOR.execute { drainQueue(appContext) }
            }
        }
    }

    @JvmStatic
    fun tryClaimRefresh(serverName: String?): Boolean = tryClaimRefreshInternal(serverName) != 0L

    private fun tryClaimRefreshInternal(serverName: String?): Long {
        if (serverName.isNullOrEmpty()) return 0L
        val now = SystemClock.elapsedRealtime()
        synchronized(STATE_LOCK) {
            val claimUntil = IN_FLIGHT_CLAIMS[serverName]
            if (claimUntil != null && now < claimUntil) return 0L
            val prev = BACKOFF[serverName]
            if (prev != null && now < prev.nextRetryAtMs) return 0L
            val attempts = if (prev == null) 1 else prev.attempts + 1
            val idx = (attempts - 1).coerceAtMost(BACKOFF_MS.size - 1)
            val deadline = now + CLAIM_TTL_MS
            BACKOFF[serverName] = BackoffState(attempts, now + BACKOFF_MS[idx], now)
            IN_FLIGHT_CLAIMS[serverName] = deadline
            enforceMaxEntries()
            return deadline
        }
    }

    @JvmStatic
    fun releaseRefresh(serverName: String?) {
        releaseRefreshInternal(serverName, 0L)
    }

    private fun releaseRefreshInternal(serverName: String?, expectedDeadline: Long) {
        if (serverName.isNullOrEmpty()) return
        synchronized(STATE_LOCK) {
            if (expectedDeadline == 0L) {
                IN_FLIGHT_CLAIMS.remove(serverName)
            } else if (IN_FLIGHT_CLAIMS[serverName] == expectedDeadline) {
                IN_FLIGHT_CLAIMS.remove(serverName)
            }
        }
    }

    @JvmStatic
    fun markServerReady(serverName: String?) {
        if (serverName.isNullOrEmpty()) return
        synchronized(STATE_LOCK) {
            BACKOFF.remove(serverName)
            IN_FLIGHT_CLAIMS.remove(serverName)
        }
    }

    @JvmStatic
    fun resetAllBackoff() {
        synchronized(STATE_LOCK) {
            BACKOFF.clear()
        }
    }

    @Throws(Exception::class)
    private fun runRecovery(appContext: Context) {
        val csrf = CoreRuntimeState.csrfToken
        val port = CoreRuntimeState.httpsPort
        val generation = CoreRuntimeState.readyGeneration
        if (csrf.isNullOrEmpty() || port <= 0) return
        if (generation != lastReadyGeneration) {
            synchronized(STATE_LOCK) {
                BACKOFF.clear()
                IN_FLIGHT_CLAIMS.clear()
            }
            lastReadyGeneration = generation
        }

        val sslFactory = createPinnedSslFactory(appContext)
        val baseUrl = "https://127.0.0.1:$port$SERVICE_BASE"
        WakeLockHolder.getShared().renewLease(appContext, RECOVERY_LEASE_MS)
        val statesResp = postRpc(sslFactory, "${baseUrl}GetMcpServerStates", csrf, JSONObject()) ?: return
        val states = statesResp.optJSONArray("states")
        val now = SystemClock.elapsedRealtime()
        val seenServers = HashSet<String>()
        val toRefresh = ArrayList<String>()

        if (states != null) {
            for (i in 0 until states.length()) {
                val st = states.optJSONObject(i) ?: continue
                val serverName = extractServerName(st)
                if (serverName.isEmpty()) continue
                seenServers.add(serverName)
                val rawStatus = st.opt("status")
                if (isReadyStatus(rawStatus)) {
                    markServerReady(serverName)
                    continue
                }
                if (isPendingStatus(rawStatus)) continue
                if (!isErrorStatus(rawStatus) || needsInteractiveAuth(st)) continue
                if (shouldAttempt(serverName, now)) toRefresh.add(serverName)
            }
        }

        pruneBackoff(seenServers, now)
        if (toRefresh.isEmpty()) return

        var refreshed = 0
        for (serverName in toRefresh) {
            val claimDeadline = tryClaimRefreshInternal(serverName)
            if (claimDeadline == 0L) continue
            WakeLockHolder.getShared().renewLease(appContext, RECOVERY_LEASE_MS)
            try {
                val req = JSONObject().apply {
                    put("shallow", false)
                    put("serverName", serverName)
                }
                postRpc(sslFactory, "${baseUrl}RefreshMcpServers", csrf, req)
                refreshed++
            } catch (e: Exception) {
                Log.w(TAG, "RefreshMcpServers failed for $serverName: ${e.message}")
            } finally {
                releaseRefreshInternal(serverName, claimDeadline)
            }
        }
        if (refreshed > 0) Log.i(TAG, "Refreshed $refreshed errored MCP server(s)")
    }

    private fun extractServerName(state: JSONObject): String {
        val spec = state.optJSONObject("spec")
        val fromSpec = spec?.optString("serverName", "").orEmpty()
        if (fromSpec.isNotEmpty()) return fromSpec
        val direct = state.optString("serverName", "")
        if (direct.isNotEmpty()) return direct
        return state.optString("name", "")
    }

    private fun isErrorStatus(raw: Any?): Boolean {
        if (raw is Number) return raw.toInt() == 3
        val s = raw?.toString().orEmpty()
        return s == "3" || s == "MCP_SERVER_STATUS_ERROR" || s == "ERROR"
    }

    private fun isReadyStatus(raw: Any?): Boolean {
        if (raw is Number) return raw.toInt() == 2
        val s = raw?.toString().orEmpty()
        return s == "2" || s == "MCP_SERVER_STATUS_READY" || s == "READY"
    }

    private fun isPendingStatus(raw: Any?): Boolean {
        if (raw is Number) return raw.toInt() == 1
        val s = raw?.toString().orEmpty()
        return s == "1" || s == "MCP_SERVER_STATUS_PENDING" || s == "PENDING"
    }

    private fun needsInteractiveAuth(state: JSONObject): Boolean {
        if (state.optBoolean("needsPluginSignIn", false)) return true
        val authUrl = state.optString("authUrl", "")
        return authUrl.isNotEmpty() && !state.optBoolean("hasAuthToken", false)
    }

    private fun shouldAttempt(serverName: String, now: Long): Boolean {
        synchronized(STATE_LOCK) {
            val claimUntil = IN_FLIGHT_CLAIMS[serverName]
            if (claimUntil != null && now < claimUntil) return false
            val prev = BACKOFF[serverName]
            return prev == null || now >= prev.nextRetryAtMs
        }
    }

    private fun pruneBackoff(seenServers: Set<String>?, now: Long) {
        synchronized(STATE_LOCK) {
            val it = BACKOFF.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                val removed = seenServers != null && entry.key !in seenServers
                val expired = (now - entry.value.updatedAtMs) > MAX_BACKOFF_AGE_MS
                if (removed || expired) it.remove()
            }
            val claimIt = IN_FLIGHT_CLAIMS.entries.iterator()
            while (claimIt.hasNext()) {
                if (now >= claimIt.next().value) claimIt.remove()
            }
            enforceMaxEntries()
        }
    }

    private fun enforceMaxEntries() {
        while (BACKOFF.size > MAX_BACKOFF_ENTRIES) {
            var oldestKey: String? = null
            var oldestTs = Long.MAX_VALUE
            for ((key, value) in BACKOFF) {
                if (value.updatedAtMs < oldestTs) {
                    oldestTs = value.updatedAtMs
                    oldestKey = key
                }
            }
            if (oldestKey == null) break
            BACKOFF.remove(oldestKey)
        }
    }

    @Throws(Exception::class)
    private fun postRpc(
        sslFactory: SSLSocketFactory,
        urlStr: String,
        csrf: String,
        body: JSONObject,
    ): JSONObject? {
        var conn: HttpsURLConnection? = null
        try {
            conn = (URL(urlStr).openConnection() as HttpsURLConnection).apply {
                sslSocketFactory = sslFactory
                setHostnameVerifier { hostname, _ -> hostname == "127.0.0.1" || hostname == "localhost" }
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Connect-Protocol-Version", "1")
                setRequestProperty("x-codeium-csrf-token", csrf)
            }
            val payload = body.toString().toByteArray(StandardCharsets.UTF_8)
            conn.setFixedLengthStreamingMode(payload.size)
            conn.outputStream.use { it.write(payload) }
            val status = conn.responseCode
            if (status !in 200..299) throw IOException("HTTP $status")
            val respText = readAllUtf8(conn.inputStream)
            return if (respText.isEmpty()) JSONObject() else JSONObject(respText)
        } finally {
            conn?.disconnect()
        }
    }

    @Throws(IOException::class)
    private fun readAllUtf8(input: InputStream?): String {
        input ?: return ""
        input.use { stream ->
            ByteArrayOutputStream().use { bos ->
                val buf = ByteArray(4096)
                var n: Int
                while (stream.read(buf).also { n = it } != -1) {
                    bos.write(buf, 0, n)
                }
                return String(bos.toByteArray(), StandardCharsets.UTF_8)
            }
        }
    }

    @Throws(Exception::class)
    private fun createPinnedSslFactory(appContext: Context): SSLSocketFactory {
        val trustManagers = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit

                @Throws(CertificateException::class)
                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    if (chain.isEmpty()) throw CertificateException("empty server certificate chain")
                    if (!CoreReadyProbe.matchesCert(appContext, chain[0])) {
                        throw CertificateException("core certificate digest mismatch")
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            },
        )
        return SSLContext.getInstance("TLS").apply { init(null, trustManagers, null) }.socketFactory
    }
}
