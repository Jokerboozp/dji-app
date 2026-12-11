package com.dji.fireops.ui

import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.dji.fireops.R
import com.dji.fireops.databinding.LayoutCockpitDjiUxsdkBinding
import com.dji.fireops.dji.CameraIndexCompat
import dji.sdk.keyvalue.value.common.CameraLensType
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.v5.network.DJINetworkManager
import dji.v5.network.IDJINetworkStatusListener
import dji.v5.ux.accessory.RTKStartServiceHelper
import dji.v5.ux.core.widget.fpv.FPVStreamSourceListener
import dji.v5.ux.core.widget.setting.SettingPanelWidget

/**
 * Isolates all direct DJI MSDK/UXSDK widget references so ART never loads DJI encrypted classes
 * when running in x86_64 Simulation mode.
 */
class HardwareCockpitController(
    private val context: Context,
    private val layoutInflater: LayoutInflater,
    private val cockpitHost: ViewGroup,
    private val settingOverlay: ViewGroup,
    private val savedInstanceState: Bundle?,
    private val onSwapCameras: () -> Unit,
    private val onToggleSettings: () -> Unit,
    private val onNetworkRecovered: () -> Unit = {}
) {
    private val binding: LayoutCockpitDjiUxsdkBinding =
        LayoutCockpitDjiUxsdkBinding.inflate(layoutInflater, cockpitHost, true)

    private val officialSetting = SettingPanelWidget(context)
    private var networkListenerAttached = false
    private var miniMapExpanded = false

    private val networkStatusListener = IDJINetworkStatusListener { isAvailable ->
        if (isAvailable) {
            runCatching { RTKStartServiceHelper.startRtkService(false) }
            onNetworkRecovered()
        }
    }

    init {
        binding.uxSecondaryFpv.setSurfaceViewZOrderOnTop(true)
        binding.uxSecondaryFpv.setSurfaceViewZOrderMediaOverlay(true)
        binding.uxSecondaryFpv.setOnClickListener { onSwapCameras() }

        binding.uxPrimaryFpv.setOnFPVStreamSourceListener(object : FPVStreamSourceListener {
            override fun onStreamSourceUpdated(devicePosition: ComponentIndexType, lensType: CameraLensType) {
                syncAllCameraWidgets(devicePosition, lensType)
            }
        })

        binding.uxMapWidget.initMapLibreMap(context.applicationContext) { map ->
            map.uiSettings?.setZoomControlsEnabled(false)
        }
        binding.uxMapWidget.onCreate(savedInstanceState)
        binding.uxMapWidget.setOnClickListener { toggleMiniMapSize() }

        binding.uxTopBarPanel.settingWidget?.setOnClickListener { onToggleSettings() }
        binding.uxTopBarPanel.systemStatusWidget?.setOnClickListener {
            binding.uxSystemStatusPanel.visibility =
                if (binding.uxSystemStatusPanel.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }

        val container = FrameLayout(context)
        container.addView(
            officialSetting,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        val density = context.resources.displayMetrics.density
        val closeBtn = TextView(context).apply {
            text = "关闭设置"
            setTextColor(ContextCompat.getColor(context, R.color.accent_cyan))
            setBackgroundResource(R.drawable.bg_pill_dark)
            textSize = 11f
            gravity = Gravity.CENTER
            val hPad = (12 * density).toInt()
            val vPad = (6 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)
            setOnClickListener { onToggleSettings() }
        }
        val closeLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            topMargin = (8 * density).toInt()
            marginEnd = (12 * density).toInt()
        }
        container.addView(closeBtn, closeLp)

        settingOverlay.removeAllViews()
        settingOverlay.addView(
            container,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    fun attachNetworkListenerAfterSdkInit() {
        if (networkListenerAttached) return
        networkListenerAttached = true
        runCatching { DJINetworkManager.getInstance().addNetworkStatusListener(networkStatusListener) }
    }

    fun handleSettingsBackPressed(): Boolean = officialSetting.onBackPressed()

    fun updatePrimarySource(index: CameraIndexCompat) {
        val comp = mapIndex(index)
        binding.uxPrimaryFpv.updateVideoSource(comp)
        syncAllCameraWidgets(comp, CameraLensType.CAMERA_LENS_DEFAULT)
    }

    fun updateSecondarySource(index: CameraIndexCompat) {
        binding.uxSecondaryFpv.updateVideoSource(mapIndex(index))
    }

    private fun syncAllCameraWidgets(cameraIndex: ComponentIndexType, lensType: CameraLensType) {
        binding.uxFpvInteraction.updateCameraSource(cameraIndex, lensType)
        binding.uxLensControl.updateCameraSource(cameraIndex, lensType)
        binding.uxCameraControls.updateCameraSource(cameraIndex, lensType)
        binding.uxFocalZoom.updateCameraSource(cameraIndex, lensType)
        binding.uxCameraVisiblePanel.updateCameraSource(cameraIndex, lensType)
        binding.uxCameraNdviPanel.updateCameraSource(cameraIndex, lensType)
        binding.uxHsiWidget.updateCameraSource(cameraIndex, lensType)
        val isNdvi = lensType == CameraLensType.CAMERA_LENS_MS_NDVI
        binding.uxCameraNdviPanel.visibility = if (isNdvi) View.VISIBLE else View.GONE
        binding.uxCameraVisiblePanel.visibility = if (isNdvi) View.GONE else View.VISIBLE
    }

    private fun toggleMiniMapSize() {
        miniMapExpanded = !miniMapExpanded
        val lp = binding.uxMapWidget.layoutParams
        val density = context.resources.displayMetrics.density
        if (miniMapExpanded) {
            lp.width = (260 * density).toInt()
            lp.height = (170 * density).toInt()
        } else {
            lp.width = (156 * density).toInt()
            lp.height = (100 * density).toInt()
        }
        binding.uxMapWidget.layoutParams = lp
    }

    fun onResume() {
        binding.uxMapWidget.onResume()
    }

    fun onPause() {
        binding.uxMapWidget.onPause()
    }

    fun onDestroy() {
        binding.uxMapWidget.onDestroy()
        if (networkListenerAttached) {
            runCatching { DJINetworkManager.getInstance().removeNetworkStatusListener(networkStatusListener) }
        }
    }

    private fun mapIndex(index: CameraIndexCompat): ComponentIndexType = when (index) {
        CameraIndexCompat.PRIMARY -> ComponentIndexType.LEFT_OR_MAIN
        CameraIndexCompat.SECONDARY -> ComponentIndexType.RIGHT
        CameraIndexCompat.FPV -> ComponentIndexType.FPV
        CameraIndexCompat.UNKNOWN -> ComponentIndexType.UNKNOWN
    }
}
