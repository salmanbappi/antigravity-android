package com.agy.ui.splash

import android.app.Activity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.window.SplashScreen
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * Cross-fades the system splash icon out into the 3-dot overlay (API31+).
 *
 * The bundled android.jar exposes the Android 12 preview callback signature
 * (onSplashScreenExit(SplashScreenView)); production devices ship
 * onSplashScreenExit(SplashScreenViewProvider). A reflective proxy lets the
 * same build satisfy both, and every call is best-effort.
 *
 * Isolated so the API31 types are only loaded when invoked.
 */
object SplashAnim31 {

    @JvmStatic
    fun install(activity: Activity, dotSplash: View?) {
        try {
            val screen = activity.splashScreen ?: return
            val listenerClass = Class.forName("android.window.SplashScreen\$OnExitAnimationListener")
            val listener = Proxy.newProxyInstance(
                listenerClass.classLoader,
                arrayOf(listenerClass),
                InvocationHandler { _, method, args ->
                    if (method.name == "onSplashScreenExit" && args != null && args.size == 1) {
                        animateExit(args[0], dotSplash)
                    }
                    null
                }
            )
            screen.setOnExitAnimationListener(listener as SplashScreen.OnExitAnimationListener)
        } catch (_: Throwable) {
            // SplashScreen is best-effort; never block startup on it.
        }
    }

    private fun animateExit(provider: Any?, dotSplash: View?) {
        try {
            var icon: View? = null
            if (provider != null) {
                icon = reflectView(provider, "getView") ?: reflectView(provider, "getIconView")
            }
            if (icon != null) {
                icon.animate()
                    .alpha(0f)
                    .scaleX(0.85f)
                    .scaleY(0.85f)
                    .setDuration(280)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction { reflectVoid(provider, "remove") }
                    .start()
            } else {
                reflectVoid(provider, "remove")
            }
            if (dotSplash != null) {
                dotSplash.alpha = 0f
                dotSplash.animate().alpha(1f).setDuration(280).start()
            }
        } catch (_: Throwable) {
        }
    }

    private fun reflectView(target: Any?, method: String): View? {
        if (target == null) {
            return null
        }
        return try {
            target.javaClass.getMethod(method).invoke(target) as? View
        } catch (_: Throwable) {
            null
        }
    }

    private fun reflectVoid(target: Any?, method: String) {
        if (target == null) {
            return
        }
        try {
            target.javaClass.getMethod(method).invoke(target)
        } catch (_: Throwable) {
        }
    }
}
