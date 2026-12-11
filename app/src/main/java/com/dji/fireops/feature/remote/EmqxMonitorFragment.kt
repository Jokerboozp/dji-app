package com.dji.fireops.feature.remote

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.dji.fireops.BuildConfig
import com.dji.fireops.R
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.databinding.FragmentEmqxMonitorBinding
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.network.mqtt.EmqxClientManager
import com.dji.fireops.network.mqtt.EmqxConnectionState
import com.dji.fireops.network.mqtt.EmqxTopics
import com.dji.fireops.ui.FlightViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

@AndroidEntryPoint
class EmqxMonitorFragment : Fragment() {

    @Inject lateinit var emqxClientManager: EmqxClientManager
    @Inject lateinit var remoteCommandCoordinator: RemoteCommandCoordinator
    @Inject lateinit var missionOrchestrator: MissionOrchestrator
    @Inject lateinit var preferences: AppPreferencesRepository
    @Inject lateinit var orderRepository: OrderRepository

    private val flightViewModel: FlightViewModel by activityViewModels()
    private var _binding: FragmentEmqxMonitorBinding? = null
    private val binding get() = _binding!!

    private var simDisconnected = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentEmqxMonitorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val showSimSection = BuildConfig.DEBUG || preferences.config.value.demoModeEnabled
        binding.layoutEmqxSimSection.visibility = if (showSimSection) View.VISIBLE else View.GONE

