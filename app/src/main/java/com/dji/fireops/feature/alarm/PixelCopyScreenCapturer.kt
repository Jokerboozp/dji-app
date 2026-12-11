package com.dji.fireops.feature.alarm

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import com.dji.fireops.R
import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class CapturedFrame(
    val bitmap: Bitmap,
    val file: File
)

/**
 * In-process zero-prompt screenshot capturer using PixelCopy (replaces MediaProjection service).
 * Composites hardware FPV SurfaceView (when present on DJI RC) beneath transparent HUD overlays
 * so the opaque root window background never erases the hardware video layer.
 */
@Singleton
class PixelCopyScreenCapturer @Inject constructor(
    private val storageManager: AppStorageManager
) {
    suspend fun captureCockpit(activity: Activity): AppResult<CapturedFrame> {
        val rootView = activity.window?.decorView?.rootView
            ?: return AppResult.Failure(AppError.Unknown("无法获取窗口视图"))
        val width = rootView.width.coerceAtLeast(1)
        val height = rootView.height.coerceAtLeast(1)

        val resultBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(resultBitmap)

        val surfaceView = findPrimarySurfaceView(rootView)
        var surfaceCopied = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && surfaceView != null) {
            val svBitmap = Bitmap.createBitmap(
                surfaceView.width.coerceAtLeast(1),
                surfaceView.height.coerceAtLeast(1),
                Bitmap.Config.ARGB_8888
            )
            surfaceCopied = pixelCopySurface(surfaceView, svBitmap)
            if (surfaceCopied) {
                val loc = IntArray(2)
                surfaceView.getLocationInWindow(loc)
                canvas.drawBitmap(
                    svBitmap,
                    null,
                    Rect(loc[0], loc[1], loc[0] + svBitmap.width, loc[1] + svBitmap.height),
                    null
                )
            }
            svBitmap.recycle()
        }

        if (surfaceCopied && surfaceView != null) {
            // Draw transparent HUD overlays individually without triggering opaque root background
            drawOverlayChild(activity, rootView, canvas, R.id.cockpitHostContainer, skipView = surfaceView)
            drawOverlayChild(activity, rootView, canvas, R.id.topBarContainer, skipView = null)
            drawOverlayChild(activity, rootView, canvas, R.id.missionControlBar, skipView = null)
            drawOverlayChild(activity, rootView, canvas, R.id.businessDrawerPanel, skipView = null)
        } else {
            val windowBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val windowOk = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && activity.window != null) {
                pixelCopyWindow(activity, windowBitmap)
            } else {
                false
            }
            if (windowOk) {
                canvas.drawBitmap(windowBitmap, 0f, 0f, null)
            } else {
                rootView.draw(canvas)
            }
            windowBitmap.recycle()
        }

        val outFile = File(storageManager.screenshotsDir(), "alarm_raw_${System.currentTimeMillis()}.jpg")
        return withContext(Dispatchers.IO) {
            runCatching {
                val maxWidth = 1920
                val scaled = if (resultBitmap.width > maxWidth) {
                    val targetH = ((resultBitmap.height.toFloat() / resultBitmap.width) * maxWidth).roundToInt().coerceAtLeast(1)
                    Bitmap.createScaledBitmap(resultBitmap, maxWidth, targetH, true)
                } else {
                    resultBitmap
                }
                FileOutputStream(outFile).use { fos ->
                    scaled.compress(Bitmap.CompressFormat.JPEG, 90, fos)
                }
                if (scaled !== resultBitmap) {
                    resultBitmap.recycle()
                }
                AppResult.Success(CapturedFrame(scaled, outFile))
            }.getOrElse { ex ->
                resultBitmap.recycle()
                AppResult.Failure(AppError.Unknown("保存截屏失败: ${ex.message}", ex))
            }
        }
    }

    private fun drawOverlayChild(
        activity: Activity,
        rootView: View,
        canvas: Canvas,
        viewId: Int,
        skipView: View?
    ) {
        val child = activity.findViewById<View>(viewId) ?: return
        if (child.visibility != View.VISIBLE || child.width <= 0 || child.height <= 0) return
        val rootLoc = IntArray(2)
        val childLoc = IntArray(2)
        rootView.getLocationInWindow(rootLoc)
        child.getLocationInWindow(childLoc)
        val dx = (childLoc[0] - rootLoc[0]).toFloat()
        val dy = (childLoc[1] - rootLoc[1]).toFloat()

        if (skipView == null) {
            canvas.save()
            canvas.translate(dx, dy)
            child.draw(canvas)
            canvas.restore()
        } else if (child is ViewGroup) {
            // Draw sibling widgets above the primary SurfaceView (secondary PIP, HSI, lens/camera controls)
            for (i in 0 until child.childCount) {
                val grandChild = child.getChildAt(i)
                if (grandChild === skipView || containsView(grandChild, skipView)) {
                    if (grandChild is ViewGroup) {
                        for (j in 0 until grandChild.childCount) {
                            val sub = grandChild.getChildAt(j)
                            if (sub !== skipView && sub.visibility == View.VISIBLE) {
                                val subLoc = IntArray(2)
                                sub.getLocationInWindow(subLoc)
                                canvas.save()
                                canvas.translate((subLoc[0] - rootLoc[0]).toFloat(), (subLoc[1] - rootLoc[1]).toFloat())
                                sub.draw(canvas)
                                canvas.restore()
                            }
                        }
                    }
                    continue
                }
                if (grandChild.visibility != View.VISIBLE) continue
                val gLoc = IntArray(2)
                grandChild.getLocationInWindow(gLoc)
                canvas.save()
                canvas.translate((gLoc[0] - rootLoc[0]).toFloat(), (gLoc[1] - rootLoc[1]).toFloat())
                grandChild.draw(canvas)
                canvas.restore()
            }
        }
    }

    private fun containsView(container: View, target: View): Boolean {
        if (container === target) return true
        if (container !is ViewGroup) return false
        for (i in 0 until container.childCount) {
            if (containsView(container.getChildAt(i), target)) return true
        }
        return false
    }

    private suspend fun pixelCopySurface(surfaceView: SurfaceView, bitmap: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return suspendCancellableCoroutine { cont ->
            try {
                PixelCopy.request(
                    surfaceView,
                    bitmap,
                    { result ->
                        if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS)
                    },
                    Handler(Looper.getMainLooper())
                )
            } catch (ex: Throwable) {
                Timber.w(ex, "PixelCopy SurfaceView failed")
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    private suspend fun pixelCopyWindow(activity: Activity, bitmap: Bitmap): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        return suspendCancellableCoroutine { cont ->
            try {
                PixelCopy.request(
                    activity.window,
                    bitmap,
                    { result ->
                        if (cont.isActive) cont.resume(result == PixelCopy.SUCCESS)
                    },
                    Handler(Looper.getMainLooper())
                )
            } catch (ex: Throwable) {
                Timber.w(ex, "PixelCopy window failed, falling back to Canvas draw")
                if (cont.isActive) cont.resume(false)
            }
        }
    }

    /**
     * Picks the largest valid SurfaceView so full-screen primary FPV is selected instead of PIP/mini-map.
     */
    private fun findPrimarySurfaceView(root: View): SurfaceView? {
        val candidates = mutableListOf<SurfaceView>()
        collectSurfaceViews(root, candidates)
        return candidates.maxByOrNull { it.width.toLong() * it.height.toLong() }
    }

    private fun collectSurfaceViews(view: View, out: MutableList<SurfaceView>) {
        if (view.visibility != View.VISIBLE) return
        if (view is SurfaceView && view.holder.surface?.isValid == true && view.width > 0 && view.height > 0) {
            out.add(view)
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                collectSurfaceViews(view.getChildAt(i), out)
            }
        }
    }
}
