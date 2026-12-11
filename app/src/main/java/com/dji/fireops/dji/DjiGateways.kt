package com.dji.fireops.dji

import android.content.Context
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.LaserMeasureState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

enum class SdkInitPhase {
    UNINITIALIZED,
    INITIALIZING,
    INITIALIZED_UNREGISTERED,
    REGISTERED,
    ERROR
}

data class SdkState(
    val phase: SdkInitPhase = SdkInitPhase.UNINITIALIZED,
    val sdkVersion: String = "5.17.0",
    val detail: String = "等待初始化"
)

data class ProductState(
    val connected: Boolean = false,
    val productId: Int = -1,
    val modelName: String = "未连接"
)

enum class CameraIndexCompat(val label: String) {
    PRIMARY("主云台相机"),
    SECONDARY("副视场相机"),
    FPV("FPV 广角"),
    UNKNOWN("未知相机")
}

data class CameraStreamSource(
    val index: CameraIndexCompat,
    val lensName: String,
    val displayName: String,
    val zoomRatio: Double = 1.0
)

enum class RcButtonEvent {
    C1_RECENTER,
    C2_ACTION
}

enum class WaypointExecuteState {
    DISCONNECTED,
    IDLE,
    READY,
    UPLOADING,
    PREPARING,
    EXECUTING,
    INTERRUPTED,
    FINISHED,
    RETURN_TO_START_POINT,
    UNKNOWN
}

data class WaylineExecutingSnapshot(
    val missionFileName: String = "",
    val waylineId: Int = 0,
    val currentWaypointIndex: Int? = null,
    val interruptReason: String? = null
)

data class KmzUploadProgress(
    val progressPercent: Double,
    val completed: Boolean
)

data class AircraftTelemetrySnapshot(
    val connected: Boolean = false,
    val modelName: String = "未连接",
    val location: Wgs84Point? = null,
    val relativeAltitude: RelativeHeightMeters = RelativeHeightMeters(0.0),
    val takeoffAltitudeAsl: AslAltitudeMeters? = null,
    val yawDegrees: Double = 0.0,
    val pitchDegrees: Double = 0.0,
    val rollDegrees: Double = 0.0,
    val velocityX: Double = 0.0,
    val velocityY: Double = 0.0,
    val velocityZ: Double = 0.0,
    val batteryPercent: Int? = null,
    val gpsSatellites: Int = 0,
    val rtkConnected: Boolean = false,
    val motorsOn: Boolean = false,
    val isFlying: Boolean = false,
    val gimbalPitchDegrees: Double = -35.0,
    val gimbalYawDegrees: Double = 0.0,
    val gimbalRollDegrees: Double = 0.0,
    val laserMeasure: LaserMeasureState = LaserMeasureState(isValid = false),
    val zoomRatio: Double = 1.0,
    val flightModeName: String = ""
)

data class LiveConfig(
    val rtmpUrl: String,
    val qualityCode: Int,
    val autoBitrate: Boolean,
    val manualBitrateBps: Int,
    val cameraIndex: CameraIndexCompat = CameraIndexCompat.PRIMARY
)

data class LiveState(
    val isStreaming: Boolean = false,
    val rtmpUrl: String? = null,
    val fps: Int = 0,
    val vbps: Int = 0,
    val lastError: String? = null
)

data class MegaphoneState(
    val connected: Boolean = false,
    val isSpeakingRealtime: Boolean = false,
    val isUploadingFile: Boolean = false,
    val uploadProgress: Int = 0,
    val isPlaying: Boolean = false,
    val activeClipName: String? = null,
    val volume: Int = 60,
    val playModeLoop: Boolean = false,
    val isRecordingClip: Boolean = false,
    val workModeLabel: String = "实时喊话",
    val statusText: String = "就绪"
)

interface DjiSdkGateway {
    val sdkState: StateFlow<SdkState>
    val productState: StateFlow<ProductState>
    fun initializeAndRegister(context: Context)
    suspend fun retryRegister(): AppResult<Unit>
}

interface AircraftGateway {
    val telemetrySnapshot: StateFlow<AircraftTelemetrySnapshot>
    val rcButtonEvents: Flow<RcButtonEvent>
    suspend fun remoteControllerSerialNumber(): AppResult<String>
    suspend fun gimbalRotateBySpeed(pitchSpeed: Double, yawSpeed: Double): AppResult<Unit>
    suspend fun cameraZoom(focalFactor: Double): AppResult<Unit>
    suspend fun gimbalRecenter(): AppResult<Unit>
    suspend fun triggerReturnToHome(): AppResult<Unit>
}

interface CameraStreamGateway {
    val availableCameras: StateFlow<List<CameraIndexCompat>>
    val primarySource: StateFlow<CameraStreamSource>
    val secondarySource: StateFlow<CameraStreamSource?>
    fun swapPrimaryAndSecondary()
    fun cyclePrimaryLens()
}

interface WaypointGateway {
    val missionExecuteState: StateFlow<WaypointExecuteState>
    val executingWaylineInfo: StateFlow<WaylineExecutingSnapshot>
    fun pushKmz(file: File): Flow<KmzUploadProgress>
    suspend fun startMission(missionName: String): AppResult<Unit>
    suspend fun pauseMission(): AppResult<Unit>
    suspend fun resumeMission(): AppResult<Unit>
    suspend fun stopMission(missionName: String): AppResult<Unit>
}

interface LiveStreamGateway {
    val liveState: StateFlow<LiveState>
    suspend fun startLive(config: LiveConfig): AppResult<Unit>
    suspend fun stopLive(): AppResult<Unit>
}

interface MegaphoneGateway {
    val megaphoneState: StateFlow<MegaphoneState>
    suspend fun startRealtimeSpeak(): AppResult<Unit>
    suspend fun startRemoteRealtimeSpeak(): AppResult<Unit> = startRealtimeSpeak()
    fun pushRemotePcm16(frame: ByteArray) = Unit
    suspend fun stopRealtimeSpeak(): AppResult<Unit>
    fun pushRecordedAudio(file: File, clipName: String): Flow<Int>
    fun pushTtsText(text: String): Flow<Int>
    suspend fun setVolume(volume: Int): AppResult<Unit>
    suspend fun setPlayModeLoop(loop: Boolean): AppResult<Unit>
    suspend fun startPlay(): AppResult<Unit>
    suspend fun stopPlay(): AppResult<Unit>
    suspend fun cancelUpload(): AppResult<Unit>
}
