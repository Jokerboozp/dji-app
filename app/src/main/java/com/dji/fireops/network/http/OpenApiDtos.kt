package com.dji.fireops.network.http

import kotlinx.serialization.Serializable

@Serializable
data class ApiResponseDto<T>(
    val code: Int? = null,
    val msg: String? = null,
    val data: T? = null
)

@Serializable
data class TaskOrderDto(
    val id: String? = null,
    val code: String? = null,
    val name: String? = null,
    val status: String? = null,
    val statusName: String? = null,
    val type: String? = null,
    val droneCode: String? = null,
    val firePointLongitude: String? = null,
    val firePointLatitude: String? = null,
    val pilotInfoList: List<PilotInfoDto>? = null,
    val loadInfoList: List<LoadInfoDto>? = null,
    val routeList: List<RouteSummaryDto>? = null,
    val hlTaskInfo: HlTaskInfoDto? = null
)

@Serializable
data class HlTaskInfoDto(
    val id: String? = null,
    val type: String? = null,
    val status: String? = null,
    val name: String? = null
)

@Serializable
data class PilotInfoDto(
    val id: String? = null,
    val name: String? = null,
    val phone: String? = null
)

@Serializable
data class LoadInfoDto(
    val id: String? = null,
    val loadType: String? = null,
    val name: String? = null,
    val webrtcSecret: String? = null
)

@Serializable
data class RouteSummaryDto(
    val id: String? = null,
    val name: String? = null,
    val geoJson: String? = null
)

@Serializable
data class RouteDetailDto(
    val id: String? = null,
    val name: String? = null,
    val geoJson: String? = null
)

@Serializable
data class FireTargetDto(
    val id: String? = null,
    val orderId: String? = null,
    val name: String? = null,
    val longitude: String? = null,
    val latitude: String? = null,
    val createTime: String? = null
)

@Serializable
data class DictItemDto(
    val dictLabel: String? = null,
    val dictValue: String? = null
)

@Serializable
data class UploadFileItemDto(
    val id: String? = null,
    val url: String? = null,
    val fileName: String? = null
)

@Serializable
data class UpdatePilotRequestDto(
    val id: String,
    val pilotIds: List<String>
)

@Serializable
data class UpdateOrderStatusRequestDto(
    val id: String,
    val status: String,
    val endStatus: String? = null,
    val endAnomalousReason: String? = null,
    val fireballCount: String? = null,
    val waterBagCount: String? = null
)

@Serializable
data class NewFlightRequestDto(
    val orderId: String,
    val firePointLongitude: String = "",
    val firePointLatitude: String = "",
    val flightSpeed: String = "",
    val maxAltitude: String = "",
    val peakLatitude: String = "",
    val peakLongitude: String = ""
)

@Serializable
data class AddTargetRequestDto(
    val orderId: String,
    val longitude: String,
    val latitude: String,
    val laserRangeDeviation: String = "",
    val elevationDeviation: String = ""
)

@Serializable
data class AddAlarmRequestDto(
    val orderId: String,
    val manualType: String,
    val alarmImage: String,
    val longitude: String,
    val latitude: String
)
