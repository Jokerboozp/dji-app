package com.dji.fireops.domain.port

import com.dji.fireops.domain.model.ActiveSessionSnapshot
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.FireTarget
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.PendingOrderSyncItem
import com.dji.fireops.domain.model.RouteDetail
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.WaylineSpec
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.network.mqtt.DeviceStatusPayload
import com.dji.fireops.network.mqtt.EmqxConnectionState
import com.dji.fireops.network.mqtt.MediaAckPayload
import com.dji.fireops.network.mqtt.MediaStatusPayload
import com.dji.fireops.network.mqtt.RemoteCommandAckPayload
import com.dji.fireops.network.mqtt.TelemetryPayload
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface PreferencesPort {
    val config: StateFlow<AppConfig>
    val cachedRcSn: StateFlow<String?>
    suspend fun currentConfigSnapshot(): AppConfig
    suspend fun updateConfig(transform: (AppConfig) -> AppConfig)
    suspend fun resetDefaults()
    suspend fun saveCachedRcSn(sn: String)
    suspend fun saveActiveSession(snapshot: ActiveSessionSnapshot?)
    suspend fun getActiveSession(): ActiveSessionSnapshot?
}

interface NetworkConnectivityPort {
    val isNetworkAvailable: StateFlow<Boolean>
    val networkRecovered: SharedFlow<Unit>
}

interface StoragePort {
    fun audioDir(): File
    fun cleanupExpiredFiles(maxLogAgeDays: Long = 14, maxArtifactAgeDays: Long = 7)
}

interface PendingSyncPort {
    val pendingItems: StateFlow<List<PendingOrderSyncItem>>
    suspend fun enqueue(item: PendingOrderSyncItem)
    suspend fun remove(orderId: String)
}

interface OrderGatewayPort {
    suspend fun getTaskOrderList(rcSn: String): AppResult<List<TaskOrder>>
    suspend fun getRouteById(routeId: String): AppResult<RouteDetail>
    suspend fun updatePilotInfo(orderId: String, pilotId: String): AppResult<Unit>
    suspend fun markOrderExecuting(orderId: String): AppResult<Unit>
    suspend fun endOrder(request: EndOrderRequest, simulateOfflineFailure: Boolean = false): AppResult<Unit>
    suspend fun newFlight(
        orderId: String,
        firePoint: Wgs84Point? = null,
        flightSpeedMps: Double? = null,
        peakInfo: PeakInfo? = null
    ): AppResult<Unit>
    suspend fun getTargets(orderId: String): AppResult<List<FireTarget>>
    suspend fun addTarget(orderId: String, point: Wgs84Point): AppResult<Unit>
    suspend fun getDictData(dictType: String): AppResult<List<DictItem>>
    suspend fun uploadAlarmImageAndSubmit(
        imageFile: File,
        orderId: String,
        manualTypeValue: String,
        targetPoint: Wgs84Point
    ): AppResult<Unit>
    suspend fun uploadKmlRoute(
        kmlFile: File,
        routeName: String,
        orderId: String,
        waypointsForDemo: List<Wgs84Point>
    ): AppResult<Unit>
}

interface KmzGeneratorPort {
    fun generateKmz(spec: WaylineSpec): AppResult<File>
}

interface EmqxPort {
    val connectionState: StateFlow<EmqxConnectionState>
    val incomingCommands: SharedFlow<String>
    val incomingPtz: SharedFlow<String>
    val incomingAudioCommands: SharedFlow<String>
    val incomingLiveCommands: SharedFlow<String>
    fun connectOrUpdate(rcSn: String, config: AppConfig)
    fun disconnectAndTriggerWillPreview()
    fun publishStatus(payload: DeviceStatusPayload)
    fun publishTelemetry(payload: TelemetryPayload)
    fun publishCommandAck(ack: RemoteCommandAckPayload)
    fun publishAudioAck(ack: MediaAckPayload)
    fun publishLiveAck(ack: MediaAckPayload)
    fun publishMediaStatus(payload: MediaStatusPayload)
}
