package com.dji.fireops.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.dji.fireops.application.DjiRuntimeEnvironment
import com.dji.fireops.application.RuntimeMode
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.PendingOrderSyncStore
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.dji.CameraStreamGateway
import com.dji.fireops.dji.CameraStreamSource
import com.dji.fireops.dji.DjiSdkGateway
import com.dji.fireops.dji.LiveState
import com.dji.fireops.dji.LiveStreamGateway
import com.dji.fireops.dji.SdkInitPhase
import com.dji.fireops.dji.SdkState
import com.dji.fireops.dji.sim.SimulationFlightEngine
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.feature.remote.PendingRemoteTakeoffPrompt
import com.dji.fireops.feature.remote.RemoteCommandCoordinator
import com.dji.fireops.network.mqtt.EmqxClientManager
import com.dji.fireops.network.mqtt.EmqxConnectionState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class FlightViewModel @Inject constructor(
    private val sdkGateway: DjiSdkGateway,
    private val aircraftGateway: AircraftGateway,
    private val cameraStreamGateway: CameraStreamGateway,
    private val liveStreamGateway: LiveStreamGateway,
    private val missionOrchestrator: MissionOrchestrator,
    private val remoteCommandCoordinator: RemoteCommandCoordinator,
    private val emqxClientManager: EmqxClientManager,
    private val preferences: AppPreferencesRepository,
    private val pendingSyncStore: PendingOrderSyncStore,
    private val simulationEngine: SimulationFlightEngine
) : ViewModel() {

    val sdkState: StateFlow<SdkState> = sdkGateway.sdkState
    val telemetry: StateFlow<AircraftTelemetrySnapshot> = aircraftGateway.telemetrySnapshot
    val primaryCamera: StateFlow<CameraStreamSource> = cameraStreamGateway.primarySource
    val secondaryCamera: StateFlow<CameraStreamSource?> = cameraStreamGateway.secondarySource
    val liveState: StateFlow<LiveState> = liveStreamGateway.liveState
    val sessionState: StateFlow<SortieSessionState> = missionOrchestrator.sessionState
    val rcSerialNumber: StateFlow<String> = missionOrchestrator.rcSerialNumber
    val emqxState: StateFlow<EmqxConnectionState> = emqxClientManager.connectionState
    val config: StateFlow<AppConfig> = preferences.config
    val activeWaypoints: StateFlow<List<Wgs84Point>> = simulationEngine.activeWaypoints
    val flightTrail: StateFlow<List<Wgs84Point>> = simulationEngine.flightTrail
    val takeoffConfirmPrompts: SharedFlow<PendingRemoteTakeoffPrompt> = remoteCommandCoordinator.takeoffConfirmPrompts

    val pendingSyncCount: StateFlow<Int> = pendingSyncStore.pendingItems
        .map { it.size }
        .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    fun initSdkIfNeeded(context: Context) {
        if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) {
            sdkGateway.initializeAndRegister(context)
        }
    }

    fun swapCameras() {
        cameraStreamGateway.swapPrimaryAndSecondary()
    }

    fun cycleLens() {
        cameraStreamGateway.cyclePrimaryLens()
    }

    fun recenterGimbal() {
        viewModelScope.launch {
            aircraftGateway.gimbalRecenter()
            notify("云台已回中")
        }
    }

    fun nudgeGimbal(pitchDelta: Double, yawDelta: Double) {
        viewModelScope.launch {
            aircraftGateway.gimbalRotateBySpeed(pitchDelta, yawDelta)
        }
    }

    fun pauseWayline() {
        viewModelScope.launch {
            when (val res = missionOrchestrator.pauseWayline()) {
                is AppResult.Success -> notify("已暂停机载航线")
                is AppResult.Failure -> notify(res.error.message)
            }
        }
    }

    fun resumeWayline() {
        viewModelScope.launch {
            when (val res = missionOrchestrator.resumeWayline()) {
                is AppResult.Success -> notify("已恢复航线执行")
                is AppResult.Failure -> notify(res.error.message)
            }
        }
    }

    fun stopWayline() {
        viewModelScope.launch {
            when (val res = missionOrchestrator.stopWayline()) {
                is AppResult.Success -> notify("已停止机载航线")
                is AppResult.Failure -> notify(res.error.message)
            }
        }
    }

    fun triggerSimulatedTakeover() {
        if (DjiRuntimeEnvironment.mode == RuntimeMode.SIMULATION) {
            simulationEngine.triggerPhysicalTakeover()
            notify("已模拟飞手拨杆接管：航线中断并同步 EMQX")
        }
    }

    fun selectOrder(order: TaskOrder): AppResult<Unit> {
        val res = missionOrchestrator.selectOrder(order)
        if (res is AppResult.Failure) {
            notify(res.error.message)
        }
        return res
    }

    fun clearSelection() {
        missionOrchestrator.clearSelection()
    }

    fun retryPendingSync(silent: Boolean = false) {
        viewModelScope.launch {
            val count = missionOrchestrator.retryPendingEndOrders()
            if (count > 0) {
                notify("已成功补传 $count 条待同步结单记录")
            } else if (!silent) {
                notify("暂无需要补传或当前网络仍不可用")
            }
        }
    }

    fun retrySdkRegister() {
        viewModelScope.launch {
            notify("正在重新注册 DJI MSDK...")
            when (val res = sdkGateway.retryRegister()) {
                is AppResult.Success -> notify("DJI MSDK 注册成功")
                is AppResult.Failure -> notify("DJI MSDK 注册失败：${res.error.message}")
            }
        }
    }

    fun reconnectLiveStream() {
        viewModelScope.launch {
            notify("正在重连 RTMP 图传推流...")
            when (val res = missionOrchestrator.reconnectLiveStream()) {
                is AppResult.Success -> notify("RTMP 图传推流已启动")
                is AppResult.Failure -> notify("图传重连失败：${res.error.message}")
            }
        }
    }

    fun notify(msg: String) {
        _uiMessages.tryEmit(msg)
    }

    fun launchNormalOrReconSortie(
        order: TaskOrder,
        pilot: PilotInfo,
        routeId: String?,
        isNewSortie: Boolean
    ) {
        notify("正在启动架次：${order.code} (飞手: ${pilot.name})")
        viewModelScope.launch {
            val res = missionOrchestrator.startNormalOrReconSortie(order, pilot, routeId, isNewSortie)
            if (res is AppResult.Failure) {
                notify("启动失败：${res.error.message}")
            }
        }
    }

    fun endOrder(request: EndOrderRequest, simulateOfflineFailure: Boolean) {
        viewModelScope.launch {
            when (val res = missionOrchestrator.endOrder(request, simulateOfflineFailure)) {
                is AppResult.Success -> notify("工单已停航结单并同步 EMQX IDLE")
                is AppResult.Failure -> notify("飞机已停航；结单上报失败已写入待同步队列 (${res.error.message})")
            }
        }
    }
}
