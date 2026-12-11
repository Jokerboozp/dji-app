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
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import com.dji.fireops.R
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.DialogPilotSelectBinding
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class PilotSelectDialogFragment : DialogFragment() {

    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var missionOrchestrator: MissionOrchestrator

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: DialogPilotSelectBinding? = null
    private val binding get() = _binding!!

    private var order: TaskOrder? = null
    private var allPilots: List<PilotInfo> = emptyList()
    private var selectedPilot: PilotInfo? = null
    private var pickResultOnly: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setStyle(STYLE_NO_TITLE, R.style.Theme_FireOps_Dialog)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogPilotSelectBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val orderId = arguments?.getString(ARG_ORDER_ID).orEmpty()
        val routeId = arguments?.getString(ARG_ROUTE_ID)
        val isNewSortie = arguments?.getBoolean(ARG_NEW_SORTIE, false) ?: false
        pickResultOnly = arguments?.getBoolean(ARG_PICK_RESULT_ONLY, false) ?: false

        binding.btnPilotConfirm.isEnabled = false
        binding.btnPilotConfirm.alpha = 0.45f
        binding.btnPilotCancel.setOnClickListener { dismissAllowingStateLoss() }
        binding.btnPilotConfirm.setOnClickListener {
            val curOrder = order ?: return@setOnClickListener
            val pilot = selectedPilot
            if (pilot == null) {
                flightViewModel.notify("请选择执行飞手")
                return@setOnClickListener
            }
            if (pickResultOnly) {
                parentFragmentManager.setFragmentResult(
                    REQUEST_KEY_PILOT_PICKED,
                    bundleOf(
                        KEY_PILOT_ID to pilot.id,
                        KEY_PILOT_NAME to pilot.name,
                        KEY_PILOT_PHONE to (pilot.phone ?: "")
                    )
                )
                dismissAllowingStateLoss()
            } else {
                dismissAllowingStateLoss()
                flightViewModel.launchNormalOrReconSortie(curOrder, pilot, routeId, isNewSortie)
            }
        }

        binding.etPilotSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                renderFilteredPilots(s?.toString().orEmpty())
            }
        })

        viewLifecycleOwner.lifecycleScope.launch {
            val sn = missionOrchestrator.rcSerialNumber.value
            val ordersRes = orderRepository.getTaskOrderList(sn)
            val found = (ordersRes as? AppResult.Success)?.data?.firstOrNull { it.id == orderId }
            val b = _binding ?: return@launch
            if (found == null) {
                b.tvPilotEmptyWarning.visibility = View.VISIBLE
                b.tvPilotEmptyWarning.text = "获取工单飞手失败：${(ordersRes as? AppResult.Failure)?.error?.message ?: "未找到工单"}"
                return@launch
            }
            order = found
            allPilots = found.pilotInfoList
            b.tvPilotDialogSubtitle.text = "工单: ${found.code} (${found.type.label})"
            renderFilteredPilots("")
        }
    }

    private fun renderFilteredPilots(query: String) {
        val b = _binding ?: return
        val q = query.trim()
        val filtered = if (q.isEmpty()) {
            allPilots
        } else {
            allPilots.filter {
                it.name.contains(q, ignoreCase = true) || it.phone.orEmpty().contains(q, ignoreCase = true)
            }
        }

        b.rgPilots.removeAllViews()
        if (filtered.isEmpty()) {
            selectedPilot = null
            b.tvPilotEmptyWarning.visibility = View.VISIBLE
            b.tvPilotEmptyWarning.text = if (allPilots.isEmpty()) {
                "当前工单暂无可用飞手，禁止起飞"
            } else {
                "未匹配到飞手「$q」"
            }
            b.btnPilotConfirm.isEnabled = false
            b.btnPilotConfirm.alpha = 0.45f
            return
        }

        b.tvPilotEmptyWarning.visibility = View.GONE
        val lastPilotId = preferences.config.value.lastSelectedPilotId
        var matchedDefault: PilotInfo? = null
        filtered.forEachIndexed { idx, pilot ->
            val rb = RadioButton(requireContext()).apply {
                id = View.generateViewId()
                text = "${pilot.name}${pilot.phone?.let { " · $it" }.orEmpty()}"
                setTextColor(ContextCompat.getColor(requireContext(), R.color.text_primary))
                textSize = 12f
                tag = pilot
            }
            b.rgPilots.addView(rb)
            if (pilot.id == selectedPilot?.id || pilot.id == lastPilotId || (selectedPilot == null && lastPilotId == null && idx == 0)) {
                rb.isChecked = true
                matchedDefault = pilot
            }
        }
        if (matchedDefault == null) {
            (b.rgPilots.getChildAt(0) as? RadioButton)?.isChecked = true
            matchedDefault = filtered.first()
        }
        selectedPilot = matchedDefault
        b.btnPilotConfirm.isEnabled = true
        b.btnPilotConfirm.alpha = 1.0f

        b.rgPilots.setOnCheckedChangeListener { group, checkedId ->
            selectedPilot = group.findViewById<RadioButton>(checkedId)?.tag as? PilotInfo
            b.btnPilotConfirm.isEnabled = selectedPilot != null
            b.btnPilotConfirm.alpha = if (selectedPilot != null) 1.0f else 0.45f
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val REQUEST_KEY_PILOT_PICKED = "pilot_picked_result"
        const val KEY_PILOT_ID = "pilot_id"
        const val KEY_PILOT_NAME = "pilot_name"
        const val KEY_PILOT_PHONE = "pilot_phone"

        private const val ARG_ORDER_ID = "arg_order_id"
        private const val ARG_ROUTE_ID = "arg_route_id"
        private const val ARG_NEW_SORTIE = "arg_new_sortie"
        private const val ARG_PICK_RESULT_ONLY = "arg_pick_result_only"

        fun newInstance(
            orderId: String,
            routeId: String?,
            isNewSortie: Boolean,
            pickResultOnly: Boolean = false
        ): PilotSelectDialogFragment = PilotSelectDialogFragment().apply {
            arguments = bundleOf(
                ARG_ORDER_ID to orderId,
                ARG_ROUTE_ID to routeId,
                ARG_NEW_SORTIE to isNewSortie,
                ARG_PICK_RESULT_ONLY to pickResultOnly
            )
        }
    }
}
