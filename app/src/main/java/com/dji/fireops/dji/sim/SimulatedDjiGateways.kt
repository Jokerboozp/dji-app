package com.dji.fireops.dji.sim

import android.content.Context
import com.dji.fireops.domain.port.PreferencesPort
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
import com.dji.fireops.dji.SdkState
import com.dji.fireops.dji.WaylineExecutingSnapshot
import com.dji.fireops.dji.WaypointExecuteState
import com.dji.fireops.dji.WaypointGateway
import com.dji.fireops.domain.model.AppResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SimulatedDjiSdkGateway @Inject constructor(
    private val engine: SimulationFlightEngine
) : DjiSdkGateway {
    override val sdkState: StateFlow<SdkState> = engine.sdkState
    override val productState: StateFlow<ProductState> = engine.productState

    override fun initializeAndRegister(context: Context) = Unit
    override suspend fun retryRegister(): AppResult<Unit> = AppResult.Success(Unit)
}

@Singleton
class SimulatedAircraftGateway @Inject constructor(
    private val engine: SimulationFlightEngine,
    private val preferences: PreferencesPort
) : AircraftGateway {
    override val telemetrySnapshot: StateFlow<AircraftTelemetrySnapshot> = engine.telemetry
    override val rcButtonEvents: Flow<RcButtonEvent> = engine.rcButtonEvents

    override suspend fun remoteControllerSerialNumber(): AppResult<String> {
        val sn = preferences.config.value.mockRcSn.ifBlank { "RC-SIM-001" }
        preferences.saveCachedRcSn(sn)
        return AppResult.Success(sn)
    }

    override suspend fun gimbalRotateBySpeed(pitchSpeed: Double, yawSpeed: Double): AppResult<Unit> {
        engine.rotateGimbal(pitchSpeed, yawSpeed)
        return AppResult.Success(Unit)
    }

    override suspend fun cameraZoom(focalFactor: Double): AppResult<Unit> {
        engine.setZoom(focalFactor)
        return AppResult.Success(Unit)
    }

    override suspend fun gimbalRecenter(): AppResult<Unit> {
        engine.recenterGimbal()
        return AppResult.Success(Unit)
    }

    override suspend fun triggerReturnToHome(): AppResult<Unit> {
        engine.returnHomeAndLand()
        return AppResult.Success(Unit)
    }
}

@Singleton
class SimulatedCameraStreamGateway @Inject constructor(
    private val engine: SimulationFlightEngine
) : CameraStreamGateway {
    override val availableCameras: StateFlow<List<CameraIndexCompat>> = engine.availableCameras
    override val primarySource: StateFlow<CameraStreamSource> = engine.primarySource
    override val secondarySource: StateFlow<CameraStreamSource?> = engine.secondarySource

    override fun swapPrimaryAndSecondary() = engine.swapCameras()
    override fun cyclePrimaryLens() = engine.cyclePrimaryLens()
}

@Singleton
class SimulatedWaypointGateway @Inject constructor(
    private val engine: SimulationFlightEngine
) : WaypointGateway {
    override val missionExecuteState: StateFlow<WaypointExecuteState> = engine.missionExecuteState
    override val executingWaylineInfo: StateFlow<WaylineExecutingSnapshot> = engine.executingInfo

    override fun pushKmz(file: File): Flow<KmzUploadProgress> = engine.pushKmz(file)
    override suspend fun startMission(missionName: String): AppResult<Unit> = engine.startMission(missionName)
    override suspend fun pauseMission(): AppResult<Unit> = engine.pauseMission()
    override suspend fun resumeMission(): AppResult<Unit> = engine.resumeMission()
    override suspend fun stopMission(missionName: String): AppResult<Unit> = engine.stopMission()
}

@Singleton
class SimulatedLiveStreamGateway @Inject constructor(
    private val engine: SimulationFlightEngine
) : LiveStreamGateway {
    override val liveState: StateFlow<LiveState> = engine.liveState
    override suspend fun startLive(config: LiveConfig): AppResult<Unit> = engine.startLive(config)
    override suspend fun stopLive(): AppResult<Unit> = engine.stopLive()
}

@Singleton
class SimulatedMegaphoneGateway @Inject constructor(
    private val engine: SimulationFlightEngine
) : MegaphoneGateway {
    override val megaphoneState: StateFlow<MegaphoneState> = engine.megaphoneState
    override suspend fun startRealtimeSpeak(): AppResult<Unit> = engine.startRealtimeSpeak()
    override suspend fun stopRealtimeSpeak(): AppResult<Unit> = engine.stopRealtimeSpeak()
    override fun pushRecordedAudio(file: File, clipName: String): Flow<Int> = engine.pushRecordedAudio(clipName)
    override fun pushTtsText(text: String): Flow<Int> = engine.pushTtsText(text)
    override suspend fun setVolume(volume: Int): AppResult<Unit> = engine.setMegaphoneVolume(volume)
    override suspend fun setPlayModeLoop(loop: Boolean): AppResult<Unit> = engine.setMegaphonePlayModeLoop(loop)
    override suspend fun startPlay(): AppResult<Unit> = engine.startMegaphonePlay()
    override suspend fun stopPlay(): AppResult<Unit> = engine.stopMegaphonePlay()
    override suspend fun cancelUpload(): AppResult<Unit> = engine.cancelMegaphoneUpload()
}
