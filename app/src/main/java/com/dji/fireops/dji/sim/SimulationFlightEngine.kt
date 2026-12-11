package com.dji.fireops.dji.sim

import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.dji.CameraIndexCompat
import com.dji.fireops.dji.CameraStreamSource
import com.dji.fireops.dji.KmzUploadProgress
import com.dji.fireops.dji.LiveConfig
import com.dji.fireops.dji.LiveState
import com.dji.fireops.dji.MegaphoneState
import com.dji.fireops.dji.ProductState
import com.dji.fireops.dji.RcButtonEvent
import com.dji.fireops.dji.SdkInitPhase
import com.dji.fireops.dji.SdkState
import com.dji.fireops.dji.WaylineExecutingSnapshot
import com.dji.fireops.dji.WaypointExecuteState
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.LaserMeasureState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Interactive drone physics & payload simulation engine for Android Emulator testing.
 * Keeps all real Kotlin state machines, EMQX telemetry/control, and UI workflows operational.
 */
@Singleton
class SimulationFlightEngine @Inject constructor() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val homeLocation = Wgs84Point(34.2007035, 108.8206850)
    private val homeTakeoffAsl = AslAltitudeMeters(450.0)

    private val _sdkState = MutableStateFlow(
        SdkState(
            phase = SdkInitPhase.REGISTERED,
            sdkVersion = "5.17.0-SIM",
            detail = "仿真飞行引擎就绪（Android 模拟器模式）"
        )
    )
    val sdkState = _sdkState.asStateFlow()

    private val _productState = MutableStateFlow(
        ProductState(connected = true, productId = 0, modelName = "Matrice 30T (SIM)")
    )
    val productState = _productState.asStateFlow()

    private val _telemetry = MutableStateFlow(initialTelemetry())
    val telemetry = _telemetry.asStateFlow()

    private val _rcButtonEvents = MutableSharedFlow<RcButtonEvent>(extraBufferCapacity = 8)
    val rcButtonEvents = _rcButtonEvents.asSharedFlow()

    private val _availableCameras = MutableStateFlow(
        listOf(CameraIndexCompat.PRIMARY, CameraIndexCompat.FPV)
    )
    val availableCameras = _availableCameras.asStateFlow()

    private val lenses = listOf("广角 1x", "变焦 5x", "红外热成像 IR")
    private var lensIdx = 0

    private val _primarySource = MutableStateFlow(
        CameraStreamSource(CameraIndexCompat.PRIMARY, lenses[0], "M30T 主云台 · ${lenses[0]}", 1.0)
    )
    val primarySource = _primarySource.asStateFlow()

    private val _secondarySource = MutableStateFlow<CameraStreamSource?>(
        CameraStreamSource(CameraIndexCompat.FPV, "FPV 广角", "机身 FPV 前视广角", 1.0)
    )
    val secondarySource = _secondarySource.asStateFlow()

    private val _missionExecuteState = MutableStateFlow(WaypointExecuteState.IDLE)
    val missionExecuteState = _missionExecuteState.asStateFlow()

    private val _executingInfo = MutableStateFlow(WaylineExecutingSnapshot())
    val executingInfo = _executingInfo.asStateFlow()

    private val _liveState = MutableStateFlow(LiveState())
    val liveState = _liveState.asStateFlow()

    private val _megaphoneState = MutableStateFlow(
        MegaphoneState(connected = true, statusText = "喊话器已连接 (SIM)")
    )
    val megaphoneState = _megaphoneState.asStateFlow()

    private val _activeWaypoints = MutableStateFlow<List<Wgs84Point>>(emptyList())
    val activeWaypoints = _activeWaypoints.asStateFlow()

    private val _flightTrail = MutableStateFlow<List<Wgs84Point>>(listOf(homeLocation))
    val flightTrail = _flightTrail.asStateFlow()

    private var simWaypoints: List<Wgs84Point> = emptyList()
    private var simMissionName: String = ""
    private var simCruiseHeightMeters: Double = 120.0
    private var simCruiseSpeedMps: Double = 10.0
    private var currentWpTargetIdx: Int = 0
    private var missionJob: Job? = null
    private var manualFlightJob: Job? = null
    private var isPaused = false

    private fun initialTelemetry(): AircraftTelemetrySnapshot = AircraftTelemetrySnapshot(
        connected = true,
        modelName = "Matrice 30T (SIM)",
        location = homeLocation,
        relativeAltitude = RelativeHeightMeters(0.0),
        takeoffAltitudeAsl = homeTakeoffAsl,
        yawDegrees = 32.0,
        pitchDegrees = 0.0,
        rollDegrees = 0.0,
        velocityX = 0.0,
        velocityY = 0.0,
        velocityZ = 0.0,
        batteryPercent = 94,
        gpsSatellites = 22,
        rtkConnected = true,
        motorsOn = false,
        isFlying = false,
        gimbalPitchDegrees = -35.0,
        gimbalYawDegrees = 32.0,
        gimbalRollDegrees = 0.0,
        laserMeasure = LaserMeasureState(
            isValid = true,
            distanceMeters = 148.5,
            targetLocation = Wgs84Point(34.201650, 108.821420)
        ),
        zoomRatio = 1.0,
        flightModeName = "GPS_NORMAL"
    )

    fun swapCameras() {
        val pri = _primarySource.value
        val sec = _secondarySource.value ?: return
        _primarySource.value = sec
        _secondarySource.value = pri
    }

    fun cyclePrimaryLens() {
        lensIdx = (lensIdx + 1) % lenses.size
        val zoom = if (lensIdx == 1) 5.0 else 1.0
        _primarySource.value = _primarySource.value.copy(
            lensName = lenses[lensIdx],
            displayName = "M30T 主云台 · ${lenses[lensIdx]}",
            zoomRatio = zoom
        )
        _telemetry.value = _telemetry.value.copy(zoomRatio = zoom)
    }

    fun rotateGimbal(pitchSpeed: Double, yawSpeed: Double) {
        val cur = _telemetry.value
        val nextPitch = (cur.gimbalPitchDegrees + pitchSpeed * 0.6).coerceIn(-90.0, 20.0)
        val nextYaw = ((cur.gimbalYawDegrees + yawSpeed * 0.6) % 360.0 + 360.0) % 360.0
        _telemetry.value = cur.copy(
            gimbalPitchDegrees = nextPitch,
            gimbalYawDegrees = nextYaw,
            laserMeasure = computeSimLaser(cur.location, cur.relativeAltitude.meters, nextPitch, nextYaw)
        )
    }

    fun recenterGimbal() {
        val cur = _telemetry.value
        _telemetry.value = cur.copy(
            gimbalPitchDegrees = -35.0,
            gimbalYawDegrees = cur.yawDegrees,
            laserMeasure = computeSimLaser(cur.location, cur.relativeAltitude.meters, -35.0, cur.yawDegrees)
        )
    }

    fun setZoom(factor: Double) {
        val clamped = factor.coerceIn(1.0, 20.0)
        _telemetry.value = _telemetry.value.copy(zoomRatio = clamped)
        _primarySource.value = _primarySource.value.copy(zoomRatio = clamped)
    }

    fun startManualReconHover() {
        missionJob?.cancel()
        manualFlightJob?.cancel()
        _missionExecuteState.value = WaypointExecuteState.IDLE
        manualFlightJob = scope.launch {
            // Simulate realistic liftoff & slow hover orbit for recon missions without KMZ
            var alt = _telemetry.value.relativeAltitude.meters
            _telemetry.value = _telemetry.value.copy(motorsOn = true)
            delay(400)
            while (isActive && alt < 65.0) {
                alt = (alt + 12.0).coerceAtMost(65.0)
                val cur = _telemetry.value
                _telemetry.value = cur.copy(
                    motorsOn = true,
                    isFlying = true,
                    relativeAltitude = RelativeHeightMeters(alt),
                    velocityZ = -3.0,
                    laserMeasure = computeSimLaser(cur.location, alt, cur.gimbalPitchDegrees, cur.gimbalYawDegrees)
                )
                delay(250)
            }
            var angle = 0.0
            while (isActive) {
                angle += 0.08
                val lat = homeLocation.latitude + 0.0005 * sin(angle)
                val lon = homeLocation.longitude + 0.0006 * cos(angle)
                val pt = Wgs84Point(lat, lon)
                val cur = _telemetry.value
                val yaw = ((Math.toDegrees(angle) + 90.0) % 360.0 + 360.0) % 360.0
                _telemetry.value = cur.copy(
                    location = pt,
                    yawDegrees = yaw,
                    pitchDegrees = -2.5,
                    rollDegrees = 3.2,
                    velocityX = 2.4 * cos(angle),
                    velocityY = 2.4 * sin(angle),
                    velocityZ = 0.0,
                    laserMeasure = computeSimLaser(pt, cur.relativeAltitude.meters, cur.gimbalPitchDegrees, cur.gimbalYawDegrees)
                )
                appendTrailPoint(pt)
                delay(400)
            }
        }
    }

    fun pushKmz(file: File): Flow<KmzUploadProgress> = flow {
        _missionExecuteState.value = WaypointExecuteState.UPLOADING
        val parsed = parseWaypointsFromKmzOrFallback(file)
        simWaypoints = parsed.waypoints
        simCruiseHeightMeters = parsed.cruiseHeight
        simCruiseSpeedMps = parsed.cruiseSpeed
        simMissionName = file.nameWithoutExtension
        _activeWaypoints.value = parsed.waypoints
        _flightTrail.value = listOf(_telemetry.value.location ?: homeLocation)

        for (step in 1..6) {
            delay(180)
            val pct = (step * 100.0 / 6.0).coerceAtMost(100.0)
            emit(KmzUploadProgress(pct, completed = step == 6))
        }
        _missionExecuteState.value = WaypointExecuteState.READY
    }

    fun startMission(missionName: String): AppResult<Unit> {
        if (simWaypoints.isEmpty()) {
            return AppResult.Failure(AppError.Validation("ROUTE_EMPTY", "未加载航线航点"))
        }
        manualFlightJob?.cancel()
        missionJob?.cancel()
        isPaused = false
        currentWpTargetIdx = 0
        simMissionName = missionName
        _missionExecuteState.value = WaypointExecuteState.PREPARING

        missionJob = scope.launch {
            delay(350)
            // Phase 1: Motors on + vertical climb until physical liftoff (isFlying = true)
            _telemetry.value = _telemetry.value.copy(motorsOn = true)
            delay(450)
            var alt = _telemetry.value.relativeAltitude.meters
            val climbTarget = simCruiseHeightMeters.coerceIn(30.0, 200.0)
            while (isActive && alt < climbTarget) {
                if (isPaused) {
                    delay(200)
                    continue
                }
                alt = (alt + 18.0).coerceAtMost(climbTarget)
                val cur = _telemetry.value
                _telemetry.value = cur.copy(
                    motorsOn = true,
                    isFlying = true,
                    relativeAltitude = RelativeHeightMeters(alt),
                    velocityZ = -4.5,
                    laserMeasure = computeSimLaser(cur.location, alt, cur.gimbalPitchDegrees, cur.gimbalYawDegrees)
                )
                delay(250)
            }

            // Phase 2: Waypoint execution loop
            _missionExecuteState.value = WaypointExecuteState.EXECUTING
            while (isActive && currentWpTargetIdx < simWaypoints.size) {
                if (isPaused) {
                    delay(200)
                    continue
                }
                val target = simWaypoints[currentWpTargetIdx]
                _executingInfo.value = WaylineExecutingSnapshot(
                    missionFileName = simMissionName,
                    waylineId = 0,
                    currentWaypointIndex = currentWpTargetIdx
                )

                val cur = _telemetry.value
                val curLoc = cur.location ?: homeLocation
                val dist = curLoc.distanceMetersTo(target)
                val stepMeters = (simCruiseSpeedMps * 0.25).coerceAtLeast(3.0)

                if (dist <= stepMeters * 1.4) {
                    _telemetry.value = cur.copy(
                        location = target,
                        velocityX = 0.0,
                        velocityY = 0.0,
                        velocityZ = 0.0,
                        laserMeasure = computeSimLaser(target, cur.relativeAltitude.meters, cur.gimbalPitchDegrees, cur.gimbalYawDegrees)
                    )
                    appendTrailPoint(target)
                    currentWpTargetIdx++
                    delay(350)
                } else {
                    val fraction = stepMeters / dist
                    val nextLat = curLoc.latitude + (target.latitude - curLoc.latitude) * fraction
                    val nextLon = curLoc.longitude + (target.longitude - curLoc.longitude) * fraction
                    val nextPt = Wgs84Point(nextLat, nextLon)
                    val bearing = curLoc.bearingDegreesTo(target)
                    val rad = Math.toRadians(bearing)
                    _telemetry.value = cur.copy(
                        location = nextPt,
                        yawDegrees = bearing,
                        gimbalYawDegrees = bearing,
                        pitchDegrees = -4.5,
                        rollDegrees = 1.2,
                        velocityX = simCruiseSpeedMps * cos(rad),
                        velocityY = simCruiseSpeedMps * sin(rad),
                        velocityZ = 0.0,
                        batteryPercent = (cur.batteryPercent ?: 94).let {
                            if (currentWpTargetIdx > 0 && Math.random() < 0.05) (it - 1).coerceAtLeast(15) else it
                        },
                        laserMeasure = computeSimLaser(nextPt, cur.relativeAltitude.meters, cur.gimbalPitchDegrees, bearing)
                    )
                    appendTrailPoint(nextPt)
                    delay(250)
                }
            }

            if (isActive && currentWpTargetIdx >= simWaypoints.size) {
                _missionExecuteState.value = WaypointExecuteState.FINISHED
                _telemetry.value = _telemetry.value.copy(
                    pitchDegrees = 0.0,
                    rollDegrees = 0.0,
                    velocityX = 0.0,
                    velocityY = 0.0,
                    velocityZ = 0.0
                )
                Timber.i("Simulated mission %s finished all %d waypoints", simMissionName, simWaypoints.size)
            }
        }
        return AppResult.Success(Unit)
    }

    fun pauseMission(): AppResult<Unit> {
        isPaused = true
        _missionExecuteState.value = WaypointExecuteState.INTERRUPTED
        _telemetry.value = _telemetry.value.copy(velocityX = 0.0, velocityY = 0.0, velocityZ = 0.0, pitchDegrees = 0.0)
        return AppResult.Success(Unit)
    }

    fun resumeMission(): AppResult<Unit> {
        isPaused = false
        _missionExecuteState.value = WaypointExecuteState.EXECUTING
        return AppResult.Success(Unit)
    }

    fun stopMission(): AppResult<Unit> {
        isPaused = false
        missionJob?.cancel()
        manualFlightJob?.cancel()
        _missionExecuteState.value = WaypointExecuteState.IDLE
        _executingInfo.value = WaylineExecutingSnapshot()
        _telemetry.value = _telemetry.value.copy(
            velocityX = 0.0,
            velocityY = 0.0,
            velocityZ = 0.0,
            pitchDegrees = 0.0,
            rollDegrees = 0.0
        )
        return AppResult.Success(Unit)
    }

    fun triggerPhysicalTakeover() {
        isPaused = true
        _missionExecuteState.value = WaypointExecuteState.INTERRUPTED
        _executingInfo.value = _executingInfo.value.copy(interruptReason = "飞手拨动遥控器物理档位杆接管")
        _telemetry.value = _telemetry.value.copy(
            velocityX = 0.0,
            velocityY = 0.0,
            velocityZ = 0.0,
            flightModeName = "GPS_SPORT"
        )
    }

    fun returnHomeAndLand() {
        missionJob?.cancel()
        manualFlightJob?.cancel()
        scope.launch {
            _missionExecuteState.value = WaypointExecuteState.RETURN_TO_START_POINT
            delay(800)
            _telemetry.value = _telemetry.value.copy(
                location = homeLocation,
                relativeAltitude = RelativeHeightMeters(0.0),
                motorsOn = false,
                isFlying = false,
                velocityX = 0.0,
                velocityY = 0.0,
                velocityZ = 0.0,
                pitchDegrees = 0.0,
                rollDegrees = 0.0
            )
            _missionExecuteState.value = WaypointExecuteState.IDLE
            _activeWaypoints.value = emptyList()
        }
    }

    fun resetToGroundHome() {
        missionJob?.cancel()
        manualFlightJob?.cancel()
        _missionExecuteState.value = WaypointExecuteState.IDLE
        _executingInfo.value = WaylineExecutingSnapshot()
        _activeWaypoints.value = emptyList()
        _telemetry.value = _telemetry.value.copy(
            location = homeLocation,
            relativeAltitude = RelativeHeightMeters(0.0),
            motorsOn = false,
            isFlying = false,
            velocityX = 0.0,
            velocityY = 0.0,
            velocityZ = 0.0,
            pitchDegrees = 0.0,
            rollDegrees = 0.0
        )
    }

    fun startLive(config: LiveConfig): AppResult<Unit> {
        _liveState.value = LiveState(
            isStreaming = true,
            rtmpUrl = config.rtmpUrl,
            fps = 30,
            vbps = if (config.autoBitrate) 2_400_000 else config.manualBitrateBps
        )
        return AppResult.Success(Unit)
    }

    fun stopLive(): AppResult<Unit> {
        _liveState.value = LiveState(isStreaming = false)
        return AppResult.Success(Unit)
    }

    fun startRealtimeSpeak(): AppResult<Unit> {
        _megaphoneState.value = _megaphoneState.value.copy(
            isSpeakingRealtime = true,
            isPlaying = false,
            workModeLabel = "实时喊话",
            statusText = "实时喊话广播中 (Opus 推流)"
        )
        return AppResult.Success(Unit)
    }

    fun stopRealtimeSpeak(): AppResult<Unit> {
        _megaphoneState.value = _megaphoneState.value.copy(
            isSpeakingRealtime = false,
            statusText = "就绪"
        )
        return AppResult.Success(Unit)
    }

    fun pushRecordedAudio(clipName: String): Flow<Int> = flow {
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = true,
            uploadProgress = 0,
            activeClipName = clipName,
            workModeLabel = "录音文件",
            statusText = "正在向喊话器上传音频: $clipName"
        )
        for (p in listOf(20, 45, 70, 90, 100)) {
            delay(160)
            _megaphoneState.value = _megaphoneState.value.copy(uploadProgress = p)
            emit(p)
        }
        val modeDesc = if (_megaphoneState.value.playModeLoop) "循环播放" else "单次播放"
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = false,
            isPlaying = true,
            statusText = "正在${modeDesc}: $clipName"
        )
    }

    fun pushTtsText(text: String): Flow<Int> = flow {
        val clean = text.trim()
        if (clean.isEmpty()) {
            throw IllegalArgumentException("TTS 文本不能为空")
        }
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = true,
            uploadProgress = 0,
            activeClipName = "TTS: ${clean.take(12)}",
            workModeLabel = "TTS 文字",
            statusText = "正在上传 TTS 语音播报..."
        )
        for (p in listOf(35, 75, 100)) {
            delay(140)
            _megaphoneState.value = _megaphoneState.value.copy(uploadProgress = p)
            emit(p)
        }
        val modeDesc = if (_megaphoneState.value.playModeLoop) "循环播放" else "单次播放"
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = false,
            isPlaying = true,
            statusText = "正在${modeDesc} TTS 播报"
        )
    }

    fun setMegaphoneVolume(volume: Int): AppResult<Unit> {
        val clamped = volume.coerceIn(0, 100)
        _megaphoneState.value = _megaphoneState.value.copy(
            volume = clamped,
            statusText = "音量已调整为 $clamped%"
        )
        return AppResult.Success(Unit)
    }

    fun setMegaphonePlayModeLoop(loop: Boolean): AppResult<Unit> {
        _megaphoneState.value = _megaphoneState.value.copy(
            playModeLoop = loop,
            statusText = if (loop) "播放模式：循环" else "播放模式：单次"
        )
        return AppResult.Success(Unit)
    }

    fun startMegaphonePlay(): AppResult<Unit> {
        val st = _megaphoneState.value
        val clip = st.activeClipName ?: "当前音频"
        _megaphoneState.value = st.copy(
            isPlaying = true,
            statusText = if (st.playModeLoop) "正在循环播放: $clip" else "正在单次播放: $clip"
        )
        return AppResult.Success(Unit)
    }

    fun cancelMegaphoneUpload(): AppResult<Unit> {
        _megaphoneState.value = _megaphoneState.value.copy(
            isUploadingFile = false,
            uploadProgress = 0,
            statusText = "已取消上传"
        )
        return AppResult.Success(Unit)
    }

    fun stopMegaphonePlay(): AppResult<Unit> {
        _megaphoneState.value = _megaphoneState.value.copy(
            isPlaying = false,
            isSpeakingRealtime = false,
            isUploadingFile = false,
            statusText = "已停止播放"
        )
        return AppResult.Success(Unit)
    }

    fun emitRcButtonC1() {
        recenterGimbal()
        _rcButtonEvents.tryEmit(RcButtonEvent.C1_RECENTER)
    }

    private fun appendTrailPoint(point: Wgs84Point) {
        val list = _flightTrail.value
        val last = list.lastOrNull()
        if (last == null || last.distanceMetersTo(point) > 4.0) {
            _flightTrail.value = (list + point).takeLast(180)
        }
    }

    private fun computeSimLaser(
        aircraftLoc: Wgs84Point?,
        relHeight: Double,
        gimbalPitchDeg: Double,
        gimbalYawDeg: Double
    ): LaserMeasureState {
        if (aircraftLoc == null || relHeight <= 1.0 || gimbalPitchDeg > -5.0) {
            return LaserMeasureState(isValid = false)
        }
        val depRad = Math.toRadians(abs(gimbalPitchDeg).coerceAtLeast(5.0))
        val slant = (relHeight / sin(depRad)).coerceIn(5.0, 1500.0)
        val horiz = slant * cos(depRad)
        val angDist = horiz / 6_371_000.0
        val lat1 = Math.toRadians(aircraftLoc.latitude)
        val lon1 = Math.toRadians(aircraftLoc.longitude)
        val brng = Math.toRadians(((gimbalYawDeg % 360.0) + 360.0) % 360.0)
        val lat2 = kotlin.math.asin(sin(lat1) * cos(angDist) + cos(lat1) * sin(angDist) * cos(brng))
        val lon2 = lon1 + kotlin.math.atan2(sin(brng) * sin(angDist) * cos(lat1), cos(angDist) - sin(lat1) * sin(lat2))
        return LaserMeasureState(
            isValid = true,
            distanceMeters = slant,
            targetLocation = Wgs84Point(Math.toDegrees(lat2), Math.toDegrees(lon2))
        )
    }

    private data class ParsedKmzWaypoints(
        val waypoints: List<Wgs84Point>,
        val cruiseHeight: Double,
        val cruiseSpeed: Double
    )

    private fun parseWaypointsFromKmzOrFallback(file: File): ParsedKmzWaypoints {
        val pts = mutableListOf<Wgs84Point>()
        var height = 120.0
        var speed = 10.0
        runCatching {
            ZipFile(file).use { zip ->
                val entry = zip.getEntry("wpmz/waylines.wpml") ?: zip.getEntry("wpmz/template.kml")
                if (entry != null) {
                    val xml = zip.getInputStream(entry).bufferedReader().readText()
                    val coordRegex = Regex("<coordinates>\\s*([-0-9.]+),([-0-9.]+)")
                    coordRegex.findAll(xml).forEach { match ->
                        val lon = match.groupValues[1].toDoubleOrNull()
                        val lat = match.groupValues[2].toDoubleOrNull()
                        if (lat != null && lon != null) {
                            Wgs84Point(lat, lon).takeIf { it.isValid() }?.let { pts.add(it) }
                        }
                    }
                    Regex("<wpml:autoFlightSpeed>([0-9.]+)</wpml:autoFlightSpeed>").find(xml)
                        ?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { speed = it }
                    Regex("<wpml:globalHeight>([0-9.]+)</wpml:globalHeight>").find(xml)
                        ?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { height = it }
                }
            }
        }
        if (pts.isEmpty()) {
            pts.addAll(
                listOf(
                    Wgs84Point(34.2018, 108.8224),
                    Wgs84Point(34.2042, 108.8251),
                    Wgs84Point(34.2022, 108.8270)
                )
            )
        }
        return ParsedKmzWaypoints(pts, height, speed)
    }
}
