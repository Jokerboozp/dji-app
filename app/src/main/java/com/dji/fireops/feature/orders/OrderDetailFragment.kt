package com.dji.fireops.feature.orders

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.amap.api.maps.AMap
import com.amap.api.maps.MapView
import com.dji.fireops.R
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.FragmentOrderDetailBinding
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.OrderPreFlightValidator
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.route.AmapHelper
import com.dji.fireops.feature.route.GeoJsonRouteParser
import com.dji.fireops.feature.route.RouteEditorFragment
import com.dji.fireops.ui.FlightDrawerNavigator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OrderDetailFragment : Fragment() {

    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var missionOrchestrator: MissionOrchestrator
    @Inject lateinit var preFlightValidator: OrderPreFlightValidator
    @Inject lateinit var geoJsonParser: GeoJsonRouteParser
    @Inject lateinit var aircraftGateway: AircraftGateway

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentOrderDetailBinding? = null
    private val binding get() = _binding!!

    private var orderId: String = ""
    private var order: TaskOrder? = null
    private var selectedRouteId: String? = null
    private var previewWaypoints: List<Wgs84Point> = emptyList()

    private var amapView: MapView? = null
    private var aMap: AMap? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOrderDetailBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        orderId = arguments?.getString(ARG_ORDER_ID).orEmpty()

        setupPreviewMap(savedInstanceState)

        binding.btnDetailBack.setOnClickListener {
            (activity as? FlightDrawerNavigator)?.popDrawerToOrderList()
        }

        binding.btnDetailEditKml.setOnClickListener {
            (activity as? FlightDrawerNavigator)?.openRouteEditorForOrder(orderId, selectedRouteId)
        }

        binding.btnDetailStartFlight.setOnClickListener {
            val current = order ?: return@setOnClickListener
            if (current.status == OrderStatus.ENDED) {
                flightViewModel.notify("已结束工单不可再次起飞")
                return@setOnClickListener
            }
            (activity as? FlightDrawerNavigator)?.openPilotSelectDialog(
                orderId = current.id,
                routeId = selectedRouteId,
                isNewSortie = false
            )
        }

        parentFragmentManager.setFragmentResultListener(
            RouteEditorFragment.REQUEST_KEY_ROUTE_UPLOADED,
            viewLifecycleOwner
        ) { _, _ ->
            loadOrder()
        }

        loadOrder()
    }

    private fun setupPreviewMap(savedInstanceState: Bundle?) {
        if (AmapHelper.isRealAmapKeyConfigured(requireContext())) {
            val mv = MapView(requireContext()).apply { onCreate(savedInstanceState) }
            binding.orderPreviewMapView.visibility = View.GONE
            binding.orderMapContainer.addView(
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

    private fun loadOrder() {
        val b = _binding ?: return
        b.progressDetail.visibility = View.VISIBLE
        b.tvDetailError.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val sn = missionOrchestrator.rcSerialNumber.value
            val res = orderRepository.getTaskOrderList(sn)
            val ui = _binding ?: return@launch
            ui.progressDetail.visibility = View.GONE
            when (res) {
                is AppResult.Success -> {
                    val found = res.data.firstOrNull { it.id == orderId }
                    if (found == null) {
                        ui.tvDetailError.visibility = View.VISIBLE
                        ui.tvDetailError.text = "未找到工单 $orderId"
                    } else {
                        order = found
                        renderOrder(found)
                    }
                }
                is AppResult.Failure -> {
                    ui.tvDetailError.visibility = View.VISIBLE
                    ui.tvDetailError.text = "加载工单详情失败：${res.error.message}"
                }
            }
        }
    }

    private fun renderOrder(o: TaskOrder) {
        val b = _binding ?: return
        b.tvDetailTitle.text = o.code
        b.tvDetailName.text = o.name
        val loads = o.loadInfoList.joinToString(", ") { it.name }.ifBlank { "无外挂" }
        val pilots = o.pilotInfoList.joinToString("、") { it.name }.ifBlank { "未指派飞手" }
        b.tvDetailMeta.text = "类型: ${o.type.label}  |  状态: ${o.statusName}\n飞机: ${o.droneCode}  |  飞手: $pilots\n载荷: $loads"

        val valid = preFlightValidator.validateOrderSelectableAndLaunchable(o)
        if (valid is AppResult.Failure) {
            b.tvDetailAirspaceBlock.visibility = View.VISIBLE
            b.tvDetailAirspaceBlock.text = valid.error.message
            b.btnDetailStartFlight.isEnabled = false
            b.btnDetailStartFlight.alpha = 0.45f
        } else {
            b.tvDetailAirspaceBlock.visibility = View.GONE
            b.btnDetailStartFlight.isEnabled = true
            b.btnDetailStartFlight.alpha = 1.0f
        }

        b.rgDetailRoutes.removeAllViews()
        if (o.routeList.isEmpty()) {
            selectedRouteId = null
            previewWaypoints = emptyList()
            b.tvDetailNoRouteHint.visibility = View.VISIBLE
            b.tvDetailNoRouteHint.text = if (o.type == OrderType.RECON) {
                "侦查任务无预设航线：将直接进入无航线实时侦查架次（支持激光/云台目标点计算）。"
            } else {
                "当前工单暂无预设航线：可直接进入无航线手动模式，或点击左侧「新建/编辑 KML」绑定航线。"
            }
            updateMapPreview()
        } else {
            b.tvDetailNoRouteHint.visibility = View.GONE
            var matchedRouteId: String? = null
            o.routeList.forEachIndexed { idx, route ->
                val rb = RadioButton(requireContext()).apply {
                    id = View.generateViewId()
                    text = route.name
                    setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
                    textSize = 12f
                    setPadding(8, 8, 8, 8)
                    tag = route.id
                }
                b.rgDetailRoutes.addView(rb)
                if (route.id == selectedRouteId || (selectedRouteId == null && idx == 0)) {
                    rb.isChecked = true
                    matchedRouteId = route.id
                }
            }
            val finalId = matchedRouteId ?: o.routeList.first().id
            selectedRouteId = finalId
            missionOrchestrator.updateSelectedRoute(finalId)
            loadRoutePreviewWaypoints(finalId)

            b.rgDetailRoutes.setOnCheckedChangeListener { group, checkedId ->
                val rId = group.findViewById<RadioButton>(checkedId)?.tag as? String
                selectedRouteId = rId
                if (rId != null) {
                    missionOrchestrator.updateSelectedRoute(rId)
                    loadRoutePreviewWaypoints(rId)
                }
            }
        }
    }

    private fun loadRoutePreviewWaypoints(routeId: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val inlineJson = order?.routeList?.firstOrNull { it.id == routeId }?.geoJson
            val geoJson = if (!inlineJson.isNullOrBlank()) {
                inlineJson
            } else {
                (orderRepository.getRouteById(routeId) as? AppResult.Success)?.data?.geoJson.orEmpty()
            }
            val parsed = (geoJsonParser.parseWaypoints(geoJson) as? AppResult.Success)?.data.orEmpty()
            previewWaypoints = parsed
            updateMapPreview()
        }
    }

    private fun updateMapPreview() {
        val map = aMap
        val firePt = order?.firePoint
        if (map != null) {
            AmapHelper.renderOrderPreviewOnAmap(map, previewWaypoints, firePt)
        } else {
            val ac = aircraftGateway.telemetrySnapshot.value
            _binding?.orderPreviewMapView?.updateMapState(
                aircraft = ac.location,
                yawDegrees = ac.yawDegrees,
                plannedWaypoints = previewWaypoints,
                flightTrail = emptyList(),
                target = firePt
            )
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

        fun newInstance(orderId: String): OrderDetailFragment = OrderDetailFragment().apply {
            arguments = bundleOf(ARG_ORDER_ID to orderId)
        }
    }
}
