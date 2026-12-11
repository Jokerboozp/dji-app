package com.dji.fireops

import android.content.Context
import com.dji.fireops.data.DemoOrderDataSource
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.dji.CameraIndexCompat
import com.dji.fireops.dji.CameraStreamGateway
import com.dji.fireops.dji.CameraStreamSource
import com.dji.fireops.dji.DjiSdkGateway
import com.dji.fireops.dji.KmzUploadProgress
import com.dji.fireops.dji.LiveConfig
import com.dji.fireops.dji.LiveState
import com.dji.fireops.dji.LiveStreamGateway
import com.dji.fireops.dji.ProductState
import com.dji.fireops.dji.RcButtonEvent
import com.dji.fireops.dji.SdkInitPhase
import com.dji.fireops.dji.SdkState
import com.dji.fireops.dji.WaylineExecutingSnapshot
import com.dji.fireops.dji.WaypointExecuteState
import com.dji.fireops.dji.WaypointGateway
import com.dji.fireops.dji.sim.SimulationFlightEngine
import com.dji.fireops.domain.model.ActiveSessionSnapshot
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.FireTarget
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.PendingOrderSyncItem
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.RouteDetail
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
import com.dji.fireops.domain.validator.AltitudeSafetyValidator
import com.dji.fireops.domain.validator.OrderPreFlightValidator
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.route.GeoJsonRouteParser
import com.dji.fireops.feature.telemetry.TelemetryEncoder
import com.dji.fireops.feature.telemetry.TelemetryPublisher
import com.dji.fireops.feature.media.MediaGatewayPort
import com.dji.fireops.feature.media.MediaProvision
import com.dji.fireops.network.mqtt.DeviceStatusPayload
import com.dji.fireops.network.mqtt.EmqxConnectionState
import com.dji.fireops.network.mqtt.MediaAckPayload
import com.dji.fireops.network.mqtt.MediaStatusPayload
import com.dji.fireops.network.mqtt.RemoteCommandAckPayload
import com.dji.fireops.network.mqtt.TelemetryPayload
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.Json
import java.io.File

class FakePreferencesPort(initial: AppConfig = AppConfig.DEFAULT) : PreferencesPort {
    private val _config = MutableStateFlow(initial)
    override val config: StateFlow<AppConfig> = _config.asStateFlow()

    private val _cachedRcSn = MutableStateFlow<String?>("RC-TEST-001")
    override val cachedRcSn: StateFlow<String?> = _cachedRcSn.asStateFlow()

    var activeSessionSnapshot: ActiveSessionSnapshot? = null

    override suspend fun currentConfigSnapshot(): AppConfig = _config.value

    override suspend fun updateConfig(transform: (AppConfig) -> AppConfig) {
        _config.value = transform(_config.value).sanitized()
    }

    override suspend fun resetDefaults() {
        _config.value = AppConfig.DEFAULT
    }

    override suspend fun saveCachedRcSn(sn: String) {
        _cachedRcSn.value = sn
    }

    override suspend fun saveActiveSession(snapshot: ActiveSessionSnapshot?) {
        activeSessionSnapshot = snapshot
    }

    override suspend fun getActiveSession(): ActiveSessionSnapshot? = activeSessionSnapshot
}

class FakePendingSyncPort : PendingSyncPort {
    private val _pending = MutableStateFlow<List<PendingOrderSyncItem>>(emptyList())
    override val pendingItems: StateFlow<List<PendingOrderSyncItem>> = _pending.asStateFlow()

    override suspend fun enqueue(item: PendingOrderSyncItem) {
        _pending.value = _pending.value.filterNot { it.orderId == item.orderId } + item
    }

    override suspend fun remove(orderId: String) {
        _pending.value = _pending.value.filterNot { it.orderId == orderId }
    }
}

class FakeNetworkConnectivityPort : NetworkConnectivityPort {
    private val _avail = MutableStateFlow(true)
    override val isNetworkAvailable: StateFlow<Boolean> = _avail.asStateFlow()
    private val _rec = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val networkRecovered: SharedFlow<Unit> = _rec.asSharedFlow()

    fun emitRecovery() {
        _avail.value = true
        _rec.tryEmit(Unit)
    }
}

