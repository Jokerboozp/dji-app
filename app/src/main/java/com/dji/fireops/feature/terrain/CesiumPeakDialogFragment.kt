package com.dji.fireops.feature.terrain

import android.annotation.SuppressLint
import android.net.http.SslError
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.dji.fireops.R
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.databinding.DialogCesiumPeakBinding
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.network.tls.TlsSecurityConfig
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import timber.log.Timber
import javax.inject.Inject

@Serializable
data class CesiumLocationPayload(
    val startLongitude: String,
    val startLatitude: String,
    val endLongitude: String,
    val endLatitude: String
)

object CesiumPeakParser {
    fun parse(peakStr: String?, json: Json): PeakInfo? {
        if (peakStr.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(peakStr) as? JsonObject }.getOrNull() ?: return null
        val lng = (obj["lng"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        val lat = (obj["lat"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        val height = (obj["height"] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: return null
        val pt = Wgs84Point(lat, lng)
        if (!pt.isValid() || !height.isFinite() || height < -500.0 || height > 9000.0) {
            return null
        }
        return PeakInfo(pt, AslAltitudeMeters(height))
    }
}

class CesiumJsBridge(
    private val locationJson: String,
    private val json: Json,
    private val onValidPeak: (lng: Double, lat: Double, height: Double) -> Unit,
    private val onInvalidPeak: (reason: String) -> Unit
) {
    @JavascriptInterface
    fun getToken(): String = "control"

    @JavascriptInterface
    fun getLocation(): String = locationJson

    @JavascriptInterface
    fun callbackMaxHeight(peakStr: String?) {
        val peak = CesiumPeakParser.parse(peakStr, json)
        if (peak == null) {
            onInvalidPeak("Cesium H5 返回最高点数据非法或为空 ($peakStr)，已阻断放行")
            return
        }
        onValidPeak(peak.location.longitude, peak.location.latitude, peak.peakAltitudeAsl.meters)
    }
}

@AndroidEntryPoint
class CesiumPeakDialogFragment : DialogFragment() {

    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var aircraftGateway: AircraftGateway
    @Inject lateinit var tlsSecurityConfig: TlsSecurityConfig
    @Inject lateinit var json: Json

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: DialogCesiumPeakBinding? = null
    private val binding get() = _binding!!

    private var timeoutJob: Job? = null
    private var resolved = false
    private var targetUrl: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_FireOps_Dialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogCesiumPeakBinding.inflate(inflater, container, false)
        return binding.root
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val fireLat = arguments?.getDouble(KEY_LAT) ?: Double.NaN
        val fireLng = arguments?.getDouble(KEY_LNG) ?: Double.NaN
        val endLoc = Wgs84Point(fireLat, fireLng)
        val startLoc = aircraftGateway.telemetrySnapshot.value.location

        binding.btnCesiumClose.setOnClickListener { dismissAllowingStateLoss() }

        if (startLoc == null || !startLoc.isValid() || !endLoc.isValid()) {
            binding.tvCesiumTimer.text = "已阻断"
            binding.tvCesiumStatus.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_danger))
            binding.tvCesiumStatus.text = "无人机未获取有效 GPS 定位或火点非法，禁止测算地形最高点"
            binding.webViewCesium.visibility = View.GONE
            return
        }

        val locPayload = json.encodeToString(
            CesiumLocationPayload(
                startLongitude = startLoc.longitude.toString(),
                startLatitude = startLoc.latitude.toString(),
                endLongitude = fireLng.toString(),
                endLatitude = fireLat.toString()
            )
        )

        val cfg = preferences.config.value
        val webView = binding.webViewCesium
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            allowFileAccess = true
        }

        val bridge = CesiumJsBridge(
            locationJson = locPayload,
            json = json,
            onValidPeak = { lng, lat, height ->
                activity?.runOnUiThread {
                    if (!isAdded || resolved) return@runOnUiThread
                    resolved = true
                    timeoutJob?.cancel()
                    parentFragmentManager.setFragmentResult(
                        REQUEST_KEY_PEAK,
                        bundleOf(KEY_LAT to lat, KEY_LNG to lng, KEY_HEIGHT to height)
                    )
                    dismissAllowingStateLoss()
                }
            },
            onInvalidPeak = { reason ->
                activity?.runOnUiThread {
                    if (!isAdded || resolved) return@runOnUiThread
                    _binding?.tvCesiumStatus?.text = reason
                    flightViewModel.notify(reason)
                }
            }
        )
        webView.addJavascriptInterface(bridge, "control")

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                if (!resolved) {
                    _binding?.tvCesiumStatus?.text = "地形页面就绪：请确认或回传路径最高点海拔 (ASL)"
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    _binding?.tvCesiumStatus?.text = "H5 加载错误：${error?.description ?: "网络异常"}"
                    _binding?.btnCesiumRetry?.visibility = View.VISIBLE
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                val handled = tlsSecurityConfig.handleWebViewSslError(cfg, handler, error)
                if (!handled) {
                    _binding?.tvCesiumStatus?.text = "H5 TLS 证书校验失败，已阻断加载"
                    _binding?.btnCesiumRetry?.visibility = View.VISIBLE
                }
            }
        }

        targetUrl = if (cfg.demoModeEnabled) {
            "file:///android_asset/cesium_location_demo.html"
        } else {
            "${cfg.h5BaseUrl.trimEnd('/')}/cesium-location"
        }

        binding.btnCesiumRetry.setOnClickListener {
            resolved = false
            binding.btnCesiumRetry.visibility = View.GONE
            binding.tvCesiumStatus.text = "正在重新加载 Cesium H5..."
            webView.loadUrl(targetUrl)
            startTimeoutCountdown()
        }

        Timber.i("Loading Cesium peak H5: %s", targetUrl)
        webView.loadUrl(targetUrl)
        startTimeoutCountdown()
    }

    private fun startTimeoutCountdown() {
        timeoutJob?.cancel()
        timeoutJob = viewLifecycleOwner.lifecycleScope.launch {
            for (sec in 15 downTo 1) {
                if (resolved) return@launch
                _binding?.tvCesiumTimer?.text = "超时 ${sec}s"
                delay(1000L)
            }
            if (!resolved) {
                resolved = true
                _binding?.webViewCesium?.stopLoading()
                _binding?.tvCesiumTimer?.text = "已超时"
                _binding?.tvCesiumStatus?.text = "Cesium H5 最高点查询超时（15s），已阻断放行，请点击「重试」"
                _binding?.btnCesiumRetry?.visibility = View.VISIBLE
                flightViewModel.notify("Cesium H5 查询超时（15s），禁止无最高点起飞")
            }
        }
    }

    override fun onDestroyView() {
        timeoutJob?.cancel()
        _binding?.webViewCesium?.apply {
            stopLoading()
            removeJavascriptInterface("control")
            destroy()
        }
        _binding = null
        super.onDestroyView()
    }

    companion object {
        const val REQUEST_KEY_PEAK = "cesium_peak_result"
        const val KEY_LAT = "peak_lat"
        const val KEY_LNG = "peak_lng"
        const val KEY_HEIGHT = "peak_height"

        fun newInstance(fireLat: Double, fireLng: Double): CesiumPeakDialogFragment =
            CesiumPeakDialogFragment().apply {
                arguments = bundleOf(KEY_LAT to fireLat, KEY_LNG to fireLng)
            }
    }
}
