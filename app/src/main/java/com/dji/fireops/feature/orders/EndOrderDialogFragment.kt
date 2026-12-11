package com.dji.fireops.feature.orders

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.dji.fireops.BuildConfig
import com.dji.fireops.R
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.DialogEndOrderBinding
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class EndOrderDialogFragment : DialogFragment() {

    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var missionOrchestrator: MissionOrchestrator
    @Inject lateinit var preferences: AppPreferencesRepository

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: DialogEndOrderBinding? = null
    private val binding get() = _binding!!

    private var selectedEndStatusValue: String = "0"
    private var showWaterBag = false
    private var showFireball = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_FireOps_Dialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogEndOrderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val orderId = arguments?.getString(ARG_ORDER_ID).orEmpty()

        val activeOrder = when (val st = missionOrchestrator.sessionState.value) {
            is SortieSessionState.Active -> st.order
            is SortieSessionState.OrderSelected -> st.order
            is SortieSessionState.Failed -> st.recoverableOrder
            else -> null
        }

        val showSimOffline = BuildConfig.DEBUG || preferences.config.value.demoModeEnabled
        binding.cbSimulateOfflineEnd.visibility = if (showSimOffline) View.VISIBLE else View.GONE

        if (activeOrder != null) {
            showWaterBag = activeOrder.hasWaterBagLoad()
            showFireball = activeOrder.hasFireballLoad()
            binding.layoutWaterBagCount.visibility = if (showWaterBag) View.VISIBLE else View.GONE
            binding.layoutFireballCount.visibility = if (showFireball) View.VISIBLE else View.GONE
        }

        binding.btnEndCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.btnEndConfirm.setOnClickListener {
            val reason = binding.etAnomalyReason.text.toString().trim()
            if (selectedEndStatusValue == "1" && reason.isBlank()) {
                binding.etAnomalyReason.error = "异常结束原因必填"
                return@setOnClickListener
            }
            val simOffline = binding.cbSimulateOfflineEnd.visibility == View.VISIBLE &&
                binding.cbSimulateOfflineEnd.isChecked
            val req = EndOrderRequest(
                orderId = orderId,
                endStatus = selectedEndStatusValue,
                endAnomalousReason = if (selectedEndStatusValue == "1") reason else null,
                fireballCount = if (showFireball) binding.etFireballCount.text.toString().trim() else null,
                waterBagCount = if (showWaterBag) binding.etWaterBagCount.text.toString().trim() else null
            )
            dismissAllowingStateLoss()
            flightViewModel.endOrder(req, simOffline)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val dictRes = orderRepository.getDictData("task_order_end_status")
            val items = (dictRes as? AppResult.Success)?.data?.takeIf { it.isNotEmpty() }
                ?: listOf(DictItem("正常结束", "0"), DictItem("异常结束", "1"))

            val b = _binding ?: return@launch
            b.rgEndStatus.removeAllViews()
            items.forEachIndexed { idx, item ->
                val rb = RadioButton(requireContext()).apply {
                    id = View.generateViewId()
                    text = item.dictLabel
                    setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
                    textSize = 12f
                    tag = item.dictValue
                }
                b.rgEndStatus.addView(rb)
                if (idx == 0) {
                    rb.isChecked = true
                    selectedEndStatusValue = item.dictValue
                }
            }
            b.rgEndStatus.setOnCheckedChangeListener { group, checkedId ->
                val value = group.findViewById<RadioButton>(checkedId)?.tag as? String ?: "0"
                selectedEndStatusValue = value
                b.etAnomalyReason.visibility = if (value == "1") View.VISIBLE else View.GONE
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_ORDER_ID = "arg_order_id"

        fun newInstance(orderId: String): EndOrderDialogFragment = EndOrderDialogFragment().apply {
            arguments = bundleOf(ARG_ORDER_ID to orderId)
        }
    }
}
