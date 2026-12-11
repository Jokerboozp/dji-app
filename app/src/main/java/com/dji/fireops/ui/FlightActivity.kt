package com.dji.fireops.ui

import android.app.AlertDialog
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.TextViewCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dji.fireops.R
import com.dji.fireops.application.DjiRuntimeEnvironment
import com.dji.fireops.application.RuntimeMode
import com.dji.fireops.databinding.ActivityFlightBinding
import com.dji.fireops.databinding.LayoutCockpitSimulationBinding
import com.dji.fireops.dji.LiveState
import com.dji.fireops.dji.SdkInitPhase
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.feature.alarm.ManualAlarmDialogFragment
import com.dji.fireops.feature.alarm.TargetCalculationDialogFragment
import com.dji.fireops.feature.flight.SortieMode
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.feature.flight.WaylineSubState
import com.dji.fireops.feature.media.MediaCommandCoordinator
import com.dji.fireops.feature.megaphone.MegaphoneFragment
import com.dji.fireops.feature.orders.EndOrderDialogFragment
import com.dji.fireops.feature.orders.FirefightingPlanFragment
import com.dji.fireops.feature.orders.OrderDetailFragment
import com.dji.fireops.feature.orders.OrderListFragment
import com.dji.fireops.feature.orders.PilotSelectDialogFragment
import com.dji.fireops.feature.remote.EmqxMonitorFragment
import com.dji.fireops.feature.remote.PendingRemoteTakeoffPrompt
import com.dji.fireops.feature.route.RouteEditorFragment
import com.dji.fireops.feature.settings.SettingsFragment
import com.dji.fireops.feature.terrain.CesiumPeakDialogFragment
import com.dji.fireops.network.mqtt.EmqxConnectionState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@AndroidEntryPoint
class FlightActivity : AppCompatActivity(), FlightDrawerNavigator {

    @Inject lateinit var mediaCommandCoordinator: MediaCommandCoordinator

    private val viewModel: FlightViewModel by viewModels()
    private lateinit var binding: ActivityFlightBinding

    private var simBinding: LayoutCockpitSimulationBinding? = null
    private var hardwareController: HardwareCockpitController? = null

    private var miniMapExpanded = false
    private var activeTab = DrawerTab.ORDERS
    private var toastHideJob: Job? = null

    private enum class DrawerTab { ORDERS, ROUTE, MEGAPHONE, EMQX, SETTINGS }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityFlightBinding.inflate(layoutInflater)
        setContentView(binding.root)
        enableImmersiveLandscape()

        viewModel.initSdkIfNeeded(this)
        setupCockpitContent(savedInstanceState)
        setupTopBarAndDrawerControls()
        observeViewModelFlows()

