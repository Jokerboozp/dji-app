package com.dji.fireops.dji.real

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.dji.fireops.BuildConfig
import com.dji.fireops.data.AppPreferencesRepository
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
import com.dji.fireops.dji.MegaphoneGateway
import com.dji.fireops.dji.MegaphoneState
import com.dji.fireops.dji.ProductState
import com.dji.fireops.dji.RcButtonEvent
import com.dji.fireops.dji.SdkInitPhase
import com.dji.fireops.dji.SdkState
import com.dji.fireops.dji.WaylineExecutingSnapshot
import com.dji.fireops.dji.WaypointExecuteState
import com.dji.fireops.dji.WaypointGateway
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.LaserMeasureState
import dagger.hilt.android.qualifiers.ApplicationContext
import dji.sdk.keyvalue.key.BatteryKey
import dji.sdk.keyvalue.key.CameraKey
import dji.sdk.keyvalue.key.FlightControllerKey
import dji.sdk.keyvalue.key.GimbalKey
import dji.sdk.keyvalue.key.KeyTools
import dji.sdk.keyvalue.key.PayloadKey
import dji.sdk.keyvalue.key.ProductKey
import dji.sdk.keyvalue.key.RemoteControllerKey
import dji.sdk.keyvalue.key.RtkMobileStationKey
import dji.sdk.keyvalue.value.camera.CameraVideoStreamSourceType
import dji.sdk.keyvalue.value.camera.LaserMeasureState as DjiLaserState
import dji.sdk.keyvalue.value.common.CameraLensType
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.sdk.keyvalue.value.common.EmptyMsg
import dji.sdk.keyvalue.value.gimbal.CtrlInfo
import dji.sdk.keyvalue.value.gimbal.GimbalResetType
import dji.sdk.keyvalue.value.gimbal.GimbalSpeedRotation
import dji.v5.common.callback.CommonCallbacks
import dji.v5.common.error.IDJIError
import dji.v5.common.recorder.AudioRecordHandler
import dji.v5.common.recorder.OpusEncoder
import dji.v5.common.register.DJISDKInitEvent
import dji.v5.common.utils.GeoidManager
import dji.v5.manager.SDKManager
import dji.v5.manager.aircraft.megaphone.FileInfo
import dji.v5.manager.aircraft.megaphone.MegaphoneInfo
import dji.v5.manager.aircraft.megaphone.MegaphoneInfoListener
import dji.v5.manager.aircraft.megaphone.MegaphoneManager
import dji.v5.manager.aircraft.megaphone.MegaphoneStatus
import dji.v5.manager.aircraft.megaphone.PlayMode
import dji.v5.manager.aircraft.megaphone.RealTimeTransimissionStateListener
import dji.v5.manager.aircraft.megaphone.UploadState
import dji.v5.manager.aircraft.megaphone.UploadType
import dji.v5.manager.aircraft.megaphone.WorkMode
import dji.v5.manager.aircraft.waypoint3.WaylineExecutingInfoListener
import dji.v5.manager.aircraft.waypoint3.WaypointMissionExecuteStateListener
import dji.v5.manager.aircraft.waypoint3.WaypointMissionManager
import dji.v5.manager.aircraft.waypoint3.model.WaylineExecutingInfo
import dji.v5.manager.aircraft.waypoint3.model.WaypointMissionExecuteState
import dji.v5.manager.datacenter.MediaDataCenter
import dji.v5.manager.datacenter.livestream.LiveStreamSettings
import dji.v5.manager.datacenter.livestream.LiveStreamStatus
import dji.v5.manager.datacenter.livestream.LiveStreamStatusListener
import dji.v5.manager.datacenter.livestream.LiveStreamType
import dji.v5.manager.datacenter.livestream.LiveVideoBitrateMode
import dji.v5.manager.datacenter.livestream.StreamQuality
import dji.v5.manager.datacenter.livestream.settings.RtmpSettings
import dji.v5.manager.interfaces.ICameraStreamManager
import dji.v5.manager.interfaces.SDKManagerCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class RealDjiSdkGateway @Inject constructor() : DjiSdkGateway {

    private val _sdkState = MutableStateFlow(SdkState())
    override val sdkState: StateFlow<SdkState> = _sdkState.asStateFlow()

    private val _productState = MutableStateFlow(ProductState())
    override val productState: StateFlow<ProductState> = _productState.asStateFlow()

    private val initStarted = AtomicBoolean(false)

    override fun initializeAndRegister(context: Context) {
        if (!initStarted.compareAndSet(false, true)) return
        _sdkState.value = SdkState(phase = SdkInitPhase.INITIALIZING, detail = "正在初始化 DJI MSDK V5")

        val sdkManager = SDKManager.getInstance()
        sdkManager.init(context.applicationContext, object : SDKManagerCallback {
            override fun onRegisterSuccess() {
                Timber.i("DJI SDK registered successfully")
                _sdkState.value = SdkState(
                    phase = SdkInitPhase.REGISTERED,
                    sdkVersion = runCatching { sdkManager.sdkVersion }.getOrDefault("5.17.0"),
                    detail = "DJI SDK 注册成功"
                )
            }

            override fun onRegisterFailure(error: IDJIError) {
                Timber.e("DJI SDK register failed: %s %s", error.errorCode(), error.description())
                _sdkState.value = SdkState(
                    phase = SdkInitPhase.ERROR,
                    detail = "注册失败: [${error.errorCode()}] ${error.description()}"
                )
            }

            override fun onProductDisconnect(productId: Int) {
                Timber.w("DJI product disconnected: %d", productId)
                _productState.value = ProductState(connected = false, productId = productId, modelName = "未连接")
            }

            override fun onProductConnect(productId: Int) {
                Timber.i("DJI product connected: %d", productId)
                _productState.value = ProductState(connected = true, productId = productId, modelName = "DJI 无人机 #$productId")
            }

            override fun onProductChanged(productId: Int) {
                Timber.i("DJI product changed: %d", productId)
                _productState.value = _productState.value.copy(productId = productId)
            }

            override fun onInitProcess(event: DJISDKInitEvent, totalProcess: Int) {
                if (event == DJISDKInitEvent.INITIALIZE_COMPLETE) {
                    _sdkState.value = SdkState(
                        phase = SdkInitPhase.INITIALIZED_UNREGISTERED,
                        detail = "SDK 初始化完成，正在自动注册"
                    )
                    sdkManager.registerApp()
                } else {
                    _sdkState.value = SdkState(
                        phase = SdkInitPhase.INITIALIZING,
                        detail = "初始化进度 $totalProcess%"
                    )
                }
            }

            override fun onDatabaseDownloadProgress(current: Long, total: Long) = Unit
        })
    }

    override suspend fun retryRegister(): AppResult<Unit> {
        return runCatching {
            if (_sdkState.value.phase == SdkInitPhase.ERROR) {
                _sdkState.value = SdkState(
                    phase = SdkInitPhase.INITIALIZED_UNREGISTERED,
                    detail = "正在重新注册 DJI SDK..."
                )
                SDKManager.getInstance().registerApp()
            }
            AppResult.Success(Unit)
        }.getOrElse { ex ->
            AppResult.Failure(AppError.Unknown(ex.message ?: "重试注册异常", ex))
        }
    }
}