class FakeStoragePort : StoragePort {
    var cleanupCount = 0
    override fun audioDir(): File = File("build/test-audio").apply { mkdirs() }
    override fun cleanupExpiredFiles(maxLogAgeDays: Long, maxArtifactAgeDays: Long) {
        cleanupCount++
    }
}

class FakeDjiSdkGateway : DjiSdkGateway {
    val mutableSdkState = MutableStateFlow(SdkState(phase = SdkInitPhase.REGISTERED))
    override val sdkState: StateFlow<SdkState> = mutableSdkState.asStateFlow()

    val mutableProductState = MutableStateFlow(ProductState(connected = true))
    override val productState: StateFlow<ProductState> = mutableProductState.asStateFlow()

    var retryCount = 0
    override fun initializeAndRegister(context: Context) = Unit
    override suspend fun retryRegister(): AppResult<Unit> {
        retryCount++
        return AppResult.Success(Unit)
    }
}

class FakeEmqxPort : EmqxPort {
    private val _state = MutableStateFlow(EmqxConnectionState.SANDBOX_LOOPBACK)
    override val connectionState: StateFlow<EmqxConnectionState> = _state.asStateFlow()

    private val _cmd = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override val incomingCommands: SharedFlow<String> = _cmd.asSharedFlow()

    private val _ptz = MutableSharedFlow<String>(extraBufferCapacity = 16)
    override val incomingPtz: SharedFlow<String> = _ptz.asSharedFlow()
    override val incomingAudioCommands: SharedFlow<String> = MutableSharedFlow()
    override val incomingLiveCommands: SharedFlow<String> = MutableSharedFlow()

    val publishedStatuses = mutableListOf<DeviceStatusPayload>()
    val publishedTelemetry = mutableListOf<TelemetryPayload>()
    val publishedAcks = mutableListOf<RemoteCommandAckPayload>()

    override fun connectOrUpdate(rcSn: String, config: AppConfig) = Unit
    override fun disconnectAndTriggerWillPreview() {
        _state.value = EmqxConnectionState.DISCONNECTED
    }

    override fun publishStatus(payload: DeviceStatusPayload) {
        publishedStatuses.add(payload)
    }

    override fun publishTelemetry(payload: TelemetryPayload) {
        publishedTelemetry.add(payload)
    }

    override fun publishCommandAck(ack: RemoteCommandAckPayload) {
        publishedAcks.add(ack)
    }
    override fun publishAudioAck(ack: MediaAckPayload) = Unit
    override fun publishLiveAck(ack: MediaAckPayload) = Unit
    override fun publishMediaStatus(payload: MediaStatusPayload) = Unit
}

class FakeAircraftGateway : AircraftGateway {
    val state = MutableStateFlow(
        AircraftTelemetrySnapshot(
            connected = true,
            modelName = "M30T",
            location = Wgs84Point(34.2007035, 108.8206850),
            relativeAltitude = RelativeHeightMeters(0.0),
            takeoffAltitudeAsl = AslAltitudeMeters(450.0),
            batteryPercent = 90,
            gpsSatellites = 20,
            motorsOn = false,
            isFlying = false
        )
    )
    override val telemetrySnapshot: StateFlow<AircraftTelemetrySnapshot> = state.asStateFlow()
    override val rcButtonEvents: Flow<RcButtonEvent> = MutableSharedFlow()

    var lastGimbalPitchSpeed: Double? = null
    var lastGimbalYawSpeed: Double? = null
    var lastZoomFactor: Double? = null
    var recenterCount = 0
    var rthCount = 0

    override suspend fun remoteControllerSerialNumber(): AppResult<String> = AppResult.Success("RC-TEST-001")

    override suspend fun gimbalRotateBySpeed(pitchSpeed: Double, yawSpeed: Double): AppResult<Unit> {
        lastGimbalPitchSpeed = pitchSpeed
        lastGimbalYawSpeed = yawSpeed
        return AppResult.Success(Unit)
    }

    override suspend fun cameraZoom(focalFactor: Double): AppResult<Unit> {
        lastZoomFactor = focalFactor
        return AppResult.Success(Unit)
    }

