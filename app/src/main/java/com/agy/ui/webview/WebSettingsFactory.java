package com.agy.ui.webview;

import android.os.Build;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.WebSettings;
import android.webkit.WebView;

import com.agy.runtime.RuntimeConfig;

/** Applies the full WebView settings profile (desktop UA, file access, TLS). */
public final class WebSettingsFactory {

    private static final String TAG = "WebViewHost";

    public static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/130.0.0.0 Safari/537.36 Antigravity/" + RuntimeConfig.CORE_VERSION;

    private WebSettingsFactory() {
    }

    private static String defaultUserAgent = null;

    public static void configure(WebView view) {
        WebSettings settings = view.getSettings();
        if (defaultUserAgent == null) {
            defaultUserAgent = settings.getUserAgentString();
        }
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(false);

        boolean desktop = DesktopModePrefs.isDesktopMode(view.getContext());
        applyDesktopMode(view, desktop);

        int textZoom = TextZoomPrefs.getTextZoom(view.getContext());
        applyTextZoom(view, textZoom);

        // The app document uses its pinned HTTPS loopback origin; file:// access
        // and HTTP mixed content are not needed and expand the bridge attack surface.
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true); // Needed for content:// file-picker results.
        settings.setAllowFileAccessFromFileURLs(false);
        settings.setAllowUniversalAccessFromFileURLs(false);
        // Allow loopback HTTP sidecars (e.g. Swarm on 127.0.0.1:port) embedded in the HTTPS core app
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settings.setSafeBrowsingEnabled(true);
        }
        // Disable offscreen pre-raster on mobile: On high-resolution (1080x2400) 120Hz displays,
        // pre-rasterizing off-screen tiles saturates the mobile GPU command buffer and starves
        // the visible frame compositor (causing massive frame drops and GPU latency).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                settings.setOffscreenPreRaster(false);
            } catch (Exception e) {
                Log.w(TAG, "setOffscreenPreRaster failed", e);
            }
        }
    }

    public static void applyDesktopMode(WebView view, boolean desktop) {
        WebSettings settings = view.getSettings();
        if (defaultUserAgent == null) {
            defaultUserAgent = settings.getUserAgentString();
        }
        settings.setUserAgentString(desktop ? DESKTOP_UA : defaultUserAgent);
        settings.setUseWideViewPort(desktop);
        settings.setLoadWithOverviewMode(desktop);
    }

    public static void applyTextZoom(WebView view, int zoom) {
        view.getSettings().setTextZoom(TextZoomPrefs.clamp(zoom));
    }
}
