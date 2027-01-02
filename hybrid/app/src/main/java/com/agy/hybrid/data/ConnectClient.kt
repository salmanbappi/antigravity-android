package com.agy.hybrid.data

import com.agy.hybrid.core.CoreConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class ConnectException(
    val code: String,
    override val message: String,
) : IOException("Connect error [$code]: $message")

/**
 * Minimal OkHttp ConnectRPC JSON client targeting the local `language_server`.
 *
 * Wire format verified directly from `web/main.js`:
 *  - Unary: `application/json`, header `Connect-Protocol-Version: 1`
 *  - Streaming: `application/connect+json` with 5-byte envelope framing
 *  - Auth: `x-codeium-csrf-token` header
 */
class ConnectClient(
    private val configProvider: () -> CoreConfig,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val unaryMediaType = "application/json; charset=utf-8".toMediaType()
    private val streamMediaType = "application/connect+json".toMediaType()

    @Volatile
    private var cachedPinKey: String = ""

    @Volatile
    private var cachedClient: OkHttpClient? = null

    private fun clientFor(config: CoreConfig): OkHttpClient {
        val key = "${config.pinnedCertSha256Hex}|${config.trustLoopbackSelfSigned}"
        val existing = cachedClient
        if (existing != null && cachedPinKey == key) return existing
        synchronized(this) {
            val again = cachedClient
            if (again != null && cachedPinKey == key) return again
            val built = buildClient(config)
            cachedPinKey = key
            cachedClient = built
            return built
        }
    }

    private fun buildClient(config: CoreConfig): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS) // required for long-lived streams
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)

        val expectedPin = hexToBytesOrNull(config.pinnedCertSha256Hex)
        if (expectedPin != null || config.trustLoopbackSelfSigned) {
            val trustManager = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit

                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    if (chain.isEmpty()) throw CertificateException("Empty server certificate chain")
                    val leaf = chain[0]
                    val digest = MessageDigest.getInstance("SHA-256").digest(leaf.encoded)
                    if (expectedPin != null) {
                        if (!MessageDigest.isEqual(expectedPin, digest)) {
                            throw CertificateException("Core certificate SHA-256 pin mismatch")
                        }
                        return
                    }
                    // Opt-in loopback dev mode only: enforce localhost subject.
                    val subject = leaf.subjectX500Principal?.name.orEmpty()
                    if (!subject.contains("CN=localhost")) {
                        throw CertificateException("Refusing non-localhost self-signed cert: $subject")
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
            builder.sslSocketFactory(sslContext.socketFactory, trustManager)
            builder.hostnameVerifier { hostname, _ ->
                hostname == "127.0.0.1" || hostname == "localhost"
            }
        }
        return builder.build()
    }

    suspend fun unary(
        service: String,
        method: String,
        bodyJson: String = "{}",
    ): JsonObject = withContext(Dispatchers.IO) {
        val config = configProvider()
        val request = buildRequest(config, service, method, bodyJson, streaming = false)
        val client = clientFor(config).newBuilder()
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw parseConnectError(response.code, raw)
            }
            if (raw.isBlank()) JsonObject(emptyMap())
            else json.parseToJsonElement(raw).jsonObject
        }
    }

    fun serverStream(
        service: String,
        method: String,
        bodyJson: String,
    ): Flow<JsonObject> = flow {
        val config = configProvider()
        val request = buildRequest(config, service, method, bodyJson, streaming = true)
        val call = clientFor(config).newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val err = response.body?.string().orEmpty()
                    throw parseConnectError(response.code, err)
                }
                val stream = response.body?.byteStream()
                    ?: throw IOException("Missing response body for $service/$method")
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val frame = ConnectEnvelope.readFrame(stream) ?: break
                    if (frame.isCompressed) {
                        throw ConnectException("unimplemented", "Compressed Connect frames are not supported")
                    }
                    val text = frame.payloadUtf8()
                    if (frame.isEndStream) {
                        if (text.isNotBlank()) {
                            val obj = json.parseToJsonElement(text).jsonObject
                            val errObj = obj["error"]?.jsonObject
                            if (errObj != null) {
                                val code = errObj["code"]?.jsonPrimitive?.content ?: "unknown"
                                val msg = errObj["message"]?.jsonPrimitive?.content ?: "Stream failed"
                                throw ConnectException(code, msg)
                            }
                        }
                        break
                    }
                    if (text.isNotBlank()) {
                        emit(json.parseToJsonElement(text).jsonObject)
                    }
                }
            }
        } catch (ce: CancellationException) {
            call.cancel()
            throw ce
        } finally {
            call.cancel()
        }
    }.flowOn(Dispatchers.IO)

    private fun buildRequest(
        config: CoreConfig,
        service: String,
        method: String,
        bodyJson: String,
        streaming: Boolean,
    ): Request {
        val url = "${config.baseUrl}/$service/$method"
        val body = if (streaming) {
            ConnectEnvelope.encode(bodyJson).toRequestBody(streamMediaType)
        } else {
            bodyJson.toRequestBody(unaryMediaType)
        }
        val builder = Request.Builder()
            .url(url)
            .post(body)
            .header("Connect-Protocol-Version", "1")
        if (config.csrfToken.isNotEmpty()) {
            builder.header("x-codeium-csrf-token", config.csrfToken)
        }
        return builder.build()
    }

    private fun parseConnectError(httpCode: Int, raw: String): ConnectException {
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            val code = obj["code"]?.jsonPrimitive?.content ?: "http_$httpCode"
            val msg = obj["message"]?.jsonPrimitive?.content ?: raw.ifBlank { "HTTP $httpCode" }
            ConnectException(code, msg)
        } catch (_: Exception) {
            ConnectException("http_$httpCode", raw.ifBlank { "HTTP $httpCode" })
        }
    }

    private fun hexToBytesOrNull(hex: String): ByteArray? {
        if (hex.length != 64) return null
        return try {
            ByteArray(32) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    companion object {
        const val LANGUAGE_SERVER_SERVICE = "exa.language_server_pb.LanguageServerService"
    }
}