private suspend fun DjiSdkGateway.awaitSdkInitialized() {
    sdkState.first { st ->
        st.phase == SdkInitPhase.INITIALIZED_UNREGISTERED || st.phase == SdkInitPhase.REGISTERED
    }
}

@Singleton
class RealCameraStreamGateway @Inject constructor(
    private val sdkGateway: DjiSdkGateway
) : CameraStreamGateway {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val attached = AtomicBoolean(false)

    private val _availableCameras = MutableStateFlow(listOf(CameraIndexCompat.PRIMARY))
    override val availableCameras: StateFlow<List<CameraIndexCompat>> = _availableCameras.asStateFlow()

    private val _primarySource = MutableStateFlow(
        CameraStreamSource(CameraIndexCompat.PRIMARY, "默认镜头", "主云台相机")
    )
    override val primarySource: StateFlow<CameraStreamSource> = _primarySource.asStateFlow()

    private val _secondarySource = MutableStateFlow<CameraStreamSource?>(
        CameraStreamSource(CameraIndexCompat.FPV, "FPV", "FPV 视角")
    )
    override val secondarySource: StateFlow<CameraStreamSource?> = _secondarySource.asStateFlow()

    @Volatile
    private var hasUserSwapped = false

    init {
        scope.launch {
            sdkGateway.awaitSdkInitialized()
            attachCameraStreamListener()
        }
    }

    private fun attachCameraStreamListener() {
        if (!attached.compareAndSet(false, true)) return
        runCatching {
            MediaDataCenter.getInstance().cameraStreamManager.addAvailableCameraUpdatedListener(
                object : ICameraStreamManager.AvailableCameraUpdatedListener {
                    override fun onAvailableCameraUpdated(availableList: MutableList<ComponentIndexType>) {
                        val mapped = availableList.map { mapIndex(it) }.distinct()
                        if (mapped.isNotEmpty()) {
                            _availableCameras.value = mapped
                            if (!hasUserSwapped) {
                                val first = mapped.first()
                                _primarySource.value = CameraStreamSource(first, first.label, first.label)
                                val second = mapped.getOrNull(1)
                                _secondarySource.value = second?.let { CameraStreamSource(it, it.label, it.label) }
                            } else {
                                if (_primarySource.value.index !in mapped) {
                                    val fallback = mapped.first()
                                    _primarySource.value = CameraStreamSource(fallback, fallback.label, fallback.label)
                                }
                                _secondarySource.value?.let { sec ->
                                    if (sec.index !in mapped) {
                                        val other = mapped.firstOrNull { it != _primarySource.value.index }
                                        _secondarySource.value = other?.let { CameraStreamSource(it, it.label, it.label) }
                                    }
                                }
                            }
                        }
                    }
                }
            )
            Timber.i("RealCameraStreamGateway listener attached")
        }.onFailure { ex ->
            Timber.e(ex, "Failed to attach AvailableCameraUpdatedListener")
        }
    }

    override fun swapPrimaryAndSecondary() {
        val pri = _primarySource.value
        val sec = _secondarySource.value ?: return
        hasUserSwapped = true
        _primarySource.value = sec
        _secondarySource.value = pri
    }

    override fun cyclePrimaryLens() {
        val pri = _primarySource.value.index
        if (pri == CameraIndexCompat.FPV) return
        val comp = toComponentIndex(pri)
        scope.launch {
            val rangeRes = getKeyResult(KeyTools.createKey(CameraKey.KeyCameraVideoStreamSourceRange, comp))
            val curRes = getKeyResult(KeyTools.createKey(CameraKey.KeyCameraVideoStreamSource, comp))
            val candidates = (rangeRes as? AppResult.Success)?.data
                ?.filter {
                    it == CameraVideoStreamSourceType.WIDE_CAMERA ||
                        it == CameraVideoStreamSourceType.ZOOM_CAMERA ||
                        it == CameraVideoStreamSourceType.INFRARED_CAMERA ||
                        it == CameraVideoStreamSourceType.DEFAULT_CAMERA
                }
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(
                    CameraVideoStreamSourceType.WIDE_CAMERA,
                    CameraVideoStreamSourceType.ZOOM_CAMERA,
                    CameraVideoStreamSourceType.INFRARED_CAMERA
                )
            val current = (curRes as? AppResult.Success)?.data
            val curIdx = candidates.indexOf(current)
            val next = candidates[(curIdx + 1) % candidates.size]
            val setRes = setKeyResult(KeyTools.createKey(CameraKey.KeyCameraVideoStreamSource, comp), next)
            if (setRes is AppResult.Success) {
                val label = when (next) {
                    CameraVideoStreamSourceType.WIDE_CAMERA -> "广角 WIDE"
                    CameraVideoStreamSourceType.ZOOM_CAMERA -> "变焦 ZOOM"
                    CameraVideoStreamSourceType.INFRARED_CAMERA -> "红外 IR"
                    else -> next.name
                }
                _primarySource.value = _primarySource.value.copy(
                    lensName = label,
                    displayName = "${pri.label} · $label"
                )
            } else if (setRes is AppResult.Failure) {
                Timber.w("Cycle primary lens failed: %s", setRes.error.message)
            }
        }
    }

    fun activePrimaryComponentIndex(): ComponentIndexType = toComponentIndex(_primarySource.value.index)

    private fun mapIndex(type: ComponentIndexType): CameraIndexCompat = when (type) {
        ComponentIndexType.LEFT_OR_MAIN -> CameraIndexCompat.PRIMARY
        ComponentIndexType.RIGHT -> CameraIndexCompat.SECONDARY
        ComponentIndexType.FPV -> CameraIndexCompat.FPV
        else -> CameraIndexCompat.UNKNOWN
    }

    private fun toComponentIndex(index: CameraIndexCompat): ComponentIndexType = when (index) {
        CameraIndexCompat.SECONDARY -> ComponentIndexType.RIGHT
        CameraIndexCompat.FPV -> ComponentIndexType.FPV
        else -> ComponentIndexType.LEFT_OR_MAIN
    }
}

