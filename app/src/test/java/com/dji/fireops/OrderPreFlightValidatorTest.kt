package com.dji.fireops

import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.HlTaskInfo
import com.dji.fireops.domain.model.LoadInfo
import com.dji.fireops.domain.model.LoadType
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.OrderPreFlightValidator
import com.dji.fireops.network.http.DomainMappers
import com.dji.fireops.network.http.LoadInfoDto
import com.dji.fireops.network.http.TaskOrderDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderPreFlightValidatorTest {

    private val validator = OrderPreFlightValidator()

    private fun sampleOrder(
        type: OrderType = OrderType.NORMAL,
        hlTaskInfo: HlTaskInfo? = null,
        loads: List<LoadInfo> = emptyList()
    ) = TaskOrder(
        id = "100",
        code = "ORD-100",
        name = "Test Order",
        status = OrderStatus.UNEXECUTED,
        statusName = "未执行",
        type = type,
        rawType = type.raw,
        droneCode = "UAV-001",
        firePoint = null,
        pilotInfoList = emptyList(),
        loadInfoList = loads,
        routeList = emptyList(),
        hlTaskInfo = hlTaskInfo
    )

    @Test
    fun blocks_road_traffic_task_when_unexecuted() {
        val blockedOrder = sampleOrder(
            hlTaskInfo = HlTaskInfo(id = "H1", type = "4", status = "UNEXECUTED")
        )
        val res = validator.validateOrderSelectableAndLaunchable(blockedOrder)
        assertTrue(res is AppResult.Failure)
        val err = (res as AppResult.Failure).error
        assertEquals(OrderPreFlightValidator.AIRSPACE_BLOCK_MESSAGE, err.message)
    }

    @Test
    fun allows_road_traffic_task_when_executing_or_null_hlTaskInfo() {
        val executingRoad = sampleOrder(hlTaskInfo = HlTaskInfo(id = "H1", type = "4", status = "EXECUTING"))
        val nullHl = sampleOrder(hlTaskInfo = null)
        assertTrue(validator.validateOrderSelectableAndLaunchable(executingRoad) is AppResult.Success)
        assertTrue(validator.validateOrderSelectableAndLaunchable(nullHl) is AppResult.Success)
    }

    @Test
    fun validates_pilot_and_route_requirements() {
        assertTrue(validator.validateSelectedPilot(null) is AppResult.Failure)
        assertTrue(validator.validateSelectedPilot(PilotInfo("P1", "Zhang")) is AppResult.Success)

        val normal = sampleOrder(type = OrderType.NORMAL)
        assertTrue(validator.validateRouteForNormalOrder(normal, listOf(Wgs84Point(34.2, 108.8))) is AppResult.Failure)
        assertTrue(
            validator.validateRouteForNormalOrder(
                normal,
                listOf(Wgs84Point(34.2, 108.8), Wgs84Point(0.0, 0.0))
            ) is AppResult.Failure
        )
        assertTrue(
            validator.validateRouteForNormalOrder(
                normal,
                listOf(Wgs84Point(34.2, 108.8), Wgs84Point(34.21, 108.81))
            ) is AppResult.Success
        )
    }

    @Test
    fun maps_nullable_dto_safely_and_matches_load_types() {
        val dto = TaskOrderDto(
            id = "200",
            type = "2",
            loadInfoList = listOf(
                LoadInfoDto(id = "L0", loadType = "0", webrtcSecret = "sec_abc"),
                LoadInfoDto(id = "L4", loadType = "4"),
                LoadInfoDto(id = "L10", loadType = "10"),
                LoadInfoDto(id = null, loadType = "4") // skipped cleanly
            )
        )
        val order = DomainMappers.mapTaskOrder(dto)!!
        assertEquals(OrderType.FIREFIGHTING, order.type)
        assertEquals("sec_abc", order.cameraWeRtcSecret())
        assertTrue(order.hasFireballLoad())
        assertTrue(order.hasWaterBagLoad())
        assertEquals(3, order.loadInfoList.size)

        assertNull(DomainMappers.mapTaskOrder(TaskOrderDto(id = null)))
        assertFalse(sampleOrder().hasWaterBagLoad())
    }
}
