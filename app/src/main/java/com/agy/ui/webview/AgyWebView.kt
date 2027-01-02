package com.agy.ui.webview

import android.content.Context
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputContentInfo
import android.webkit.WebView
import org.json.JSONObject
import java.util.Locale

/**
 * WebView subclass that advertises rich image MIME types on its InputConnection
 * so soft keyboards (Gboard, Samsung Keyboard, etc.) can paste images/stickers
 * directly into chat composers via `commitContent`.
 */
open class AgyWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : WebView(context, attrs) {

    override fun onCreateInputConnection(outAttrs: EditorInfo?): InputConnection? {
        val base = super.onCreateInputConnection(outAttrs) ?: return null
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1 || outAttrs == null) {
            return base
        }
        outAttrs.contentMimeTypes = ACCEPTED_IMAGE_MIMES
        return object : InputConnectionWrapper(base, false) {
            override fun commitContent(
                inputContentInfo: InputContentInfo,
                flags: Int,
                opts: Bundle?
            ): Boolean {
                val desc = inputContentInfo.description
                if (desc == null || !desc.hasMimeType("image/*")) {
                    return super.commitContent(inputContentInfo, flags, opts)
                }

                val contentUri = inputContentInfo.contentUri ?: return false

                var preferredMime: String? = null
                for (i in 0 until desc.mimeTypeCount) {
                    val m = desc.getMimeType(i)
                    if (m != null && m.lowercase(Locale.US).startsWith("image/") &&
                        !"image/*".equals(m, ignoreCase = true)
                    ) {
                        preferredMime = m
                        break
                    }
                }
                val mimeHint = preferredMime

                val needsPermission = (flags and INPUT_CONTENT_GRANT_READ_URI_PERMISSION) != 0
                if (needsPermission) {
                    try {
                        inputContentInfo.requestPermission()
                    } catch (t: Throwable) {
                        Log.w(TAG, "commitContent requestPermission failed: ${t.message}")
                        return false
                    }
                }

                Thread({
                    try {
                        val img = ClipboardImageReader.readFromUri(context, contentUri, mimeHint)
                        dispatchImageToWebView(this@AgyWebView, img)
                    } finally {
                        if (needsPermission) {
                            try {
                                inputContentInfo.releasePermission()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }, "AgyImeImagePaste").apply {
                    isDaemon = true
                    start()
                }
                return true
            }
        }
    }

    companion object {
        private const val TAG = "AgyWebView"
        private val ACCEPTED_IMAGE_MIMES = arrayOf(
            "image/png", "image/jpeg", "image/webp", "image/gif", "image/*"
        )

        /** Dispatches an encoded image payload into the chat WebView on its UI thread. */
        @JvmStatic
        fun dispatchImageToWebView(webView: WebView?, img: ClipboardImageReader.ImageData?) {
            if (webView == null || img == null || img.base64.isEmpty()) {
                return
            }
            webView.post {
                try {
                    val js = "window.__agPasteImage && window.__agPasteImage(" +
                        JSONObject.quote(img.base64) + "," +
                        JSONObject.quote(img.mimeType) + "," +
                        JSONObject.quote(img.filename) + ");"
                    webView.evaluateJavascript(js, null)
                } catch (_: Throwable) {
                }
            }
        }
    }
}
