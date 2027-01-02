package com.agy.ui.splash

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.agy.theme.ThemeManager
import com.agy.util.ViewParams

/**
 * Owns the splash overlay: uses a lightweight native Canvas view
 * ([NativeSplashDotsView]) for the normal loading state to avoid spawning
 * a second Chromium WebView (~40 MB RAM saved), and lazily creates a splash
 * WebView only when transient restart or fatal error overlays are needed.
 */
class SplashController(
    private val context: Context,
    private val theme: ThemeManager,
    private val root: FrameLayout?
) {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var container: FrameLayout? = null
    private var nativeDotsView: NativeSplashDotsView? = null
    private var overlayNativeView: ScrollView? = null
    private var retryListener: SplashRetryListener? = null
    private var dismissed = false
    private var fatalShown = false
    private var mode = -1

    init {
        ensureContainer()
    }

    private fun ensureContainer(): FrameLayout {
        val existing = container
        if (existing != null) {
            if (existing.parent == null && root != null) {
                root.addView(existing, ViewParams.full())
            }
            return existing
        }
        val created = FrameLayout(context).apply {
            setBackgroundColor(theme.getBackgroundColor())
        }
        val dots = NativeSplashDotsView(context).apply {
            setDark(theme.isDark())
        }
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        )
        created.addView(dots, lp)
        container = created
        nativeDotsView = dots
        root?.addView(created, ViewParams.full())
        return created
    }

    private fun destroyOverlayView() {
        val view = overlayNativeView ?: return
        overlayNativeView = null
        try {
            view.visibility = View.GONE
            (view.parent as? ViewGroup)?.removeView(view)
        } catch (_: Throwable) {
        }
    }

    private fun showNativeOverlay(title: String?, message: String?, showRetry: Boolean) {
        val c = ensureContainer()
        destroyOverlayView()
        val fgColor = Color.parseColor(foreground())
        val bgColor = Color.parseColor(background())
        c.setBackgroundColor(bgColor)

        val padH = dp(24)
        val padV = dp(32)

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            setBackgroundColor(bgColor)
        }

        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(padH, padV, padH, padV)
        }

        val titleView = TextView(context).apply {
            text = title ?: ""
            setTextColor(fgColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        content.addView(
            titleView,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val msgView = TextView(context).apply {
            text = message ?: ""
            setTextColor(fgColor)
            alpha = 0.85f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val msgLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            topMargin = dp(16)
        }
        content.addView(msgView, msgLp)

        if (showRetry && retryListener != null) {
            val retryBtn = Button(context).apply {
                text = "Retry"
                isAllCaps = false
                setTextColor(bgColor)
                setBackgroundColor(fgColor)
                val btnPadH = dp(28)
                val btnPadV = dp(12)
                setPadding(btnPadH, btnPadV, btnPadH, btnPadV)
                setOnClickListener { retryListener?.onRetry() }
            }
            val btnLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(24)
            }
            content.addView(retryBtn, btnLp)
        }

        scroll.addView(
            content,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        c.addView(scroll, ViewParams.full())
        overlayNativeView = scroll
    }

    private fun dp(value: Int): Int {
        return Math.round(
            TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                value.toFloat(),
                context.resources.displayMetrics
            )
        )
    }

    fun view(): View = ensureContainer()

    fun mode(): Int = mode

    fun isFatalShown(): Boolean = fatalShown

    fun setRetryListener(listener: SplashRetryListener?) {
        retryListener = listener
    }

    /** First render of the loading splash (pure native Canvas, zero extra WebView). */
    fun loadInitial() {
        val c = ensureContainer()
        mode = MODE_LOADING
        c.setBackgroundColor(theme.getBackgroundColor())
        nativeDotsView?.let { dots ->
            dots.setDark(theme.isDark())
            dots.visibility = View.VISIBLE
            dots.startAnimation()
        }
        destroyOverlayView()
    }

    /** Show the animated loading splash again (startup or post-restart ready). */
    fun showLoading() {
        val c = setVisible()
        if (mode != MODE_LOADING) {
            mode = MODE_LOADING
            c.setBackgroundColor(theme.getBackgroundColor())
            nativeDotsView?.let { dots ->
                dots.setDark(theme.isDark())
                dots.visibility = View.VISIBLE
                dots.startAnimation()
            }
            destroyOverlayView()
        }
    }

    /** Non-fatal status (auto-restart running): overlay without a Retry button. */
    fun showTransient(message: String?) {
        if (fatalShown) {
            return
        }
        setVisible()
        mode = MODE_TRANSIENT
        nativeDotsView?.let { dots ->
            dots.stopAnimation()
            dots.visibility = View.GONE
        }
        showNativeOverlay("Restarting Antigravity", message, false)
    }

    /** Fail-closed startup failure: readable native message with a Retry action. */
    fun showFatalError(message: String?) {
        if (fatalShown) {
            return
        }
        fatalShown = true
        mode = MODE_ERROR
        setVisible()
        nativeDotsView?.let { dots ->
            dots.stopAnimation()
            dots.visibility = View.GONE
        }
        showNativeOverlay("Antigravity failed to start", message, retryListener != null)
    }

    /** Called when a fresh ready generation begins; errors can be shown again. */
    fun clearFatal() {
        fatalShown = false
    }

    fun setVisible(): FrameLayout {
        dismissed = false
        val c = ensureContainer()
        c.animate().cancel()
        c.alpha = 1f
        if (c.visibility != View.VISIBLE) {
            c.visibility = View.VISIBLE
        }
        root?.bringChildToFront(c)
        return c
    }

    /** Idempotent; fades out then tears down splash resources on the main thread. */
    fun dismiss() {
        val task = Runnable {
            if (dismissed) {
                return@Runnable
            }
            dismissed = true
            val target = container ?: return@Runnable
            target.animate().cancel()
            target.animate()
                .alpha(0f)
                .setDuration(280)
                .withEndAction {
                    if (!dismissed || target !== container) {
                        return@withEndAction
                    }
                    teardownSplash(target)
                }
                .start()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run()
        } else {
            mainHandler.post(task)
        }
    }

    /** Immediately destroys any active splash views (safe to call repeatedly). */
    fun destroy() {
        dismissed = true
        mainHandler.removeCallbacksAndMessages(null)
        val target = container
        if (target != null) {
            target.animate().cancel()
            teardownSplash(target)
        }
    }

    private fun teardownSplash(target: FrameLayout?) {
        if (container === target) {
            container = null
            mode = -1
        }
        nativeDotsView?.releaseResources()
        nativeDotsView = null
        destroyOverlayView()
        if (target != null) {
            try {
                target.visibility = View.GONE
                target.removeAllViews()
                (target.parent as? ViewGroup)?.removeView(target)
            } catch (_: Throwable) {
            }
        }
    }

    /** Re-render the splash after a theme/configuration change. */
    fun refresh() {
        val c = container
        if (c == null || dismissed) {
            return
        }
        c.setBackgroundColor(theme.getBackgroundColor())
        if (nativeDotsView != null && mode == MODE_LOADING) {
            nativeDotsView?.setDark(theme.isDark())
        }
    }

    /** API31+: cross-fade the system splash into this overlay. */
    fun installExitAnimation(activity: Activity) {
        container?.let { SplashExitInstaller.install(activity, it) }
    }

    private fun foreground(): String = theme.getForegroundHex()

    private fun background(): String = theme.getBackgroundHex()

    companion object {
        const val MODE_LOADING = 0
        const val MODE_TRANSIENT = 1
        const val MODE_ERROR = 2
    }
}
