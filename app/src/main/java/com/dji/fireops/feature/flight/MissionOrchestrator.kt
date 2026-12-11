package com.dji.fireops.feature.flight

import com.dji.fireops.application.DjiRuntimeEnvironment
import com.dji.fireops.application.RuntimeMode
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.dji.CameraStreamGateway
import com.dji.fireops.dji.DjiSdkGateway
import com.dji.fireops.dji.LiveConfig
import com.dji.fireops.dji.LiveStreamGateway
import com.dji.fireops.dji.SdkInitPhase
import com.dji.fireops.dji.WaypointExecuteState
import com.dji.fireops.dji.WaypointGateway
import com.dji.fireops.dji.sim.SimulationFlightEngine
import com.dji.fireops.domain.model.ActiveSessionSnapshot
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.PendingOrderSyncItem
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.WaylineSpec
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.port.EmqxPort
import com.dji.fireops.domain.port.KmzGeneratorPort
import com.dji.fireops.domain.port.NetworkConnectivityPort
import com.dji.fireops.domain.port.OrderGatewayPort
import com.dji.fireops.domain.port.PendingSyncPort
import com.dji.fireops.domain.port.PreferencesPort
import com.dji.fireops.domain.port.StoragePort
import com.dji.fireops.domain.validator.AltitudeCheckResult
import com.dji.fireops.domain.validator.AltitudeSafetyValidator
import com.dji.fireops.domain.validator.OrderPreFlightValidator
import com.dji.fireops.feature.media.MediaGatewayPort
import com.dji.fireops.feature.route.GeoJsonRouteParser
import com.dji.fireops.feature.telemetry.TelemetryPublisher
import com.dji.fireops.network.mqtt.CmdAckCode
import com.dji.fireops.network.mqtt.DeviceStateEnum
import com.dji.fireops.network.mqtt.DeviceStatusPayload
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

data class LiveRuntimeSnapshot(
    val phase: String = "IDLE",
    val reconnectAttempts: Int = 0,
    val lastError: String? = null
)

internal fun liveReconnectDelayMs(attempt: Int): Long =
    (1_000L * (1L shl attempt.coerceIn(0, 5))).coerceAtMost(30_000L)

/**
 * Dual-source mission state machine orchestrating local UI actions, EMQX remote commands,
 * passive Flight Controller state updates, RTMP live stream, process-death session recovery,
 * network recovery compensation, and 500ms EMQX telemetry.
 */
