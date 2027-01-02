package com.agy.hybrid.ui

import android.annotation.SuppressLint
import android.net.http.SslCertificate
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.agy.hybrid.core.CoreConfig
import java.io.ByteArrayInputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Scoped WebView host for unported upstream surfaces (settings, plugins,
 * sidecars, complex diffs, artifact previews). Shares the exact same core
 * loopback origin, CSRF token, and TLS pin rules as [com.agy.hybrid.data.ConnectClient].
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebFallbackSheet(
    config: CoreConfig,
    modifier: Modifier = Modifier,
) {
    val startUrl = buildString {
        append(config.baseUrl)
        append("/")
        if (config.csrfToken.isNotEmpty()) {
            append("?csrf_token=")
            append(URLEncoder.encode(config.csrfToken, "UTF-8"))
        }
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.databaseEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = true
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        val host = request?.url?.host.orEmpty()
                        return host != "127.0.0.1" && host != "localhost"
                    }

                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?,
                    ) {
                        val host = error?.url?.let { android.net.Uri.parse(it).host }.orEmpty()
                        val isLoopback = host == "127.0.0.1" || host == "localhost"
                        if (!isLoopback || handler == null) {
                            handler?.cancel()
                            return
                        }
                        if (matchesPinOrDevBypass(config, error)) {
                            handler.proceed()
                        } else {
                            handler.cancel()
                        }
                    }
                }
                tag = startUrl
                loadUrl(startUrl)
            }
        },
        update = { webView ->
            if (webView.tag != startUrl) {
                webView.tag = startUrl
                webView.loadUrl(startUrl)
            }
        },
    )
}

private fun matchesPinOrDevBypass(config: CoreConfig, error: SslError?): Boolean {
    val expectedHex = config.pinnedCertSha256Hex
    if (expectedHex.length == 64) {
        val x509 = extractX509(error?.certificate) ?: return false
        val actual = MessageDigest.getInstance("SHA-256").digest(x509.encoded)
        val expected = ByteArray(32) { i ->
            expectedHex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return MessageDigest.isEqual(actual, expected)
    }
    return config.trustLoopbackSelfSigned
}

private fun extractX509(cert: SslCertificate?): X509Certificate? {
    if (cert == null) return null
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
        cert.x509Certificate?.let { return it }
    }
    val der = SslCertificate.saveState(cert)?.getByteArray("x509-certificate") ?: return null
    if (der.isEmpty()) return null
    return runCatching {
        CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(der)) as? X509Certificate
    }.getOrNull()
}
