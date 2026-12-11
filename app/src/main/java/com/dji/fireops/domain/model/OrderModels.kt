package com.dji.fireops.domain.model

import kotlinx.serialization.Serializable

enum class OrderStatus(val raw: String, val label: String, val colorHex: Long) {
    UNEXECUTED("UNEXECUTED", "未执行", 0xFFFFCE54),
    EXECUTING("EXECUTING", "执行中", 0xFF00D3FF),
    ENDED("ENDED", "已结束", 0xFF20A3F5);

    companion object {
        fun fromRaw(raw: String?): OrderStatus = when (raw?.uppercase()) {
            "EXECUTING" -> EXECUTING
            "ENDED" -> ENDED
            else -> UNEXECUTED
        }
    }
}

enum class OrderType(val raw: String?, val label: String) {
    NORMAL(null, "普通巡检"),
    RECON("1", "消防侦查"),
    FIREFIGHTING("2", "消防灭火");

    companion object {
        fun fromRaw(raw: String?): OrderType = when (raw?.trim()) {
            "1" -> RECON
            "2" -> FIREFIGHTING
            else -> NORMAL
        }
    }
}

enum class LoadType(val raw: String, val label: String) {
    CAMERA("0", "直播相机"),
    FIREBALL("4", "灭火弹"),
    WATER_BAG("10", "灭火水袋"),
    OTHER("99", "其他负载");

    companion object {
        fun fromRaw(raw: String?): LoadType = when (raw?.trim()) {
            "0" -> CAMERA
            "4" -> FIREBALL
            "10" -> WATER_BAG
            else -> OTHER
        }
    }
}

data class HlTaskInfo(
    val id: String? = null,
    val type: String? = null,
    val status: String? = null,
    val name: String? = null
)

data class PilotInfo(
    val id: String,
    val name: String,
    val phone: String? = null
)

data class LoadInfo(
    val id: String,
    val loadType: LoadType,
    val rawLoadType: String,
    val name: String,
    val webrtcSecret: String? = null
)

data class RouteSummary(
    val id: String,
    val name: String,
    val geoJson: String? = null,
    val pointCount: Int = 0
)

data class RouteDetail(
    val id: String,
    val name: String,
    val geoJson: String
)

data class TaskOrder(
    val id: String,
    val code: String,
    val name: String,
    val status: OrderStatus,
    val statusName: String,
    val type: OrderType,
    val rawType: String?,
    val droneCode: String,
    val firePoint: Wgs84Point?,
    val pilotInfoList: List<PilotInfo>,
    val loadInfoList: List<LoadInfo>,
    val routeList: List<RouteSummary>,
    val hlTaskInfo: HlTaskInfo?
) {
    fun cameraWeRtcSecret(): String? =
        loadInfoList.firstOrNull { it.loadType == LoadType.CAMERA }?.webrtcSecret
            ?.takeIf { it.isNotBlank() }

    fun hasWaterBagLoad(): Boolean = loadInfoList.any { it.loadType == LoadType.WATER_BAG }

    fun hasFireballLoad(): Boolean = loadInfoList.any { it.loadType == LoadType.FIREBALL }
}

data class FireTarget(
    val id: String,
    val orderId: String,
    val name: String,
    val location: Wgs84Point,
    val createTime: String
)

data class DictItem(
    val dictLabel: String,
    val dictValue: String
)

data class PeakInfo(
    val location: Wgs84Point,
    val peakAltitudeAsl: AslAltitudeMeters
)

data class WaylineSpec(
    val orderId: String,
    val routeId: String,
    val routeName: String,
    val waypoints: List<Wgs84Point>,
    val flightHeight: RelativeHeightMeters,
    val flightSpeedMps: Double,
    val securityTakeOffHeight: RelativeHeightMeters,
    val globalTransitionalSpeed: Double,
    val globalRthHeight: RelativeHeightMeters,
    val flyToWaylineMode: Int,
    val finishAction: Int,
    val rcLostBehavior: Int,
    val rcLostAction: Int
)

data class EndOrderRequest(
    val orderId: String,
    val endStatus: String,
    val endAnomalousReason: String? = null,
    val fireballCount: String? = null,
    val waterBagCount: String? = null
)

@Serializable
data class PendingOrderSyncItem(
    val orderId: String,
    val orderCode: String,
    val endStatus: String,
    val endAnomalousReason: String? = null,
    val fireballCount: String? = null,
    val waterBagCount: String? = null,
    val createdAtMs: Long,
    val lastError: String? = null
)
