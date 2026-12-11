package com.dji.fireops.domain.validator

import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.OrderType
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Enforces business pre-flight rules identically across local UI and remote EMQX TAKEOFF commands.
 */
@Singleton
class OrderPreFlightValidator @Inject constructor() {

    fun validateOrderSelectableAndLaunchable(order: TaskOrder): AppResult<Unit> {
        val hl = order.hlTaskInfo
        if (hl != null && hl.type == ROAD_TRAFFIC_TASK_TYPE && hl.status.equals("UNEXECUTED", ignoreCase = true)) {
            return AppResult.Failure(
                AppError.Validation(
                    code = CODE_AIRSPACE_UNAPPROVED,
                    message = AIRSPACE_BLOCK_MESSAGE
                )
            )
        }
        return AppResult.Success(Unit)
    }

    fun validateSelectedPilot(pilot: PilotInfo?): AppResult<PilotInfo> {
        if (pilot == null || pilot.id.isBlank()) {
            return AppResult.Failure(
                AppError.Validation(
                    code = CODE_PILOT_REQUIRED,
                    message = "请选择执行飞手后再开始飞行"
                )
            )
        }
        return AppResult.Success(pilot)
    }

    fun validateRouteForNormalOrder(order: TaskOrder, waypoints: List<Wgs84Point>): AppResult<List<Wgs84Point>> {
        if (order.type == OrderType.NORMAL && waypoints.size < 2) {
            return AppResult.Failure(
                AppError.Validation(
                    code = CODE_ROUTE_INVALID,
                    message = "普通航线工单至少需要 2 个有效 WGS84 航点"
                )
            )
        }
        val invalidIndex = waypoints.indexOfFirst { !it.isValid() }
        if (invalidIndex >= 0) {
            return AppResult.Failure(
                AppError.Validation(
                    code = CODE_ROUTE_INVALID,
                    message = "航线第 ${invalidIndex + 1} 个航点坐标非法"
                )
            )
        }
        return AppResult.Success(waypoints)
    }

    companion object {
        const val ROAD_TRAFFIC_TASK_TYPE = "4"
        const val CODE_AIRSPACE_UNAPPROVED = "AIRSPACE_UNAPPROVED"
        const val CODE_PILOT_REQUIRED = "PILOT_REQUIRED"
        const val CODE_ROUTE_INVALID = "ROUTE_INVALID"
        const val AIRSPACE_BLOCK_MESSAGE = "请先前往 WEB/APP 开始任务并上传空域审批单"
    }
}