@Singleton
class RealAircraftGateway @Inject constructor(
    private val preferences: AppPreferencesRepository,
    private val sdkGateway: DjiSdkGateway,
    private val cameraStreamGateway: RealCameraStreamGateway
) : AircraftGateway {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val attached = AtomicBoolean(false)

    private val _telemetry = MutableStateFlow(AircraftTelemetrySnapshot())
    override val telemetrySnapshot: StateFlow<AircraftTelemetrySnapshot> = _telemetry.asStateFlow()

    private val _rcButtons = MutableSharedFlow<RcButtonEvent>(extraBufferCapacity = 8)
    override val rcButtonEvents: Flow<RcButtonEvent> = _rcButtons.asSharedFlow()

    private val listenerTag = this

    @Volatile
    private var rtkTakeoffEllipsoidMeters: Double? = null

    init {
        scope.launch {
            sdkGateway.awaitSdkInitialized()
            attachAircraftListeners()
        }
    }

    private fun attachAircraftListeners() {
        if (!attached.compareAndSet(false, true)) return
        Timber.i("RealAircraftGateway attaching MSDK key listeners")
        val mainCamera = ComponentIndexType.LEFT_OR_MAIN

        scope.launch {
            listenKeyFlow(KeyTools.createKey(ProductKey.KeyConnection), listenerTag).collect { conn ->
                _telemetry.value = _telemetry.value.copy(connected = conn == true)
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(ProductKey.KeyProductType), listenerTag).collect { type ->
                if (type != null) {
                    _telemetry.value = _telemetry.value.copy(modelName = type.name)
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyAircraftLocation3D), listenerTag).collect { loc ->
                if (loc != null) {
                    val pt = Wgs84Point(loc.latitude, loc.longitude).takeIf { it.isValid() }
                    _telemetry.value = _telemetry.value.copy(
                        location = pt,
                        relativeAltitude = RelativeHeightMeters(loc.altitude ?: 0.0)
                    )
                    recomputeRtkTakeoffAslIfNeeded(pt)
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyAircraftAttitude), listenerTag).collect { att ->
                if (att != null) {
                    _telemetry.value = _telemetry.value.copy(
                        yawDegrees = att.yaw ?: 0.0,
                        pitchDegrees = att.pitch ?: 0.0,
                        rollDegrees = att.roll ?: 0.0
                    )
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyAircraftVelocity), listenerTag).collect { vel ->
                if (vel != null) {
                    _telemetry.value = _telemetry.value.copy(
                        velocityX = vel.x ?: 0.0,
                        velocityY = vel.y ?: 0.0,
                        velocityZ = vel.z ?: 0.0
                    )
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyAreMotorsOn), listenerTag).collect { on ->
                _telemetry.value = _telemetry.value.copy(motorsOn = on == true)
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyIsFlying), listenerTag).collect { flying ->
                _telemetry.value = _telemetry.value.copy(isFlying = flying == true)
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyFlightMode), listenerTag).collect { mode ->
                if (mode != null) {
                    _telemetry.value = _telemetry.value.copy(flightModeName = mode.name)
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyGPSSatelliteCount), listenerTag).collect { sats ->
                _telemetry.value = _telemetry.value.copy(gpsSatellites = sats ?: 0)
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(FlightControllerKey.KeyTakeoffLocationAltitude), listenerTag).collect { alt ->
                if (alt != null && alt.isFinite() && _telemetry.value.takeoffAltitudeAsl == null) {
                    _telemetry.value = _telemetry.value.copy(takeoffAltitudeAsl = AslAltitudeMeters(alt))
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(RtkMobileStationKey.KeyRTKTakeoffAltitudeInfo), listenerTag).collect { info ->
                val rawAlt = info?.altitude
                if (info != null && info.valid == true && rawAlt != null && rawAlt.isFinite()) {
                    rtkTakeoffEllipsoidMeters = rawAlt
                    recomputeRtkTakeoffAslIfNeeded(_telemetry.value.location)
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(RtkMobileStationKey.KeyConnection), listenerTag).collect { rtk ->
                _telemetry.value = _telemetry.value.copy(rtkConnected = rtk == true)
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(BatteryKey.KeyChargeRemainingInPercent), listenerTag).collect { pct ->
                _telemetry.value = _telemetry.value.copy(batteryPercent = pct)
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(GimbalKey.KeyGimbalAttitude, mainCamera), listenerTag).collect { gAtt ->
                if (gAtt != null) {
                    _telemetry.value = _telemetry.value.copy(
                        gimbalPitchDegrees = gAtt.pitch ?: -35.0,
                        gimbalYawDegrees = gAtt.yaw ?: 0.0,
                        gimbalRollDegrees = gAtt.roll ?: 0.0
                    )
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(CameraKey.KeyLaserMeasureInformation, mainCamera), listenerTag).collect { laser ->
                if (laser != null) {
                    val isNormal = laser.laserMeasureState == DjiLaserState.NORMAL
                    val pt = laser.location3D?.let {
                        Wgs84Point(it.latitude, it.longitude).takeIf { p -> p.isValid() }
                    }
                    _telemetry.value = _telemetry.value.copy(
                        laserMeasure = LaserMeasureState(
                            isValid = isNormal,
                            distanceMeters = laser.distance,
                            targetLocation = pt
                        )
                    )
                }
            }
        }
        scope.launch {
            listenKeyFlow(KeyTools.createKey(RemoteControllerKey.KeyCustomButton1Down), listenerTag).collect { down ->
                if (down == true) {
                    _rcButtons.tryEmit(RcButtonEvent.C1_RECENTER)
                    gimbalRecenter()
                }
            }
        }
    }

    /**
     * Converts WGS84 ellipsoidal takeoff altitude from RTK to Orthometric ASL using DJI GeoidManager (EGM96).
     */
    private fun recomputeRtkTakeoffAslIfNeeded(location: Wgs84Point?) {
        val ellipsoidMeters = rtkTakeoffEllipsoidMeters ?: return
        if (location == null || !location.isValid()) return
        val geoidUndulation = runCatching {
            GeoidManager.getInstance().geoidhEgm96(location.latitude, location.longitude)
        }.getOrNull()
        val asl = if (geoidUndulation != null && geoidUndulation.isFinite()) {
            ellipsoidMeters - geoidUndulation
        } else {
            ellipsoidMeters
        }
        if (asl.isFinite()) {
            _telemetry.value = _telemetry.value.copy(takeoffAltitudeAsl = AslAltitudeMeters(asl))
        }
    }

    override suspend fun remoteControllerSerialNumber(): AppResult<String> {
        val phase = sdkGateway.sdkState.value.phase
        if (phase == SdkInitPhase.INITIALIZED_UNREGISTERED || phase == SdkInitPhase.REGISTERED) {
            val primary = getKeyResult(KeyTools.createKey(RemoteControllerKey.KeySerialNumber))
            if (primary is AppResult.Success && primary.data.isNotBlank()) {
                preferences.saveCachedRcSn(primary.data)
                return primary
            }
            val rk3399 = getKeyResult(KeyTools.createKey(RemoteControllerKey.KeyRcRK3399SirialNumber))
            if (rk3399 is AppResult.Success && rk3399.data.isNotBlank()) {
                preferences.saveCachedRcSn(rk3399.data)
                return rk3399
            }
        }
        val cached = preferences.cachedRcSn.value
        if (!cached.isNullOrBlank()) {
            return AppResult.Success(cached)
        }
        return if (BuildConfig.DEBUG) {
            AppResult.Success(preferences.config.value.mockRcSn)
        } else {
            AppResult.Failure(AppError.DjiSdk("RC_SN_UNAVAILABLE", "未能读取遥控器硬件序列号，请确认遥控器与 MSDK 连接状态"))
        }
    }

    private fun gimbalComponentIndex(): ComponentIndexType {
        val pri = cameraStreamGateway.activePrimaryComponentIndex()
        return if (pri == ComponentIndexType.FPV) ComponentIndexType.LEFT_OR_MAIN else pri
    }

    override suspend fun gimbalRotateBySpeed(pitchSpeed: Double, yawSpeed: Double): AppResult<Unit> {
        val rotation = GimbalSpeedRotation(pitchSpeed, yawSpeed, 0.0, CtrlInfo())
        val key = KeyTools.createKey(GimbalKey.KeyRotateBySpeed, gimbalComponentIndex())
        return when (val res = performKeyAction(key, rotation)) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> res
        }
    }

    override suspend fun cameraZoom(focalFactor: Double): AppResult<Unit> {
        val comp = gimbalComponentIndex()
        val key = KeyTools.createCameraKey(CameraKey.KeyCameraZoomRatios, comp, CameraLensType.CAMERA_LENS_ZOOM)
        val res = setKeyResult(key, focalFactor)
        if (res is AppResult.Success) {
            _telemetry.value = _telemetry.value.copy(zoomRatio = focalFactor)
        }
        return res
    }

    override suspend fun gimbalRecenter(): AppResult<Unit> {
        val key = KeyTools.createKey(GimbalKey.KeyGimbalReset, gimbalComponentIndex())
        return when (val res = performKeyAction(key, GimbalResetType.PITCH_YAW)) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> res
        }
    }

    override suspend fun triggerReturnToHome(): AppResult<Unit> {
        val key = KeyTools.createKey(FlightControllerKey.KeyStartGoHome)
        return when (val res = performKeyAction(key, EmptyMsg())) {
            is AppResult.Success -> AppResult.Success(Unit)
            is AppResult.Failure -> res
        }
    }
}