    override suspend fun gimbalRecenter(): AppResult<Unit> {
        recenterCount++
        return AppResult.Success(Unit)
    }

    override suspend fun triggerReturnToHome(): AppResult<Unit> {
        rthCount++
        return AppResult.Success(Unit)
    }
}

class FakeCameraStreamGateway : CameraStreamGateway {
    override val availableCameras = MutableStateFlow(listOf(CameraIndexCompat.PRIMARY))
    override val primarySource = MutableStateFlow(CameraStreamSource(CameraIndexCompat.PRIMARY, "广角", "主相机"))
    override val secondarySource = MutableStateFlow<CameraStreamSource?>(null)
    override fun swapPrimaryAndSecondary() = Unit
    override fun cyclePrimaryLens() = Unit
}

class FakeWaypointGateway(private val autoFlyOnStart: Boolean = true, private val aircraft: FakeAircraftGateway? = null) : WaypointGateway {
    val execState = MutableStateFlow(WaypointExecuteState.IDLE)
    override val missionExecuteState: StateFlow<WaypointExecuteState> = execState.asStateFlow()

    val execInfo = MutableStateFlow(WaylineExecutingSnapshot())
    override val executingWaylineInfo: StateFlow<WaylineExecutingSnapshot> = execInfo.asStateFlow()

    var stopCount = 0

    override fun pushKmz(file: File): Flow<KmzUploadProgress> = flow {
        emit(KmzUploadProgress(50.0, false))
        emit(KmzUploadProgress(100.0, true))
    }

    override suspend fun startMission(missionName: String): AppResult<Unit> {
        execState.value = WaypointExecuteState.EXECUTING
        if (autoFlyOnStart && aircraft != null) {
            aircraft.state.value = aircraft.state.value.copy(
                motorsOn = true,
                isFlying = true,
                relativeAltitude = RelativeHeightMeters(60.0)
            )
        }
        return AppResult.Success(Unit)
    }

    override suspend fun pauseMission(): AppResult<Unit> {
        execState.value = WaypointExecuteState.INTERRUPTED
        return AppResult.Success(Unit)
    }

    override suspend fun resumeMission(): AppResult<Unit> {
        execState.value = WaypointExecuteState.EXECUTING
        return AppResult.Success(Unit)
    }

    override suspend fun stopMission(missionName: String): AppResult<Unit> {
        stopCount++
        execState.value = WaypointExecuteState.IDLE
        return AppResult.Success(Unit)
    }
}

class FakeLiveStreamGateway : LiveStreamGateway {
    private val _live = MutableStateFlow(LiveState())
    override val liveState: StateFlow<LiveState> = _live.asStateFlow()

    override suspend fun startLive(config: LiveConfig): AppResult<Unit> {
        _live.value = LiveState(isStreaming = true, rtmpUrl = config.rtmpUrl)
        return AppResult.Success(Unit)
    }

    override suspend fun stopLive(): AppResult<Unit> {
        _live.value = LiveState(isStreaming = false)
        return AppResult.Success(Unit)
    }
}

class FakeOrderGateway(private val demo: DemoOrderDataSource = DemoOrderDataSource()) : OrderGatewayPort {
    var forceEndFailure = false
    var updateStatusCallCount = 0
    var newFlightCallCount = 0
    var lastNewFlightFirePoint: Wgs84Point? = null
    var lastNewFlightPeak: PeakInfo? = null
    var overrideOrders: List<TaskOrder>? = null

    override suspend fun getTaskOrderList(rcSn: String): AppResult<List<TaskOrder>> =
        AppResult.Success(overrideOrders ?: demo.getOrders())

    override suspend fun getRouteById(routeId: String): AppResult<RouteDetail> =
        demo.getRouteById(routeId)?.let { AppResult.Success(it) }
            ?: AppResult.Failure(AppError.Business(404, "missing"))

    override suspend fun updatePilotInfo(orderId: String, pilotId: String): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun markOrderExecuting(orderId: String): AppResult<Unit> {
        updateStatusCallCount++
        demo.updateOrderStatus(orderId, OrderStatus.EXECUTING)
        return AppResult.Success(Unit)
    }

