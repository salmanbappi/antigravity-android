package com.agy.core;

import android.content.Context;
import android.net.http.SslCertificate;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

import com.agy.util.ProcessUtils;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** One-shot loopback readiness probe and core leaf certificate pinning helper. */
public final class CoreReadyProbe {

    private static final String TAG = "CoreReadyProbe";
    public static final long READY_TIMEOUT_MS = 60000;
    /** Re-probe gap while the core boots. */
    private static final long RETRY_SLEEP_MS = 60;
    private static volatile byte[] expectedCertDigest;
    /**
     * Per-boot loopback leaf SHA-256 captured right after the local core binds
     * its port. Upstream Antigravity 2.42.0+ generates a fresh self-signed
     * CN=localhost certificate on every launch rather than embedding a static cert.
     */
    private static volatile byte[] sessionCertDigest;

    private CoreReadyProbe() {
    }

    /** Clears the per-boot certificate pin when restarting or stopping the core. */
    public static void resetSessionCert() {
        sessionCertDigest = null;
    }

    public static boolean probeOnce(Context context, int port) {
        // Fast loopback TCP socket connection check: verifies that language_server
        // has successfully bound port and is actively listening for connections.
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress("127.0.0.1", port), 350);
        } catch (Exception notReady) {
            ProcessUtils.sleep(RETRY_SLEEP_MS);
            return false;
        }
        // Capture the per-boot loopback leaf certificate SHA-256 once per core launch
        // so WebView can pin ephemeral 2.42.0+ self-signed localhost certificates.
        if (sessionCertDigest == null) {
            if (!captureSessionCert(port)) {
                ProcessUtils.sleep(150);
                captureSessionCert(port);
            }
        }
        return true;
    }

    private static boolean captureSessionCert(int port) {
        try {
            TrustManager[] trustAll = new TrustManager[]{
                    new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public void checkServerTrusted(X509Certificate[] chain, String authType) {
                        }

                        @Override
                        public X509Certificate[] getAcceptedIssuers() {
                            return new X509Certificate[0];
                        }
                    }
            };
            SSLContext sslCtx = SSLContext.getInstance("TLS");
            sslCtx.init(null, trustAll, null);
            try (SSLSocket tls = (SSLSocket) sslCtx.getSocketFactory().createSocket()) {
                tls.connect(new java.net.InetSocketAddress("127.0.0.1", port), 2000);
                tls.setSoTimeout(2000);
                tls.startHandshake();
                SSLSession session = tls.getSession();
                Certificate[] chain = session != null ? session.getPeerCertificates() : null;
                if (chain != null && chain.length > 0 && chain[0] instanceof X509Certificate) {
                    X509Certificate leaf = (X509Certificate) chain[0];
                    String subject = leaf.getSubjectX500Principal() != null
                            ? leaf.getSubjectX500Principal().getName()
                            : "";
                    if (subject.contains("CN=localhost")) {
                        // Guard against blind TOFU pinning if another listener squats the port:
                        // verify the TLS peer speaks HTTP/1.x before pinning its leaf digest.
                        java.io.OutputStream out = tls.getOutputStream();
                        out.write(("GET / HTTP/1.1\r\nHost: 127.0.0.1:" + port + "\r\nConnection: close\r\n\r\n")
                                .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                        out.flush();
                        byte[] resp = new byte[16];
                        int n = tls.getInputStream().read(resp);
                        String head = n > 0 ? new String(resp, 0, n, java.nio.charset.StandardCharsets.US_ASCII) : "";
                        if (head.startsWith("HTTP/1.") || head.startsWith("HTTP/2")) {
                            sessionCertDigest = sha256(leaf.getEncoded());
                            Log.i(TAG, "pinned per-boot loopback core cert for port " + port);
                            return true;
                        } else {
                            Log.w(TAG, "refusing to pin loopback cert: unexpected response prefix");
                        }
                    } else {
                        Log.w(TAG, "ignoring unexpected loopback cert subject: " + subject);
                    }
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "loopback cert capture failed on port " + port + ": " + e.getMessage());
        }
        return false;
    }

    /**
     * Returns true iff the peer SslCertificate SHA-256 matches either the per-boot
     * pinned loopback core certificate (2.42.0+) or the bundled static certificate.
     */
    public static boolean matchesCert(Context context, SslCertificate cert) {
        if (context == null || cert == null) {
            return false;
        }
        try {
            X509Certificate x509 = extractX509(cert);
            return x509 != null && matchesCert(context, x509);
        } catch (Exception e) {
            Log.w(TAG, "certificate pin check failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Returns true iff the peer X509Certificate SHA-256 matches either the per-boot
     * pinned loopback core certificate (2.42.0+) or the bundled static certificate.
     */
    public static boolean matchesCert(Context context, X509Certificate x509) {
        if (context == null || x509 == null) {
            return false;
        }
        try {
            byte[] actual = sha256(x509.getEncoded());
            byte[] session = sessionCertDigest;
            if (session != null && session.length > 0 && MessageDigest.isEqual(session, actual)) {
                return true;
            }
            byte[] expected = expectedCertDigest(context);
            return expected != null && expected.length > 0 && MessageDigest.isEqual(expected, actual);
        } catch (Exception e) {
            Log.w(TAG, "certificate pin check failed: " + e.getMessage());
            return false;
        }
    }

    private static X509Certificate extractX509(SslCertificate cert) throws Exception {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            X509Certificate x509 = cert.getX509Certificate();
            if (x509 != null) {
                return x509;
            }
        }
        Bundle state = SslCertificate.saveState(cert);
        byte[] der = state != null ? state.getByteArray("x509-certificate") : null;
        if (der == null || der.length == 0) {
            return null;
        }
        Certificate parsed = CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        return (parsed instanceof X509Certificate) ? (X509Certificate) parsed : null;
    }

    public static byte[] expectedCertDigest(Context context) throws Exception {
        byte[] cached = expectedCertDigest;
        if (cached != null) {
            return cached;
        }
        synchronized (CoreReadyProbe.class) {
            cached = expectedCertDigest;
            if (cached != null) {
                return cached;
            }
            int resourceId = context.getResources().getIdentifier(
                    "agy_core_cert", "raw", context.getPackageName());
            if (resourceId == 0) {
                Log.e(TAG, "bundled core certificate resource is missing");
                return null;
            }
            try (InputStream input = context.getResources().openRawResource(resourceId)) {
                Certificate certificate = CertificateFactory.getInstance("X.509")
                        .generateCertificate(input);
                if (!(certificate instanceof X509Certificate)) {
                    return null;
                }
                cached = sha256(certificate.getEncoded());
                expectedCertDigest = cached;
                return cached;
            }
        }
    }

    private static byte[] sha256(byte[] input) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(input);
    }
}