        binding.btnSimRemoteTakeoff.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val (orderId, routeId) = resolveTargetOrderAndRoute()
                val reqId = "cmd-${System.currentTimeMillis() % 100000}"
                val ts = System.currentTimeMillis()
                val routeJson = routeId?.let { """"$it"""" } ?: "null"
                val cmdJson = """{"reqId":"$reqId","cmd":"TAKEOFF","orderId":"$orderId","routeId":$routeJson,"ts":$ts}"""
                emqxClientManager.injectSimulatedCommand(cmdJson)
                flightViewModel.notify("已模拟注入 EMQX TAKEOFF 指令 ($reqId · 工单 $orderId)")
            }
        }

        binding.btnSimExpiredCmd.setOnClickListener {
            viewLifecycleOwner.lifecycleScope.launch {
                val (orderId, _) = resolveTargetOrderAndRoute()
                val reqId = "cmd-exp-${System.currentTimeMillis() % 10000}"
                val expiredTs = System.currentTimeMillis() - 30_000L
                val cmdJson = """{"reqId":"$reqId","cmd":"TAKEOFF","orderId":"$orderId","ts":$expiredTs}"""
                emqxClientManager.injectSimulatedCommand(cmdJson)
                flightViewModel.notify("已注入超期 >15s 指令，观察 cmd/ack 拒绝回执")
            }
        }

        binding.btnSimRemotePause.setOnClickListener {
            val reqId = "cmd-p-${System.currentTimeMillis() % 10000}"
            val cmdJson = """{"reqId":"$reqId","cmd":"PAUSE","ts":${System.currentTimeMillis()}}"""
            emqxClientManager.injectSimulatedCommand(cmdJson)
        }

        binding.btnSimRemoteResume.setOnClickListener {
            val reqId = "cmd-r-${System.currentTimeMillis() % 10000}"
            val cmdJson = """{"reqId":"$reqId","cmd":"RESUME","ts":${System.currentTimeMillis()}}"""
            emqxClientManager.injectSimulatedCommand(cmdJson)
        }

        binding.btnSimPtzDown.setOnClickListener {
            emqxClientManager.injectSimulatedPtz("""{"act":"GIMBAL","dir":"DOWN","speed":10.0}""")
        }

        binding.btnSimPtzRecenter.setOnClickListener {
            emqxClientManager.injectSimulatedPtz("""{"act":"GIMBAL","dir":"RECENTER"}""")
        }

        binding.btnSimLwtDisconnect.setOnClickListener {
            if (!simDisconnected) {
                simDisconnected = true
                emqxClientManager.disconnectAndTriggerWillPreview()
                flightViewModel.notify("已触发断线 LWT 遗嘱 (online=false)")
            } else {
                simDisconnected = false
                emqxClientManager.connectOrUpdate(
                    missionOrchestrator.rcSerialNumber.value,
                    preferences.config.value
                )
                missionOrchestrator.publishEmqxStatusSnapshot(force = true)
                flightViewModel.notify("EMQX 已重连并重新发布 online=true Retained 快照")
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    emqxClientManager.connectionState.collect { st ->
                        val b = _binding ?: return@collect
                        b.tvEmqxConnHeader.text = "EMQX 状态：${st.label}"
                        val color = when (st) {
                            EmqxConnectionState.CONNECTED,
                            EmqxConnectionState.SANDBOX_LOOPBACK -> R.color.status_ok
                            EmqxConnectionState.CONNECTING -> R.color.accent_amber
                            else -> R.color.status_danger
                        }
                        b.tvEmqxConnHeader.setTextColor(ContextCompat.getColor(requireContext(), color))
                    }
                }
                launch {
                    emqxClientManager.activeClientId.collect { cid ->
                        val sn = missionOrchestrator.rcSerialNumber.value
                        _binding?.tvEmqxMeta?.text =
                            "ClientId: $cid | KeepAlive: 20s | CleanStart: true\n" +
                            "PUB: ${EmqxTopics.status(sn)} (QoS1,Retain)\n" +
                            "PUB: ${EmqxTopics.telemetry(sn)} (QoS0,500ms) | ${EmqxTopics.cmdAck(sn)}\n" +
                            "SUB: ${EmqxTopics.cmd(sn)} (QoS1) | ${EmqxTopics.ptz(sn)} (QoS0)"
                    }
                }
                launch {
                    emqxClientManager.lastTelemetryJson.collect { raw ->
                        if (raw.isNotBlank()) {
                            val bytes = emqxClientManager.lastTelemetryBytes.value
                            val count = emqxClientManager.telemetryPublishedCount.value
                            _binding?.tvEmqxTelemetryHeader?.text =
                                "500ms 紧凑遥测 (QoS 0 · ${bytes}B · 累计 $count 帧)"
                            _binding?.tvEmqxTelemetryJson?.text = raw
                        }
                    }
                }
                launch {
                    emqxClientManager.lastStatusJson.collect { raw ->
                        if (raw.isNotBlank()) {
                            _binding?.tvEmqxStatusJson?.text = raw
                        }
                    }
                }
                launch {
                    remoteCommandCoordinator.cmdHistory.collect { list ->
                        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
                        val text = if (list.isEmpty()) {
                            "暂无下行指令记录（可点击上方按钮模拟 EMQX 远程指令）"
                        } else {
                            list.take(8).joinToString("\n") { entry ->
                                "${fmt.format(Date(entry.timestampMs))} [${entry.cmd}/${entry.phase}] ${entry.code}: ${entry.msg}"
                            }
                        }
                        _binding?.tvEmqxAckLog?.text = text
                    }
                }
            }
        }
    }

    private suspend fun resolveTargetOrderAndRoute(): Pair<String, String?> {
        val fromSession: Pair<TaskOrder, String?>? = when (val st = missionOrchestrator.sessionState.value) {
            is SortieSessionState.Active -> st.order to st.order.routeList.firstOrNull()?.id
            is SortieSessionState.OrderSelected -> st.order to (st.selectedRouteId ?: st.order.routeList.firstOrNull()?.id)
            is SortieSessionState.PreparingSortie -> st.order to st.order.routeList.firstOrNull()?.id
            is SortieSessionState.Failed -> st.recoverableOrder?.let { it to it.routeList.firstOrNull()?.id }
            else -> null
        }
        if (fromSession != null) {
            return fromSession.first.id to fromSession.second
        }
        val list = (orderRepository.getTaskOrderList(missionOrchestrator.rcSerialNumber.value) as? AppResult.Success)?.data
        val preferred = list?.firstOrNull { it.routeList.isNotEmpty() } ?: list?.firstOrNull()
        return if (preferred != null) {
            preferred.id to preferred.routeList.firstOrNull()?.id
        } else {
            "1829301" to "R-1001"
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
