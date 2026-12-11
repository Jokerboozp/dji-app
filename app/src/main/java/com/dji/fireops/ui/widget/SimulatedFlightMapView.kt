package com.dji.fireops.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.dji.fireops.domain.model.Wgs84Point
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Interactive tactical mini-map plotting home, planned WGS84 waypoints, flight trail,
 * fire points, and live aircraft heading.
 */
class SimulatedFlightMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var aircraftPoint: Wgs84Point? = null
    private var aircraftYawDeg: Double = 0.0
    private var waypoints: List<Wgs84Point> = emptyList()
    private var trail: List<Wgs84Point> = emptyList()
    private var fireTarget: Wgs84Point? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F5F8FAFC")
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CBD5E1")
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        strokeWidth = 1.2f
    }
    private val routePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        strokeWidth = 4.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0284C7")
        strokeWidth = 3f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(10f, 6f), 0f)
    }
    private val wpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        style = Paint.Style.FILL
    }
    private val wpTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 16f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val firePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#DC2626")
        style = Paint.Style.FILL
    }
    private val uavPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#059669")
        style = Paint.Style.FILL
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#475569")
        textSize = 18f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun updateMapState(
        aircraft: Wgs84Point?,
        yawDegrees: Double,
        plannedWaypoints: List<Wgs84Point>,
        flightTrail: List<Wgs84Point>,
        target: Wgs84Point?
    ) {
        aircraftPoint = aircraft
        aircraftYawDeg = yawDegrees
        waypoints = plannedWaypoints
        trail = flightTrail
        fireTarget = target
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        canvas.drawRoundRect(0f, 0f, w, h, 24f, 24f, bgPaint)
        canvas.drawRoundRect(1f, 1f, w - 1f, h - 1f, 24f, 24f, borderPaint)
        for (i in 1..4) {
            canvas.drawLine(0f, h * i / 5f, w, h * i / 5f, gridPaint)
            canvas.drawLine(w * i / 5f, 0f, w * i / 5f, h, gridPaint)
        }

        val allPts = buildList {
            aircraftPoint?.takeIf { it.isValid() }?.let(::add)
            addAll(waypoints.filter { it.isValid() })
            addAll(trail.filter { it.isValid() })
            fireTarget?.takeIf { it.isValid() }?.let(::add)
        }

        if (allPts.isEmpty()) {
            canvas.drawText("MAP WAIT GPS", 16f, 30f, labelPaint)
            return
        }

        val minLat = allPts.minOf { it.latitude }
        val maxLat = allPts.maxOf { it.latitude }
        val minLon = allPts.minOf { it.longitude }
        val maxLon = allPts.maxOf { it.longitude }

        val centerLat = (minLat + maxLat) / 2.0
        val centerLon = (minLon + maxLon) / 2.0
        val spanLat = max(maxLat - minLat, 0.0045) * 1.45
        val spanLon = max(maxLon - minLon, 0.0055) * 1.45

        val pad = 18f
        val drawW = w - pad * 2
        val drawH = h - pad * 2

        fun toX(pt: Wgs84Point): Float = (pad + ((pt.longitude - (centerLon - spanLon / 2)) / spanLon) * drawW).toFloat()
        fun toY(pt: Wgs84Point): Float = (pad + (1.0 - (pt.latitude - (centerLat - spanLat / 2)) / spanLat) * drawH).toFloat()

        // Draw planned route
        if (waypoints.size >= 2) {
            val path = Path()
            waypoints.forEachIndexed { idx, pt ->
                val x = toX(pt)
                val y = toY(pt)
                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            canvas.drawPath(path, routePaint)
        }

        // Draw trail
        if (trail.size >= 2) {
            val tPath = Path()
            trail.forEachIndexed { idx, pt ->
                val x = toX(pt)
                val y = toY(pt)
                if (idx == 0) tPath.moveTo(x, y) else tPath.lineTo(x, y)
            }
            canvas.drawPath(tPath, trailPaint)
        }

        // Draw waypoints
        waypoints.forEachIndexed { idx, pt ->
            val x = toX(pt)
            val y = toY(pt)
            canvas.drawCircle(x, y, 11f, wpPaint)
            canvas.drawText("${idx + 1}", x, y + 6f, wpTextPaint)
        }

        // Draw fire target
        fireTarget?.takeIf { it.isValid() }?.let { ft ->
            val fx = toX(ft)
            val fy = toY(ft)
            val diamond = Path().apply {
                moveTo(fx, fy - 12f)
                lineTo(fx + 10f, fy)
                lineTo(fx, fy + 12f)
                lineTo(fx - 10f, fy)
                close()
            }
            canvas.drawPath(diamond, firePaint)
        }

        // Draw aircraft chevron
        aircraftPoint?.takeIf { it.isValid() }?.let { ac ->
            val ax = toX(ac)
            val ay = toY(ac)
            val rad = Math.toRadians(aircraftYawDeg)
            val tipX = ax + (14f * sin(rad)).toFloat()
            val tipY = ay - (14f * cos(rad)).toFloat()
            val leftX = ax + (10f * sin(rad - 2.4)).toFloat()
            val leftY = ay - (10f * cos(rad - 2.4)).toFloat()
            val rightX = ax + (10f * sin(rad + 2.4)).toFloat()
            val rightY = ay - (10f * cos(rad + 2.4)).toFloat()

            val arrow = Path().apply {
                moveTo(tipX, tipY)
                lineTo(leftX, leftY)
                lineTo(ax, ay)
                lineTo(rightX, rightY)
                close()
            }
            canvas.drawPath(arrow, uavPaint)
        }

        canvas.drawText("WGS84 态势小地图", 12f, 22f, labelPaint)
    }
}
