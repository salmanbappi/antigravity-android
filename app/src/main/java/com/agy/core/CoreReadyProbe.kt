package com.agy.core

import android.content.Context
import android.net.http.SslCertificate
import android.os.Build
import android.util.Log
import com.agy.util.ProcessUtils
import java.io.ByteArrayInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

/** One-shot loopback readiness probe and core leaf certificate pinning helper. */
object CoreReadyProbe {
    private const val TAG = "CoreReadyProbe"
    const val READY_TIMEOUT_MS = 60000L
    private const val RETRY_SLEEP_MS = 60L

    @Volatile
    private var expectedCertDigest: ByteArray? = null

    @Volatile
    private var sessionCertDigest: ByteArray? = null

    @JvmStatic
    fun resetSessionCert() {
        sessionCertDigest = null
    }

    @JvmStatic
    fun probeOnce(context: Context?, port: Int): Boolean {
        try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", port), 350)
            }
        } catch (_: Exception) {
            ProcessUtils.sleep(RETRY_SLEEP_MS)
            return false
        }
        if (sessionCertDigest == null) {
            if (!captureSessionCert(port)) {
                ProcessUtils.sleep(150)
                captureSessionCert(port)
            }
        }
        return true
    }

    private fun captureSessionCert(port: Int): Boolean {
        try {
            val trustAll = arrayOf<TrustManager>(
                object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
                },
            )
            val sslCtx = SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
            (sslCtx.socketFactory.createSocket() as SSLSocket).use { tls ->
                tls.connect(InetSocketAddress("127.0.0.1", port), 2000)
                tls.soTimeout = 2000
                tls.startHandshake()
                val chain = tls.session?.peerCertificates
                val leaf = chain?.firstOrNull() as? X509Certificate
                if (leaf != null) {
                    val subject = leaf.subjectX500Principal?.name.orEmpty()
                    if (subject.contains("CN=localhost")) {
                        val out = tls.outputStream
                        out.write(
                            "GET / HTTP/1.1\r\nHost: 127.0.0.1:$port\r\nConnection: close\r\n\r\n"
                                .toByteArray(StandardCharsets.US_ASCII),
                        )
                        out.flush()
                        val resp = ByteArray(16)
                        val n = tls.inputStream.read(resp)
                        val head = if (n > 0) String(resp, 0, n, StandardCharsets.US_ASCII) else ""
                        if (head.startsWith("HTTP/1.") || head.startsWith("HTTP/2")) {
                            sessionCertDigest = sha256(leaf.encoded)
                            Log.i(TAG, "pinned per-boot loopback core cert for port $port")
                            return true
                        } else {
                            Log.w(TAG, "refusing to pin loopback cert: unexpected response prefix")
                        }
                    } else {
                        Log.w(TAG, "ignoring unexpected loopback cert subject: $subject")
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "loopback cert capture failed on port $port: ${e.message}")
        }
        return false
    }

    @JvmStatic
    fun matchesCert(context: Context?, cert: SslCertificate?): Boolean {
        if (context == null || cert == null) return false
        return try {
            val x509 = extractX509(cert)
            x509 != null && matchesCert(context, x509)
        } catch (e: Exception) {
            Log.w(TAG, "certificate pin check failed: ${e.message}")
            false
        }
    }

    @JvmStatic
    fun matchesCert(context: Context?, x509: X509Certificate?): Boolean {
        if (context == null || x509 == null) return false
        return try {
            val actual = sha256(x509.encoded)
            val session = sessionCertDigest
            if (session != null && session.isNotEmpty() && MessageDigest.isEqual(session, actual)) {
                return true
            }
            val expected = expectedCertDigest(context)
            expected != null && expected.isNotEmpty() && MessageDigest.isEqual(expected, actual)
        } catch (e: Exception) {
            Log.w(TAG, "certificate pin check failed: ${e.message}")
            false
        }
    }

    @Throws(Exception::class)
    private fun extractX509(cert: SslCertificate): X509Certificate? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            cert.x509Certificate?.let { return it }
        }
        val state = SslCertificate.saveState(cert)
        val der = state?.getByteArray("x509-certificate")
        if (der == null || der.isEmpty()) return null
        return CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as? X509Certificate
    }

    @JvmStatic
    @Throws(Exception::class)
    fun expectedCertDigest(context: Context): ByteArray? {
        expectedCertDigest?.let { return it }
        synchronized(this) {
            expectedCertDigest?.let { return it }
            val resourceId = context.resources.getIdentifier("agy_core_cert", "raw", context.packageName)
            if (resourceId == 0) {
                Log.e(TAG, "bundled core certificate resource is missing")
                return null
            }
            context.resources.openRawResource(resourceId).use { input ->
                val certificate = CertificateFactory.getInstance("X.509").generateCertificate(input) as? X509Certificate
                    ?: return null
                return sha256(certificate.encoded).also { expectedCertDigest = it }
            }
        }
    }

    @Throws(Exception::class)
    private fun sha256(input: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(input)
}
