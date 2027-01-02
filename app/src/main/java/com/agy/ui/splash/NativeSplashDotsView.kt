package com.agy.ui.splash

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import com.agy.R
import kotlin.math.ceil

/**
 * Clean, lightweight native splash loading view.
 * Displays a smooth pulsing gray Antigravity logo with seamless entrance fade.
 */
open class NativeSplashDotsView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destRect = RectF()
    private var pulseAnimator: ValueAnimator? = null
    private var entranceAnimator: ValueAnimator? = null

    private var logoSizePx = 0f
    private var logoBitmap: Bitmap? = null
    private var entranceAlpha = 0f
    private var pulseAlpha = 1f
    private var isDark = true

    init {
        val density = resources.displayMetrics.density
        logoSizePx = 56.0f * density

        updateTint()

        try {
            logoBitmap = BitmapFactory.decodeResource(resources, R.drawable.splash_logo)
        } catch (_: Throwable) {
        }
    }

    fun setDotColor(color: Int) {
        // Adapt dark/light mode from theme color
        isDark = color == Color.WHITE
        updateTint()
        invalidate()
    }

    fun setDark(dark: Boolean) {
        isDark = dark
        updateTint()
        invalidate()
    }

    private fun updateTint() {
        // Material neutral gray: #9AA0A6 for dark mode, #5F6368 for light mode
        val gray = if (isDark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
        logoPaint.colorFilter = PorterDuffColorFilter(gray, PorterDuff.Mode.SRC_IN)
    }

    fun startAnimation() {
        stopAnimation()

        // 1. Smooth entrance fade-in
        entranceAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animation ->
                entranceAlpha = animation.animatedValue as Float
                invalidate()
            }
        }

        // 2. Slow, gentle continuous breathing animation (2400ms per phase)
        pulseAnimator = ValueAnimator.ofFloat(0.25f, 0.90f).apply {
            duration = 2400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animation ->
                pulseAlpha = animation.animatedValue as Float
                invalidate()
            }
        }

        entranceAnimator?.start()
        pulseAnimator?.start()
    }

    fun stopAnimation() {
        entranceAnimator?.cancel()
        entranceAnimator = null
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (visibility == VISIBLE) {
            startAnimation()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE) {
            startAnimation()
        } else {
            stopAnimation()
        }
    }

    fun releaseResources() {
        stopAnimation()
        logoBitmap?.let { bmp ->
            if (!bmp.isRecycled) {
                bmp.recycle()
            }
            logoBitmap = null
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val totalSize = logoSizePx + paddingLeft + paddingRight
        setMeasuredDimension(
            resolveSize(ceil(totalSize.toDouble()).toInt(), widthMeasureSpec),
            resolveSize(ceil(totalSize.toDouble()).toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = logoBitmap
        if (bmp == null || bmp.isRecycled) {
            return
        }

        val centerX = width / 2f
        val centerY = height / 2f

        val logoLeft = centerX - (logoSizePx / 2f)
        val logoTop = centerY - (logoSizePx / 2f)
        destRect.set(logoLeft, logoTop, logoLeft + logoSizePx, logoTop + logoSizePx)

        val currentAlpha = maxOf(0f, minOf(1f, entranceAlpha * pulseAlpha))
        logoPaint.alpha = Math.round(255 * currentAlpha)

        canvas.drawBitmap(bmp, null, destRect, logoPaint)
    }
}
