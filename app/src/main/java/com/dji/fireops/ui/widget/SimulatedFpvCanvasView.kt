package com.dji.fireops.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.dji.CameraStreamSource
import java.util.Locale
import kotlin.math.sqrt

/**
 * Modern aviation-grade simulation HUD rendered in Simulation mode (x86_64 emulator),
 * styled after flagship enterprise UAV flight consoles (DJI Pilot 2 / twilight terrain aesthetic).
 */
class SimulatedFpvCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val d = resources.displayMetrics.density
    private var rightInsetPx: Float = 0f

    private var telemetry = AircraftTelemetrySnapshot()
    private var lensName = "广角 1x"
    private var zoomRatio = 1.0
    private var isThermal = false

    private val skyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val horizonGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val terrainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ridgeFarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ridgeMidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ridgeNearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val subtleGridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(36, 255, 255, 255)
        strokeWidth = 1f * d
        style = Paint.Style.STROKE
    }
    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 255, 255, 255)
        strokeWidth = 1.4f * d
        strokeCap = Paint.Cap.ROUND
    }
    private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(240, 255, 255, 255)
        strokeWidth = 1.6f * d
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F59E0B")
        style = Paint.Style.FILL
    }
    private val fireGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val glassBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(235, 255, 255, 255)
    }
    private val glassStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 203, 213, 225)
        strokeWidth = 1f * d
        style = Paint.Style.STROKE
    }
    private val compassTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 15, 23, 42)
        strokeWidth = 1f * d
    }
    private val hudLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#64748B")
        textSize = 9.5f * d
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val hudValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        textSize = 11.5f * d
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }
    private val hudAccentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0284C7")
        textSize = 10f * d
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    fun setRightInsetPx(insetPx: Float) {
        if (rightInsetPx != insetPx) {
            rightInsetPx = insetPx
            invalidate()
        }
    }

    fun updateTelemetry(snapshot: AircraftTelemetrySnapshot, source: CameraStreamSource?) {
        telemetry = snapshot
        if (source != null) {
            lensName = source.lensName
            zoomRatio = source.zoomRatio
            isThermal = source.lensName.contains("IR", ignoreCase = true) ||
                source.lensName.contains("红外")
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val visibleW = (w - rightInsetPx).coerceAtLeast(w * 0.45f)
        val cx = visibleW / 2f
        val cy = h / 2f

        // 1. Atmospheric sky + layered twilight mountain silhouette
        canvas.save()
        canvas.rotate(-telemetry.rollDegrees.toFloat(), cx, cy)
        val pitchOffset = (telemetry.pitchDegrees.toFloat() * 2.2f * d).coerceIn(-h * 0.25f, h * 0.25f)
        val horizonY = cy + pitchOffset

        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, horizonY.coerceAtLeast(1f),
            intArrayOf(
                if (isThermal) Color.parseColor("#1E1B4B") else Color.parseColor("#3B82F6"),
                if (isThermal) Color.parseColor("#4C1D95") else Color.parseColor("#93C5FD"),
                if (isThermal) Color.parseColor("#9D174D") else Color.parseColor("#E0F2FE")
            ),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(-w, -h, w * 2f, horizonY, skyPaint)

        // Subtle daylight horizon haze band
        horizonGlowPaint.shader = LinearGradient(
            0f, horizonY - 34f * d, 0f, horizonY + 12f * d,
            Color.TRANSPARENT,
            if (isThermal) Color.argb(75, 245, 158, 11) else Color.argb(95, 255, 255, 255),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(-w, horizonY - 34f * d, w * 2f, horizonY + 12f * d, horizonGlowPaint)

        terrainPaint.shader = LinearGradient(
            0f, horizonY, 0f, h * 2f,
            if (isThermal) Color.parseColor("#3B1D38") else Color.parseColor("#4B6B5F"),
            if (isThermal) Color.parseColor("#5C2418") else Color.parseColor("#2B413B"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(-w, horizonY, w * 2f, h * 2f, terrainPaint)

        // Far mountain range
        val farRidge = Path().apply {
            moveTo(-w * 0.2f, horizonY + 8f * d)
            lineTo(w * 0.08f, horizonY - 26f * d)
            lineTo(w * 0.26f, horizonY - 12f * d)
            lineTo(w * 0.44f, horizonY - 38f * d)
            lineTo(w * 0.62f, horizonY - 18f * d)
            lineTo(w * 0.84f, horizonY - 32f * d)
            lineTo(w * 1.18f, horizonY - 14f * d)
            lineTo(w * 1.25f, horizonY + 12f * d)
            close()
        }
        ridgeFarPaint.color = if (isThermal) Color.parseColor("#4C1D4F") else Color.parseColor("#94A3B8")
        canvas.drawPath(farRidge, ridgeFarPaint)

        // Mid mountain range
        val midRidge = Path().apply {
            moveTo(-w * 0.2f, horizonY + 18f * d)
            lineTo(w * 0.16f, horizonY - 10f * d)
            lineTo(w * 0.36f, horizonY + 2f * d)
            lineTo(w * 0.58f, horizonY - 16f * d)
            lineTo(w * 0.78f, horizonY + 4f * d)
            lineTo(w * 1.05f, horizonY - 12f * d)
            lineTo(w * 1.25f, horizonY + 22f * d)
            close()
        }
        ridgeMidPaint.color = if (isThermal) Color.parseColor("#3B1A3C") else Color.parseColor("#64748B")
        canvas.drawPath(midRidge, ridgeMidPaint)

        // Near foothill silhouette
        val nearRidge = Path().apply {
            moveTo(-w * 0.2f, horizonY + 34f * d)
            lineTo(w * 0.22f, horizonY + 10f * d)
            lineTo(w * 0.48f, horizonY + 22f * d)
            lineTo(w * 0.74f, horizonY + 8f * d)
            lineTo(w * 1.25f, horizonY + 36f * d)
            close()
        }
        ridgeNearPaint.color = if (isThermal) Color.parseColor("#2B142C") else Color.parseColor("#475569")
        canvas.drawPath(nearRidge, ridgeNearPaint)

        // Ultra-subtle ground perspective reference lines
        for (i in 1..5) {
            val y = horizonY + 24f * d + i * i * 5.2f * d
            if (y < h * 1.4f) {
                canvas.drawLine(-w, y, w * 2f, y, subtleGridPaint)
            }
        }
        for (k in -4..4) {
            canvas.drawLine(cx + k * 24f * d, horizonY + 24f * d, cx + k * 105f * d, h * 1.4f, subtleGridPaint)
        }

        // Minimalist aviation artificial horizon wings + pitch ladder
        canvas.drawLine(cx - 88f * d, horizonY, cx - 26f * d, horizonY, horizonPaint)
        canvas.drawLine(cx + 26f * d, horizonY, cx + 88f * d, horizonY, horizonPaint)
        for (deg in listOf(-10, 10)) {
            val ly = horizonY - deg * 2.2f * d
            canvas.drawLine(cx - 26f * d, ly, cx - 14f * d, ly, horizonPaint)
            canvas.drawLine(cx + 14f * d, ly, cx + 26f * d, ly, horizonPaint)
        }
        canvas.restore()

        // 2. Simulated thermal hotspot glow when airborne or in IR mode
        if (telemetry.isFlying || isThermal) {
            val fx = cx + 44f * d
            val fy = cy + 20f * d
            fireGlowPaint.color = if (isThermal) Color.argb(145, 239, 68, 68) else Color.argb(95, 245, 158, 11)
            canvas.drawCircle(fx, fy, 13f * d, fireGlowPaint)
            fireGlowPaint.color = Color.argb(230, 253, 224, 71)
            canvas.drawCircle(fx, fy, 4.5f * d, fireGlowPaint)
        }

        // 3. Minimalist DJI Pilot 2-style corner-bracket center reticle
        val r = 14f * d
        val seg = 6f * d
        canvas.drawLine(cx - r, cy - r, cx - r + seg, cy - r, reticlePaint)
        canvas.drawLine(cx - r, cy - r, cx - r, cy - r + seg, reticlePaint)
        canvas.drawLine(cx + r, cy - r, cx + r - seg, cy - r, reticlePaint)
        canvas.drawLine(cx + r, cy - r, cx + r, cy - r + seg, reticlePaint)
        canvas.drawLine(cx - r, cy + r, cx - r + seg, cy + r, reticlePaint)
        canvas.drawLine(cx - r, cy + r, cx - r, cy + r - seg, reticlePaint)
        canvas.drawLine(cx + r, cy + r, cx + r - seg, cy + r, reticlePaint)
        canvas.drawLine(cx + r, cy + r, cx + r, cy + r - seg, reticlePaint)
        canvas.drawCircle(cx, cy, 2.2f * d, accentDotPaint)

        // 4. Top compass heading pill + micro ticks
        val compassY = 66f * d
        val yaw = ((telemetry.yawDegrees % 360.0) + 360.0) % 360.0
        val pillHalfW = 104f * d
        canvas.drawRoundRect(
            cx - pillHalfW, compassY - 14f * d,
            cx + pillHalfW, compassY + 10f * d,
            12f * d, 12f * d, glassBgPaint
        )
        canvas.drawRoundRect(
            cx - pillHalfW, compassY - 14f * d,
            cx + pillHalfW, compassY + 10f * d,
            12f * d, 12f * d, glassStrokePaint
        )
        for (tick in -4..4) {
            if (tick == 0) continue
            val tx = cx + tick * 20f * d
            val th = if (tick % 2 == 0) 4f * d else 2.5f * d
            canvas.drawLine(tx, compassY + 10f * d, tx, compassY + 10f * d + th, compassTickPaint)
        }
        hudValuePaint.textAlign = Paint.Align.CENTER
        hudValuePaint.textSize = 10.5f * d
        canvas.drawText(
            String.format(Locale.US, "HDG %03.0f°   ·   %s %.1fx", yaw, lensName, zoomRatio),
            cx,
            compassY + 1f * d,
            hudValuePaint
        )

        // 5. Laser rangefinder sleek chip beneath reticle
        val laser = telemetry.laserMeasure
        val lrfStr = if (laser.isValid && laser.distanceMeters != null) {
            String.format(Locale.US, "LRF  %.1f m", laser.distanceMeters)
        } else {
            "LRF  --"
        }
        val lrfY = cy + r + 20f * d
        canvas.drawRoundRect(cx - 42f * d, lrfY - 11f * d, cx + 42f * d, lrfY + 6f * d, 8f * d, 8f * d, glassBgPaint)
        hudAccentPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(lrfStr, cx, lrfY + 1f * d, hudAccentPaint)

        // 6. Refined Frosted Telemetry Card (positioned cleanly to the right of left camera dock)
        val speed = sqrt(telemetry.velocityX * telemetry.velocityX + telemetry.velocityY * telemetry.velocityY)
        val cardLeft = 104f * d
        val cardTop = cy - 42f * d
        val cardRight = cardLeft + 124f * d
        val cardBottom = cardTop + 88f * d
        canvas.drawRoundRect(cardLeft, cardTop, cardRight, cardBottom, 12f * d, 12f * d, glassBgPaint)
        canvas.drawRoundRect(cardLeft, cardTop, cardRight, cardBottom, 12f * d, 12f * d, glassStrokePaint)

        val labelX = cardLeft + 11f * d
        val valueX = cardRight - 11f * d
        hudLabelPaint.textAlign = Paint.Align.LEFT
        hudValuePaint.textAlign = Paint.Align.RIGHT
        hudValuePaint.textSize = 11f * d
        hudAccentPaint.textAlign = Paint.Align.RIGHT

        val row1 = cardTop + 20f * d
        val row2 = cardTop + 40f * d
        val row3 = cardTop + 60f * d
        val row4 = cardTop + 79f * d

        canvas.drawText("ALT", labelX, row1, hudLabelPaint)
        canvas.drawText(String.format(Locale.US, "%.1f m", telemetry.relativeAltitude.meters), valueX, row1, hudValuePaint)

        canvas.drawText("SPD", labelX, row2, hudLabelPaint)
        canvas.drawText(String.format(Locale.US, "%.1f m/s", speed), valueX, row2, hudValuePaint)

        canvas.drawText("ASL", labelX, row3, hudLabelPaint)
        val aslStr = telemetry.takeoffAltitudeAsl?.let {
            String.format(Locale.US, "%.0f m", it.meters + telemetry.relativeAltitude.meters)
        } ?: "--"
        canvas.drawText(aslStr, valueX, row3, hudValuePaint)

        canvas.drawText("云台", labelX, row4, hudLabelPaint)
        canvas.drawText(
            String.format(Locale.US, "%+.0f° / %.0f°", telemetry.gimbalPitchDegrees, telemetry.gimbalYawDegrees),
            valueX,
            row4,
            hudAccentPaint
        )
    }
}