@Singleton
class MissionOrchestrator @Inject constructor(
    private val djiSdkGateway: DjiSdkGateway,
    private val aircraftGateway: AircraftGateway,
    private val waypointGateway: WaypointGateway,
    private val liveStreamGateway: LiveStreamGateway,
    private val cameraStreamGateway: CameraStreamGateway,
    private val orderRepository: OrderGatewayPort,
    private val preferences: PreferencesPort,
    private val pendingSyncStore: PendingSyncPort,
    private val networkConnectivity: NetworkConnectivityPort,
    private val storageManager: StoragePort,
    private val preFlightValidator: OrderPreFlightValidator,
    private val altitudeSafetyValidator: AltitudeSafetyValidator,
    private val geoJsonParser: GeoJsonRouteParser,
    private val kmzGenerator: KmzGeneratorPort,
    private val telemetryPublisher: TelemetryPublisher,
    private val emqxClientManager: EmqxPort,
    private val simulationFlightEngine: SimulationFlightEngine,
    private val mediaGatewayClient: MediaGatewayPort
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val commandMutex = Mutex()

    private val _sessionState = MutableStateFlow<SortieSessionState>(SortieSessionState.Idle)
    val sessionState: StateFlow<SortieSessionState> = _sessionState.asStateFlow()

    private val _rcSerialNumber = MutableStateFlow("RC-PENDING")
    val rcSerialNumber: StateFlow<String> = _rcSerialNumber.asStateFlow()

    private val _liveRuntime = MutableStateFlow(LiveRuntimeSnapshot())
    val liveRuntime: StateFlow<LiveRuntimeSnapshot> = _liveRuntime.asStateFlow()
    private var liveReconnectJob: Job? = null
    @Volatile private var liveStopRequested = false

    private var activeMissionFileName: String? = null
    private var lastDeviceStateForEmqx: String? = null
    private var lastConnectedForEmqx: Boolean? = null
    private var lastFlyingForEmqx: Boolean? = null
    private var lastMotorsForEmqx: Boolean? = null
    private var lastLiveForEmqx: Boolean? = null
    private var lastPrimaryCameraIdx = cameraStreamGateway.primarySource.value.index
    private var lastUserPauseRequestedMs: Long = 0L
    private var recoveryAttempted = false

    init {
        observePassiveAircraftAndWaylineFlows()
        observeLiveReconnect()
        initializeRcAndEmqx()
        observeNetworkRecovery()
        attemptSessionRecovery()
    }

    fun initializeRcAndEmqx() {
        scope.launch {
            refreshRcSerialNumber()
            preferences.config.collect { cfg ->
                val effectiveSn = if (cfg.demoModeEnabled && DjiRuntimeEnvironment.mode == RuntimeMode.SIMULATION) {
                    cfg.mockRcSn
                } else {
                    _rcSerialNumber.value
                }
                _rcSerialNumber.value = effectiveSn
                emqxClientManager.connectOrUpdate(effectiveSn, cfg)
                publishEmqxStatusSnapshot(force = true)
            }
        }
        scope.launch {
            djiSdkGateway.sdkState.collect { st ->
                if (st.phase == SdkInitPhase.REGISTERED) {
                    refreshRcSerialNumber()
                }
            }
        }
        scope.launch {
            djiSdkGateway.productState.collect { st ->
                if (st.connected) {
                    refreshRcSerialNumber()
                }
            }
        }
    }

    private suspend fun refreshRcSerialNumber() {
        val snResult = aircraftGateway.remoteControllerSerialNumber()
        val resolved = when (snResult) {
            is AppResult.Success -> snResult.data
            is AppResult.Failure -> preferences.cachedRcSn.value
                ?: preferences.config.value.mockRcSn
        }
        if (resolved.isNotBlank() && resolved != _rcSerialNumber.value) {
            _rcSerialNumber.value = resolved
            emqxClientManager.connectOrUpdate(resolved, preferences.config.value)
            publishEmqxStatusSnapshot(force = true)
        }
    }

    private fun observeNetworkRecovery() {
        scope.launch {
            networkConnectivity.networkRecovered.collect {
                if (pendingSyncStore.pendingItems.value.isNotEmpty()) {
                    val synced = retryPendingEndOrders()
                    if (synced > 0) {
                        Timber.i("Auto-synced %d pending end-order item(s) on network recovery", synced)
                    }
                }
                if (djiSdkGateway.sdkState.value.phase == SdkInitPhase.ERROR) {
                    djiSdkGateway.retryRegister()
                }
            }
        }
    }

    private fun attemptSessionRecovery() {
        scope.launch {
            val saved = preferences.getActiveSession() ?: return@launch
            if (recoveryAttempted) return@launch
            recoveryAttempted = true
            val fcState = waypointGateway.missionExecuteState.value
            val isFcActive = fcState == WaypointExecuteState.EXECUTING ||
                fcState == WaypointExecuteState.INTERRUPTED ||
                fcState == WaypointExecuteState.FINISHED ||
                fcState == WaypointExecuteState.RETURN_TO_START_POINT
            val shouldRecover = isFcActive || aircraftGateway.telemetrySnapshot.value.isFlying
            if (!shouldRecover) {
                preferences.saveActiveSession(null)
                return@launch
            }
            val ordersRes = orderRepository.getTaskOrderList(_rcSerialNumber.value)
            val order = (ordersRes as? AppResult.Success)?.data?.firstOrNull { it.id == saved.orderId }
                ?: return@launch
            if (_sessionState.value !is SortieSessionState.Idle) return@launch

            activeMissionFileName = saved.activeMissionFileName
            val mode = runCatching { SortieMode.valueOf(saved.sortieModeName) }.getOrDefault(SortieMode.WAYLINE)
            val subState = when {
                mode == SortieMode.MANUAL_RECON -> WaylineSubState.NotApplicable
                fcState == WaypointExecuteState.INTERRUPTED -> WaylineSubState.Paused
                fcState == WaypointExecuteState.FINISHED -> WaylineSubState.Finished(FinishReason.COMPLETED)
                else -> WaylineSubState.Executing(waypointGateway.executingWaylineInfo.value.currentWaypointIndex)
            }
            Timber.i("Recovered active sortie session after restart: order=%s mode=%s", order.code, mode)
            updateSessionState(SortieSessionState.Active(order = order, sortieMode = mode, waylineState = subState))
        }
    }

    private fun observePassiveAircraftAndWaylineFlows() {
        scope.launch {
            waypointGateway.missionExecuteState.collect { fcState ->
                handlePassiveWaylineState(fcState)
            }
        }
        scope.launch {
            waypointGateway.executingWaylineInfo.collect { info ->
                val cur = _sessionState.value
                if (cur is SortieSessionState.Active && cur.sortieMode == SortieMode.WAYLINE) {
                    val wl = cur.waylineState
                    if (wl is WaylineSubState.Executing && wl.currentWaypointIndex != info.currentWaypointIndex) {
                        updateSessionState(
                            cur.copy(waylineState = WaylineSubState.Executing(info.currentWaypointIndex))
                        )
                    }
                }
            }
        }
        scope.launch {
            aircraftGateway.telemetrySnapshot.collect { snap ->
                val changed = lastConnectedForEmqx != snap.connected ||
                    lastFlyingForEmqx != snap.isFlying ||
                    lastMotorsForEmqx != snap.motorsOn
                if (changed) {
                    publishEmqxStatusSnapshot(force = true)
                }
            }
        }
        scope.launch {
            liveStreamGateway.liveState.collect { live ->
                if (lastLiveForEmqx != live.isStreaming) {
                    publishEmqxStatusSnapshot(force = true)
                }
            }
        }
        scope.launch {
            cameraStreamGateway.primarySource.collect { src ->
                if (src.index != lastPrimaryCameraIdx) {
                    lastPrimaryCameraIdx = src.index
                    rebindLiveCameraSourceIfStreaming(src.index)
                }
            }
        }
    }

    suspend fun reconnectLiveStream(): AppResult<Unit> {
        val cur = _sessionState.value
        if (cur !is SortieSessionState.Active) {
            return AppResult.Failure(AppError.Validation("NO_ACTIVE_SORTIE", "当前无执行中架次，无法重连图传"))
        }
        liveStopRequested = false
        liveReconnectJob?.cancel()
        _liveRuntime.value = LiveRuntimeSnapshot(phase = "STARTING")
        return startLiveForActiveOrder(cur.order, cameraStreamGateway.primarySource.value.index)
    }

    suspend fun stopLiveStream(): AppResult<Unit> {
        liveStopRequested = true
        liveReconnectJob?.cancel()
        _liveRuntime.value = LiveRuntimeSnapshot(phase = "STOPPED")
        val result = liveStreamGateway.stopLive()
        if (preferences.currentConfigSnapshot().managedMediaEnabled) {
            scope.launch {
                runCatching { mediaGatewayClient.setRecording(_rcSerialNumber.value, start = false) }
            }
        }
        return result
    }

    private fun observeLiveReconnect() {
        scope.launch {
            var wasStreaming = false
            liveStreamGateway.liveState.collect { live ->
                if (live.isStreaming) {
                    wasStreaming = true
                    liveStopRequested = false
                    _liveRuntime.value = LiveRuntimeSnapshot(phase = "STREAMING")
                } else {
                    val error = live.lastError
                    if (!liveStopRequested && (wasStreaming || error != null)) {
                        wasStreaming = false
                        _liveRuntime.value = _liveRuntime.value.copy(
                            phase = "RECONNECTING",
                            lastError = error ?: "RTMP 推流中断"
                        )
                        scheduleLiveReconnect()
                    } else if (!liveStopRequested) {
                        _liveRuntime.value = _liveRuntime.value.copy(lastError = error)
                    }
                }
            }
        }
    }

    private fun scheduleLiveReconnect() {
        if (liveReconnectJob?.isActive == true || liveStopRequested) return
        liveReconnectJob = scope.launch {
            val cfg = preferences.currentConfigSnapshot()
            if (!cfg.liveAutoReconnect || _sessionState.value !is SortieSessionState.Active) {
                _liveRuntime.value = _liveRuntime.value.copy(phase = "FAILED")
                return@launch
            }
            for (attempt in 1..cfg.liveMaxReconnectAttempts) {
                if (liveStopRequested) return@launch
                _liveRuntime.value = LiveRuntimeSnapshot(
                    phase = "RECONNECTING",
                    reconnectAttempts = attempt,
                    lastError = _liveRuntime.value.lastError
                )
                delay(liveReconnectDelayMs(attempt - 1))
                val active = _sessionState.value as? SortieSessionState.Active ?: return@launch
                when (val result = startLiveForActiveOrder(active.order, cameraStreamGateway.primarySource.value.index)) {
                    is AppResult.Success -> return@launch
                    is AppResult.Failure -> {
                        _liveRuntime.value = _liveRuntime.value.copy(lastError = result.error.message)
                    }
                }
            }
            _liveRuntime.value = _liveRuntime.value.copy(phase = "FAILED", lastError = "直播自动重连次数已耗尽")
        }
    }

    private suspend fun startLiveForActiveOrder(
        order: TaskOrder,
        cameraIndex: com.dji.fireops.dji.CameraIndexCompat
    ): AppResult<Unit> {
        val secret = order.cameraWeRtcSecret()
        val cfg = preferences.currentConfigSnapshot()
        val provision = if (cfg.managedMediaEnabled && !cfg.demoModeEnabled) {
            runCatching { mediaGatewayClient.provision(_rcSerialNumber.value) }.getOrElse { error ->
                return AppResult.Failure(AppError.Network("获取 LiveKit 推流配置失败: ${error.message}", error))
            }
        } else null
        val rtmpUrl = provision?.rtmpUrl ?: secret?.let { cfg.rtmpHostPrefix.trimEnd('/') + "/" + it }
            ?: return AppResult.Failure(AppError.Validation("NO_RTMP_SECRET", "当前工单未配置图传推流密钥"))
        val result = liveStreamGateway.startLive(
            LiveConfig(
                rtmpUrl = rtmpUrl,
                qualityCode = cfg.liveQualityCode,
                autoBitrate = cfg.liveAutoBitrate,
                manualBitrateBps = cfg.rtmpBitrateBps(),
                cameraIndex = cameraIndex
            )
        )
        if (result is AppResult.Failure) {
            _liveRuntime.value = _liveRuntime.value.copy(phase = "RECONNECTING", lastError = result.error.message)
            scheduleLiveReconnect()
        } else if (provision?.recordingEnabled == true) {
            scope.launch {
                runCatching { mediaGatewayClient.setRecording(_rcSerialNumber.value, start = true) }
                    .onFailure { Timber.w(it, "LiveKit recording start request failed") }
            }
        }
        return result
    }

    private suspend fun rebindLiveCameraSourceIfStreaming(newIndex: com.dji.fireops.dji.CameraIndexCompat) {
        val live = liveStreamGateway.liveState.value
        val cur = _sessionState.value
        if (!live.isStreaming || cur !is SortieSessionState.Active) return
        startLiveForActiveOrder(cur.order, newIndex)
    }

    private fun handlePassiveWaylineState(fcState: WaypointExecuteState) {
        val cur = _sessionState.value
        if (cur !is SortieSessionState.Active) {
            if (fcState == WaypointExecuteState.EXECUTING || fcState == WaypointExecuteState.INTERRUPTED) {
                attemptSessionRecovery()
            }
            return
        }
        if (cur.sortieMode != SortieMode.WAYLINE) return

        when (fcState) {
            WaypointExecuteState.EXECUTING -> {
                val wpIdx = waypointGateway.executingWaylineInfo.value.currentWaypointIndex
                if (cur.waylineState !is WaylineSubState.Executing || cur.manualTakeover) {
                    updateSessionState(
                        cur.copy(
                            waylineState = WaylineSubState.Executing(wpIdx),
                            manualTakeover = false
                        )
                    )
                }
            }
            WaypointExecuteState.INTERRUPTED -> {
                val now = System.currentTimeMillis()
                val withinSoftwarePauseWindow = (now - lastUserPauseRequestedMs) <= 3_000L
                val reason = waypointGateway.executingWaylineInfo.value.interruptReason.orEmpty()
                val flightMode = aircraftGateway.telemetrySnapshot.value.flightModeName.uppercase()
                val explicitTakeoverMode = flightMode in setOf("MANUAL", "ATTI", "GPS_SPORT", "GPS_TRIPOD") ||
                    reason.contains("遥控") ||
                    reason.contains("SWITCH", ignoreCase = true) ||
                    reason.contains("MANUAL", ignoreCase = true)

                val isPhysicalTakeover = explicitTakeoverMode ||
                    (cur.waylineState !is WaylineSubState.Pausing &&
                        cur.waylineState !is WaylineSubState.Paused &&
                        !withinSoftwarePauseWindow)

                if (cur.waylineState !is WaylineSubState.Paused || cur.manualTakeover != isPhysicalTakeover) {
                    Timber.w("Passive FC INTERRUPTED detected (manualTakeover=%s mode=%s reason=%s)", isPhysicalTakeover, flightMode, reason)
                    updateSessionState(
                        cur.copy(
                            waylineState = WaylineSubState.Paused,
                            manualTakeover = isPhysicalTakeover
                        )
                    )
                }
            }
            WaypointExecuteState.FINISHED -> {
                if (cur.waylineState !is WaylineSubState.Finished) {
                    Timber.i("Passive FC FINISHED detected for order=%s", cur.order.code)
                    updateSessionState(
                        cur.copy(
                            waylineState = WaylineSubState.Finished(FinishReason.COMPLETED),
                            manualTakeover = false
                        )
                    )
                }
            }
            WaypointExecuteState.RETURN_TO_START_POINT -> {
                if (cur.waylineState !is WaylineSubState.Finished) {
                    updateSessionState(
                        cur.copy(waylineState = WaylineSubState.Finished(FinishReason.RETURN_TO_HOME))
                    )
                }
            }
            else -> Unit
        }
    }

    fun selectOrder(order: TaskOrder, routeId: String? = order.routeList.firstOrNull()?.id): AppResult<Unit> {
        val cur = _sessionState.value
        if (cur is SortieSessionState.Active ||
            cur is SortieSessionState.PreparingSortie ||
            cur is SortieSessionState.Ending
        ) {
            return AppResult.Failure(AppError.Validation(CmdAckCode.MISSION_BUSY, "当前已有执行中任务，请先结单"))
        }
        val valid = preFlightValidator.validateOrderSelectableAndLaunchable(order)
        if (valid is AppResult.Failure) {
            return valid
        }
        updateSessionState(SortieSessionState.OrderSelected(order, routeId))
        return AppResult.Success(Unit)
    }

    fun updateSelectedRoute(routeId: String) {
        val cur = _sessionState.value
        if (cur is SortieSessionState.OrderSelected) {
            updateSessionState(cur.copy(selectedRouteId = routeId))
        }
    }

    fun clearSelection() {
        val cur = _sessionState.value
        if (cur is SortieSessionState.OrderSelected || cur is SortieSessionState.Ended || cur is SortieSessionState.Failed) {
            updateSessionState(SortieSessionState.Idle)
        }
    }

    suspend fun startNormalOrReconSortie(
        order: TaskOrder,
        pilot: PilotInfo,
        routeId: String?,
        isNewSortie: Boolean = false,
        onUploadProgress: ((Int, String) -> Unit)? = null
    ): AppResult<Unit> = commandMutex.withLock {
        val preCheck = preFlightValidator.validateOrderSelectableAndLaunchable(order)
        if (preCheck is AppResult.Failure) {
            return@withLock failWith(MissionStage.SELECT_ORDER, preCheck.error, order)
        }
        val pilotCheck = preFlightValidator.validateSelectedPilot(pilot)
        if (pilotCheck is AppResult.Failure) {
            return@withLock failWith(MissionStage.SELECT_ORDER, pilotCheck.error, order)
        }

        val config = preferences.currentConfigSnapshot()
        preferences.updateConfig { it.copy(lastSelectedPilotId = pilot.id) }

        val chosenRouteId = routeId?.takeIf { it.isNotBlank() } ?: order.routeList.firstOrNull()?.id
        val sortieMode = if (chosenRouteId == null) {
            SortieMode.MANUAL_RECON
        } else {
            SortieMode.WAYLINE
        }

        if (isNewSortie && !activeMissionFileName.isNullOrBlank()) {
            runCatching { waypointGateway.stopMission(activeMissionFileName.orEmpty()) }
        }

        var kmzFile: File? = null
        if (sortieMode == SortieMode.WAYLINE && chosenRouteId != null) {
            updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.GENERATING_KMZ, 10.0))

            val routeDetail = when (val routeDetailRes = orderRepository.getRouteById(chosenRouteId)) {
                is AppResult.Success -> routeDetailRes.data
                is AppResult.Failure -> return@withLock failWith(MissionStage.PREPARE_KMZ, routeDetailRes.error, order)
            }
            val parsedPts = when (val p = geoJsonParser.parseWaypoints(routeDetail.geoJson)) {
                is AppResult.Success -> p.data
                is AppResult.Failure -> return@withLock failWith(MissionStage.PREPARE_KMZ, p.error, order)
            }
            val validPts = when (val v = preFlightValidator.validateRouteForNormalOrder(order, parsedPts)) {
                is AppResult.Success -> v.data
                is AppResult.Failure -> return@withLock failWith(MissionStage.PREPARE_KMZ, v.error, order)
            }

            val spec = WaylineSpec(
                orderId = order.id,
                routeId = chosenRouteId,
                routeName = routeDetail.name,
                waypoints = validPts,
                flightHeight = RelativeHeightMeters(config.globalFlightHeightMeters),
                flightSpeedMps = config.autoFlightSpeedMps,
                securityTakeOffHeight = RelativeHeightMeters(config.securityTakeOffHeightMeters),
                globalTransitionalSpeed = config.globalTransitionalSpeedMps,
                globalRthHeight = RelativeHeightMeters(config.globalRthHeightMeters),
                flyToWaylineMode = config.flyToWaylineMode,
                finishAction = config.finishAction,
                rcLostBehavior = config.rcLostBehavior,
                rcLostAction = config.rcLostAction
            )
            kmzFile = when (val gen = kmzGenerator.generateKmz(spec)) {
                is AppResult.Success -> gen.data
                is AppResult.Failure -> return@withLock failWith(MissionStage.PREPARE_KMZ, gen.error, order)
            }
        }

        updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.UPDATING_PILOT, 25.0))
        when (val res = orderRepository.updatePilotInfo(order.id, pilot.id)) {
            is AppResult.Failure -> return@withLock failWith(MissionStage.API_SYNC, res.error, order)
            is AppResult.Success -> Unit
        }

        var workingOrder = order
        if (!isNewSortie && order.status == OrderStatus.UNEXECUTED) {
            updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.UPDATING_ORDER_STATUS, 40.0))
            when (val res = orderRepository.markOrderExecuting(order.id)) {
                is AppResult.Failure -> return@withLock failWith(MissionStage.API_SYNC, res.error, order)
                is AppResult.Success -> {
                    workingOrder = order.copy(status = OrderStatus.EXECUTING, statusName = OrderStatus.EXECUTING.label)
                }
            }
        }

        updateSessionState(SortieSessionState.PreparingSortie(workingOrder, PrepareStep.CREATING_SORTIE, 55.0))
        when (val res = orderRepository.newFlight(workingOrder.id)) {
            is AppResult.Failure -> return@withLock failWith(MissionStage.API_SYNC, res.error, workingOrder)
            is AppResult.Success -> Unit
        }

        return@withLock executePostSyncFlightStart(workingOrder, sortieMode, kmzFile, onUploadProgress)
    }

    suspend fun startFirefightingSortie(
        order: TaskOrder,
        pilot: PilotInfo,
        firePoint: Wgs84Point,
        peakInfo: PeakInfo,
        flightHeight: RelativeHeightMeters,
        flightSpeedMps: Double,
        isNewSortie: Boolean = false
    ): AppResult<Unit> = commandMutex.withLock {
        val preCheck = preFlightValidator.validateOrderSelectableAndLaunchable(order)
        if (preCheck is AppResult.Failure) {
            return@withLock failWith(MissionStage.SELECT_ORDER, preCheck.error, order)
        }
        val pilotCheck = preFlightValidator.validateSelectedPilot(pilot)
        if (pilotCheck is AppResult.Failure) {
            return@withLock failWith(MissionStage.SELECT_ORDER, pilotCheck.error, order)
        }
        val config = preferences.currentConfigSnapshot()
        preferences.updateConfig { it.copy(lastSelectedPilotId = pilot.id) }

        val snap = aircraftGateway.telemetrySnapshot.value
        val aircraftLoc = snap.location
        if (aircraftLoc == null || !aircraftLoc.isValid()) {
            return@withLock failWith(
                MissionStage.PREPARE_KMZ,
                AppError.Validation(CmdAckCode.NO_GPS, "无人机未定位，无法规划灭火航线"),
                order
            )
        }
        if (aircraftLoc.distanceMetersTo(firePoint) < 1.0) {
            return@withLock failWith(
                MissionStage.PREPARE_KMZ,
                AppError.Validation(CmdAckCode.ROUTE_INVALID, "飞机当前位置与火点过近 (<1m)，无需生成航线"),
                order
            )
        }

        val safety = altitudeSafetyValidator.validate(
            takeoffAltitudeAsl = snap.takeoffAltitudeAsl,
            relativeFlightHeight = flightHeight,
            pathPeakAsl = peakInfo.peakAltitudeAsl,
            safetyMarginMeters = config.fireSafetyMarginMeters
        )
        if (safety is AltitudeCheckResult.CollisionRisk) {
            return@withLock failWith(
                MissionStage.PREPARE_KMZ,
                AppError.Validation("ALTITUDE_COLLISION_RISK", safety.message),
                order
            )
        }

        if (isNewSortie && !activeMissionFileName.isNullOrBlank()) {
            runCatching { waypointGateway.stopMission(activeMissionFileName.orEmpty()) }
        }

        updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.GENERATING_KMZ, 15.0))
        val spec = WaylineSpec(
            orderId = order.id,
            routeId = "fire_${System.currentTimeMillis() % 10000}",
            routeName = "灭火两点直飞航线",
            waypoints = listOf(aircraftLoc, firePoint),
            flightHeight = flightHeight,
            flightSpeedMps = flightSpeedMps,
            securityTakeOffHeight = RelativeHeightMeters(config.securityTakeOffHeightMeters),
            globalTransitionalSpeed = config.globalTransitionalSpeedMps,
            globalRthHeight = RelativeHeightMeters(config.globalRthHeightMeters),
            flyToWaylineMode = config.flyToWaylineMode,
            finishAction = config.finishAction,
            rcLostBehavior = config.rcLostBehavior,
            rcLostAction = config.rcLostAction
        )
        val kmzFile = when (val gen = kmzGenerator.generateKmz(spec)) {
            is AppResult.Success -> gen.data
            is AppResult.Failure -> return@withLock failWith(MissionStage.PREPARE_KMZ, gen.error, order)
        }

        updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.UPDATING_PILOT, 30.0))
        when (val res = orderRepository.updatePilotInfo(order.id, pilot.id)) {
            is AppResult.Failure -> return@withLock failWith(MissionStage.API_SYNC, res.error, order)
            is AppResult.Success -> Unit
        }

        var workingOrder = order
        if (!isNewSortie && order.status == OrderStatus.UNEXECUTED) {
            updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.UPDATING_ORDER_STATUS, 45.0))
            when (val res = orderRepository.markOrderExecuting(order.id)) {
                is AppResult.Failure -> return@withLock failWith(MissionStage.API_SYNC, res.error, order)
                is AppResult.Success -> {
                    workingOrder = order.copy(status = OrderStatus.EXECUTING, statusName = OrderStatus.EXECUTING.label)
                }
            }
        }

        updateSessionState(SortieSessionState.PreparingSortie(workingOrder, PrepareStep.CREATING_SORTIE, 55.0))
        when (
            val res = orderRepository.newFlight(
                orderId = workingOrder.id,
                firePoint = firePoint,
                flightSpeedMps = flightSpeedMps,
                peakInfo = peakInfo
            )
        ) {
            is AppResult.Failure -> return@withLock failWith(MissionStage.API_SYNC, res.error, workingOrder)
            is AppResult.Success -> Unit
        }

        return@withLock executePostSyncFlightStart(workingOrder, SortieMode.WAYLINE, kmzFile, onUploadProgress = null)
    }

    suspend fun startRemoteTakeoff(
        orderId: String,
        routeId: String?,
        onProgress: (Int, String) -> Unit
    ): AppResult<Unit> {
        val current = _sessionState.value
        if (current is SortieSessionState.Active ||
            current is SortieSessionState.PreparingSortie ||
            current is SortieSessionState.Ending
        ) {
            return AppResult.Failure(AppError.Validation(CmdAckCode.MISSION_BUSY, "当前已有执行中任务"))
        }
        val orders = when (val ordersRes = orderRepository.getTaskOrderList(_rcSerialNumber.value)) {
            is AppResult.Success -> ordersRes.data
            is AppResult.Failure -> return AppResult.Failure(ordersRes.error)
        }
        val order = orders.firstOrNull { it.id == orderId }
            ?: return AppResult.Failure(AppError.Validation(CmdAckCode.ORDER_NOT_FOUND, "未找到工单 $orderId"))

        if (order.type == OrderType.FIREFIGHTING) {
            return AppResult.Failure(
                AppError.Validation(CmdAckCode.ROUTE_INVALID, "消防灭火工单必须在遥控器完成火点确认与 Cesium 最高点安全校核")
            )
        }
        val pilot = order.pilotInfoList.firstOrNull { it.id == preferences.config.value.lastSelectedPilotId }
            ?: order.pilotInfoList.firstOrNull()
            ?: return AppResult.Failure(AppError.Validation(CmdAckCode.NO_PILOT, "工单未指派飞手，拒绝远程起飞"))

        val chosenRoute = routeId?.takeIf { it.isNotBlank() } ?: order.routeList.firstOrNull()?.id
            ?: return AppResult.Failure(AppError.Validation(CmdAckCode.ROUTE_INVALID, "该工单缺少可执行 KMZ 航线，拒绝自动起飞"))

        onProgress(20, "正在校验工单并准备航线")
        val launchRes = startNormalOrReconSortie(order, pilot, chosenRoute, isNewSortie = false, onUploadProgress = onProgress)
        if (launchRes is AppResult.Failure) return launchRes

        onProgress(88, "航线已下发，等待无人机离地起飞确认")
        val liftedOff = withTimeoutOrNull(15_000L) {
            aircraftGateway.telemetrySnapshot.first { it.isFlying }
            true
        } ?: false

        return if (liftedOff) {
            AppResult.Success(Unit)
        } else {
            AppResult.Failure(
                AppError.Validation(
                    CmdAckCode.TAKEOFF_TIMEOUT,
                    "已下发起飞指令，但 15s 内未检测到飞控 isFlying=true 离地状态"
                )
            )
        }
    }

    private suspend fun executePostSyncFlightStart(
        order: TaskOrder,
        sortieMode: SortieMode,
        kmzFile: File?,
        onUploadProgress: ((Int, String) -> Unit)?
    ): AppResult<Unit> {
        if (sortieMode == SortieMode.WAYLINE && kmzFile != null) {
            activeMissionFileName = kmzFile.nameWithoutExtension
            updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.UPLOADING_KMZ, 65.0))
            try {
                var lastPct = -1
                waypointGateway.pushKmz(kmzFile).collect { progress ->
                    val scaled = 65.0 + progress.progressPercent * 0.25
                    updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.UPLOADING_KMZ, scaled))
                    val reportedPct = (30 + (progress.progressPercent * 0.5)).toInt().coerceIn(30, 80)
                    if (reportedPct != lastPct) {
                        lastPct = reportedPct
                        onUploadProgress?.invoke(reportedPct, "正在向飞机上传航线 KMZ (${progress.progressPercent.toInt()}%)")
                    }
                }
            } catch (ex: Throwable) {
                return failWith(
                    MissionStage.KMZ_UPLOAD,
                    AppError.DjiSdk("KMZ_UPLOAD_ERR", ex.message ?: "KMZ 上传失败"),
                    order
                )
            }

            updateSessionState(SortieSessionState.PreparingSortie(order, PrepareStep.STARTING_WAYLINE, 92.0))
            when (val startRes = waypointGateway.startMission(kmzFile.nameWithoutExtension)) {
                is AppResult.Failure -> return failWith(MissionStage.WAYLINE_START, startRes.error, order)
                is AppResult.Success -> Unit
            }

            updateSessionState(
                SortieSessionState.Active(
                    order = order,
                    sortieMode = SortieMode.WAYLINE,
                    waylineState = WaylineSubState.Executing(0)
                )
            )
        } else {
            activeMissionFileName = null
            if (DjiRuntimeEnvironment.mode == RuntimeMode.SIMULATION) {
                simulationFlightEngine.startManualReconHover()
            }
            updateSessionState(
                SortieSessionState.Active(
                    order = order,
                    sortieMode = SortieMode.MANUAL_RECON,
                    waylineState = WaylineSubState.NotApplicable
                )
            )
        }

        val secret = order.cameraWeRtcSecret()
        if (!secret.isNullOrBlank()) {
            val cfg = preferences.currentConfigSnapshot()
            val prefix = cfg.rtmpHostPrefix.trimEnd('/') + "/"
            val rtmpUrl = prefix + secret
            val liveRes = liveStreamGateway.startLive(
                LiveConfig(
                    rtmpUrl = rtmpUrl,
                    qualityCode = cfg.liveQualityCode,
                    autoBitrate = cfg.liveAutoBitrate,
                    manualBitrateBps = cfg.rtmpBitrateBps(),
                    cameraIndex = cameraStreamGateway.primarySource.value.index
                )
            )
            if (liveRes is AppResult.Failure) {
                Timber.w("RTMP live start warning: %s", liveRes.error.message)
            }
        }

        return AppResult.Success(Unit)
    }

    suspend fun pauseWayline(): AppResult<Unit> = commandMutex.withLock {
        val cur = _sessionState.value as? SortieSessionState.Active
            ?: return@withLock AppResult.Failure(AppError.Validation("NO_ACTIVE_MISSION", "当前无活动飞行任务"))
        if (cur.sortieMode != SortieMode.WAYLINE) {
            return@withLock AppResult.Failure(AppError.Validation("NOT_WAYLINE", "无航线侦查模式不支持暂停"))
        }
        lastUserPauseRequestedMs = System.currentTimeMillis()
        updateSessionState(cur.copy(waylineState = WaylineSubState.Pausing))
        val res = waypointGateway.pauseMission()
        when (res) {
            is AppResult.Success -> updateSessionState(cur.copy(waylineState = WaylineSubState.Paused, manualTakeover = false))
            is AppResult.Failure -> updateSessionState(cur)
        }
        res
    }

    suspend fun resumeWayline(): AppResult<Unit> = commandMutex.withLock {
        val cur = _sessionState.value as? SortieSessionState.Active
            ?: return@withLock AppResult.Failure(AppError.Validation("NO_ACTIVE_MISSION", "当前无活动飞行任务"))
        if (cur.sortieMode != SortieMode.WAYLINE) {
            return@withLock AppResult.Failure(AppError.Validation("NOT_WAYLINE", "无航线侦查模式不支持继续"))
        }
        updateSessionState(cur.copy(waylineState = WaylineSubState.Resuming))
        val res = waypointGateway.resumeMission()
        val wpIdx = waypointGateway.executingWaylineInfo.value.currentWaypointIndex
        when (res) {
            is AppResult.Success -> updateSessionState(
                cur.copy(waylineState = WaylineSubState.Executing(wpIdx), manualTakeover = false)
            )
            is AppResult.Failure -> updateSessionState(cur)
        }
        res
    }

    suspend fun stopWayline(): AppResult<Unit> = commandMutex.withLock {
        val cur = _sessionState.value as? SortieSessionState.Active
            ?: return@withLock AppResult.Failure(AppError.Validation("NO_ACTIVE_MISSION", "当前无活动飞行任务"))
        if (cur.sortieMode != SortieMode.WAYLINE) {
            return@withLock AppResult.Failure(AppError.Validation("NOT_WAYLINE", "当前不是航线飞行模式"))
        }
        updateSessionState(cur.copy(waylineState = WaylineSubState.Stopping))
        val res = waypointGateway.stopMission(activeMissionFileName.orEmpty())
        when (res) {
            is AppResult.Success -> updateSessionState(
                cur.copy(waylineState = WaylineSubState.Finished(FinishReason.STOPPED_BY_USER), manualTakeover = false)
            )
            is AppResult.Failure -> updateSessionState(cur)
        }
        res
    }

    suspend fun triggerReturnToHome(): AppResult<Unit> = commandMutex.withLock {
        val cur = _sessionState.value as? SortieSessionState.Active
            ?: return@withLock AppResult.Failure(AppError.Validation("NO_ACTIVE_MISSION", "当前无活动飞行任务"))
        val res = aircraftGateway.triggerReturnToHome()
        if (res is AppResult.Success && cur.sortieMode == SortieMode.WAYLINE) {
            updateSessionState(
                cur.copy(
                    waylineState = WaylineSubState.Finished(FinishReason.RETURN_TO_HOME),
                    manualTakeover = false
                )
            )
        }
        res
    }

    suspend fun endOrder(
        request: EndOrderRequest,
        simulateOfflineFailure: Boolean = false
    ): AppResult<Unit> = commandMutex.withLock {
        val cur = _sessionState.value
        val activeOrder = when (cur) {
            is SortieSessionState.Active -> cur.order
            is SortieSessionState.OrderSelected -> cur.order
            is SortieSessionState.Failed -> cur.recoverableOrder
            else -> null
        } ?: return@withLock AppResult.Failure(AppError.Validation("NO_ORDER", "当前无需要结束的工单"))

        // 1. Immediately stop aircraft wayline (when WAYLINE) & local channels BEFORE HTTP request
        val wasWayline = cur is SortieSessionState.Active && cur.sortieMode == SortieMode.WAYLINE
        if (wasWayline) {
            runCatching { waypointGateway.stopMission(activeMissionFileName.orEmpty()) }
        }
        if (DjiRuntimeEnvironment.mode == RuntimeMode.SIMULATION) {
            simulationFlightEngine.resetToGroundHome()
        }
        runCatching { stopLiveStream() }
        activeMissionFileName = null

        // 2. Immediately stop telemetry + notify server via EMQX status = IDLE (NO fake (0,0) coords!)
        telemetryPublisher.syncWithSession(SortieSessionState.Ended(activeOrder.code, syncPending = false))
        publishIdleStatusNow()

        // 3. Sync HTTP updateStatus; on failure enqueue to PendingOrderSyncStore without blocking shutdown
        val apiRes = orderRepository.endOrder(request, simulateOfflineFailure)
        when (apiRes) {
            is AppResult.Success -> {
                pendingSyncStore.remove(activeOrder.id)
                updateSessionState(SortieSessionState.Ended(activeOrder.code, syncPending = false))
            }
            is AppResult.Failure -> {
                pendingSyncStore.enqueue(
                    PendingOrderSyncItem(
                        orderId = activeOrder.id,
                        orderCode = activeOrder.code,
                        endStatus = request.endStatus,
                        endAnomalousReason = request.endAnomalousReason,
                        fireballCount = request.fireballCount,
                        waterBagCount = request.waterBagCount,
                        createdAtMs = System.currentTimeMillis(),
                        lastError = apiRes.error.message
                    )
                )
                updateSessionState(SortieSessionState.Ended(activeOrder.code, syncPending = true))
            }
        }
        scope.launch { storageManager.cleanupExpiredFiles() }
        apiRes
    }

    private fun publishIdleStatusNow() {
        val snap = aircraftGateway.telemetrySnapshot.value
        lastDeviceStateForEmqx = DeviceStateEnum.IDLE.name
        lastConnectedForEmqx = snap.connected
        lastFlyingForEmqx = snap.isFlying
        lastMotorsForEmqx = snap.motorsOn
        lastLiveForEmqx = false
        emqxClientManager.publishStatus(
            DeviceStatusPayload(
                online = true,
                aircraftConnected = snap.connected,
                motorsOn = snap.motorsOn,
                isFlying = snap.isFlying,
                model = snap.modelName,
                droneCode = null,
                orderId = null,
                sortieMode = null,
                state = DeviceStateEnum.IDLE.name,
                liveStreaming = false,
                ts = System.currentTimeMillis()
            )
        )
    }

    suspend fun retryPendingEndOrders(): Int {
        val items = pendingSyncStore.pendingItems.value
        var syncedCount = 0
        for (item in items) {
            val res = orderRepository.endOrder(
                EndOrderRequest(
                    orderId = item.orderId,
                    endStatus = item.endStatus,
                    endAnomalousReason = item.endAnomalousReason,
                    fireballCount = item.fireballCount,
                    waterBagCount = item.waterBagCount
                )
            )
            if (res is AppResult.Success) {
                pendingSyncStore.remove(item.orderId)
                syncedCount++
            }
        }
        return syncedCount
    }

    private fun failWith(stage: MissionStage, error: AppError, order: TaskOrder?): AppResult.Failure {
        Timber.e("Mission failure at stage=%s: %s", stage, error.message)
        updateSessionState(SortieSessionState.Failed(stage, error, order))
        return AppResult.Failure(error)
    }

    private fun updateSessionState(newState: SortieSessionState) {
        _sessionState.value = newState
        telemetryPublisher.syncWithSession(newState)
        publishEmqxStatusSnapshot(force = true)
        scope.launch {
            when (newState) {
                is SortieSessionState.Active -> preferences.saveActiveSession(
                    ActiveSessionSnapshot(
                        orderId = newState.order.id,
                        orderCode = newState.order.code,
                        sortieModeName = newState.sortieMode.name,
                        activeMissionFileName = activeMissionFileName
                    )
                )
                is SortieSessionState.Idle,
                is SortieSessionState.Ended,
                is SortieSessionState.Failed -> preferences.saveActiveSession(null)
                else -> Unit
            }
        }
    }

    fun publishEmqxStatusSnapshot(force: Boolean = false) {
        val state = _sessionState.value
        val snap = aircraftGateway.telemetrySnapshot.value
        val live = liveStreamGateway.liveState.value

        val emqxStateEnum = when (state) {
            is SortieSessionState.Idle,
            is SortieSessionState.OrderSelected,
            is SortieSessionState.Ended,
            is SortieSessionState.Failed -> DeviceStateEnum.IDLE
            is SortieSessionState.PreparingSortie -> when (state.step) {
                PrepareStep.UPLOADING_KMZ -> DeviceStateEnum.UPLOADING_KMZ
                else -> DeviceStateEnum.PREPARING
            }
            is SortieSessionState.Active -> when {
                state.manualTakeover -> DeviceStateEnum.MANUAL_TAKEOVER
                state.waylineState is WaylineSubState.Paused ||
                    state.waylineState is WaylineSubState.Pausing -> DeviceStateEnum.PAUSED
                state.waylineState is WaylineSubState.Finished -> DeviceStateEnum.FINISHED
                else -> DeviceStateEnum.EXECUTING
            }
            is SortieSessionState.Ending -> DeviceStateEnum.ENDING
        }

        val stateName = emqxStateEnum.name
        if (!force &&
            lastDeviceStateForEmqx == stateName &&
            lastConnectedForEmqx == snap.connected &&
            lastFlyingForEmqx == snap.isFlying &&
            lastMotorsForEmqx == snap.motorsOn &&
            lastLiveForEmqx == live.isStreaming
        ) {
            return
        }
        lastDeviceStateForEmqx = stateName
        lastConnectedForEmqx = snap.connected
        lastFlyingForEmqx = snap.isFlying
        lastMotorsForEmqx = snap.motorsOn
        lastLiveForEmqx = live.isStreaming

        val activeOrder = when (state) {
            is SortieSessionState.Active -> state.order
            is SortieSessionState.PreparingSortie -> state.order
            is SortieSessionState.Ending -> state.order
            else -> null
        }

        val payload = DeviceStatusPayload(
            online = true,
            aircraftConnected = snap.connected,
            motorsOn = snap.motorsOn,
            isFlying = snap.isFlying,
            model = snap.modelName,
            droneCode = activeOrder?.droneCode,
            orderId = activeOrder?.id,
            sortieMode = (state as? SortieSessionState.Active)?.sortieMode?.name,
            state = stateName,
            liveStreaming = live.isStreaming,
            ts = System.currentTimeMillis()
        )
        emqxClientManager.publishStatus(payload)
    }
}
