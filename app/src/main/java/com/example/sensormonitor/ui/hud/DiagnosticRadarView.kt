package com.example.sensormonitor.ui.hud

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class DiagnosticRadarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class Status { LIVE, WARN, ALERT }

    data class RadarBlip(
        val angleDeg: Float,
        val radiusFraction: Float,
        val status: Status,
        val label: String
    )

    private var sweepAngle = 0f
    private var healthPct = 100
    private var lowPowerMode = false

    private var blips: List<RadarBlip> = listOf(
        RadarBlip(35f, 0.55f, Status.LIVE, "GPS"),
        RadarBlip(130f, 0.65f, Status.LIVE, "WIFI"),
        RadarBlip(225f, 0.50f, Status.WARN, "PWR"),
        RadarBlip(310f, 0.72f, Status.LIVE, "MOT")
    )

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#04101F")
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#5500F0FF")
    }
    private val outerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f
        color = Color.parseColor("#00F0FF")
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = Color.parseColor("#8800B8D4")
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
        color = Color.parseColor("#4400F0FF")
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2200F0FF")
    }
    private val coreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        color = Color.parseColor("#E6FAFF")
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00F0FF")
        textSize = 24f
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#8CDFFF")
        textSize = 20f
        textAlign = Paint.Align.LEFT
        typeface = android.graphics.Typeface.MONOSPACE
    }
    private val arcRect = RectF()
    private var lastGradientRadius = -1f
    private var sweepGradient: SweepGradient? = null

    private val animator = ValueAnimator.ofFloat(0f, 360f).apply {
        duration = 3600L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            sweepAngle = it.animatedValue as Float
            postInvalidateOnAnimation()
        }
    }

    fun setHealthPercent(pct: Int) {
        healthPct = pct.coerceIn(0, 100)
        invalidate()
    }

    fun updateBlips(newBlips: List<RadarBlip>) {
        blips = newBlips
        invalidate()
    }

    fun setLowPowerMode(enabled: Boolean) {
        lowPowerMode = enabled
        updateAnimationState()
        invalidate()
    }

    private fun updateAnimationState() {
        val shouldRun = !lowPowerMode && isAttachedToWindow && visibility == VISIBLE && windowVisibility == VISIBLE
        if (shouldRun && !animator.isRunning) {
            animator.start()
        } else if (!shouldRun && animator.isRunning) {
            animator.cancel()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateAnimationState()
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateAnimationState()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateAnimationState()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(cx, cy) - 18f
        if (radius <= 0f) return

        // Base circular radar backing
        canvas.drawCircle(cx, cy, radius, bgPaint)

        // Sweep cone (paused when lowPowerMode is true)
        if (!lowPowerMode) {
            if (lastGradientRadius != radius || sweepGradient == null) {
                sweepGradient = SweepGradient(
                    cx,
                    cy,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.parseColor("#0000F0FF"),
                        Color.parseColor("#5500F0FF")
                    ),
                    floatArrayOf(0f, 0.78f, 1f)
                )
                lastGradientRadius = radius
            }
            sweepPaint.shader = sweepGradient
            canvas.save()
            canvas.rotate(sweepAngle, cx, cy)
            canvas.drawCircle(cx, cy, radius, sweepPaint)
            canvas.restore()
        }

        // Concentric rings
        canvas.drawCircle(cx, cy, radius, outerRingPaint)
        canvas.drawCircle(cx, cy, radius * 0.72f, ringPaint)
        canvas.drawCircle(cx, cy, radius * 0.44f, ringPaint)

        // Crosshairs
        canvas.drawLine(cx - radius, cy, cx + radius, cy, axisPaint)
        canvas.drawLine(cx, cy - radius, cx, cy + radius, axisPaint)

        // Outer radial dial ticks (36 ticks = 10° each)
        for (i in 0 until 36) {
            val rad = Math.toRadians((i * 10).toDouble())
            val inner = if (i % 3 == 0) radius - 14f else radius - 8f
            val sx = cx + (inner * cos(rad)).toFloat()
            val sy = cy + (inner * sin(rad)).toFloat()
            val ex = cx + (radius * cos(rad)).toFloat()
            val ey = cy + (radius * sin(rad)).toFloat()
            canvas.drawLine(sx, sy, ex, ey, tickPaint)
        }

        // Health arc indicator along outer rim
        arcRect.set(cx - radius - 6f, cy - radius - 6f, cx + radius + 6f, cy + radius + 6f)
        val arcPaint = Paint(outerRingPaint).apply {
            color = when {
                healthPct < 15 -> Color.parseColor("#FF5252")
                healthPct < 30 -> Color.parseColor("#FFB800")
                else -> Color.parseColor("#00FF9C")
            }
            strokeWidth = 4f
        }
        canvas.drawArc(arcRect, -90f, healthPct * 3.6f, false, arcPaint)

        // Real hardware blips
        for (blip in blips) {
            val rad = Math.toRadians(blip.angleDeg.toDouble())
            val bx = cx + (radius * blip.radiusFraction.coerceIn(0.18f, 0.9f) * cos(rad)).toFloat()
            val by = cy + (radius * blip.radiusFraction.coerceIn(0.18f, 0.9f) * sin(rad)).toFloat()
            val color = when (blip.status) {
                Status.LIVE -> Color.parseColor("#00FF9C")
                Status.WARN -> Color.parseColor("#FFB800")
                Status.ALERT -> Color.parseColor("#FF5252")
            }
            blipPaint.color = Color.argb(70, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawCircle(bx, by, 14f, blipPaint)
            blipPaint.color = color
            canvas.drawCircle(bx, by, 6f, blipPaint)
            canvas.drawText(blip.label, bx + 10f, by + 6f, labelPaint)
        }

        // Central Arc-Reactor core
        canvas.drawCircle(cx, cy, radius * 0.22f, corePaint)
        canvas.drawCircle(cx, cy, radius * 0.19f, coreStrokePaint)
        canvas.drawText("${healthPct}%", cx, cy + 8f, textPaint)
    }
}
