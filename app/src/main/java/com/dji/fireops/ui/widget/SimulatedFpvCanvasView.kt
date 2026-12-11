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
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Aviation-grade interactive simulation HUD rendered in Simulation mode (x86_64 emulator),
 * driven directly by live AircraftTelemetrySnapshot & CameraStreamSource flows.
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
    private val terrainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ridgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#182B40")
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(42, 0, 211, 255)
        strokeWidth = 1.2f * d
        style = Paint.Style.STROKE
    }
    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#7700D3FF")
        strokeWidth = 1.4f * d
    }
    private val reticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00D3FF")
        strokeWidth = 1.5f * d
        style = Paint.Style.STROKE
    }
    private val amberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFCE54")
        strokeWidth = 1.5f * d
        style = Paint.Style.STROKE
    }
    private val fireGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E6F4FF")
        textSize = 11f * d
        typeface = Typeface.MONOSPACE
        setShadowLayer(2f * d, 0f, 1f, Color.BLACK)
    }
    private val hudSubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00D3FF")
        textSize = 10f * d
        typeface = Typeface.MONOSPACE
        setShadowLayer(2f * d, 0f, 1f, Color.BLACK)
    }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 10, 18, 29)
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

        // Background sky + terrain rotated by aircraft roll & pitch
        canvas.save()
        canvas.rotate(-telemetry.rollDegrees.toFloat(), cx, cy)
        val pitchOffset = (telemetry.pitchDegrees.toFloat() * 2.2f * d).coerceIn(-h * 0.25f, h * 0.25f)
        val horizonY = cy + pitchOffset

        skyPaint.shader = LinearGradient(
            0f, 0f, 0f, horizonY.coerceAtLeast(1f),
            if (isThermal) Color.parseColor("#141926") else Color.parseColor("#0A1D33"),
            if (isThermal) Color.parseColor("#2A223B") else Color.parseColor("#143454"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(-w, -h, w * 2f, horizonY, skyPaint)

        terrainPaint.shader = LinearGradient(
            0f, horizonY, 0f, h * 2f,
            if (isThermal) Color.parseColor("#24192D") else Color.parseColor("#112130"),
            if (isThermal) Color.parseColor("#3B2118") else Color.parseColor("#09131C"),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(-w, horizonY, w * 2f, h * 2f, terrainPaint)

        // Qinling ridge silhouette
        val ridgePath = Path().apply {
            moveTo(-w * 0.2f, horizonY + 4f * d)
            lineTo(w * 0.14f, horizonY - 20f * d)
            lineTo(w * 0.34f, horizonY - 8f * d)
            lineTo(w * 0.56f, horizonY - 28f * d)
            lineTo(w * 0.78f, horizonY - 12f * d)
            lineTo(w * 1.15f, horizonY - 22f * d)
            lineTo(w * 1.2f, horizonY + 6f * d)
            close()
        }
        ridgePaint.color = if (isThermal) Color.parseColor("#2E1D38") else Color.parseColor("#162B40")
        canvas.drawPath(ridgePath, ridgePaint)

        // Perspective ground grid
        for (i in 1..6) {
            val y = horizonY + i * i * 4.5f * d
            if (y < h * 1.4f) {
                canvas.drawLine(-w, y, w * 2f, y, gridPaint)
            }
        }
        for (k in -5..5) {
            canvas.drawLine(cx + k * 20f * d, horizonY, cx + k * 90f * d, h * 1.4f, gridPaint)
        }

        // Horizon line + pitch ladder
        canvas.drawLine(cx - 110f * d, horizonY, cx - 22f * d, horizonY, horizonPaint)
        canvas.drawLine(cx + 22f * d, horizonY, cx + 110f * d, horizonY, horizonPaint)
        for (deg in listOf(-10, 10)) {
            val ly = horizonY - deg * 2.2f * d
            canvas.drawLine(cx - 34f * d, ly, cx - 14f * d, ly, horizonPaint)
            canvas.drawLine(cx + 14f * d, ly, cx + 34f * d, ly, horizonPaint)
        }
        canvas.restore()

        // Simulated thermal target flare near center when airborne or IR mode
        if (telemetry.isFlying || isThermal) {
            val fx = cx + 44f * d
            val fy = cy + 20f * d
            fireGlowPaint.color = if (isThermal) Color.argb(175, 255, 90, 35) else Color.argb(115, 255, 165, 44)
            canvas.drawCircle(fx, fy, 11f * d, fireGlowPaint)
            fireGlowPaint.color = Color.argb(220, 255, 224, 110)
            canvas.drawCircle(fx, fy, 4f * d, fireGlowPaint)
        }

        // Center Laser Crosshair Reticle
        val r = 13f * d
        canvas.drawCircle(cx, cy, r, reticlePaint)
        canvas.drawLine(cx - r - 8f * d, cy, cx - r + 3f * d, cy, reticlePaint)
        canvas.drawLine(cx + r - 3f * d, cy, cx + r + 8f * d, cy, reticlePaint)
        canvas.drawLine(cx, cy - r - 8f * d, cx, cy - r + 3f * d, reticlePaint)
        canvas.drawLine(cx, cy + r - 3f * d, cx, cy + r + 8f * d, reticlePaint)
        canvas.drawPoint(cx, cy, amberPaint)

        // Top compass heading tape (placed well below 42dp topBarContainer)
        val compassY = 66f * d
        val yaw = ((telemetry.yawDegrees % 360.0) + 360.0) % 360.0
        canvas.drawRoundRect(
            cx - 95f * d,
            compassY - 14f * d,
            cx + 95f * d,
            compassY + 7f * d,
            6f * d,
            6f * d,
            badgeBgPaint
        )
        hudSubPaint.textAlign = Paint.Align.CENTER
        canvas.drawText(
            String.format(Locale.US, "HDG %03.0f° | %s %.1fx", yaw, lensName, zoomRatio),
            cx,
            compassY,
            hudSubPaint
        )

        // Laser rangefinder readout under reticle
        val laser = telemetry.laserMeasure
        val lrfStr = if (laser.isValid && laser.distanceMeters != null) {
            String.format(Locale.US, "LRF %.1fm", laser.distanceMeters)
        } else {
            "LRF --"
        }
        canvas.drawText(lrfStr, cx, cy + r + 16f * d, hudSubPaint)

        // Left-side flight telemetry strip positioned cleanly to the RIGHT of simQuickCameraControls
        val speed = sqrt(
            telemetry.velocityX * telemetry.velocityX +
                telemetry.velocityY * telemetry.velocityY
        )
        val leftX = 110f * d
        val hudMidY = cy - 26f * d
        canvas.drawRoundRect(
            leftX - 8f * d,
            hudMidY - 16f * d,
            leftX + 120f * d,
            hudMidY + 56f * d,
            8f * d,
            8f * d,
            badgeBgPaint
        )
        hudTextPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(
            String.format(Locale.US, "ALT %5.1fm", telemetry.relativeAltitude.meters),
            leftX,
            hudMidY,
            hudTextPaint
        )
        canvas.drawText(
            String.format(Locale.US, "SPD %5.1fm/s", speed),
            leftX,
            hudMidY + 16f * d,
            hudTextPaint
        )
        val aslStr = telemetry.takeoffAltitudeAsl?.let {
            String.format(Locale.US, "ASL %5.0fm", it.meters + telemetry.relativeAltitude.meters)
        } ?: "ASL   --"
        canvas.drawText(aslStr, leftX, hudMidY + 32f * d, hudTextPaint)

        val gStr = String.format(
            Locale.US,
            "云台 %+.0f°/%.0f°",
            telemetry.gimbalPitchDegrees,
            telemetry.gimbalYawDegrees
        )
        hudSubPaint.textAlign = Paint.Align.LEFT
        canvas.drawText(gStr, leftX, hudMidY + 48f * d, hudSubPaint)
    }
}