@Singleton
class RealWaypointGateway @Inject constructor(
    private val sdkGateway: DjiSdkGateway
) : WaypointGateway {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val attached = AtomicBoolean(false)

    private val _missionExecuteState = MutableStateFlow(WaypointExecuteState.IDLE)
    override val missionExecuteState: StateFlow<WaypointExecuteState> = _missionExecuteState.asStateFlow()

    private val _executingInfo = MutableStateFlow(WaylineExecutingSnapshot())
    override val executingWaylineInfo: StateFlow<WaylineExecutingSnapshot> = _executingInfo.asStateFlow()

    init {
        scope.launch {
            sdkGateway.awaitSdkInitialized()
            attachWaypointListeners()
        }
    }

    private fun attachWaypointListeners() {
        if (!attached.compareAndSet(false, true)) return
        runCatching {
            val mgr = WaypointMissionManager.getInstance()
            mgr.addWaypointMissionExecuteStateListener(object : WaypointMissionExecuteStateListener {
                override fun onMissionStateUpdate(state: WaypointMissionExecuteState) {
                    _missionExecuteState.value = mapState(state)
                }
            })
            mgr.addWaylineExecutingInfoListener(object : WaylineExecutingInfoListener {
                override fun onWaylineExecutingInfoUpdate(info: WaylineExecutingInfo) {
                    _executingInfo.value = WaylineExecutingSnapshot(
                        missionFileName = info.missionFileName.orEmpty(),
                        waylineId = info.waylineID,
                        currentWaypointIndex = info.currentWaypointIndex
                    )
                }

                override fun onWaylineExecutingInterruptReasonUpdate(error: IDJIError?) {
                    if (error != null) {
                        _executingInfo.value = _executingInfo.value.copy(
                            interruptReason = "[${error.errorCode()}] ${error.description()}"
                        )
                    }
                }
            })
            Timber.i("RealWaypointGateway listeners attached")
        }.onFailure { ex ->
            Timber.e(ex, "Failed attaching WaypointMissionManager listeners")
        }
    }

    override fun pushKmz(file: File): Flow<KmzUploadProgress> = callbackFlow {
        val cancelled = AtomicBoolean(false)
        val callback = object : CommonCallbacks.CompletionCallbackWithProgress<Double> {
            override fun onProgressUpdate(progress: Double) {
                if (cancelled.get()) return
                val pct = if (progress <= 1.0) progress * 100.0 else progress
                trySend(KmzUploadProgress(pct.coerceIn(0.0, 99.0), completed = false))
            }

            override fun onSuccess() {
                if (cancelled.get()) return
                trySend(KmzUploadProgress(100.0, completed = true))
                close()
            }

            override fun onFailure(error: IDJIError) {
                if (cancelled.get()) return
                val detail = error.toAppError("KMZ 上传失败")
                Timber.e("pushKMZ failed: %s", detail.message)
                close(IllegalStateException(detail.message))
            }
        }
        WaypointMissionManager.getInstance().pushKMZFileToAircraft(file.absolutePath, callback)
        awaitClose {
            cancelled.set(true)
        }
    }

    override suspend fun startMission(missionName: String): AppResult<Unit> = performCallbackUnit(8_000L) { cb ->
        WaypointMissionManager.getInstance().startMission(missionName, cb)
    }

    override suspend fun pauseMission(): AppResult<Unit> = performCallbackUnit { cb ->
        WaypointMissionManager.getInstance().pauseMission(cb)
    }

    override suspend fun resumeMission(): AppResult<Unit> = performCallbackUnit { cb ->
        WaypointMissionManager.getInstance().resumeMission(cb)
    }

    override suspend fun stopMission(missionName: String): AppResult<Unit> = performCallbackUnit { cb ->
        WaypointMissionManager.getInstance().stopMission(missionName, cb)
    }

    private fun mapState(state: WaypointMissionExecuteState): WaypointExecuteState = when (state) {
        WaypointMissionExecuteState.DISCONNECTED -> WaypointExecuteState.DISCONNECTED
        WaypointMissionExecuteState.IDLE -> WaypointExecuteState.IDLE
        WaypointMissionExecuteState.READY -> WaypointExecuteState.READY
        WaypointMissionExecuteState.UPLOADING -> WaypointExecuteState.UPLOADING
        WaypointMissionExecuteState.PREPARING -> WaypointExecuteState.PREPARING
        WaypointMissionExecuteState.ENTER_WAYLINE,
        WaypointMissionExecuteState.EXECUTING,
        WaypointMissionExecuteState.RECOVERING -> WaypointExecuteState.EXECUTING
        WaypointMissionExecuteState.INTERRUPTED -> WaypointExecuteState.INTERRUPTED
        WaypointMissionExecuteState.FINISHED -> WaypointExecuteState.FINISHED
        WaypointMissionExecuteState.RETURN_TO_START_POINT -> WaypointExecuteState.RETURN_TO_START_POINT
        WaypointMissionExecuteState.NOT_SUPPORTED -> WaypointExecuteState.DISCONNECTED
        WaypointMissionExecuteState.UNKNOWN -> WaypointExecuteState.UNKNOWN
    }
}