        if (savedInstanceState == null) {
            selectDrawerTab(DrawerTab.ORDERS)
        }
        setupBackNavigation()
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    binding.officialSettingOverlay.visibility == View.VISIBLE -> {
                        if (hardwareController?.handleSettingsBackPressed() != true) {
                            binding.officialSettingOverlay.visibility = View.GONE
                            updateSimulatedHudCenterInset()
                        }
                    }
                    supportFragmentManager.backStackEntryCount > 0 -> {
                        supportFragmentManager.popBackStack()
                    }
                    binding.businessDrawerPanel.visibility == View.VISIBLE -> {
                        binding.businessDrawerPanel.visibility = View.GONE
                        updateSimulatedHudCenterInset()
                    }
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        })
    }

    private fun enableImmersiveLandscape() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, binding.root)
        controller.hide(WindowInsetsCompat.Type.systemBars())
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }

    private fun setupCockpitContent(savedInstanceState: Bundle?) {
        binding.cockpitHostContainer.removeAllViews()
        if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) {
            binding.tvRuntimeBadge.text = "MSDK 5.17"
            hardwareController = HardwareCockpitController(
                context = this,
                layoutInflater = layoutInflater,
                cockpitHost = binding.cockpitHostContainer,
                settingOverlay = binding.officialSettingOverlay,
                savedInstanceState = savedInstanceState,
                onSwapCameras = { viewModel.swapCameras() },
                onToggleSettings = { toggleOfficialSettingsPanel() },
                onNetworkRecovered = { viewModel.retryPendingSync(silent = true) }
            )
        } else {
            binding.tvRuntimeBadge.text = "SIM 仿真"
            val sim = LayoutCockpitSimulationBinding.inflate(layoutInflater, binding.cockpitHostContainer, true)
            simBinding = sim
            sim.simSecondaryPipCard.setOnClickListener { viewModel.swapCameras() }
            sim.btnSimCycleLens.setOnClickListener { viewModel.cycleLens() }
            sim.btnSimGimbalCenter.setOnClickListener { viewModel.recenterGimbal() }
            sim.btnSimPitchUp.setOnClickListener { viewModel.nudgeGimbal(8.0, 0.0) }
            sim.btnSimPitchDown.setOnClickListener { viewModel.nudgeGimbal(-8.0, 0.0) }
            sim.simMiniMapView.setOnClickListener { toggleMiniMapSize() }

            val simOfficialView = LayoutInflater.from(this)
                .inflate(R.layout.layout_official_settings_sim, binding.officialSettingOverlay, false)
            simOfficialView.findViewById<View>(R.id.btnCloseOfficialSimSettings).setOnClickListener {
                binding.officialSettingOverlay.visibility = View.GONE
            }
            binding.officialSettingOverlay.removeAllViews()
            binding.officialSettingOverlay.addView(simOfficialView)
        }
    }

    private fun toggleMiniMapSize() {
        val mapView = simBinding?.simMiniMapView ?: return
        miniMapExpanded = !miniMapExpanded
        val lp = mapView.layoutParams
        val density = resources.displayMetrics.density
        if (miniMapExpanded) {
            lp.width = (260 * density).toInt()
            lp.height = (170 * density).toInt()
        } else {
            lp.width = (140 * density).toInt()
            lp.height = (90 * density).toInt()
        }
        mapView.layoutParams = lp
    }

    private fun setupTopBarAndDrawerControls() {
        updateSimulatedHudCenterInset()
        binding.btnOfficialSettings.setOnClickListener { toggleOfficialSettingsPanel() }
        binding.btnToggleBusinessDrawer.setOnClickListener {
            val isVisible = binding.businessDrawerPanel.visibility == View.VISIBLE
            binding.businessDrawerPanel.visibility = if (isVisible) View.GONE else View.VISIBLE
            binding.officialSettingOverlay.visibility = View.GONE
            updateSimulatedHudCenterInset()
        }
        binding.btnCloseDrawer.setOnClickListener {
            binding.businessDrawerPanel.visibility = View.GONE
            updateSimulatedHudCenterInset()
        }
        binding.btnPendingSyncTop.setOnClickListener {
            viewModel.retryPendingSync()
        }
        binding.tvLiveBadge.setOnClickListener {
            viewModel.reconnectLiveStream()
        }
        binding.tvRuntimeBadge.setOnClickListener {
            if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE &&
                viewModel.sdkState.value.phase == SdkInitPhase.ERROR
            ) {
                viewModel.retrySdkRegister()
            }
        }

        binding.tabOrders.setOnClickListener { selectDrawerTab(DrawerTab.ORDERS) }
        binding.tabRoute.setOnClickListener { selectDrawerTab(DrawerTab.ROUTE) }
        binding.tabMegaphone.setOnClickListener { selectDrawerTab(DrawerTab.MEGAPHONE) }
        binding.tabEmqx.setOnClickListener { selectDrawerTab(DrawerTab.EMQX) }
        binding.tabSettings.setOnClickListener { selectDrawerTab(DrawerTab.SETTINGS) }

        binding.btnMissionSimTakeover.setOnClickListener {
            viewModel.triggerSimulatedTakeover()
        }
    }

    private fun updateSimulatedHudCenterInset() {
        val insetPx = if (binding.businessDrawerPanel.visibility == View.VISIBLE) {
            372f * resources.displayMetrics.density
        } else {
            0f
        }
        simBinding?.simPrimaryFpvView?.setRightInsetPx(insetPx)
    }

    private fun toggleOfficialSettingsPanel() {
        val willShow = binding.officialSettingOverlay.visibility != View.VISIBLE
        binding.officialSettingOverlay.visibility = if (willShow) View.VISIBLE else View.GONE
        if (willShow) {
            binding.businessDrawerPanel.visibility = View.GONE
        }
        updateSimulatedHudCenterInset()
    }

    private fun selectDrawerTab(tab: DrawerTab) {
        activeTab = tab
        val tabViews = mapOf(
            DrawerTab.ORDERS to binding.tabOrders,
            DrawerTab.ROUTE to binding.tabRoute,
            DrawerTab.MEGAPHONE to binding.tabMegaphone,
            DrawerTab.EMQX to binding.tabEmqx,
            DrawerTab.SETTINGS to binding.tabSettings
        )
        tabViews.forEach { (key, tv) ->
            val selected = key == tab
            val textColor = ContextCompat.getColor(
                this,
                if (selected) R.color.text_primary else R.color.text_secondary
            )
            val iconColor = ContextCompat.getColor(
                this,
                if (selected) R.color.accent_cyan else R.color.text_muted
            )
            tv.setTextColor(textColor)
            tv.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            TextViewCompat.setCompoundDrawableTintList(tv, ColorStateList.valueOf(iconColor))
            if (selected) {
                tv.setBackgroundResource(R.drawable.bg_tab_selected)
            } else {
                tv.setBackgroundColor(0x00000000)
            }
        }

        val fragment: Fragment = when (tab) {
            DrawerTab.ORDERS -> OrderListFragment()
            DrawerTab.ROUTE -> RouteEditorFragment.newInstance()
            DrawerTab.MEGAPHONE -> MegaphoneFragment()
            DrawerTab.EMQX -> EmqxMonitorFragment()
            DrawerTab.SETTINGS -> SettingsFragment()
        }
        supportFragmentManager.popBackStack(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
        supportFragmentManager.beginTransaction()
            .replace(R.id.businessDrawerFragmentContainer, fragment)
            .commit()
    }

    private fun observeViewModelFlows() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.sdkState.collect { sdk ->
                        if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) {
                            when (sdk.phase) {
                                SdkInitPhase.REGISTERED -> {
                                    binding.tvRuntimeBadge.text = "MSDK 已注册"
                                    binding.tvRuntimeBadge.setBackgroundResource(R.drawable.bg_pill_green)
                                    binding.tvRuntimeBadge.setTextColor(
                                        ContextCompat.getColor(this@FlightActivity, R.color.status_ok)
                                    )
                                    hardwareController?.attachNetworkListenerAfterSdkInit()
                                }
                                SdkInitPhase.INITIALIZED_UNREGISTERED -> {
                                    binding.tvRuntimeBadge.text = "MSDK 未激活"
                                    binding.tvRuntimeBadge.setBackgroundResource(R.drawable.bg_pill_amber)
                                    binding.tvRuntimeBadge.setTextColor(
                                        ContextCompat.getColor(this@FlightActivity, R.color.accent_amber)
                                    )
                                    hardwareController?.attachNetworkListenerAfterSdkInit()
                                }
                                SdkInitPhase.INITIALIZING,
                                SdkInitPhase.UNINITIALIZED -> {
                                    binding.tvRuntimeBadge.text = "MSDK 初始化"
                                    binding.tvRuntimeBadge.setBackgroundResource(R.drawable.bg_pill_dark)
                                    binding.tvRuntimeBadge.setTextColor(
                                        ContextCompat.getColor(this@FlightActivity, R.color.accent_cyan)
                                    )
                                }
                                SdkInitPhase.ERROR -> {
                                    binding.tvRuntimeBadge.text = "MSDK 异常·重试"
                                    binding.tvRuntimeBadge.setBackgroundResource(R.drawable.bg_pill_red)
                                    binding.tvRuntimeBadge.setTextColor(
                                        ContextCompat.getColor(this@FlightActivity, R.color.status_danger)
                                    )
                                    showCockpitBanner("DJI MSDK 错误：${sdk.detail}（点击左上角徽标重试）")
                                }
                            }
                        }
                    }
                }
                launch {
                    viewModel.rcSerialNumber.collect { sn ->
                        binding.tvRcSn.text = "SN:$sn"
                    }
                }
                launch {
                    viewModel.emqxState.collect { st ->
                        when (st) {
                            EmqxConnectionState.CONNECTED -> {
                                binding.tvEmqxBadge.text = "● EMQX 在线"
                                binding.tvEmqxBadge.setBackgroundResource(R.drawable.bg_pill_green)
                                binding.tvEmqxBadge.setTextColor(ContextCompat.getColor(this@FlightActivity, R.color.status_ok))
                            }
                            EmqxConnectionState.SANDBOX_LOOPBACK -> {
                                binding.tvEmqxBadge.text = "● EMQX 沙盒"
                                binding.tvEmqxBadge.setBackgroundResource(R.drawable.bg_pill_green)
                                binding.tvEmqxBadge.setTextColor(ContextCompat.getColor(this@FlightActivity, R.color.status_ok))
                            }
                            EmqxConnectionState.CONNECTING -> {
                                binding.tvEmqxBadge.text = "◌ EMQX 重连"
                                binding.tvEmqxBadge.setBackgroundResource(R.drawable.bg_pill_amber)
                                binding.tvEmqxBadge.setTextColor(ContextCompat.getColor(this@FlightActivity, R.color.accent_amber))
                            }
                            else -> {
                                binding.tvEmqxBadge.text = "○ EMQX 离线"
                                binding.tvEmqxBadge.setBackgroundResource(R.drawable.bg_pill_red)
                                binding.tvEmqxBadge.setTextColor(ContextCompat.getColor(this@FlightActivity, R.color.status_danger))
                            }
                        }
                    }
                }
                launch {
                    viewModel.telemetry.collect { snap ->
                        val bat = snap.batteryPercent?.let { "$it%" } ?: "--"
                        val rtk = if (snap.rtkConnected) "RTK" else "GPS"
                        val flightPhase = when {
                            snap.isFlying -> "离地飞行中"
                            snap.motorsOn -> "电机已启"
                            snap.connected -> "地面待命"
                            else -> "未连飞机"
                        }
                        binding.tvAircraftSummary.text =
                            "${snap.modelName} | 电量:$bat | ${snap.gpsSatellites}星 $rtk | $flightPhase"

                        simBinding?.simPrimaryFpvView?.updateTelemetry(snap, viewModel.primaryCamera.value)
                        val activeOrder = (viewModel.sessionState.value as? SortieSessionState.Active)?.order
                        simBinding?.simMiniMapView?.updateMapState(
                            aircraft = snap.location,
                            yawDegrees = snap.yawDegrees,
                            plannedWaypoints = viewModel.activeWaypoints.value,
                            flightTrail = viewModel.flightTrail.value,
                            target = activeOrder?.firePoint
                        )
                    }
                }
                launch {
                    viewModel.primaryCamera.collect { src ->
                        simBinding?.simPrimaryFpvView?.updateTelemetry(viewModel.telemetry.value, src)
                        hardwareController?.updatePrimarySource(src.index)
                    }
                }
                launch {
                    viewModel.secondaryCamera.collect { src ->
                        if (src != null) {
                            simBinding?.tvSimSecondaryTitle?.text = "副路: ${src.displayName}"
                            hardwareController?.updateSecondarySource(src.index)
                        }
                    }
                }
                launch {
                    viewModel.liveState.collect { live ->
                        renderLiveBadge(live, viewModel.sessionState.value)
                    }
                }
                launch {
                    viewModel.pendingSyncCount.collect { count ->
                        if (count > 0) {
                            binding.btnPendingSyncTop.visibility = View.VISIBLE
                            binding.btnPendingSyncTop.text = "待同步:$count"
                        } else {
                            binding.btnPendingSyncTop.visibility = View.GONE
                        }
                    }
                }
                launch {
                    viewModel.sessionState.collect { state ->
                        renderMissionControlBar(state)
                        renderLiveBadge(viewModel.liveState.value, state)
                    }
                }
                launch {
                    viewModel.uiMessages.collect { msg ->
                        showCockpitBanner(msg)
                    }
                }
                launch {
                    viewModel.takeoffConfirmPrompts.collect { prompt ->
                        showRemoteTakeoffConfirmDialog(prompt)
                    }
                }
            }
        }
    }

    private fun renderMissionControlBar(state: SortieSessionState) {
        when (state) {
            is SortieSessionState.Idle,
            is SortieSessionState.Ended -> {
                binding.missionControlBar.visibility = View.GONE
            }
            is SortieSessionState.OrderSelected -> {
                binding.missionControlBar.visibility = View.VISIBLE
                binding.progressMissionPrepare.visibility = View.GONE
                binding.tvMissionOrderCode.text = state.order.code
                binding.tvMissionTwoLayerState.text = "已选工单 · ${state.order.type.label}"
                binding.btnMissionLaunch.visibility = View.VISIBLE
                binding.btnMissionPauseResume.visibility = View.GONE
                binding.btnMissionAuxAction.visibility = View.GONE
                binding.btnMissionSimTakeover.visibility = View.GONE
                binding.btnMissionAlarm.visibility = View.GONE
                binding.btnMissionEnd.visibility = View.VISIBLE
                binding.btnMissionEnd.text = "取消"

                binding.btnMissionLaunch.setOnClickListener {
                    if (state.order.type == OrderType.FIREFIGHTING) {
                        openOrderDetail(state.order)
                        binding.businessDrawerPanel.visibility = View.VISIBLE
                    } else {
                        openPilotSelectDialog(state.order.id, state.selectedRouteId, isNewSortie = false)
                    }
                }
                binding.btnMissionEnd.setOnClickListener { viewModel.clearSelection() }
            }
            is SortieSessionState.PreparingSortie -> {
                binding.missionControlBar.visibility = View.VISIBLE
                binding.progressMissionPrepare.visibility = View.VISIBLE
                binding.progressMissionPrepare.progress = state.progressPercent.toInt().coerceIn(0, 100)
                binding.tvMissionOrderCode.text = state.order.code
                binding.tvMissionTwoLayerState.text = "准备架次 · ${state.step.label}"
                binding.btnMissionLaunch.visibility = View.GONE
                binding.btnMissionPauseResume.visibility = View.GONE
                binding.btnMissionAuxAction.visibility = View.GONE
                binding.btnMissionSimTakeover.visibility = View.GONE
                binding.btnMissionAlarm.visibility = View.GONE
                binding.btnMissionEnd.visibility = View.GONE
            }
            is SortieSessionState.Active -> {
                binding.missionControlBar.visibility = View.VISIBLE
                binding.progressMissionPrepare.visibility = View.GONE
                binding.tvMissionOrderCode.text = state.order.code
                binding.btnMissionLaunch.visibility = View.GONE
                binding.btnMissionAlarm.visibility = View.VISIBLE
                binding.btnMissionEnd.visibility = View.VISIBLE
                binding.btnMissionEnd.text = "结束工单"

                val waylineLabel = when (val wl = state.waylineState) {
                    is WaylineSubState.NotApplicable -> "无航线侦查模式"
                    is WaylineSubState.Uploading -> "上传KMZ ${wl.progress.toInt()}%"
                    is WaylineSubState.Starting -> "启动航线中"
                    is WaylineSubState.Executing -> "执行中 · 航点 ${(wl.currentWaypointIndex ?: 0) + 1}"
                    is WaylineSubState.Pausing -> "正在暂停"
                    is WaylineSubState.Paused -> if (state.manualTakeover) "飞手拨杆接管已暂停" else "航线已暂停"
                    is WaylineSubState.Resuming -> "正在继续"
                    is WaylineSubState.Stopping -> "正在停止"
                    is WaylineSubState.Finished -> "航线完成 (${wl.reason.label})"
                }
                binding.tvMissionTwoLayerState.text = "${state.order.type.label} · $waylineLabel"

                if (state.sortieMode == SortieMode.WAYLINE) {
                    binding.btnMissionPauseResume.visibility = View.VISIBLE
                    binding.btnMissionSimTakeover.visibility =
                        if (DjiRuntimeEnvironment.mode == RuntimeMode.SIMULATION) View.VISIBLE else View.GONE

                    when (state.waylineState) {
                        is WaylineSubState.Paused -> {
                            binding.btnMissionPauseResume.text = "继续航线"
                            binding.btnMissionPauseResume.setOnClickListener { viewModel.resumeWayline() }
                        }
                        is WaylineSubState.Finished -> {
                            binding.btnMissionPauseResume.visibility = View.GONE
                        }
                        else -> {
                            binding.btnMissionPauseResume.text = "暂停航线"
                            binding.btnMissionPauseResume.setOnClickListener { viewModel.pauseWayline() }
                        }
                    }
                } else {
                    binding.btnMissionPauseResume.visibility = View.GONE
                    binding.btnMissionSimTakeover.visibility = View.GONE
                }

                binding.btnMissionAuxAction.visibility = View.VISIBLE
                if (state.order.type == OrderType.RECON) {
                    binding.btnMissionAuxAction.text = "目标点/打点"
                    binding.btnMissionAuxAction.setOnClickListener {
                        openTargetCalculationDialog(state.order.id)
                    }
                } else {
                    binding.btnMissionAuxAction.text = "新架次"
                    binding.btnMissionAuxAction.setOnClickListener {
                        if (state.order.type == OrderType.FIREFIGHTING) {
                            binding.businessDrawerPanel.visibility = View.VISIBLE
                            supportFragmentManager.beginTransaction()
                                .replace(
                                    R.id.businessDrawerFragmentContainer,
                                    FirefightingPlanFragment.newInstance(state.order.id, isNewSortie = true)
                                )
                                .addToBackStack("fire_new_sortie")
                                .commit()
                        } else {
                            openPilotSelectDialog(
                                state.order.id,
                                state.order.routeList.firstOrNull()?.id,
                                isNewSortie = true
                            )
                        }
                    }
                }

                binding.btnMissionAlarm.setOnClickListener { openManualAlarmDialog(state.order.id) }
                binding.btnMissionEnd.setOnClickListener { openEndOrderDialog(state.order.id) }
            }
            is SortieSessionState.Ending -> {
                binding.missionControlBar.visibility = View.VISIBLE
                binding.tvMissionOrderCode.text = state.order.code
                binding.tvMissionTwoLayerState.text = "正在停航结单清理..."
            }
            is SortieSessionState.Failed -> {
                binding.missionControlBar.visibility = View.VISIBLE
                binding.progressMissionPrepare.visibility = View.GONE
                binding.tvMissionOrderCode.text = state.recoverableOrder?.code ?: "任务异常"
                binding.tvMissionTwoLayerState.text = "失败(${state.stage.label}): ${state.error.message}"
                binding.btnMissionLaunch.visibility = View.GONE
                binding.btnMissionPauseResume.visibility = View.GONE
                binding.btnMissionAuxAction.visibility = View.GONE
                binding.btnMissionSimTakeover.visibility = View.GONE
                binding.btnMissionAlarm.visibility = View.GONE
                binding.btnMissionEnd.visibility = View.VISIBLE
                binding.btnMissionEnd.text = "关闭提示"
                binding.btnMissionEnd.setOnClickListener { viewModel.clearSelection() }
            }
        }
    }

    private fun renderLiveBadge(live: LiveState, session: SortieSessionState) {
        if (live.isStreaming) {
            binding.tvLiveBadge.visibility = View.VISIBLE
            val kbps = live.vbps / 1000
            binding.tvLiveBadge.text = if (kbps > 0) {
                "● LIVE ${live.fps}fps ${kbps}kbps"
            } else {
                "● LIVE 推流中"
            }
            return
        }
        val hasSecret = (session as? SortieSessionState.Active)?.order?.cameraWeRtcSecret() != null
        if (hasSecret) {
            binding.tvLiveBadge.visibility = View.VISIBLE
            binding.tvLiveBadge.text = if (live.lastError != null) "○ 推流异常·重连" else "○ 重连推流"
        } else {
            binding.tvLiveBadge.visibility = View.GONE
        }
    }

    private fun showCockpitBanner(msg: String) {
        binding.tvCockpitToastBanner.visibility = View.VISIBLE
        binding.tvCockpitToastBanner.text = msg
        toastHideJob?.cancel()
        toastHideJob = lifecycleScope.launch {
            delay(4_500L)
            binding.tvCockpitToastBanner.visibility = View.GONE
        }
    }

    private fun showRemoteTakeoffConfirmDialog(prompt: PendingRemoteTakeoffPrompt) {
        val dialog = AlertDialog.Builder(this)
            .setTitle("EMQX 远程起飞确认")
            .setMessage("收到远程起飞指令 (${prompt.reqId})，工单 ${prompt.orderId}。请在 10 秒内确认，超时将自动拒绝（Fail-Closed）")
            .setCancelable(false)
            .setPositiveButton("允许起飞") { _, _ -> prompt.deferred.complete(true) }
            .setNegativeButton("飞手拒绝") { _, _ -> prompt.deferred.complete(false) }
            .setOnCancelListener { prompt.deferred.complete(false) }
            .create()
        val countdownJob = lifecycleScope.launch {
            for (sec in 10 downTo 1) {
                if (!prompt.deferred.isActive) return@launch
                dialog.setMessage(
                    "收到远程起飞指令 (${prompt.reqId})，工单 ${prompt.orderId}。\n" +
                        "倒计时 ${sec}s（超时将安全拒绝 Fail-Closed）"
                )
                delay(1_000L)
            }
            if (prompt.deferred.complete(false) && dialog.isShowing) {
                dialog.dismiss()
            }
        }
        dialog.setOnDismissListener {
            countdownJob.cancel()
            if (prompt.deferred.isActive) {
                prompt.deferred.complete(false)
            }
        }
        dialog.show()
    }

    override fun openOrderDetail(order: TaskOrder) {
        val frag: Fragment = if (order.type == OrderType.FIREFIGHTING) {
            FirefightingPlanFragment.newInstance(order.id, isNewSortie = false)
        } else {
            OrderDetailFragment.newInstance(order.id)
        }
        supportFragmentManager.beginTransaction()
            .replace(R.id.businessDrawerFragmentContainer, frag)
            .addToBackStack("order_detail")
            .commit()
    }

    override fun openRouteEditorForOrder(orderId: String, routeId: String?) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.businessDrawerFragmentContainer, RouteEditorFragment.newInstance(orderId, routeId))
            .addToBackStack("route_editor")
            .commit()
    }

    override fun popDrawerToOrderList() {
        supportFragmentManager.popBackStack()
    }

    override fun openPilotSelectDialog(orderId: String, routeId: String?, isNewSortie: Boolean) {
        PilotSelectDialogFragment.newInstance(orderId, routeId, isNewSortie)
            .show(supportFragmentManager, "pilot_select")
    }

    override fun openPilotPickerForResult(orderId: String) {
        PilotSelectDialogFragment.newInstance(
            orderId = orderId,
            routeId = null,
            isNewSortie = true,
            pickResultOnly = true
        ).show(supportFragmentManager, "pilot_picker")
    }

    override fun openCesiumPeakDialog(fireLat: Double, fireLng: Double) {
        CesiumPeakDialogFragment.newInstance(fireLat, fireLng)
            .show(supportFragmentManager, "cesium_peak")
    }

    override fun openTargetCalculationDialog(orderId: String) {
        TargetCalculationDialogFragment.newInstance(orderId)
            .show(supportFragmentManager, "target_calc")
    }

    override fun openManualAlarmDialog(orderId: String) {
        ManualAlarmDialogFragment.newInstance(orderId)
            .show(supportFragmentManager, "manual_alarm")
    }

    override fun openEndOrderDialog(orderId: String) {
        EndOrderDialogFragment.newInstance(orderId)
            .show(supportFragmentManager, "end_order")
    }

    override fun onResume() {
        super.onResume()
        hardwareController?.onResume()
    }

    override fun onPause() {
        super.onPause()
        hardwareController?.onPause()
    }

    override fun onDestroy() {
        hardwareController?.onDestroy()
        Timber.d("FlightActivity destroyed cleanly")
        super.onDestroy()
    }
}
