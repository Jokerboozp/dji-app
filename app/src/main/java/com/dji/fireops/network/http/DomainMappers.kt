package com.dji.fireops.network.http

import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.FireTarget
import com.dji.fireops.domain.model.HlTaskInfo
import com.dji.fireops.domain.model.LoadInfo
import com.dji.fireops.domain.model.LoadType
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.RouteDetail
import com.dji.fireops.domain.model.RouteSummary
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point

object DomainMappers {

    fun mapTaskOrder(dto: TaskOrderDto): TaskOrder? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val firePoint = parsePoint(dto.firePointLatitude, dto.firePointLongitude)
        val status = OrderStatus.fromRaw(dto.status)
        return TaskOrder(
            id = id,
            code = dto.code?.takeIf { it.isNotBlank() } ?: "ORD-$id",
            name = dto.name?.takeIf { it.isNotBlank() } ?: dto.code ?: "未命名工单",
            status = status,
            statusName = dto.statusName?.takeIf { it.isNotBlank() } ?: status.label,
            type = OrderType.fromRaw(dto.type),
            rawType = dto.type,
            droneCode = dto.droneCode.orEmpty(),
            firePoint = firePoint,
            pilotInfoList = dto.pilotInfoList.orEmpty().mapNotNull { mapPilot(it) },
            loadInfoList = dto.loadInfoList.orEmpty().mapNotNull { mapLoad(it) },
            routeList = dto.routeList.orEmpty().mapNotNull { mapRouteSummary(it) },
            hlTaskInfo = dto.hlTaskInfo?.let {
                HlTaskInfo(id = it.id, type = it.type, status = it.status, name = it.name)
            }
        )
    }

    fun mapPilot(dto: PilotInfoDto): PilotInfo? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        return PilotInfo(
            id = id,
            name = dto.name?.takeIf { it.isNotBlank() } ?: "飞手 $id",
            phone = dto.phone
        )
    }

    fun mapLoad(dto: LoadInfoDto): LoadInfo? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val raw = dto.loadType.orEmpty()
        return LoadInfo(
            id = id,
            loadType = LoadType.fromRaw(raw),
            rawLoadType = raw,
            name = dto.name?.takeIf { it.isNotBlank() } ?: LoadType.fromRaw(raw).label,
            webrtcSecret = dto.webrtcSecret
        )
    }

    fun mapRouteSummary(dto: RouteSummaryDto): RouteSummary? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        return RouteSummary(
            id = id,
            name = dto.name?.takeIf { it.isNotBlank() } ?: "航线 $id",
            geoJson = dto.geoJson
        )
    }

    fun mapRouteDetail(dto: RouteDetailDto): RouteDetail? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val geoJson = dto.geoJson?.takeIf { it.isNotBlank() } ?: return null
        return RouteDetail(
            id = id,
            name = dto.name?.takeIf { it.isNotBlank() } ?: "航线 $id",
            geoJson = geoJson
        )
    }

    fun mapFireTarget(dto: FireTargetDto): FireTarget? {
        val id = dto.id?.takeIf { it.isNotBlank() } ?: return null
        val point = parsePoint(dto.latitude, dto.longitude) ?: return null
        return FireTarget(
            id = id,
            orderId = dto.orderId.orEmpty(),
            name = dto.name?.takeIf { it.isNotBlank() } ?: "火点 $id",
            location = point,
            createTime = dto.createTime.orEmpty()
        )
    }

    fun mapDictItem(dto: DictItemDto): DictItem? {
        val label = dto.dictLabel?.takeIf { it.isNotBlank() } ?: return null
        val value = dto.dictValue?.takeIf { it.isNotBlank() } ?: return null
        return DictItem(dictLabel = label, dictValue = value)
    }

    private fun parsePoint(latStr: String?, lonStr: String?): Wgs84Point? {
        val lat = latStr?.toDoubleOrNull() ?: return null
        val lon = lonStr?.toDoubleOrNull() ?: return null
        return Wgs84Point(lat, lon).takeIf { it.isValid() }
    }
}
