package com.dji.fireops.feature.alarm

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.dji.fireops.R
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.DialogTargetCalcBinding
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.validator.TargetCalculationResult
import com.dji.fireops.domain.validator.TargetPointCalculator
import com.dji.fireops.ui.FlightDrawerNavigator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class TargetCalculationDialogFragment : DialogFragment() {

    @Inject lateinit var aircraftGateway: AircraftGateway
    @Inject lateinit var calculator: TargetPointCalculator
    @Inject lateinit var orderRepository: OrderRepository

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: DialogTargetCalcBinding? = null
    private val binding get() = _binding!!

    private var computedResult: TargetCalculationResult.Valid? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_FireOps_Dialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogTargetCalcBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val orderId = arguments?.getString(ARG_ORDER_ID).orEmpty()

        val snap = aircraftGateway.telemetrySnapshot.value
        val locStr = snap.location?.let {
            String.format(Locale.US, "%.6f, %.6f", it.latitude, it.longitude)
        } ?: "无GPS"
        binding.tvTargetAircraftInfo.text = String.format(
            Locale.US,
            "飞机坐标: %s  |  相对高度: %.1fm\n云台俯仰: %+.1f°  偏航: %.1f°  |  激光: %s",
            locStr,
            snap.relativeAltitude.meters,
            snap.gimbalPitchDegrees,
            snap.gimbalYawDegrees,
            if (snap.laserMeasure.isValid) "有效 (${snap.laserMeasure.distanceMeters?.toInt()}m)" else "无效/回退三角估算"
        )

        val result = calculator.calculate(
            aircraftLocation = snap.location,
            relativeHeight = snap.relativeAltitude,
            aircraftYawDegrees = snap.yawDegrees,
            gimbalPitchDegrees = snap.gimbalPitchDegrees,
            gimbalYawDegrees = snap.gimbalYawDegrees,
            laserState = snap.laserMeasure
        )

        when (result) {
            is TargetCalculationResult.Valid -> {
                computedResult = result
                binding.tvTargetCalcResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_ok))
                binding.tvTargetCalcResult.text = String.format(
                    Locale.US,
                    "来源: %s\n目标纬度: %.7f\n目标经度: %.7f\n水平距离: %.1fm",
                    result.source.label,
                    result.point.latitude,
                    result.point.longitude,
                    result.horizontalDistanceMeters
                )
                binding.btnTargetReport.isEnabled = true
                binding.btnTargetReport.alpha = 1.0f
            }
            is TargetCalculationResult.Unavailable -> {
                computedResult = null
                binding.tvTargetCalcResult.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_danger))
                binding.tvTargetCalcResult.text = "暂不可计算目标点：\n${result.reason}"
                binding.btnTargetReport.isEnabled = false
                binding.btnTargetReport.alpha = 0.45f
            }
        }

        binding.btnTargetCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.btnTargetToAlarm.setOnClickListener {
            dismissAllowingStateLoss()
            (activity as? FlightDrawerNavigator)?.openManualAlarmDialog(orderId)
        }
        binding.btnTargetReport.setOnClickListener {
            val valid = computedResult ?: return@setOnClickListener
            binding.btnTargetReport.isEnabled = false
            viewLifecycleOwner.lifecycleScope.launch {
                when (val res = orderRepository.addTarget(orderId, valid.point)) {
                    is AppResult.Success -> {
                        flightViewModel.notify("火点坐标已上报 (${valid.source.label})")
                        dismissAllowingStateLoss()
                    }
                    is AppResult.Failure -> {
                        flightViewModel.notify("上报火点失败：${res.error.message}")
                        _binding?.btnTargetReport?.isEnabled = true
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ORDER_ID = "arg_order_id"

        fun newInstance(orderId: String): TargetCalculationDialogFragment =
            TargetCalculationDialogFragment().apply {
                arguments = bundleOf(ARG_ORDER_ID to orderId)
            }
    }
}
