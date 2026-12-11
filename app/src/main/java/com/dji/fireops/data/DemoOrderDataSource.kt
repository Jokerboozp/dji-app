package com.dji.fireops.data

import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.EndOrderRequest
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
import kotlinx.coroutines.delay
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Rich realistic sandbox dataset covering all order types, load types,
 * airspace rules, GeoJSON routes, targets, and dictionaries for Emulator / offline UI testing.
 */
@Singleton
class DemoOrderDataSource @Inject constructor() {

    private val defaultPilots = listOf(
        PilotInfo(id = "P-101", name = "张伟（主飞手）", phone = "13800138001"),
        PilotInfo(id = "P-102", name = "李强（消防飞手）", phone = "13800138002"),
        PilotInfo(id = "P-103", name = "陈晨（应急机动）", phone = "13800138003")
    )

    private val routeGeoJsons = mutableMapOf(
        "R-1001" to """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [
                      [108.820685, 34.200704],
                      [108.823200, 34.202800],
                      [108.826400, 34.202100],
                      [108.825100, 34.199500],
                      [108.820900, 34.199800]
                    ]
                  }
                }
              ]
            }
        """.trimIndent(),
        "R-1002" to """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "geometry": {
                    "type": "Polygon",
                    "coordinates": [[
                      [108.818500, 34.201500],
                      [108.821800, 34.204200],
                      [108.824900, 34.201900],
                      [108.821200, 34.198900],
                      [108.818500, 34.201500]
                    ]]
                  }
                }
              ]
            }
        """.trimIndent()
    )

    private val orders = mutableListOf(
        TaskOrder(
            id = "1829301",
            code = "GD-20261211-001",
            name = "秦岭北麓林区日常航线巡检",
            status = OrderStatus.UNEXECUTED,
            statusName = "未执行",
            type = OrderType.NORMAL,
            rawType = null,
            droneCode = "UAV-M30T-001",
            firePoint = null,
            pilotInfoList = defaultPilots,
            loadInfoList = listOf(
                LoadInfo("L-1", LoadType.CAMERA, "0", "H20T/M30T 直播相机", webrtcSecret = "fireops_cam_001")
            ),
            routeList = listOf(
                RouteSummary("R-1001", "北麓1号巡检折线 (5航点)", routeGeoJsons["R-1001"], pointCount = 5),
                RouteSummary("R-1002", "林区边界环绕航线 (5航点)", routeGeoJsons["R-1002"], pointCount = 5)
            ),
            hlTaskInfo = HlTaskInfo(id = "HL-1", type = "1", status = "EXECUTING", name = "常规森林巡护")
        ),
        TaskOrder(
            id = "1829302",
            code = "GD-20261211-002",
            name = "南五台火情水袋精确投送灭火",
            status = OrderStatus.UNEXECUTED,
            statusName = "未执行",
            type = OrderType.FIREFIGHTING,
            rawType = "2",
            droneCode = "UAV-FC30-002",
            firePoint = Wgs84Point(34.205920, 108.826410),
            pilotInfoList = defaultPilots,
            loadInfoList = listOf(
                LoadInfo("L-21", LoadType.CAMERA, "0", "广角图传相机", webrtcSecret = "fireops_cam_002"),
                LoadInfo("L-22", LoadType.WATER_BAG, "10", "消防灭火水袋挂架")
            ),
            routeList = emptyList(),
            hlTaskInfo = HlTaskInfo(id = "HL-2", type = "2", status = "EXECUTING", name = "山区灭火应急")
        ),
        TaskOrder(
            id = "1829303",
            code = "GD-20261211-003",
            name = "东沟林缘灭火弹快速压制",
            status = OrderStatus.UNEXECUTED,
            statusName = "未执行",
            type = OrderType.FIREFIGHTING,
            rawType = "2",
            droneCode = "UAV-M350-003",
            firePoint = Wgs84Point(34.208450, 108.829180),
            pilotInfoList = defaultPilots,
            loadInfoList = listOf(
                LoadInfo("L-31", LoadType.CAMERA, "0", "三光云台相机", webrtcSecret = "fireops_cam_003"),
                LoadInfo("L-32", LoadType.FIREBALL, "4", "干粉灭火弹发射巢")
            ),
            routeList = emptyList(),
            hlTaskInfo = HlTaskInfo(id = "HL-3", type = "2", status = "EXECUTING", name = "火点投弹压制")
        ),
        TaskOrder(
            id = "1829304",
            code = "GD-20261211-004",
            name = "高新区火场热成像红外侦查",
            status = OrderStatus.EXECUTING,
            statusName = "执行中",
            type = OrderType.RECON,
            rawType = "1",
            droneCode = "UAV-M30T-004",
            firePoint = null,
            pilotInfoList = defaultPilots,
            loadInfoList = listOf(
                LoadInfo("L-41", LoadType.CAMERA, "0", "M30T 红外激光云台", webrtcSecret = "fireops_cam_004")
            ),
            routeList = emptyList(),
            hlTaskInfo = HlTaskInfo(id = "HL-4", type = "1", status = "EXECUTING", name = "火情实时侦查")
        ),
        TaskOrder(
            id = "1829305",
            code = "GD-20261211-005",
            name = "西汉高速沿线交通巡查（空域待审批）",
            status = OrderStatus.UNEXECUTED,
            statusName = "未执行",
            type = OrderType.NORMAL,
            rawType = null,
            droneCode = "UAV-M3E-005",
            firePoint = null,
            pilotInfoList = defaultPilots,
            loadInfoList = listOf(
                LoadInfo("L-51", LoadType.CAMERA, "0", "可见光云台", webrtcSecret = "fireops_cam_005")
            ),
            routeList = listOf(
                RouteSummary("R-1001", "高速路段巡查航线", routeGeoJsons["R-1001"], pointCount = 5)
            ),
            hlTaskInfo = HlTaskInfo(id = "HL-5", type = "4", status = "UNEXECUTED", name = "道路交通监管任务")
        ),
        TaskOrder(
            id = "1829300",
            code = "GD-20261210-009",
            name = "昨日输电走廊精细巡检（历史记录）",
            status = OrderStatus.ENDED,
            statusName = "已结束",
            type = OrderType.NORMAL,
            rawType = null,
            droneCode = "UAV-M30T-001",
            firePoint = null,
            pilotInfoList = defaultPilots,
            loadInfoList = listOf(
                LoadInfo("L-01", LoadType.CAMERA, "0", "可见光相机", webrtcSecret = "fireops_cam_009")
            ),
            routeList = listOf(
                RouteSummary("R-1002", "输电塔巡检航线", routeGeoJsons["R-1002"], pointCount = 5)
            ),
            hlTaskInfo = null
        )
    )