    override suspend fun endOrder(request: EndOrderRequest, simulateOfflineFailure: Boolean): AppResult<Unit> {
        if (simulateOfflineFailure || forceEndFailure) {
            return AppResult.Failure(AppError.Network("offline"))
        }
        demo.updateOrderStatus(request.orderId, OrderStatus.ENDED, request)
        return AppResult.Success(Unit)
    }

    override suspend fun newFlight(orderId: String, firePoint: Wgs84Point?, flightSpeedMps: Double?, peakInfo: PeakInfo?): AppResult<Unit> {
        newFlightCallCount++
        lastNewFlightFirePoint = firePoint
        lastNewFlightPeak = peakInfo
        return AppResult.Success(Unit)
    }

    override suspend fun getTargets(orderId: String): AppResult<List<FireTarget>> =
        AppResult.Success(demo.getTargets(orderId))

    override suspend fun addTarget(orderId: String, point: Wgs84Point): AppResult<Unit> = AppResult.Success(Unit)
    override suspend fun getDictData(dictType: String): AppResult<List<DictItem>> =
        AppResult.Success(demo.getDict(dictType))

    override suspend fun uploadAlarmImageAndSubmit(imageFile: File, orderId: String, manualTypeValue: String, targetPoint: Wgs84Point): AppResult<Unit> =
        AppResult.Success(Unit)

    override suspend fun uploadKmlRoute(kmlFile: File, routeName: String, orderId: String, waypointsForDemo: List<Wgs84Point>): AppResult<Unit> =
        AppResult.Success(Unit)
}

class FakeKmzGenerator : KmzGeneratorPort {
    override fun generateKmz(spec: WaylineSpec): AppResult<File> =
        AppResult.Success(File("test_${spec.orderId}_${spec.routeId}.kmz"))
}

class FakeMediaGatewayPort : MediaGatewayPort {
    override suspend fun provision(deviceId: String) = MediaProvision(
        deviceId = deviceId,
        liveKitUrl = "ws://localhost:7880",
        audioRoom = "audio-test",
        audioToken = "token",
        videoRoom = "video-test",
        rtmpUrl = "rtmp://localhost/live/test",
        viewerUrl = "http://localhost/console/",
        recordingEnabled = false
    )
    override suspend fun setRecording(deviceId: String, start: Boolean): Boolean = true
}

fun buildTestOrchestrator(
    sdk: FakeDjiSdkGateway = FakeDjiSdkGateway(),
    aircraft: FakeAircraftGateway = FakeAircraftGateway(),
    waypoint: FakeWaypointGateway = FakeWaypointGateway(true, aircraft),
    live: FakeLiveStreamGateway = FakeLiveStreamGateway(),
    orders: FakeOrderGateway = FakeOrderGateway(),
    prefs: FakePreferencesPort = FakePreferencesPort(),
    pendingSync: FakePendingSyncPort = FakePendingSyncPort(),
    network: FakeNetworkConnectivityPort = FakeNetworkConnectivityPort(),
    storage: FakeStoragePort = FakeStoragePort(),
    emqx: FakeEmqxPort = FakeEmqxPort()
): MissionOrchestrator {
    val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true; explicitNulls = false }
    val publisher = TelemetryPublisher(aircraft, waypoint, TelemetryEncoder(), emqx)
    return MissionOrchestrator(
        djiSdkGateway = sdk,
        aircraftGateway = aircraft,
        waypointGateway = waypoint,
        liveStreamGateway = live,
        cameraStreamGateway = FakeCameraStreamGateway(),
        orderRepository = orders,
        preferences = prefs,
        pendingSyncStore = pendingSync,
        networkConnectivity = network,
        storageManager = storage,
        preFlightValidator = OrderPreFlightValidator(),
        altitudeSafetyValidator = AltitudeSafetyValidator(),
        geoJsonParser = GeoJsonRouteParser(json),
        kmzGenerator = FakeKmzGenerator(),
        telemetryPublisher = publisher,
        emqxClientManager = emqx,
        simulationFlightEngine = SimulationFlightEngine(),
        mediaGatewayClient = FakeMediaGatewayPort()
    )
}