@Singleton
class RealLiveStreamGateway @Inject constructor(
    private val sdkGateway: DjiSdkGateway
) : LiveStreamGateway {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val attached = AtomicBoolean(false)

    private val _liveState = MutableStateFlow(LiveState())
    override val liveState: StateFlow<LiveState> = _liveState.asStateFlow()

    init {
        scope.launch {
            sdkGateway.awaitSdkInitialized()
            attachLiveListener()
        }
    }

    private fun attachLiveListener() {
        if (!attached.compareAndSet(false, true)) return
        runCatching {
            MediaDataCenter.getInstance().liveStreamManager.addLiveStreamStatusListener(
                object : LiveStreamStatusListener {
                    override fun onLiveStreamStatusUpdate(status: LiveStreamStatus?) {
                        if (status != null) {
                            _liveState.value = _liveState.value.copy(
                                isStreaming = status.isStreaming,
                                fps = status.fps,
                                vbps = status.vbps
                            )
                        }
                    }

                    override fun onError(error: IDJIError?) {
                        if (error != null) {
                            _liveState.value = _liveState.value.copy(
                                lastError = error.toAppError().message
                            )
                        }
                    }
                }
            )
            Timber.i("RealLiveStreamGateway listener attached")
        }.onFailure { ex ->
            Timber.e(ex, "Failed attaching LiveStreamStatusListener")
        }
    }

    override suspend fun startLive(config: LiveConfig): AppResult<Unit> {
        val mgr = MediaDataCenter.getInstance().liveStreamManager
        if (mgr.isStreaming) {
            performCallbackUnit(4_000L) { cb -> mgr.stopStream(cb) }
        }
        val settings = LiveStreamSettings.Builder()
            .setLiveStreamType(LiveStreamType.RTMP)
            .setRtmpSettings(RtmpSettings.Builder().setUrl(config.rtmpUrl).build())
            .build()

        mgr.liveStreamSettings = settings
        mgr.cameraIndex = when (config.cameraIndex) {
            CameraIndexCompat.SECONDARY -> ComponentIndexType.RIGHT
            CameraIndexCompat.FPV -> ComponentIndexType.FPV
            else -> ComponentIndexType.LEFT_OR_MAIN
        }
        mgr.liveStreamQuality = when (config.qualityCode) {
            1 -> StreamQuality.SD
            3 -> StreamQuality.FULL_HD
            else -> StreamQuality.HD
        }
        mgr.liveVideoBitrateMode = if (config.autoBitrate) {
            LiveVideoBitrateMode.AUTO
        } else {
            LiveVideoBitrateMode.MANUAL
        }
        if (!config.autoBitrate) {
            mgr.liveVideoBitrate = config.manualBitrateBps
        }

        val res = performCallbackUnit(8_000L) { cb -> mgr.startStream(cb) }
        if (res is AppResult.Success) {
            _liveState.value = _liveState.value.copy(isStreaming = true, rtmpUrl = config.rtmpUrl, lastError = null)
        } else if (res is AppResult.Failure) {
            _liveState.value = _liveState.value.copy(isStreaming = false, lastError = res.error.message)
        }
        return res
    }

    override suspend fun stopLive(): AppResult<Unit> {
        val res = performCallbackUnit { cb -> MediaDataCenter.getInstance().liveStreamManager.stopStream(cb) }
        if (res is AppResult.Success) {
            _liveState.value = LiveState(isStreaming = false)
        } else if (res is AppResult.Failure) {
            _liveState.value = _liveState.value.copy(lastError = res.error.message)
        }
        return res
    }
}

