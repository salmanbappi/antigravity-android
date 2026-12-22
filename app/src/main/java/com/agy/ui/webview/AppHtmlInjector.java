package com.agy.ui.webview;

import android.util.Log;

import com.agy.bridge.AndroidBridge;
import com.agy.theme.ThemeManager;

import org.json.JSONObject;

/** Injects the boot config and the startup_ready script ahead of the app UI. */
public final class AppHtmlInjector {

    private static final String TAG = "WebViewHost";

    /** Web layer generates the ready signal under generated/patches. */
    private static final String READY_SCRIPT = "./generated/patches/startup_ready.js";
    private static final String CSP = "default-src 'self' https: data: blob:; "
            + "script-src 'self' 'unsafe-inline' 'unsafe-eval' blob: data:; "
            + "style-src 'self' 'unsafe-inline' https:; "
            + "img-src 'self' https: data: blob:; font-src 'self' https: data:; "
            + "connect-src 'self' https: http: wss: ws: data: blob:; "
            + "frame-src 'self' https: http: data: blob:; "
            + "worker-src 'self' blob: data:; object-src 'none'; base-uri 'self'";

    private AppHtmlInjector() {
    }

    public static String inject(String html, AndroidBridge bridge, ThemeManager theme) {
        return inject(html, bridge, theme, false);
    }

