package com.dji.fireops.feature.orders

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.amap.api.maps.AMap
import com.amap.api.maps.MapView
import com.dji.fireops.R
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.FragmentFirefightingPlanBinding
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.FireTarget
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.AltitudeCheckResult
import com.dji.fireops.domain.validator.AltitudeSafetyValidator
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.route.AmapHelper
import com.dji.fireops.feature.terrain.CesiumPeakDialogFragment
import com.dji.fireops.ui.FlightDrawerNavigator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class FirefightingPlanFragment : Fragment() {

    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var aircraftGateway: AircraftGateway
    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var altitudeSafetyValidator: AltitudeSafetyValidator
    @Inject lateinit var missionOrchestrator: MissionOrchestrator

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentFirefightingPlanBinding? = null
    private val binding get() = _binding!!

    private var orderId: String = ""
    private var order: TaskOrder? = null
    private var selectedTarget: FireTarget? = null
    private var peakInfo: PeakInfo? = null
    private var isNewSortie: Boolean = false

    private var amapView: MapView? = null
    private var aMap: AMap? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentFirefightingPlanBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        orderId = arguments?.getString(ARG_ORDER_ID).orEmpty()
        isNewSortie = arguments?.getBoolean(ARG_NEW_SORTIE, false) ?: false

        setupPlanMap(savedInstanceState)

        binding.btnFireBack.setOnClickListener {
            (activity as? FlightDrawerNavigator)?.popDrawerToOrderList()
        }

        binding.btnToggleManualFire.setOnClickListener {
            val show = binding.layoutManualFireInput.visibility != View.VISIBLE
            binding.layoutManualFireInput.visibility = if (show) View.VISIBLE else View.GONE
        }

        binding.btnApplyManualFire.setOnClickListener {
            val lat = binding.etManualFireLat.text.toString().toDoubleOrNull()
            val lng = binding.etManualFireLng.text.toString().toDoubleOrNull()
            val pt = if (lat != null && lng != null) Wgs84Point(lat, lng) else null
            if (pt == null || !pt.isValid()) {
                flightViewModel.notify("请输入合法 WGS84 火点经纬度")
                return@setOnClickListener
            }
            val nowStr = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
            val manualTarget = FireTarget("manual_${System.currentTimeMillis()}", orderId, "手动定位火点", pt, nowStr)
            selectTargetAndInvalidatePeak(manualTarget)
            binding.layoutManualFireInput.visibility = View.GONE
            flightViewModel.notify("已切换至手动火点 (${pt.latitude}, ${pt.longitude})，请重新测算最高点")
        }

        binding.btnQueryCesiumPeak.setOnClickListener {
            val target = selectedTarget
            if (target == null) {
                flightViewModel.notify("请先选择一个灭火火点")
                return@setOnClickListener
            }
            (activity as? FlightDrawerNavigator)?.openCesiumPeakDialog(
                target.location.latitude,
                target.location.longitude
            )
        }

        parentFragmentManager.setFragmentResultListener(
            CesiumPeakDialogFragment.REQUEST_KEY_PEAK,
            viewLifecycleOwner
        ) { _, bundle ->
            val lat = bundle.getDouble(CesiumPeakDialogFragment.KEY_LAT)
            val lng = bundle.getDouble(CesiumPeakDialogFragment.KEY_LNG)
            val height = bundle.getDouble(CesiumPeakDialogFragment.KEY_HEIGHT)
            val pt = Wgs84Point(lat, lng)
            if (pt.isValid() && height.isFinite()) {
                peakInfo = PeakInfo(pt, AslAltitudeMeters(height))
                binding.tvPeakResultSummary.text = String.format(
                    Locale.US,
                    "最高点海拔: %.1f m (ASL)\n坐标: %.6f, %.6f",
                    height,
                    lat,
                    lng
                )
                evaluateAltitudeSafety()
                updatePlanMap()
            }
        }

        parentFragmentManager.setFragmentResultListener(
            PilotSelectDialogFragment.REQUEST_KEY_PILOT_PICKED,
            viewLifecycleOwner
        ) { _, bundle ->
            val id = bundle.getString(PilotSelectDialogFragment.KEY_PILOT_ID).orEmpty()
            val name = bundle.getString(PilotSelectDialogFragment.KEY_PILOT_NAME).orEmpty()
            val phone = bundle.getString(PilotSelectDialogFragment.KEY_PILOT_PHONE)?.takeIf { it.isNotBlank() }
            if (id.isNotBlank() && name.isNotBlank()) {
                launchFirefightingMission(PilotInfo(id, name, phone))
            }
        }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = evaluateAltitudeSafety()
        }
        binding.etFireRelHeight.addTextChangedListener(watcher)
        binding.etFireSpeed.addTextChangedListener(watcher)

        binding.btnLaunchFireSortie.setOnClickListener {
            val curOrder = order ?: return@setOnClickListener
            if (selectedTarget == null || peakInfo == null) {
                flightViewModel.notify("请先完成火点选择和 Cesium 最高点校验")
                return@setOnClickListener
            }
            (activity as? FlightDrawerNavigator)?.openPilotPickerForResult(curOrder.id)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                aircraftGateway.telemetrySnapshot.collect {
                    evaluateAltitudeSafety()
                    updatePlanMap()
                }
            }
        }

        loadOrderAndTargets(orderId)
        evaluateAltitudeSafety()
    }

    private fun setupPlanMap(savedInstanceState: Bundle?) {
        if (AmapHelper.isRealAmapKeyConfigured(requireContext())) {
            val mv = MapView(requireContext()).apply { onCreate(savedInstanceState) }
            binding.firePreviewMapView.visibility = View.GONE
            binding.fireMapContainer.addView(
                mv,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            amapView = mv
            aMap = mv.map.apply {
                isTrafficEnabled = false
                uiSettings.isZoomControlsEnabled = false
            }
        }
    }

    private fun selectTargetAndInvalidatePeak(newTarget: FireTarget) {
        val changed = selectedTarget?.id != newTarget.id || selectedTarget?.location != newTarget.location
        selectedTarget = newTarget
        if (changed) {
            // Invalidate prior target's terrain peak so stale heights can never be reused for another target
            peakInfo = null
            _binding?.tvPeakResultSummary?.text = "目标火点已变更，请重新「测量最高点」"
            evaluateAltitudeSafety()
        }
        updatePlanMap()
    }

    private fun loadOrderAndTargets(orderId: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val sn = missionOrchestrator.rcSerialNumber.value
            val ordersRes = orderRepository.getTaskOrderList(sn)
            val foundOrder = (ordersRes as? AppResult.Success)?.data?.firstOrNull { it.id == orderId }
            order = foundOrder
            foundOrder?.let {
                _binding?.tvFireOrderTitle?.text = "灭火规划 · ${it.code}"
            }

            when (val targetsRes = orderRepository.getTargets(orderId)) {
                is AppResult.Success -> {
                    val b = _binding ?: return@launch
                    b.rgFireTargets.removeAllViews()
                    if (targetsRes.data.isEmpty()) {
                        b.layoutManualFireInput.visibility = View.VISIBLE
                        flightViewModel.notify("暂无预设火点，请手动输入火点 WGS84 坐标")
                    } else {
                        targetsRes.data.forEachIndexed { idx, ft ->
                            val rb = RadioButton(requireContext()).apply {
                                id = View.generateViewId()
                                text = String.format(
                                    Locale.US,
                                    "%s (%.5f, %.5f)",
                                    ft.name,
                                    ft.location.latitude,
                                    ft.location.longitude
                                )
                                setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
                                textSize = 11.5f
                                tag = ft
                            }
                            b.rgFireTargets.addView(rb)
                            if (idx == 0) {
                                rb.isChecked = true
                                selectedTarget = ft
                            }
                        }
                        b.rgFireTargets.setOnCheckedChangeListener { group, checkedId ->
                            val picked = group.findViewById<RadioButton>(checkedId)?.tag as? FireTarget
                            if (picked != null) {
                                selectTargetAndInvalidatePeak(picked)
                            }
                        }
                        updatePlanMap()
                    }
                }
                is AppResult.Failure -> flightViewModel.notify("获取火点失败: ${targetsRes.error.message}")
            }
        }
    }

    private fun updatePlanMap() {
        val acLoc = aircraftGateway.telemetrySnapshot.value.location
        val targetLoc = selectedTarget?.location
        val peak = peakInfo
        val map = aMap
        if (map != null) {
            AmapHelper.renderFirePlanOnAmap(
                aMap = map,
                aircraftWgs84 = acLoc,
                firePointWgs84 = targetLoc,
                peakPointWgs84 = peak?.location,
                peakAslMeters = peak?.peakAltitudeAsl?.meters
            )
        } else {
            val pts = listOfNotNull(acLoc, peak?.location, targetLoc)
            _binding?.firePreviewMapView?.updateMapState(
                aircraft = acLoc,
                yawDegrees = aircraftGateway.telemetrySnapshot.value.yawDegrees,
                plannedWaypoints = pts,
                flightTrail = emptyList(),
                target = targetLoc
            )
        }
    }

    private fun evaluateAltitudeSafety() {
        val b = _binding ?: return
        val peak = peakInfo
        if (peak == null) {
            b.tvAltitudeSafetyBanner.setBackgroundResource(R.drawable.bg_pill_dark)
            b.tvAltitudeSafetyBanner.setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
            b.tvAltitudeSafetyBanner.text = "请先点击「测量最高点」获取 Cesium H5 地形最高海拔"
            b.btnLaunchFireSortie.isEnabled = false
            b.btnLaunchFireSortie.alpha = 0.45f
            return
        }

        val relHeight = b.etFireRelHeight.text.toString().toDoubleOrNull() ?: 0.0
        val takeoffAsl = aircraftGateway.telemetrySnapshot.value.takeoffAltitudeAsl
        val margin = preferences.config.value.fireSafetyMarginMeters

        when (
            val check = altitudeSafetyValidator.validate(
                takeoffAltitudeAsl = takeoffAsl,
                relativeFlightHeight = RelativeHeightMeters(relHeight),
                pathPeakAsl = peak.peakAltitudeAsl,
                safetyMarginMeters = margin
            )
        ) {
            is AltitudeCheckResult.Safe -> {
                b.tvAltitudeSafetyBanner.setBackgroundResource(R.drawable.bg_pill_green)
                b.tvAltitudeSafetyBanner.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_ok))
                b.tvAltitudeSafetyBanner.text = String.format(
                    Locale.US,
                    "✔ 高程安全校核通过：巡航海拔 %.1fm（超出山峰 %.1fm，余量阈值 %.0fm）",
                    check.plannedCruiseAslMeters,
                    check.clearanceMeters,
                    margin
                )
                b.btnLaunchFireSortie.isEnabled = true
                b.btnLaunchFireSortie.alpha = 1.0f
            }
            is AltitudeCheckResult.CollisionRisk -> {
                b.tvAltitudeSafetyBanner.setBackgroundResource(R.drawable.bg_pill_red)
                b.tvAltitudeSafetyBanner.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_danger))
                b.tvAltitudeSafetyBanner.text = "✖ ${check.message}"
                b.btnLaunchFireSortie.isEnabled = false
                b.btnLaunchFireSortie.alpha = 0.45f
            }
        }
    }

    private fun launchFirefightingMission(pilot: PilotInfo) {
        val curOrder = order ?: return
        val target = selectedTarget ?: return
        val peak = peakInfo ?: return
        val relHeight = binding.etFireRelHeight.text.toString().toDoubleOrNull() ?: return
        val speed = binding.etFireSpeed.text.toString().toDoubleOrNull()?.coerceIn(1.0, 15.0) ?: 10.0

        viewLifecycleOwner.lifecycleScope.launch {
            val res = missionOrchestrator.startFirefightingSortie(
                order = curOrder,
                pilot = pilot,
                firePoint = target.location,
                peakInfo = peak,
                flightHeight = RelativeHeightMeters(relHeight),
                flightSpeedMps = speed,
                isNewSortie = isNewSortie
            )
            when (res) {
                is AppResult.Success -> {
                    flightViewModel.notify("灭火架次已启动 (飞手: ${pilot.name})，飞往火点：${target.name}")
                }
                is AppResult.Failure -> {
                    flightViewModel.notify("灭火起飞失败：${res.error.message}")
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        amapView?.onResume()
    }

    override fun onPause() {
        amapView?.onPause()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        amapView?.onSaveInstanceState(outState)
    }

    override fun onDestroyView() {
        aMap = null
        amapView?.onDestroy()
        amapView = null
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ORDER_ID = "arg_order_id"
        private const val ARG_NEW_SORTIE = "arg_new_sortie"

        fun newInstance(orderId: String, isNewSortie: Boolean = false): FirefightingPlanFragment =
            FirefightingPlanFragment().apply {
                arguments = bundleOf(
                    ARG_ORDER_ID to orderId,
                    ARG_NEW_SORTIE to isNewSortie
                )
            }
    }
}
