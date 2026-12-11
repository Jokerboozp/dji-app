package com.dji.fireops.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.dji.fireops.domain.model.CoordinateConverter.toGcj02
import com.dji.fireops.domain.model.CoordinateConverter.toWgs84
import com.dji.fireops.domain.model.Gcj02Point
import com.dji.fireops.domain.model.Wgs84Point
import java.util.Locale
import kotlin.math.hypot

/**
 * Interactive route editor map view keeping GCJ02 display coordinates inside
 * and explicitly converting to WGS84 for KML export and flight controllers.
 * Supports: tap to add, drag waypoints, select & delete specific waypoint, tap '+' midpoint to insert,
 * per-segment meter labels, reverse, undo, and zoom.
 */
class InteractiveRouteMapView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var centerGcj = Wgs84Point(34.2007035, 108.8206850).toGcj02()
    private var spanLat = 0.012
    private var spanLon = 0.016

    private val gcjWaypoints = mutableListOf<Gcj02Point>()
    private var selectedIndex: Int = -1
    private var draggingIndex: Int = -1
    private var onWaypointsChangedListener: ((List<Wgs84Point>) -> Unit)? = null
    private var onSelectionChangedListener: ((Int) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#F8FAFC")
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E2E8F0")
        strokeWidth = 1.2f
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        strokeWidth = 4.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val selectedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F172A")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val wpFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        style = Paint.Style.FILL
    }
    private val wpFirstPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#059669")
        style = Paint.Style.FILL
    }
    private val wpStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }
    private val midpointFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0F2FE")
        style = Paint.Style.FILL
    }
    private val midpointStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0284C7")
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(4f, 4f), 0f)
    }
    private val wpLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFFFFF")
        textSize = 22f
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val distLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#334155")
        textSize = 18f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#475569")
        textSize = 20f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    fun setOnWaypointsChangedListener(listener: (List<Wgs84Point>) -> Unit) {
        onWaypointsChangedListener = listener
    }

    fun setOnSelectionChangedListener(listener: (Int) -> Unit) {
        onSelectionChangedListener = listener
    }

    fun setInitialWgs84Waypoints(points: List<Wgs84Point>) {
        gcjWaypoints.clear()
        points.filter { it.isValid() }.forEach { gcjWaypoints.add(it.toGcj02()) }
        if (gcjWaypoints.isNotEmpty()) {
            val avgLat = gcjWaypoints.map { it.latitude }.average()
            val avgLon = gcjWaypoints.map { it.longitude }.average()
            centerGcj = Gcj02Point(avgLat, avgLon)
        }
        selectedIndex = gcjWaypoints.lastIndex
        invalidate()
        notifyChanged()
    }

    fun jumpToCenterWgs84(point: Wgs84Point) {
        if (!point.isValid()) return
        centerGcj = point.toGcj02()
        invalidate()
    }

    fun appendWgs84Waypoint(point: Wgs84Point) {
        if (!point.isValid()) return
        gcjWaypoints.add(point.toGcj02())
        centerGcj = gcjWaypoints.last()
        selectedIndex = gcjWaypoints.lastIndex
        invalidate()
        notifyChanged()
    }

    fun zoom(factor: Double) {
        spanLat = (spanLat * factor).coerceIn(0.002, 0.2)
        spanLon = (spanLon * factor).coerceIn(0.0025, 0.25)
        invalidate()
    }

    fun reverseWaypoints() {
        gcjWaypoints.reverse()
        selectedIndex = gcjWaypoints.lastIndex
        invalidate()
        notifyChanged()
    }

    fun deleteSelectedOrLast() {
        if (gcjWaypoints.isEmpty()) return
        val idx = if (selectedIndex in gcjWaypoints.indices) selectedIndex else gcjWaypoints.lastIndex
        gcjWaypoints.removeAt(idx)
        selectedIndex = if (gcjWaypoints.isEmpty()) -1 else (idx - 1).coerceAtLeast(0)
        invalidate()
        notifyChanged()
    }

    fun undoLastWaypoint() = deleteSelectedOrLast()

    fun clearWaypoints() {
        gcjWaypoints.clear()
        selectedIndex = -1
        invalidate()
        notifyChanged()
    }

    fun selectedWaypointIndex(): Int = selectedIndex

    fun currentWgs84Waypoints(): List<Wgs84Point> = gcjWaypoints.map { it.toWgs84() }

    private fun notifyChanged() {
        onSelectionChangedListener?.invoke(selectedIndex)
        onWaypointsChangedListener?.invoke(currentWgs84Waypoints())
    }

    private fun toScreenX(pt: Gcj02Point): Float {
        val w = width.toFloat().coerceAtLeast(1f)
        val minLon = centerGcj.longitude - spanLon / 2.0
        return (((pt.longitude - minLon) / spanLon) * w).toFloat()
    }

    private fun toScreenY(pt: Gcj02Point): Float {
        val h = height.toFloat().coerceAtLeast(1f)
        val minLat = centerGcj.latitude - spanLat / 2.0
        return ((1.0 - (pt.latitude - minLat) / spanLat) * h).toFloat()
    }

    private fun fromScreen(x: Float, y: Float): Gcj02Point {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val minLon = centerGcj.longitude - spanLon / 2.0
        val minLat = centerGcj.latitude - spanLat / 2.0
        val lon = minLon + (x / w) * spanLon
        val lat = minLat + (1.0 - y / h) * spanLat
        return Gcj02Point(lat, lon)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        canvas.drawRoundRect(0f, 0f, w, h, 12f, 12f, bgPaint)

        for (i in 1..5) {
            canvas.drawLine(0f, h * i / 6f, w, h * i / 6f, gridPaint)
            canvas.drawLine(w * i / 6f, 0f, w * i / 6f, h, gridPaint)
        }

        if (gcjWaypoints.size >= 2) {
            val path = Path()
            gcjWaypoints.forEachIndexed { idx, pt ->
                val sx = toScreenX(pt)
                val sy = toScreenY(pt)
                if (idx == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            canvas.drawPath(path, linePaint)

            // Draw midpoint '+' insert handles and segment distance labels
            val wgsPts = currentWgs84Waypoints()
            for (i in 0 until gcjWaypoints.size - 1) {
                val mx = (toScreenX(gcjWaypoints[i]) + toScreenX(gcjWaypoints[i + 1])) / 2f
                val my = (toScreenY(gcjWaypoints[i]) + toScreenY(gcjWaypoints[i + 1])) / 2f
                canvas.drawCircle(mx, my, 12f, midpointFillPaint)
                canvas.drawCircle(mx, my, 12f, midpointStrokePaint)
                val segDist = wgsPts[i].distanceMetersTo(wgsPts[i + 1])
                canvas.drawText("+${segDist.toInt()}m", mx, my - 16f, distLabelPaint)
            }
        }

        gcjWaypoints.forEachIndexed { idx, pt ->
            val sx = toScreenX(pt)
            val sy = toScreenY(pt)
            val fill = if (idx == 0) wpFirstPaint else wpFillPaint
            if (idx == selectedIndex) {
                canvas.drawCircle(sx, sy, 23f, selectedRingPaint)
            }
            canvas.drawCircle(sx, sy, 17f, fill)
            canvas.drawCircle(sx, sy, 17f, wpStrokePaint)
            val label = if (idx == 0) "S" else "${idx + 1}"
            canvas.drawText(label, sx, sy + 7f, wpLabelPaint)
        }

        val selWgs = gcjWaypoints.getOrNull(selectedIndex)?.toWgs84() ?: gcjWaypoints.lastOrNull()?.toWgs84()
        val hint = if (selWgs != null) {
            val idxLabel = if (selectedIndex >= 0) "WP${selectedIndex + 1}" else "末点"
            String.format(
                Locale.US,
                "点+插点 / 拖航点 | %s WGS84: %.5f, %.5f",
                idxLabel,
                selWgs.latitude,
                selWgs.longitude
            )
        } else {
            "点击画布添加航点（GCJ02 规划边界自动转 WGS84）"
        }
        canvas.drawText(hint, 12f, 24f, infoPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                draggingIndex = gcjWaypoints.indexOfFirst { pt ->
                    hypot((toScreenX(pt) - x).toDouble(), (toScreenY(pt) - y).toDouble()) <= 34.0
                }
                if (draggingIndex >= 0) {
                    selectedIndex = draggingIndex
                    invalidate()
                    notifyChanged()
                    return true
                }

                // Check midpoint '+' handle click to insert between segment i and i+1
                for (i in 0 until gcjWaypoints.size - 1) {
                    val mx = (toScreenX(gcjWaypoints[i]) + toScreenX(gcjWaypoints[i + 1])) / 2f
                    val my = (toScreenY(gcjWaypoints[i]) + toScreenY(gcjWaypoints[i + 1])) / 2f
                    if (hypot((mx - x).toDouble(), (my - y).toDouble()) <= 28.0) {
                        val mid = fromScreen(x, y)
                        gcjWaypoints.add(i + 1, mid)
                        selectedIndex = i + 1
                        draggingIndex = i + 1
                        invalidate()
                        notifyChanged()
                        return true
                    }
                }

                // Append new waypoint
                gcjWaypoints.add(fromScreen(x, y))
                selectedIndex = gcjWaypoints.lastIndex
                draggingIndex = gcjWaypoints.lastIndex
                invalidate()
                notifyChanged()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (draggingIndex in gcjWaypoints.indices) {
                    gcjWaypoints[draggingIndex] = fromScreen(x, y)
                    invalidate()
                    notifyChanged()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                draggingIndex = -1
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
