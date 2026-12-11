package com.dji.fireops.network.mqtt

import kotlinx.serialization.Serializable

object EmqxTopics {
    fun status(rcSn: String) = "uav/$rcSn/status"
    fun telemetry(rcSn: String) = "uav/$rcSn/telemetry"
    fun cmd(rcSn: String) = "uav/$rcSn/cmd"
    fun cmdAck(rcSn: String) = "uav/$rcSn/cmd/ack"
    fun ptz(rcSn: String) = "uav/$rcSn/ptz"
}

enum class DeviceStateEnum {
    OFFLINE,
    IDLE,
    PREPARING,
    UPLOADING_KMZ,
    EXECUTING,
    PAUSED,
    MANUAL_TAKEOVER,
    FINISHED,
    ENDING
}

enum class RemoteCommandType {
    TAKEOFF,
    PAUSE,
    RESUME,
    STOP,
    RTH,
    UNKNOWN
}

enum class CmdAckPhase {
    ACCEPTED,
    PROGRESS,
    COMPLETED,
    REJECTED,
    FAILED
}

object CmdAckCode {
    const val OK = "OK"
    const val CMD_EXPIRED = "CMD_EXPIRED"
    const val DUPLICATE_REQ = "DUPLICATE_REQ"
    const val AIRCRAFT_DISCONNECTED = "AIRCRAFT_DISCONNECTED"
    const val NO_GPS = "NO_GPS"
    const val MISSION_BUSY = "MISSION_BUSY"
    const val ORDER_NOT_FOUND = "ORDER_NOT_FOUND"
    const val ROUTE_INVALID = "ROUTE_INVALID"
    const val AIRSPACE_UNAPPROVED = "AIRSPACE_UNAPPROVED"
    const val PILOT_REJECTED = "PILOT_REJECTED"
    const val NO_PILOT = "NO_PILOT"
    const val TAKEOFF_TIMEOUT = "TAKEOFF_TIMEOUT"
    const val DJI_SDK_ERROR = "DJI_SDK_ERROR"
    const val UNKNOWN_CMD = "UNKNOWN_CMD"
    const val INVALID_PAYLOAD = "INVALID_PAYLOAD"
}

@Serializable
data class DeviceStatusPayload(
    val online: Boolean,
    val aircraftConnected: Boolean,
    val motorsOn: Boolean,
    val isFlying: Boolean,
    val model: String? = null,
    val droneCode: String? = null,
    val orderId: String? = null,
    val sortieMode: String? = null,
    val state: String,
    val liveStreaming: Boolean,
    val ts: Long
)

@Serializable
data class TelemetryPayload(
    val d: String,
    val m: Int = 2,
    val lng: Long,
    val lat: Long,
    val rAlt: Int,
    val alt: Int,
    val yaw: Int,
    val pit: Int,
    val rol: Int,
    val vx: Int,
    val vy: Int,
    val vz: Int,
    val bat: Int? = null,
    val wp: Int? = null,
    val ts: Long
)

@Serializable
data class RemoteCommandPayload(
    val reqId: String = "",
    val cmd: String = "",
    val orderId: String? = null,
    val routeId: String? = null,
    val ts: Long = 0L
)

@Serializable
data class RemoteCommandAckPayload(
    val reqId: String,
    val cmd: String,
    val phase: String,
    val ok: Boolean,
    val code: String,
    val msg: String,
    val progress: Int? = null,
    val ts: Long
)

@Serializable
data class RemotePtzPayload(
    val act: String = "",
    val dir: String? = null,
    val speed: Double? = null,
    val focal: Double? = null
)

enum class EmqxConnectionState(val label: String) {
    DISCONNECTED("未连接"),
    CONNECTING("连接中"),
    CONNECTED("在线 (MQTT 5.0)"),
    SANDBOX_LOOPBACK("本地EMQX沙盒在线"),
    ERROR("连接异常")
}

data class EmqxExchangeLog(
    val timestampMs: Long,
    val direction: String, // "PUB" or "SUB"
    val topic: String,
    val qos: Int,
    val payloadPreview: String
)