@Singleton
class RealMegaphoneGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sdkGateway: DjiSdkGateway
) : MegaphoneGateway {

    private val audioDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "megaphone-audio-thread").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val audioScope = CoroutineScope(SupervisorJob() + audioDispatcher)
    private val listenerTag = this
    private val attached = AtomicBoolean(false)

    private val _megaphoneState = MutableStateFlow(MegaphoneState())
    override val megaphoneState: StateFlow<MegaphoneState> = _megaphoneState.asStateFlow()

    @Volatile
    private var audioRecordHandler: AudioRecordHandler? = null
    @Volatile
    private var opusEncoder: OpusEncoder? = null
    private val remotePcmQueue = Channel<ByteArray>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var remotePcmJob: kotlinx.coroutines.Job? = null

    init {
        audioScope.launch {
            sdkGateway.awaitSdkInitialized()
            attachMegaphoneListeners()
        }
    }

    private fun attachMegaphoneListeners() {
        if (!attached.compareAndSet(false, true)) return
        runCatching {
            val mgr = MegaphoneManager.getInstance()
            mgr.addMegaphoneInfoListener(object : MegaphoneInfoListener {
                override fun onUpdateMegaphoneInfo(info: MegaphoneInfo?) {
                    if (info != null) {
                        val st = info.status
                        _megaphoneState.value = _megaphoneState.value.copy(
                            connected = st != MegaphoneStatus.UNKNOWN,
                            isPlaying = st == MegaphoneStatus.PLAYING,
                            statusText = st.name
                        )
                    }
                }
            })
            mgr.addRealTimeTransmissionStateListener(object : RealTimeTransimissionStateListener {
                override fun onProgress(sentBytes: Long, totalBytes: Long) {
                    val pct = if (totalBytes > 0L) ((sentBytes * 100L) / totalBytes).toInt().coerceIn(0, 100) else 0
                    _megaphoneState.value = _megaphoneState.value.copy(uploadProgress = pct)
                }

                override fun onUploadedStatus(state: UploadState?) {
                    if (state == UploadState.UPLOAD_FAILED || state == UploadState.MD5_FAILED || state == UploadState.ABORTED) {
                        _megaphoneState.value = _megaphoneState.value.copy(
                            isUploadingFile = false,
                            statusText = "音频传输异常: ${state.name}"
                        )
                    }
                }
            })
            mgr.getVolume(object : CommonCallbacks.CompletionCallbackWithParam<Int> {
                override fun onSuccess(vol: Int) {
                    _megaphoneState.value = _megaphoneState.value.copy(volume = vol.coerceIn(0, 100))
                }

                override fun onFailure(error: IDJIError) = Unit
            })
            mgr.getPlayMode(object : CommonCallbacks.CompletionCallbackWithParam<PlayMode> {
                override fun onSuccess(mode: PlayMode) {
                    _megaphoneState.value = _megaphoneState.value.copy(playModeLoop = mode == PlayMode.LOOP)
                }

                override fun onFailure(error: IDJIError) = Unit
            })
            audioScope.launch {
                listenKeyFlow(KeyTools.createKey(PayloadKey.KeyConnection, ComponentIndexType.UP), listenerTag)
                    .collect { connected ->
                        val isConn = connected == true
                        _megaphoneState.value = _megaphoneState.value.copy(connected = isConn)
                        if (!isConn && _megaphoneState.value.isSpeakingRealtime) {
                            stopRealtimeSpeak()
                        }
                    }
            }
            Timber.i("RealMegaphoneGateway listeners attached")
        }.onFailure { ex ->
            Timber.e(ex, "Failed attaching Megaphone listeners")
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun startRealtimeSpeak(): AppResult<Unit> = withContext(audioDispatcher) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return@withContext AppResult.Failure(AppError.Validation("MIC_PERMISSION", "未授予麦克风录音权限"))
        }

        val mgr = MegaphoneManager.getInstance()
        val modeRes = performCallbackUnit { cb -> mgr.setWorkMode(WorkMode.REAL_TIME, cb) }
        if (modeRes is AppResult.Failure) return@withContext modeRes
        val startRes = performCallbackUnit { cb -> mgr.startRealTimeTransmission(cb) }
        if (startRes is AppResult.Failure) return@withContext startRes

        return@withContext runCatching {
            val recorder = AudioRecordHandler.getInstance().apply { init() }
            val encoder = OpusEncoder().apply {
                config(recorder.audioConfig)
                setEncodedDataCallback { data, size ->
                    if (size > 0) {
                        mgr.sendRealTimeDataToMegaphone(
                            data,
                            size,
                            object : CommonCallbacks.CompletionCallback {
                                override fun onSuccess() = Unit
                                override fun onFailure(error: IDJIError) {
                                    Timber.w("Megaphone Opus send error: %s", error.description())
                                }
                            }
                        )
                    }
                }
            }
            recorder.setDataCallBack { data, _ ->
                if (data != null) {
                    encoder.putData(data)
                }
            }
            recorder.start()
            encoder.start()
            audioRecordHandler = recorder
            opusEncoder = encoder
            _megaphoneState.value = _megaphoneState.value.copy(
                isSpeakingRealtime = true,
                isPlaying = false,
                workModeLabel = "实时喊话 (Opus)",
                statusText = "实时 Opus 喊话广播中"
            )
            AppResult.Success(Unit)
        }.getOrElse { ex ->
            releaseAudioPipeline()
            Timber.e(ex, "Failed starting Opus realtime megaphone pipeline")
            AppResult.Failure(AppError.Unknown("启动麦克风 Opus 编码失败: ${ex.message}", ex))
        }
    }

    override suspend fun startRemoteRealtimeSpeak(): AppResult<Unit> = withContext(audioDispatcher) {
        releaseAudioPipeline()
        val mgr = MegaphoneManager.getInstance()
        val modeRes = performCallbackUnit { cb -> mgr.setWorkMode(WorkMode.REAL_TIME, cb) }
        if (modeRes is AppResult.Failure) return@withContext modeRes
        val startRes = performCallbackUnit { cb -> mgr.startRealTimeTransmission(cb) }
        if (startRes is AppResult.Failure) return@withContext startRes
        return@withContext runCatching {
            val recorder = AudioRecordHandler.getInstance().apply { init() }
            val encoder = OpusEncoder().apply {
                config(recorder.audioConfig)
                setEncodedDataCallback { data, size ->
                    if (size > 0) {
                        mgr.sendRealTimeDataToMegaphone(data, size, object : CommonCallbacks.CompletionCallback {
                            override fun onSuccess() = Unit
                            override fun onFailure(error: IDJIError) {
                                Timber.w("Remote megaphone Opus send error: %s", error.description())
                            }
                        })
                    }
                }
                start()
            }
            audioRecordHandler = recorder
            opusEncoder = encoder
            remotePcmJob = audioScope.launch {
                val pending = ByteArrayOutputStream()
                for (chunk in remotePcmQueue) {
                    pending.write(chunk)
                    while (pending.size() >= 640) {
                        val bytes = pending.toByteArray()
                        encoder.putData(bytes.copyOfRange(0, 640))
                        pending.reset()
                        if (bytes.size > 640) pending.write(bytes, 640, bytes.size - 640)
                        delay(20)
                    }
                }
            }
            _megaphoneState.value = _megaphoneState.value.copy(
                isSpeakingRealtime = true,
                isPlaying = false,
                workModeLabel = "远程实时喊话",
                statusText = "WebRTC PCM → DJI Opus 广播中"
            )
            AppResult.Success(Unit)
        }.getOrElse { ex ->
            releaseAudioPipeline()
            AppResult.Failure(AppError.Unknown("启动远程音频 Opus 编码失败: ${ex.message}", ex))
        }
    }

    override fun pushRemotePcm16(frame: ByteArray) {
        if (frame.isNotEmpty()) remotePcmQueue.trySend(frame)
    }

    override suspend fun stopRealtimeSpeak(): AppResult<Unit> = withContext(audioDispatcher) {
        releaseAudioPipeline()
        val mgr = MegaphoneManager.getInstance()
        performCallbackUnit(3_000L) { cb -> mgr.appendEOFToRealTimeData(cb) }
        val res = performCallbackUnit { cb -> mgr.cancelRealTimeTransmission(cb) }
        _megaphoneState.value = _megaphoneState.value.copy(isSpeakingRealtime = false, statusText = "就绪")
        res
    }

    private fun releaseAudioPipeline() {
        remotePcmJob?.cancel()
        remotePcmJob = null
        while (remotePcmQueue.tryReceive().isSuccess) { /* drop stale remote audio */ }
        runCatching { audioRecordHandler?.stop() }
        runCatching { audioRecordHandler?.release() }
        runCatching { opusEncoder?.release() }
        audioRecordHandler = null
        opusEncoder = null
    }

    override fun pushRecordedAudio(file: File, clipName: String): Flow<Int> =
        pushFileInternal(FileInfo(UploadType.VOICE_FILE, file, null), WorkMode.VOICE, clipName)

    override fun pushTtsText(text: String): Flow<Int> {
        val clean = text.trim()
        val info = FileInfo(UploadType.TTS_DATA, null, clean.toByteArray(Charsets.UTF_8))
        return pushFileInternal(info, WorkMode.TTS, "TTS: ${clean.take(12)}")
    }

    private fun pushFileInternal(fileInfo: FileInfo, targetWorkMode: WorkMode, label: String): Flow<Int> = callbackFlow {
        val mgr = MegaphoneManager.getInstance()
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = true,
            uploadProgress = 0,
            activeClipName = label,
            workModeLabel = if (targetWorkMode == WorkMode.TTS) "TTS 文字" else "音频文件",
            statusText = "正在上传: $label"
        )
        mgr.startPushingFileToMegaphone(
            fileInfo,
            object : CommonCallbacks.CompletionCallbackWithProgress<Int> {
                override fun onProgressUpdate(progress: Int) {
                    _megaphoneState.value = _megaphoneState.value.copy(uploadProgress = progress)
                    trySend(progress)
                }

                override fun onSuccess() {
                    trySend(100)
                    audioScope.launch {
                        val modeRes = performCallbackUnit { cb -> mgr.setWorkMode(targetWorkMode, cb) }
                        if (modeRes is AppResult.Failure) {
                            _megaphoneState.value = _megaphoneState.value.copy(
                                isUploadingFile = false,
                                statusText = "切换模式失败: ${modeRes.error.message}"
                            )
                            close(IllegalStateException(modeRes.error.message))
                            return@launch
                        }
                        val targetPlayMode = if (_megaphoneState.value.playModeLoop) PlayMode.LOOP else PlayMode.SINGLE
                        val playModeRes = performCallbackUnit { cb -> mgr.setPlayMode(targetPlayMode, cb) }
                        if (playModeRes is AppResult.Failure) {
                            _megaphoneState.value = _megaphoneState.value.copy(
                                isUploadingFile = false,
                                statusText = "设置播放模式失败: ${playModeRes.error.message}"
                            )
                            close(IllegalStateException(playModeRes.error.message))
                            return@launch
                        }
                        val playRes = performCallbackUnit { cb -> mgr.startPlay(cb) }
                        if (playRes is AppResult.Failure) {
                            _megaphoneState.value = _megaphoneState.value.copy(
                                isUploadingFile = false,
                                isPlaying = false,
                                statusText = "开始播放失败: ${playRes.error.message}"
                            )
                            close(IllegalStateException(playRes.error.message))
                        } else {
                            _megaphoneState.value = _megaphoneState.value.copy(
                                isUploadingFile = false,
                                isPlaying = true,
                                statusText = "正在播放: $label"
                            )
                            close()
                        }
                    }
                }

                override fun onFailure(error: IDJIError) {
                    val msg = error.toAppError().message
                    _megaphoneState.value = _megaphoneState.value.copy(
                        isUploadingFile = false,
                        statusText = "上传失败: $msg"
                    )
                    close(IllegalStateException(msg))
                }
            }
        )
        awaitClose {
            if (_megaphoneState.value.isUploadingFile) {
                mgr.cancelPushingFileToMegaphone(object : CommonCallbacks.CompletionCallback {
                    override fun onSuccess() = Unit
                    override fun onFailure(error: IDJIError) = Unit
                })
            }
        }
    }

    override suspend fun setVolume(volume: Int): AppResult<Unit> {
        val clamped = volume.coerceIn(0, 100)
        val res = performCallbackUnit { cb -> MegaphoneManager.getInstance().setVolume(clamped, cb) }
        if (res is AppResult.Success) {
            _megaphoneState.value = _megaphoneState.value.copy(volume = clamped, statusText = "音量: $clamped%")
        }
        return res
    }

    override suspend fun setPlayModeLoop(loop: Boolean): AppResult<Unit> {
        val mode = if (loop) PlayMode.LOOP else PlayMode.SINGLE
        val res = performCallbackUnit { cb -> MegaphoneManager.getInstance().setPlayMode(mode, cb) }
        if (res is AppResult.Success) {
            _megaphoneState.value = _megaphoneState.value.copy(
                playModeLoop = loop,
                statusText = if (loop) "播放模式：循环" else "播放模式：单次"
            )
        }
        return res
    }

    override suspend fun startPlay(): AppResult<Unit> {
        val res = performCallbackUnit { cb -> MegaphoneManager.getInstance().startPlay(cb) }
        if (res is AppResult.Success) {
            _megaphoneState.value = _megaphoneState.value.copy(isPlaying = true, statusText = "正在播放")
        }
        return res
    }

    override suspend fun stopPlay(): AppResult<Unit> {
        val res = performCallbackUnit { cb -> MegaphoneManager.getInstance().stopPlay(cb) }
        _megaphoneState.value = _megaphoneState.value.copy(isPlaying = false, statusText = "已停止播放")
        return res
    }

    override suspend fun cancelUpload(): AppResult<Unit> {
        val res = performCallbackUnit { cb -> MegaphoneManager.getInstance().cancelPushingFileToMegaphone(cb) }
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = false,
            uploadProgress = 0,
            statusText = "已取消上传"
        )
        return res
    }
}