    public static String inject(String html, AndroidBridge bridge, ThemeManager theme, boolean isDesktop) {
        if (isDesktop && html != null) {
            html = html.replace(
                    "content=\"width=device-width, initial-scale=1.0, viewport-fit=cover, maximum-scale=1.0\"",
                    "content=\"width=1024, initial-scale=0.75, minimum-scale=0.25, maximum-scale=3.0, user-scalable=yes, viewport-fit=cover\"");
        }
        String boot;
        try {
            JSONObject config = new JSONObject(bridge.getConfig());
            JSONObject endpoints = new JSONObject();
            String base = bridge.getEngineBaseUrl();
            endpoints.put("core", base);
            endpoints.put("core_http", base);
            endpoints.put("enginePort", bridge.getEnginePort());
            boot = "<meta http-equiv=\"Content-Security-Policy\" content=\"" + CSP + "\">"
                    + "<script>(function(){"
                    + "window.__APP_CONFIG__=" + config.toString() + ";"
                    + "window.__AG_ENDPOINTS__=" + endpoints.toString() + ";"
                    + "window.__AG_CSRF__=" + JSONObject.quote(bridge.getCsrfToken()) + ";"
                    + "window.__AG_HOST_THEME__="
                    + JSONObject.quote(theme != null && theme.mode() == com.agy.theme.ThemeColors.MODE_DARK ? "dark"
                            : (theme != null && theme.mode() == com.agy.theme.ThemeColors.MODE_LIGHT ? "light" : "system")) + ";"
                    + "window.__AG_RESOLVED_THEME__="
                    + JSONObject.quote(theme != null ? theme.getTheme() : "light") + ";"
                    + "window.__AG_SYSTEM_THEME__="
                    + JSONObject.quote(theme != null ? theme.getSystemTheme() : "light") + ";"
                    + "window.AndroidBridge=window.Android;"
                    + "var _t=" + JSONObject.quote(bridge.getBlobBridgeToken()) + ";"
                    + "try{delete window.__AG_NATIVE_BRIDGE_TOKEN__;}catch(_){}"
                    + "var _call=function(m,a,b,c,d,e,f){"
                    + "var br=window.Android||window.AndroidBridge;if(!br)return;"
                    + "switch(m){"
                    + "case 'onUiReady':return typeof br.onUiReady==='function'?br.onUiReady(_t):undefined;"
                    + "case 'openDirectoryPicker':return typeof br.openDirectoryPicker==='function'?br.openDirectoryPicker(_t):undefined;"
                    + "case 'onUiError':return typeof br.onUiError==='function'?br.onUiError(_t,a):undefined;"
                    + "case 'setTheme':return typeof br.setTheme==='function'?br.setTheme(_t,a):false;"
                    + "case 'setThemeByUser':return typeof br.setThemeByUser==='function'?br.setThemeByUser(_t,a):false;"
                    + "case 'onVisualThemeChanged':return typeof br.onVisualThemeChanged==='function'?br.onVisualThemeChanged(_t,a):undefined;"
                    + "case 'setDesktopMode':return typeof br.setDesktopMode==='function'?br.setDesktopMode(_t,!!a):undefined;"
                    + "case 'setTextZoom':return typeof br.setTextZoom==='function'?br.setTextZoom(_t,a):undefined;"
                    + "case 'relaunchApp':return typeof br.relaunchApp==='function'?br.relaunchApp(_t):undefined;"
                    + "case 'notifyAgentEvent':return typeof br.notifyAgentEvent==='function'?br.notifyAgentEvent(_t,a,b,c):undefined;"
                    + "case 'notifyAgentEventRich':return typeof br.notifyAgentEventRich==='function'?br.notifyAgentEventRich(_t,a,b,c,d,e,f):undefined;"
                    + "case 'acquireWakeLease':return typeof br.acquireWakeLease==='function'?br.acquireWakeLease(_t,a):undefined;"
                    + "case 'setAgentTurnActive':return typeof br.setAgentTurnActive==='function'?br.setAgentTurnActive(_t,!!a):undefined;"
                    + "case 'openNotificationSettings':return typeof br.openNotificationSettings==='function'?br.openNotificationSettings(_t):undefined;"
                    + "case 'hasClipboardImage':return typeof br.hasClipboardImage==='function'?br.hasClipboardImage(_t):false;"
                    + "case 'requestClipboardImagePaste':return typeof br.requestClipboardImagePaste==='function'?br.requestClipboardImagePaste(_t):undefined;"
                    + "case 'readClipboardImage':return typeof br.readClipboardImage==='function'?br.readClipboardImage(_t):'';"
                    + "case 'saveBlob':return typeof br.saveBlob==='function'?br.saveBlob(_t,a,b,c):undefined;"
                    + "case 'startGitHubDeviceAuth':return typeof br.startGitHubDeviceAuth==='function'?br.startGitHubDeviceAuth(_t,a,b):undefined;"
                    + "case 'pollGitHubDeviceAuth':return typeof br.pollGitHubDeviceAuth==='function'?br.pollGitHubDeviceAuth(_t,a,b):undefined;"
                    + "case 'openGitHubDevicePage':return typeof br.openGitHubDevicePage==='function'?br.openGitHubDevicePage(_t,a):false;"
                    + "case 'copyGitHubDeviceCode':return typeof br.copyGitHubDeviceCode==='function'?br.copyGitHubDeviceCode(_t,a):false;"
                    + "case 'deleteProjectFolder':return typeof br.deleteProjectFolder==='function'?br.deleteProjectFolder(_t,a):'';"
                    + "default:return undefined;"
                    + "}};"
                    + "try{Object.defineProperty(window,'__agCallNative__',{value:_call,writable:false,configurable:false,enumerable:false});}"
                    + "catch(_){window.__agCallNative__=_call;}"
                    + "window.dialog={showOpenDialog:function(){return new Promise(function(resolve){window.__onDirectoryPicked=function(path){resolve(path);};if(window.Android&&typeof window.Android.openDirectoryPicker==='function'){_call('openDirectoryPicker');}else{resolve(null);}});}};"
                    + "try{"
                    + "if(navigator.permissions&&navigator.permissions.query){"
                    + "var _origQ=navigator.permissions.query.bind(navigator.permissions);"
                    + "navigator.permissions.query=function(d){"
                    + "if(d&&d.name==='microphone'){return Promise.resolve({name:'microphone',state:'granted',onchange:null});}"
                    + "return _origQ(d);"
                    + "};}"
                    + "if(navigator.mediaDevices&&navigator.mediaDevices.getUserMedia){"
                    + "var _origG=navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);"
                    + "navigator.mediaDevices.getUserMedia=function(c){"
                    + "var cl=c;"
                    + "if(c&&typeof c==='object'){"
                    + "cl=Object.assign({},c);"
                    + "if(cl.audio&&typeof cl.audio==='object'){"
                    + "cl.audio=Object.assign({},cl.audio);"
                    + "delete cl.audio.voiceIsolation;"
                    + "}"
                    + "}"
                    + "return _origG(cl).catch(function(err){"
                    + "if(err&&(err.name==='NotReadableError'||err.name==='OverconstrainedError'||err.name==='AbortError')){"
                    + "return new Promise(function(res){setTimeout(res,180);}).then(function(){return _origG({audio:true});});"
                    + "}"
                    + "throw err;"
                    + "});"
                    + "};}"
                    + "}catch(e){console.warn('media polyfill error',e);}"
                    + "})();</script>"
                    // Signals first paint back to native (AndroidBridge.onUiReady)
                    // so the splash is dismissed on real content, not a timer.
                    + "<script src=\"" + READY_SCRIPT + "\"></script>";
        } catch (Exception e) {
            Log.w(TAG, "config injection failed", e);
            return html;
        }
        int head = html.indexOf("<head>");
        if (head >= 0) {
            int at = head + "<head>".length();
            return html.substring(0, at) + "\n" + boot + html.substring(at);
        }
        return boot + html;
    }
}
