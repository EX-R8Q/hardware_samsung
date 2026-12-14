/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.soundalive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View

class AdaptSoundGraphView
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val gains = IntArray(AdaptSoundCore.BANDS_PER_EAR) { AdaptSoundCore.MIN_GAIN }
    private var profileActive = false

    private val accentColor = resolveThemeColor(android.R.attr.colorAccent, Color.CYAN)
    private val primaryTextColor = resolveThemeColor(android.R.attr.textColorPrimary, Color.WHITE)
    private val secondaryTextColor =
        resolveThemeColor(android.R.attr.textColorSecondary, Color.LTGRAY)

    private val gridPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1f)
            color = withAlpha(secondaryTextColor, 48)
        }

    private val linePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2.5f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

    private val dotPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }

    private val valueLabelPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = sp(10f)
        }

    private val axisLabelPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = sp(10f)
            color = secondaryTextColor
        }

    private val linePath = Path()
    private val fillPath = Path()

    fun setBandGains(values: IntArray, active: Boolean) {
        for (i in 0 until AdaptSoundCore.BANDS_PER_EAR) {
            gains[i] =
                if (i < values.size) {
                    AdaptSoundCore.sanitizeGain(values[i])
                } else {
                    AdaptSoundCore.MIN_GAIN
                }
        }
        profileActive = active
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padLeft = dp(12f)
        val padRight = dp(12f)
        val padTop = dp(20f)
        val padBottom = dp(22f)
        val plotLeft = padLeft
        val plotRight = w - padRight
        val plotTop = padTop
        val plotBottom = h - padBottom
        val plotWidth = (plotRight - plotLeft).coerceAtLeast(1f)
        val plotHeight = (plotBottom - plotTop).coerceAtLeast(1f)

        // Draw horizontal reference gridlines (5, 22.5, 40)
        for (step in 0..2) {
            val y = plotBottom - (plotHeight * step / 2f)
            canvas.drawLine(plotLeft, y, plotRight, y, gridPaint)
        }

        val curveColor = if (profileActive) accentColor else withAlpha(secondaryTextColor, 110)
        linePaint.color = curveColor
        fillPaint.color = withAlpha(curveColor, if (profileActive) 48 else 24)
        dotPaint.color = curveColor
        valueLabelPaint.color =
            if (profileActive) primaryTextColor else withAlpha(secondaryTextColor, 128)

        val count = AdaptSoundCore.BANDS_PER_EAR
        val minVal = AdaptSoundCore.MIN_GAIN.toFloat()
        val span = (AdaptSoundCore.MAX_GAIN - AdaptSoundCore.MIN_GAIN).toFloat()

        linePath.reset()
        fillPath.reset()

        val xs = FloatArray(count)
        val ys = FloatArray(count)
        for (i in 0 until count) {
            val fracX = i.toFloat() / (count - 1).toFloat()
            val fracY = ((gains[i] - minVal) / span).coerceIn(0f, 1f)
            val x = plotLeft + fracX * plotWidth
            val y = plotBottom - fracY * plotHeight
            xs[i] = x
            ys[i] = y
            if (i == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, plotBottom)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(xs[count - 1], plotBottom)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)

        val dotRadius = dp(3.5f)
        val valueOffset = dp(7f)
        val axisY = h - dp(4f)

        for (i in 0 until count) {
            canvas.drawCircle(xs[i], ys[i], dotRadius, dotPaint)
            canvas.drawText(gains[i].toString(), xs[i], ys[i] - valueOffset, valueLabelPaint)
            canvas.drawText(FREQ_LABELS[i], xs[i], axisY, axisLabelPaint)
        }
    }

    private fun resolveThemeColor(attrRes: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(attrRes, tv, true)) {
            if (tv.resourceId != 0) context.getColor(tv.resourceId) else tv.data
        } else {
            fallback
        }
    }

    private fun withAlpha(color: Int, alpha: Int): Int =
        Color.argb(alpha.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    private fun sp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics)

    companion object {
        private val FREQ_LABELS = arrayOf("250", "500", "1k", "2k", "4k", "8k")
    }
}
