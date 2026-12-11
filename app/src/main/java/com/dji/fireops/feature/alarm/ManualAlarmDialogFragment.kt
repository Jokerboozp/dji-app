package com.dji.fireops.feature.alarm

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.dji.fireops.R
import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.DialogManualAlarmBinding
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.TargetCalculationResult
import com.dji.fireops.domain.validator.TargetPointCalculator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class ManualAlarmDialogFragment : DialogFragment() {

    @Inject lateinit var screenCapturer: PixelCopyScreenCapturer
    @Inject lateinit var aircraftGateway: AircraftGateway
    @Inject lateinit var targetPointCalculator: TargetPointCalculator
    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var storageManager: AppStorageManager

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: DialogManualAlarmBinding? = null
    private val binding get() = _binding!!

    private var alarmDictItems: List<DictItem> = emptyList()
    private var resolvedTargetPoint: Wgs84Point? = null
    private var strokePresetIndex = 1
    private val strokePresets = listOf("细笔" to 4f, "中笔" to 8f, "粗笔" to 15f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_FireOps_Dialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogManualAlarmBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val orderId = arguments?.getString(ARG_ORDER_ID)?.trim().orEmpty()
        if (orderId.isEmpty()) {
            flightViewModel.notify("当前未关联有效工单，无法触发手动报警")
            dismissAllowingStateLoss()
            return
        }

        binding.btnAlarmBrushRed.setOnClickListener {
            binding.drawingCanvas.setBrushColor(Color.parseColor("#FF4D5A"))
        }
        binding.btnAlarmBrushYellow.setOnClickListener {
            binding.drawingCanvas.setBrushColor(Color.parseColor("#FFCE54"))
        }
        binding.btnAlarmBrushCyan.setOnClickListener {
            binding.drawingCanvas.setBrushColor(Color.parseColor("#00D3FF"))
        }
        binding.btnAlarmWidthToggle.setOnClickListener {
            strokePresetIndex = (strokePresetIndex + 1) % strokePresets.size
            val (label, width) = strokePresets[strokePresetIndex]
            binding.btnAlarmWidthToggle.text = label
            binding.drawingCanvas.setStrokeWidth(width)
        }
        binding.btnAlarmUndo.setOnClickListener { binding.drawingCanvas.undo() }
        binding.btnAlarmClear.setOnClickListener { binding.drawingCanvas.clearStrokes() }
        binding.btnAlarmCancel.setOnClickListener { dismissAllowingStateLoss() }

        val snap = aircraftGateway.telemetrySnapshot.value
        val calc = targetPointCalculator.calculate(
            aircraftLocation = snap.location,
            relativeHeight = snap.relativeAltitude,
            aircraftYawDegrees = snap.yawDegrees,
            gimbalPitchDegrees = snap.gimbalPitchDegrees,
            gimbalYawDegrees = snap.gimbalYawDegrees,
            laserState = snap.laserMeasure
        )
        when (calc) {
            is TargetCalculationResult.Valid -> {
                resolvedTargetPoint = calc.point
                binding.tvAlarmCoord.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_cyan))
                binding.tvAlarmCoord.text = String.format(
                    Locale.US,
                    "目标 WGS84 (%s): %.5f, %.5f",
                    calc.source.label,
                    calc.point.latitude,
                    calc.point.longitude
                )
            }
            is TargetCalculationResult.Unavailable -> {
                resolvedTargetPoint = snap.location
                if (snap.location != null && snap.location.isValid()) {
                    binding.tvAlarmCoord.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))
                    binding.tvAlarmCoord.text = String.format(
                        Locale.US,
                        "反算受限 · 回退飞机 WGS84: %.5f, %.5f",
                        snap.location.latitude,
                        snap.location.longitude
                    )
                } else {
                    binding.tvAlarmCoord.setTextColor(ContextCompat.getColor(requireContext(), R.color.status_danger))
                    binding.tvAlarmCoord.text = "无定位坐标，禁止上报"
                }
            }
        }

        // Capture cockpit in-process via PixelCopy (zero MediaProjection dialog!)
        viewLifecycleOwner.lifecycleScope.launch {
            val hostActivity = activity ?: return@launch
            when (val cap = screenCapturer.captureCockpit(hostActivity)) {
                is AppResult.Success -> _binding?.drawingCanvas?.setScreenshotBitmap(cap.data.bitmap)
                is AppResult.Failure -> flightViewModel.notify("截屏失败：${cap.error.message}")
            }

            val dictRes = orderRepository.getDictData("manual_alarm_type")
            alarmDictItems = (dictRes as? AppResult.Success)?.data?.takeIf { it.isNotEmpty() }
                ?: listOf(DictItem("明火火点告警", "1"), DictItem("浓烟异常告警", "2"))

            val b = _binding ?: return@launch
            val adapter = ArrayAdapter(
                requireContext(),
                android.R.layout.simple_spinner_dropdown_item,
                alarmDictItems.map { it.dictLabel }
            )
            b.spinnerAlarmType.adapter = adapter
        }

        binding.btnAlarmSubmit.setOnClickListener {
            submitAlarm(orderId)
        }
    }

    private fun submitAlarm(orderId: String) {
        val target = resolvedTargetPoint
        if (target == null || !target.isValid()) {
            flightViewModel.notify("当前无有效 WGS84 目标坐标，禁止上报报警")
            return
        }
        val selectedPos = binding.spinnerAlarmType.selectedItemPosition
        val manualType = alarmDictItems.getOrNull(selectedPos)?.dictValue ?: "1"
        val outFile = File(storageManager.screenshotsDir(), "alarm_annotated_${System.currentTimeMillis()}.jpg")

        binding.btnAlarmSubmit.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            runCatching {
                binding.drawingCanvas.exportAnnotatedJpeg(outFile)
            }.onFailure { ex ->
                flightViewModel.notify("导出标注图失败：${ex.message}")
                _binding?.btnAlarmSubmit?.isEnabled = true
                return@launch
            }
            when (val res = orderRepository.uploadAlarmImageAndSubmit(outFile, orderId, manualType, target)) {
                is AppResult.Success -> {
                    flightViewModel.notify("截屏标注已上传并提交手动报警")
                    dismissAllowingStateLoss()
                }
                is AppResult.Failure -> {
                    flightViewModel.notify("上报报警失败：${res.error.message}")
                    _binding?.btnAlarmSubmit?.isEnabled = true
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

        fun newInstance(orderId: String): ManualAlarmDialogFragment =
            ManualAlarmDialogFragment().apply {
                arguments = bundleOf(ARG_ORDER_ID to orderId)
            }
    }
}
