package com.dji.fireops.feature.remote

import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.port.EmqxPort
import com.dji.fireops.domain.port.PreferencesPort
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.network.mqtt.CmdAckCode
import com.dji.fireops.network.mqtt.CmdAckPhase
import com.dji.fireops.network.mqtt.RemoteCommandAckPayload
import com.dji.fireops.network.mqtt.RemoteCommandPayload
import com.dji.fireops.network.mqtt.RemoteCommandType
import com.dji.fireops.network.mqtt.RemotePtzPayload
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

data class PendingRemoteTakeoffPrompt(
    val reqId: String,
    val orderId: String,
    val routeId: String?,
    val deferred: CompletableDeferred<Boolean>
)

data class RemoteCmdHistoryEntry(
    val timestampMs: Long,
    val reqId: String,
    val cmd: String,
    val phase: String,
    val code: String,
    val msg: String
)

/**
 * Coordinates EMQX downlink flight commands (uav/{rcSn}/cmd -> uav/{rcSn}/cmd/ack)
 * cleanly without blocking emergency STOP/PAUSE/RTH behind in-progress TAKEOFF,
 * plus conflated low-latency PTZ/Zoom control with auto-stop safety watchdog.
 */
@Singleton
class RemoteCommandCoordinator @Inject constructor(
    private val emqxClientManager: EmqxPort,
    private val missionOrchestrator: MissionOrchestrator,
    private val aircraftGateway: AircraftGateway,
    private val preferences: PreferencesPort,
    private val json: Json
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val processedReqIds = LinkedHashSet<String>()
    private val reqLock = Any()

    private val _takeoffConfirmPrompts = MutableSharedFlow<PendingRemoteTakeoffPrompt>(extraBufferCapacity = 4)
    val takeoffConfirmPrompts: SharedFlow<PendingRemoteTakeoffPrompt> = _takeoffConfirmPrompts.asSharedFlow()

    private val _cmdHistory = MutableStateFlow<List<RemoteCmdHistoryEntry>>(emptyList())
    val cmdHistory: StateFlow<List<RemoteCmdHistoryEntry>> = _cmdHistory.asStateFlow()

    private val ptzChannel = Channel<String>(Channel.CONFLATED)
    private var ptzStopWatchdogJob: Job? = null

    init {
        scope.launch {
            emqxClientManager.incomingCommands.collect { raw ->
                // Launch asynchronously so emergency STOP/PAUSE/RTH never wait behind a 20s+ TAKEOFF
                scope.launch {
                    handleRawCommand(raw)
                }
            }
        }
        scope.launch {
            emqxClientManager.incomingPtz.collect { raw ->
                ptzChannel.trySend(raw)
            }
        }
        scope.launch {
            for (raw in ptzChannel) {
                handleRawPtz(raw)
            }
        }
    }

    suspend fun handleRawCommand(rawJson: String, nowMs: Long = System.currentTimeMillis()) {
        val cmdPayload = runCatching { json.decodeFromString<RemoteCommandPayload>(rawJson) }
            .getOrElse { ex ->
                Timber.w(ex, "Invalid EMQX command JSON: %s", rawJson)
                emitAck("unknown", "UNKNOWN", CmdAckPhase.REJECTED, false, CmdAckCode.INVALID_PAYLOAD, "指令 JSON 解析失败")
                return
            }

        val reqId = cmdPayload.reqId.trim()
        val cmdName = cmdPayload.cmd.trim().uppercase()
        if (reqId.isBlank() || cmdName.isBlank()) {
            emitAck(reqId.ifBlank { "missing" }, cmdName.ifBlank { "UNKNOWN" }, CmdAckPhase.REJECTED, false, CmdAckCode.INVALID_PAYLOAD, "缺少 reqId 或 cmd")
            return
        }

        // 15s message staleness guard
        if (cmdPayload.ts <= 0L || abs(nowMs - cmdPayload.ts) > CMD_EXPIRY_WINDOW_MS) {
            emitAck(reqId, cmdName, CmdAckPhase.REJECTED, false, CmdAckCode.CMD_EXPIRED, "指令已超过 15 秒安全有效期，拒绝执行")
            return
        }

        // Idempotency guard
        synchronized(reqLock) {
            if (!processedReqIds.add(reqId)) {
                emitAck(reqId, cmdName, CmdAckPhase.REJECTED, false, CmdAckCode.DUPLICATE_REQ, "重复指令 reqId=$reqId，已忽略")
                return
            }
            if (processedReqIds.size > MAX_REQ_CACHE) {
                processedReqIds.iterator().let { it.next(); it.remove() }
            }
        }

        val cmdType = runCatching { RemoteCommandType.valueOf(cmdName) }.getOrDefault(RemoteCommandType.UNKNOWN)
        when (cmdType) {
            RemoteCommandType.TAKEOFF -> handleTakeoff(reqId, cmdPayload)
            RemoteCommandType.PAUSE -> handleFlightOp(reqId, "PAUSE") { missionOrchestrator.pauseWayline() }
            RemoteCommandType.RESUME -> handleFlightOp(reqId, "RESUME") { missionOrchestrator.resumeWayline() }
            RemoteCommandType.STOP -> handleFlightOp(reqId, "STOP") { missionOrchestrator.stopWayline() }
            RemoteCommandType.RTH -> handleFlightOp(reqId, "RTH") { missionOrchestrator.triggerReturnToHome() }
            RemoteCommandType.UNKNOWN -> {
                emitAck(reqId, cmdName, CmdAckPhase.REJECTED, false, CmdAckCode.UNKNOWN_CMD, "不支持的远程指令: $cmdName")
            }
        }
    }

    private suspend fun handleTakeoff(reqId: String, payload: RemoteCommandPayload) {
        val snap = aircraftGateway.telemetrySnapshot.value
        if (!snap.connected) {
            emitAck(reqId, "TAKEOFF", CmdAckPhase.REJECTED, false, CmdAckCode.AIRCRAFT_DISCONNECTED, "飞机未连接，拒绝起飞")
            return
        }
        val loc = snap.location
        if (loc == null || !loc.isValid()) {
            emitAck(reqId, "TAKEOFF", CmdAckPhase.REJECTED, false, CmdAckCode.NO_GPS, "飞机当前未定位，拒绝执行远程起飞")
            return
        }
        val cur = missionOrchestrator.sessionState.value
        if (cur is SortieSessionState.Active ||
            cur is SortieSessionState.PreparingSortie ||
            cur is SortieSessionState.Ending
        ) {
            emitAck(reqId, "TAKEOFF", CmdAckPhase.REJECTED, false, CmdAckCode.MISSION_BUSY, "当前已有执行中或清理中任务，拒绝并发抢占")
            return
        }
        val orderId = payload.orderId?.trim().orEmpty()
        if (orderId.isBlank()) {
            emitAck(reqId, "TAKEOFF", CmdAckPhase.REJECTED, false, CmdAckCode.ORDER_NOT_FOUND, "缺少 orderId")
            return
        }

        if (preferences.config.value.remoteTakeoffConfirmRequired) {
            if (_takeoffConfirmPrompts.subscriptionCount.value <= 0) {
                emitAck(reqId, "TAKEOFF", CmdAckPhase.REJECTED, false, CmdAckCode.PILOT_REJECTED, "遥控器界面未在前台，无法进行人工起飞确认")
                return
            }
            emitAck(reqId, "TAKEOFF", CmdAckPhase.PROGRESS, true, CmdAckCode.OK, "等待遥控器飞手人工确认 (10s)", progress = 5)
            val deferred = CompletableDeferred<Boolean>()
            _takeoffConfirmPrompts.tryEmit(PendingRemoteTakeoffPrompt(reqId, orderId, payload.routeId, deferred))
            // Safety fail-closed: timeout defaults to false (rejected) unless explicitly approved
            val approved = withTimeoutOrNull(10_500L) { deferred.await() } ?: false
            if (!approved) {
                emitAck(reqId, "TAKEOFF", CmdAckPhase.REJECTED, false, CmdAckCode.PILOT_REJECTED, "遥控器飞手拒绝或超时未确认起飞")
                return
            }
        }

        emitAck(reqId, "TAKEOFF", CmdAckPhase.ACCEPTED, true, CmdAckCode.OK, "已接收远程起飞指令，开始准备架次", progress = 10)
        val res = missionOrchestrator.startRemoteTakeoff(orderId, payload.routeId) { pct, msg ->
            emitAck(reqId, "TAKEOFF", CmdAckPhase.PROGRESS, true, CmdAckCode.OK, msg, progress = pct)
        }
        when (res) {
            is AppResult.Success -> {
                emitAck(
                    reqId = reqId,
                    cmd = "TAKEOFF",
                    phase = CmdAckPhase.COMPLETED,
                    ok = true,
                    code = CmdAckCode.OK,
                    msg = "无人机已离地起飞并开始执行航线",
                    progress = 100
                )
            }
            is AppResult.Failure -> {
                emitAck(
                    reqId = reqId,
                    cmd = "TAKEOFF",
                    phase = CmdAckPhase.FAILED,
                    ok = false,
                    code = mapErrorToAckCode(res.error),
                    msg = res.error.message
                )
            }
        }
    }

    private suspend fun handleFlightOp(
        reqId: String,
        cmdName: String,
        block: suspend () -> AppResult<Unit>
    ) {
        emitAck(reqId, cmdName, CmdAckPhase.ACCEPTED, true, CmdAckCode.OK, "已接收指令 $cmdName", progress = 30)
        when (val res = block()) {
            is AppResult.Success -> {
                emitAck(reqId, cmdName, CmdAckPhase.COMPLETED, true, CmdAckCode.OK, "指令 $cmdName 执行成功", progress = 100)
            }
            is AppResult.Failure -> {
                emitAck(reqId, cmdName, CmdAckPhase.FAILED, false, mapErrorToAckCode(res.error), res.error.message)
            }
        }
    }

    suspend fun handleRawPtz(rawJson: String) {
        val ptz = runCatching { json.decodeFromString<RemotePtzPayload>(rawJson) }.getOrNull() ?: return
        when (ptz.act.uppercase()) {
            "GIMBAL" -> {
                val speed = (ptz.speed ?: DEFAULT_GIMBAL_SPEED).coerceIn(1.0, 60.0)
                when (ptz.dir?.uppercase()) {
                    "UP" -> {
                        aircraftGateway.gimbalRotateBySpeed(speed, 0.0)
                        armPtzStopWatchdog()
                    }
                    "DOWN" -> {
                        aircraftGateway.gimbalRotateBySpeed(-speed, 0.0)
                        armPtzStopWatchdog()
                    }
                    "LEFT" -> {
                        aircraftGateway.gimbalRotateBySpeed(0.0, -speed)
                        armPtzStopWatchdog()
                    }
                    "RIGHT" -> {
                        aircraftGateway.gimbalRotateBySpeed(0.0, speed)
                        armPtzStopWatchdog()
                    }
                    "STOP" -> {
                        ptzStopWatchdogJob?.cancel()
                        aircraftGateway.gimbalRotateBySpeed(0.0, 0.0)
                    }
                    "RECENTER" -> {
                        ptzStopWatchdogJob?.cancel()
                        aircraftGateway.gimbalRecenter()
                    }
                }
            }
            "ZOOM" -> {
                val focal = ptz.focal ?: return
                if (focal.isFinite() && focal >= 1.0) {
                    aircraftGateway.cameraZoom(focal)
                }
            }
        }
    }

    private fun armPtzStopWatchdog() {
        ptzStopWatchdogJob?.cancel()
        ptzStopWatchdogJob = scope.launch {
            delay(PTZ_AUTO_STOP_MS)
            aircraftGateway.gimbalRotateBySpeed(0.0, 0.0)
        }
    }

    private fun mapErrorToAckCode(err: AppError): String = when (err) {
        is AppError.Validation -> err.code
        is AppError.DjiSdk -> CmdAckCode.DJI_SDK_ERROR
        is AppError.Timeout -> CmdAckCode.TAKEOFF_TIMEOUT
        else -> CmdAckCode.DJI_SDK_ERROR
    }

    private fun emitAck(
        reqId: String,
        cmd: String,
        phase: CmdAckPhase,
        ok: Boolean,
        code: String,
        msg: String,
        progress: Int? = null
    ) {
        val ts = System.currentTimeMillis()
        val ack = RemoteCommandAckPayload(
            reqId = reqId,
            cmd = cmd,
            phase = phase.name,
            ok = ok,
            code = code,
            msg = msg,
            progress = progress,
            ts = ts
        )
        emqxClientManager.publishCommandAck(ack)
        val logEntry = RemoteCmdHistoryEntry(
            timestampMs = ts,
            reqId = reqId,
            cmd = cmd,
            phase = phase.name,
            code = code,
            msg = msg
        )
        _cmdHistory.value = (listOf(logEntry) + _cmdHistory.value).take(30)
    }

    companion object {
        const val CMD_EXPIRY_WINDOW_MS = 15_000L
        private const val MAX_REQ_CACHE = 100
        private const val DEFAULT_GIMBAL_SPEED = 10.0
        private const val PTZ_AUTO_STOP_MS = 600L
    }
}
