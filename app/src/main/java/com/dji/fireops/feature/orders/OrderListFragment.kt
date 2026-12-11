package com.dji.fireops.feature.orders

import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.dji.fireops.R
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.data.PendingOrderSyncStore
import com.dji.fireops.databinding.FragmentOrderListBinding
import com.dji.fireops.databinding.ItemTaskOrderBinding
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.validator.OrderPreFlightValidator
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.ui.FlightDrawerNavigator
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class OrderListFragment : Fragment() {

    @Inject lateinit var orderRepository: OrderRepository
    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var pendingSyncStore: PendingOrderSyncStore
    @Inject lateinit var missionOrchestrator: MissionOrchestrator
    @Inject lateinit var preFlightValidator: OrderPreFlightValidator

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentOrderListBinding? = null
    private val binding get() = _binding!!

    private lateinit var adapter: OrderAdapter
    private var allOrders: List<TaskOrder> = emptyList()
    private var activeFilter: OrderStatus? = null
    private var skipFirstResumeLoad = true

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOrderListBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = OrderAdapter(preFlightValidator) { order ->
            when (val valid = preFlightValidator.validateOrderSelectableAndLaunchable(order)) {
                is AppResult.Failure -> {
                    Toast.makeText(requireContext(), valid.error.message, Toast.LENGTH_LONG).show()
                    flightViewModel.notify(valid.error.message)
                }
                is AppResult.Success -> {
                    val selectRes = missionOrchestrator.selectOrder(order)
                    if (selectRes is AppResult.Failure) {
                        flightViewModel.notify(selectRes.error.message)
                    } else {
                        (activity as? FlightDrawerNavigator)?.openOrderDetail(order)
                    }
                }
            }
        }

        binding.rvOrders.layoutManager = LinearLayoutManager(requireContext())
        binding.rvOrders.adapter = adapter

        binding.btnRefreshOrders.setOnClickListener { loadOrders() }
        binding.btnRetrySyncNow.setOnClickListener { flightViewModel.retryPendingSync() }

        binding.btnFilterAll.setOnClickListener { applyFilter(null) }
        binding.btnFilterUnexecuted.setOnClickListener { applyFilter(OrderStatus.UNEXECUTED) }
        binding.btnFilterExecuting.setOnClickListener { applyFilter(OrderStatus.EXECUTING) }
        binding.btnFilterEnded.setOnClickListener { applyFilter(OrderStatus.ENDED) }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    preferences.config.collect { cfg ->
                        binding.tvOrderDataSource.text = if (cfg.demoModeEnabled) {
                            "工单列表（演示沙盒）"
                        } else {
                            "工单列表（实网 REST）"
                        }
                    }
                }
                launch {
                    pendingSyncStore.pendingItems.collect { items ->
                        if (items.isEmpty()) {
                            binding.bannerPendingSync.visibility = View.GONE
                        } else {
                            binding.bannerPendingSync.visibility = View.VISIBLE
                            binding.tvPendingSyncMsg.text = "有 ${items.size} 条断网结单待同步"
                        }
                    }
                }
            }
        }

        skipFirstResumeLoad = true
        loadOrders()
    }

    override fun onResume() {
        super.onResume()
        if (pendingSyncStore.pendingItems.value.isNotEmpty()) {
            flightViewModel.retryPendingSync(silent = true)
        }
        if (skipFirstResumeLoad) {
            skipFirstResumeLoad = false
        } else {
            loadOrders()
        }
    }

    private fun applyFilter(status: OrderStatus?) {
        activeFilter = status
        val b = _binding ?: return
        val pills = mapOf(
            null to b.btnFilterAll,
            OrderStatus.UNEXECUTED to b.btnFilterUnexecuted,
            OrderStatus.EXECUTING to b.btnFilterExecuting,
            OrderStatus.ENDED to b.btnFilterEnded
        )
        pills.forEach { (st, tv) ->
            val selected = st == status
            if (selected) {
                tv.setBackgroundResource(R.drawable.bg_tab_selected)
            } else {
                tv.setBackgroundColor(0x00000000)
            }
            tv.setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    if (selected) R.color.text_primary else R.color.text_secondary
                )
            )
            tv.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        val filtered = if (status == null) allOrders else allOrders.filter { it.status == status }
        adapter.submitList(filtered)
        if (filtered.isEmpty() && allOrders.isNotEmpty()) {
            b.tvOrdersError.visibility = View.VISIBLE
            b.tvOrdersError.text = "「${status?.label ?: "全部"}」分类下暂无工单"
        } else if (allOrders.isNotEmpty()) {
            b.tvOrdersError.visibility = View.GONE
        }
    }

    private fun loadOrders() {
        val b = _binding ?: return
        b.progressOrders.visibility = View.VISIBLE
        b.tvOrdersError.visibility = View.GONE

        viewLifecycleOwner.lifecycleScope.launch {
            val sn = missionOrchestrator.rcSerialNumber.value
            when (val res = orderRepository.getTaskOrderList(sn)) {
                is AppResult.Success -> {
                    allOrders = res.data
                    val ui = _binding ?: return@launch
                    ui.progressOrders.visibility = View.GONE
                    if (res.data.isEmpty()) {
                        adapter.submitList(emptyList())
                        ui.tvOrdersError.visibility = View.VISIBLE
                        ui.tvOrdersError.text = "当前遥控器 ($sn) 暂无指派工单"
                    } else {
                        applyFilter(activeFilter)
                    }
                }
                is AppResult.Failure -> {
                    _binding?.let {
                        it.progressOrders.visibility = View.GONE
                        it.tvOrdersError.visibility = View.VISIBLE
                        it.tvOrdersError.text = "拉取工单失败：${res.error.message}"
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        binding.rvOrders.adapter = null
        super.onDestroyView()
        _binding = null
    }

    private class OrderAdapter(
        private val validator: OrderPreFlightValidator,
        private val onClick: (TaskOrder) -> Unit
    ) : ListAdapter<TaskOrder, OrderAdapter.VH>(DIFF) {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val binding = ItemTaskOrderBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(binding)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(getItem(position), validator, onClick)
        }

        class VH(private val b: ItemTaskOrderBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(
                order: TaskOrder,
                validator: OrderPreFlightValidator,
                onClick: (TaskOrder) -> Unit
            ) {
                b.tvItemOrderCode.text = order.code
                b.tvItemOrderName.text = order.name
                b.tvItemTypeTag.text = order.type.label
                b.tvItemLoadTag.text = order.loadInfoList.joinToString("/") { it.loadType.label }
                    .ifBlank { "无外挂载荷" }
                b.tvItemDroneCode.text = order.droneCode

                val statusColor = order.status.colorHex.toInt()
                b.tvItemStatusBadge.text = order.statusName
                b.tvItemStatusBadge.setTextColor(statusColor)
                val bg = ContextCompat.getDrawable(b.root.context, R.drawable.bg_pill_dark)?.mutate()
                if (bg is GradientDrawable) {
                    bg.setStroke(2, statusColor)
                    b.tvItemStatusBadge.background = bg
                }

                val isBlocked = validator.validateOrderSelectableAndLaunchable(order) is AppResult.Failure
                b.tvItemAirspaceWarning.visibility = if (isBlocked) View.VISIBLE else View.GONE
                if (order.type == OrderType.FIREFIGHTING) {
                    b.tvItemTypeTag.setTextColor(ContextCompat.getColor(b.root.context, R.color.accent_amber))
                } else {
                    b.tvItemTypeTag.setTextColor(ContextCompat.getColor(b.root.context, R.color.accent_cyan))
                }

                b.root.setOnClickListener { onClick(order) }
            }
        }

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<TaskOrder>() {
                override fun areItemsTheSame(oldItem: TaskOrder, newItem: TaskOrder) = oldItem.id == newItem.id
                override fun areContentsTheSame(oldItem: TaskOrder, newItem: TaskOrder) = oldItem == newItem
            }
        }
    }
}