    private val fireTargets = mutableListOf(
        FireTarget("T-1", "1829302", "1号山脊主火点", Wgs84Point(34.205920, 108.826410), "2026-12-11 14:15:00"),
        FireTarget("T-2", "1829302", "2号东侧蔓延火头", Wgs84Point(34.207800, 108.828900), "2026-12-11 14:22:10"),
        FireTarget("T-3", "1829302", "3号烟点复燃隐患", Wgs84Point(34.203600, 108.824800), "2026-12-11 14:30:45"),
        FireTarget("T-4", "1829303", "东沟林缘高温火点", Wgs84Point(34.208450, 108.829180), "2026-12-11 15:02:00"),
        FireTarget("T-5", "1829303", "北侧灌木复燃点", Wgs84Point(34.210200, 108.831100), "2026-12-11 15:10:00")
    )

    suspend fun getOrders(): List<TaskOrder> {
        delay(120)
        return orders.toList()
    }

    suspend fun getRouteById(routeId: String): RouteDetail? {
        delay(80)
        val geo = routeGeoJsons[routeId] ?: return null
        val name = orders.flatMap { it.routeList }.firstOrNull { it.id == routeId }?.name ?: "航线 $routeId"
        return RouteDetail(id = routeId, name = name, geoJson = geo)
    }

    suspend fun updatePilot(orderId: String, pilotId: String) {
        delay(60)
    }

    suspend fun updateOrderStatus(orderId: String, status: OrderStatus, endRequest: EndOrderRequest? = null) {
        delay(80)
        val idx = orders.indexOfFirst { it.id == orderId }
        if (idx >= 0) {
            val old = orders[idx]
            orders[idx] = old.copy(status = status, statusName = status.label)
        }
    }

    suspend fun newFlight(orderId: String) {
        delay(80)
    }

    suspend fun getTargets(orderId: String): List<FireTarget> {
        delay(80)
        return fireTargets.filter { it.orderId == orderId }.ifEmpty {
            fireTargets.take(2)
        }
    }

    suspend fun addTarget(orderId: String, point: Wgs84Point) {
        delay(80)
        val nextId = "T-${fireTargets.size + 1}"
        fireTargets.add(
            0,
            FireTarget(
                id = nextId,
                orderId = orderId,
                name = "侦查上报火点 #$nextId",
                location = point,
                createTime = "刚刚"
            )
        )
    }

    suspend fun getDict(dictType: String): List<DictItem> {
        delay(50)
        return when (dictType) {
            "manual_alarm_type" -> listOf(
                DictItem("明火火点告警", "1"),
                DictItem("浓烟异常告警", "2"),
                DictItem("人员受困告警", "3"),
                DictItem("道路阻断告警", "4")
            )
            "task_order_end_status" -> listOf(
                DictItem("正常完成任务", "0"),
                DictItem("异常中断结束", "1")
            )
            else -> emptyList()
        }
    }

    suspend fun uploadAlarmImage(): String {
        delay(120)
        return "img_${UUID.randomUUID().toString().take(8)}"
    }

    suspend fun addAlarm() {
        delay(80)
    }

    suspend fun uploadKmlRoute(orderId: String, routeName: String, waypoints: List<Wgs84Point>) {
        delay(120)
        val routeId = "R-${System.currentTimeMillis() % 100000}"
        val coordsJson = waypoints.joinToString(",") { "[${it.longitude},${it.latitude}]" }
        val geoJson = """
            {"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"LineString","coordinates":[$coordsJson]}}]}
        """.trimIndent()
        routeGeoJsons[routeId] = geoJson

        val idx = orders.indexOfFirst { it.id == orderId }
        if (idx >= 0) {
            val old = orders[idx]
            val summary = RouteSummary(routeId, routeName, geoJson, waypoints.size)
            orders[idx] = old.copy(routeList = listOf(summary) + old.routeList)
        }
    }
}
