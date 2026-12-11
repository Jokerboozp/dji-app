package com.dji.fireops.feature.route

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.dji.fireops.R
import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.FragmentRouteEditorBinding
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.CoordinateConverter.toGcj02
import com.dji.fireops.domain.model.CoordinateConverter.toWgs84
import com.dji.fireops.domain.model.Gcj02Point
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.ui.FlightDrawerNavigator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class RouteEditorFragment : Fragment() {

    @Inject lateinit var kmlSerializer: KmlRouteSerializer
    @Inject lateinit var geoJsonParser: GeoJsonRouteParser
    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var storageManager: AppStorageManager
    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var aircraftGateway: AircraftGateway
    @Inject lateinit var missionOrchestrator: MissionOrchestrator

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentRouteEditorBinding? = null
    private val binding get() = _binding!!

    private var targetOrderId: String? = null
    private var initialRouteId: String? = null

    private var amapView: MapView? = null
    private var aMap: AMap? = null
    private val amapWgsWaypoints = mutableListOf<Wgs84Point>()
    private var amapSelectedIndex: Int = -1

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentRouteEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        targetOrderId = arguments?.getString(ARG_ORDER_ID)?.takeIf { it.isNotBlank() }
        initialRouteId = arguments?.getString(ARG_ROUTE_ID)?.takeIf { it.isNotBlank() }

        setupMapHost(savedInstanceState)

        binding.btnLocateMe.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val aircraftPt = aircraftGateway.telemetrySnapshot.value.location
                when (val res = AmapHelper.locateSingleWgs84(requireContext(), aircraftPt)) {
                    is AppResult.Success -> {
                        focusMapOnWgs84(res.data)
                        flightViewModel.notify(
                            String.format(Locale.US, "已定位至 (%.5f, %.5f)", res.data.latitude, res.data.longitude)
                        )
                    }
                    is AppResult.Failure -> flightViewModel.notify(res.error.message)
                }
            }
        }

        binding.btnPoiSearch.setOnClickListener {
            val query = binding.etPoiQuery.text.toString().trim()
            viewLifecycleOwner.lifecycleScope.launch {
                when (val res = AmapHelper.searchPoi(requireContext(), query)) {
                    is AppResult.Success -> showPoiCandidates(res.data)
                    is AppResult.Failure -> flightViewModel.notify(res.error.message)
                }
            }
        }

        binding.btnRouteReverse.setOnClickListener {
            if (aMap != null) {
                amapWgsWaypoints.reverse()
                amapSelectedIndex = amapWgsWaypoints.lastIndex
                refreshAmapMarkers()
            } else {
                binding.routeMapCanvas.reverseWaypoints()
            }
        }
        binding.btnRouteDeleteSelected.setOnClickListener {
            if (aMap != null) {
                deleteAmapSelectedOrLast()
            } else {
                binding.routeMapCanvas.deleteSelectedOrLast()
            }
        }
        binding.btnRouteUndo.setOnClickListener {
            if (aMap != null) {
                if (amapWgsWaypoints.isNotEmpty()) {
                    amapWgsWaypoints.removeAt(amapWgsWaypoints.lastIndex)
                    amapSelectedIndex = amapWgsWaypoints.lastIndex
                    refreshAmapMarkers()
                }
            } else {
                binding.routeMapCanvas.undoLastWaypoint()
            }
        }
        binding.btnRouteClear.setOnClickListener {
            if (aMap != null) {
                amapWgsWaypoints.clear()
                amapSelectedIndex = -1
                refreshAmapMarkers()
            } else {
                binding.routeMapCanvas.clearWaypoints()
            }
        }
        binding.btnRoutePresetDemo.setOnClickListener {
            setEditorWaypoints(
                listOf(
                    Wgs84Point(34.2009, 108.8208),
                    Wgs84Point(34.2035, 108.8235),
                    Wgs84Point(34.2020, 108.8268),
                    Wgs84Point(34.1992, 108.8240)
                )
            )
        }

        binding.btnUploadKmlRoute.setOnClickListener {
            uploadRoute()
        }

        loadInitialRouteOrDemoSeed()
    }

    private fun setupMapHost(savedInstanceState: Bundle?) {
        if (AmapHelper.isRealAmapKeyConfigured(requireContext())) {
            val mapView = MapView(requireContext()).apply {
                onCreate(savedInstanceState)
            }
            binding.routeMapCanvas.visibility = View.GONE
            binding.routeMapContainer.addView(
                mapView,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            amapView = mapView
            val map = mapView.map
            aMap = map
            map.isTrafficEnabled = false
            map.uiSettings.apply {
                isRotateGesturesEnabled = false
                isTiltGesturesEnabled = false
                isMyLocationButtonEnabled = false
            }
            map.setOnMapClickListener { latLng ->
                val wgs = Gcj02Point(latLng.latitude, latLng.longitude).toWgs84()
                amapWgsWaypoints.add(wgs)
                amapSelectedIndex = amapWgsWaypoints.lastIndex
                refreshAmapMarkers()
            }
            map.setOnMarkerClickListener { marker ->
                val idx = marker.`object` as? Int
                if (idx != null) {
                    amapSelectedIndex = idx
                    refreshAmapMarkers()
                }
                true
            }
            map.setOnMarkerDragListener(object : AMap.OnMarkerDragListener {
                override fun onMarkerDragStart(marker: Marker) = Unit
                override fun onMarkerDrag(marker: Marker) = Unit
                override fun onMarkerDragEnd(marker: Marker) {
                    val idx = marker.`object` as? Int ?: return
                    if (idx in amapWgsWaypoints.indices) {
                        val pos = marker.position
                        amapWgsWaypoints[idx] = Gcj02Point(pos.latitude, pos.longitude).toWgs84()
                        amapSelectedIndex = idx
                        refreshAmapMarkers()
                    }
                }
            })
        } else {
            binding.routeMapCanvas.visibility = View.VISIBLE
            binding.routeMapCanvas.setOnWaypointsChangedListener { pts ->
                updateStatsText(pts)
            }
        }
    }

    private fun loadInitialRouteOrDemoSeed() {
        val rId = initialRouteId
        if (!rId.isNullOrBlank()) {
            viewLifecycleOwner.lifecycleScope.launch {
                val res = orderRepository.getRouteById(rId)
                if (res is AppResult.Success) {
                    val parsed = geoJsonParser.parseWaypoints(res.data.geoJson)
                    if (parsed is AppResult.Success && parsed.data.isNotEmpty()) {
                        _binding?.etRouteName?.setText("${res.data.name}_编辑")
                        setEditorWaypoints(parsed.data)
                        return@launch
                    }
                }
                seedDefaultWaypointsIfEmpty()
            }
        } else {
            seedDefaultWaypointsIfEmpty()
        }
    }

    private fun seedDefaultWaypointsIfEmpty() {
        if (currentWaypoints().isEmpty()) {
            setEditorWaypoints(
                listOf(
                    Wgs84Point(34.2009, 108.8208),
                    Wgs84Point(34.2032, 108.8238),
                    Wgs84Point(34.2016, 108.8264)
                )
            )
        }
    }

    private fun showPoiCandidates(candidates: List<PoiCandidate>) {
        val b = _binding ?: return
        b.layoutPoiResults.removeAllViews()
        if (candidates.isEmpty()) {
            b.scrollPoiResults.visibility = View.GONE
            flightViewModel.notify("未找到匹配的 POI 地点")
            return
        }
        b.scrollPoiResults.visibility = View.VISIBLE
        candidates.forEach { poi ->
            val chip = TextView(requireContext()).apply {
                text = poi.name
                textSize = 10.5f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_cyan))
                setBackgroundResource(R.drawable.bg_pill_dark)
                val hPad = (8 * resources.displayMetrics.density).toInt()
                val vPad = (4 * resources.displayMetrics.density).toInt()
                setPadding(hPad, vPad, hPad, vPad)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (6 * resources.displayMetrics.density).toInt()
                }
                setOnClickListener {
                    focusMapOnWgs84(poi.wgs84Point)
                    flightViewModel.notify("已定位至 POI: ${poi.name}")
                }
            }
            b.layoutPoiResults.addView(chip)
        }
    }

    private fun focusMapOnWgs84(point: Wgs84Point) {
        val map = aMap
        if (map != null) {
            val gcj = point.toGcj02()
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(gcj.latitude, gcj.longitude), 16f))
        } else {
            binding.routeMapCanvas.jumpToCenterWgs84(point)
        }
    }

    private fun setEditorWaypoints(points: List<Wgs84Point>) {
        if (aMap != null) {
            amapWgsWaypoints.clear()
            amapWgsWaypoints.addAll(points.filter { it.isValid() })
            amapSelectedIndex = amapWgsWaypoints.lastIndex
            refreshAmapMarkers()
            amapWgsWaypoints.firstOrNull()?.let { focusMapOnWgs84(it) }
        } else {
            binding.routeMapCanvas.setInitialWgs84Waypoints(points)
        }
    }

    private fun deleteAmapSelectedOrLast() {
        if (amapWgsWaypoints.isEmpty()) return
        val idx = if (amapSelectedIndex in amapWgsWaypoints.indices) amapSelectedIndex else amapWgsWaypoints.lastIndex
        amapWgsWaypoints.removeAt(idx)
        amapSelectedIndex = if (amapWgsWaypoints.isEmpty()) -1 else (idx - 1).coerceAtLeast(0)
        refreshAmapMarkers()
    }

    private fun refreshAmapMarkers() {
        val map = aMap ?: return
        AmapHelper.renderEditableWaypointsOnAmap(map, amapWgsWaypoints, amapSelectedIndex)
        updateStatsText(amapWgsWaypoints)
    }

    private fun currentWaypoints(): List<Wgs84Point> =
        if (aMap != null) amapWgsWaypoints.toList() else binding.routeMapCanvas.currentWgs84Waypoints()

    private fun updateStatsText(pts: List<Wgs84Point>) {
        var dist = 0.0
        for (i in 0 until pts.size - 1) {
            dist += pts[i].distanceMetersTo(pts[i + 1])
        }
        val h = preferences.config.value.globalFlightHeightMeters.toInt()
        _binding?.tvRouteStats?.text = String.format(
            Locale.US,
            "航点数: %d  |  航程: %.0f m  |  默认航高: %dm  (WGS84 KML)",
            pts.size,
            dist,
            h
        )
    }

    private fun uploadRoute() {
        val routeName = binding.etRouteName.text.toString().trim()
        if (routeName.isBlank()) {
            binding.etRouteName.error = "请输入航线名称"
            return
        }
        val pts = currentWaypoints()
        val effectiveOrderId = targetOrderId ?: when (val st = missionOrchestrator.sessionState.value) {
            is SortieSessionState.OrderSelected -> st.order.id
            is SortieSessionState.Active -> st.order.id
            else -> null
        }
        if (effectiveOrderId.isNullOrBlank()) {
            flightViewModel.notify("请先在「工单」中选择要绑定的工单后再上传 KML")
            return
        }

        val defaultAlt = preferences.config.value.globalFlightHeightMeters
        val kmlRes = kmlSerializer.writeKmlFile(
            outputDir = storageManager.kmlDir(),
            orderId = effectiveOrderId,
            routeName = routeName,
            waypoints = pts,
            altitudeMeters = defaultAlt
        )
        val kmlFile = when (kmlRes) {
            is AppResult.Success -> kmlRes.data
            is AppResult.Failure -> {
                flightViewModel.notify(kmlRes.error.message)
                return
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            when (
                val res = orderRepository.uploadKmlRoute(
                    kmlFile = kmlFile,
                    routeName = routeName,
                    orderId = effectiveOrderId,
                    waypointsForDemo = pts
                )
            ) {
                is AppResult.Success -> {
                    flightViewModel.notify("KML 航线「$routeName」上传并绑定工单成功")
                    parentFragmentManager.setFragmentResult(REQUEST_KEY_ROUTE_UPLOADED, bundleOf("orderId" to effectiveOrderId))
                    if (targetOrderId != null) {
                        (activity as? FlightDrawerNavigator)?.popDrawerToOrderList()
                    }
                }
                is AppResult.Failure -> {
                    flightViewModel.notify("上传 KML 失败：${res.error.message}")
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
        const val REQUEST_KEY_ROUTE_UPLOADED = "route_uploaded_result"
        private const val ARG_ORDER_ID = "arg_order_id"
        private const val ARG_ROUTE_ID = "arg_route_id"

        fun newInstance(orderId: String? = null, routeId: String? = null): RouteEditorFragment =
            RouteEditorFragment().apply {
                arguments = bundleOf(
                    ARG_ORDER_ID to orderId,
                    ARG_ROUTE_ID to routeId
                )
            }
    }
}
