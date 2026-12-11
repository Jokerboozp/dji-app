package com.dji.fireops.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/**
 * In-process screenshot annotation canvas supporting Red/Yellow/Cyan strokes, width presets,
 * undo/clear, and IO-offloaded JPEG export.
 */
class DrawingCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class ColoredStroke(val path: Path, val color: Int, val widthPx: Float)

    private var baseBitmap: Bitmap? = null
    private val strokes = mutableListOf<ColoredStroke>()
    private var activeStroke: ColoredStroke? = null
    private var currentColor: Int = Color.parseColor("#FF4D5A")
    private var currentStrokeWidthPx: Float = 8f

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 8f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val destRect = RectF()

    fun setScreenshotBitmap(bitmap: Bitmap) {
        baseBitmap = bitmap
        strokes.clear()
        invalidate()
    }

    fun setBrushColor(color: Int) {
        currentColor = color
    }

    fun setStrokeWidth(widthPx: Float) {
        currentStrokeWidthPx = widthPx.coerceIn(3f, 28f)
    }

    fun undo() {
        if (strokes.isNotEmpty()) {
            strokes.removeAt(strokes.lastIndex)
            invalidate()
        }
    }

    fun clearStrokes() {
        strokes.clear()
        invalidate()
    }

    suspend fun exportAnnotatedJpeg(outFile: File, quality: Int = 90): File {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val outBmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(outBmp)
        draw(c)
        return withContext(Dispatchers.IO) {
            try {
                FileOutputStream(outFile).use { fos ->
                    outBmp.compress(Bitmap.CompressFormat.JPEG, quality, fos)
                }
                outFile
            } finally {
                outBmp.recycle()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        canvas.drawColor(Color.parseColor("#081018"))

        baseBitmap?.let { bmp ->
            val scale = minOf(w / bmp.width, h / bmp.height)
            val dw = bmp.width * scale
            val dh = bmp.height * scale
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f
            destRect.set(left, top, left + dw, top + dh)
            canvas.drawBitmap(bmp, null, destRect, null)
        }

        strokes.forEach { stroke ->
            strokePaint.color = stroke.color
            strokePaint.strokeWidth = stroke.widthPx
            canvas.drawPath(stroke.path, strokePaint)
        }
        activeStroke?.let { stroke ->
            strokePaint.color = stroke.color
            strokePaint.strokeWidth = stroke.widthPx
            canvas.drawPath(stroke.path, strokePaint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val p = Path().apply { moveTo(x, y) }
                activeStroke = ColoredStroke(p, currentColor, currentStrokeWidthPx)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                activeStroke?.path?.lineTo(x, y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeStroke?.let { strokes.add(it) }
                activeStroke = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
