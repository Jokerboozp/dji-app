package com.dji.fireops.domain.validator

import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.RelativeHeightMeters
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AltitudeCheckResult {
    data class Safe(
        val plannedCruiseAslMeters: Double,
        val clearanceMeters: Double
    ) : AltitudeCheckResult

    data class CollisionRisk(
        val plannedCruiseAslMeters: Double,
        val requiredMinAslMeters: Double,
        val deficitMeters: Double,
        val message: String
    ) : AltitudeCheckResult
}

/**
 * Verifies terrain clearance in firefighting missions:
 * takeoffAsl + relativeFlightHeight >= pathPeakAsl + safetyMarginMeters
 */
@Singleton
class AltitudeSafetyValidator @Inject constructor() {

    fun validate(
        takeoffAltitudeAsl: AslAltitudeMeters?,
        relativeFlightHeight: RelativeHeightMeters,
        pathPeakAsl: AslAltitudeMeters,
        safetyMarginMeters: Double
    ): AltitudeCheckResult {
        if (!relativeFlightHeight.meters.isFinite() || relativeFlightHeight.meters <= 0.0) {
            return AltitudeCheckResult.CollisionRisk(
                plannedCruiseAslMeters = Double.NaN,
                requiredMinAslMeters = pathPeakAsl.meters + safetyMarginMeters,
                deficitMeters = Double.NaN,
                message = "相对起飞点航高必须大于 0 米"
            )
        }
        if (!pathPeakAsl.meters.isFinite()) {
            return AltitudeCheckResult.CollisionRisk(
                plannedCruiseAslMeters = Double.NaN,
                requiredMinAslMeters = Double.NaN,
                deficitMeters = Double.NaN,
                message = "路径最高点海拔无效，禁止生成灭火航线"
            )
        }
        if (takeoffAltitudeAsl == null || !takeoffAltitudeAsl.meters.isFinite()) {
            return AltitudeCheckResult.CollisionRisk(
                plannedCruiseAslMeters = Double.NaN,
                requiredMinAslMeters = pathPeakAsl.meters + safetyMarginMeters,
                deficitMeters = Double.NaN,
                message = "未获取到起飞点海拔高度（ASL），无法核验撞山风险"
            )
        }

        val plannedAsl = takeoffAltitudeAsl.meters + relativeFlightHeight.meters
        val requiredAsl = pathPeakAsl.meters + safetyMarginMeters
        val clearance = plannedAsl - pathPeakAsl.meters

        return if (plannedAsl >= requiredAsl) {
            AltitudeCheckResult.Safe(
                plannedCruiseAslMeters = plannedAsl,
                clearanceMeters = clearance
            )
        } else {
            val deficit = requiredAsl - plannedAsl
            AltitudeCheckResult.CollisionRisk(
                plannedCruiseAslMeters = plannedAsl,
                requiredMinAslMeters = requiredAsl,
                deficitMeters = deficit,
                message = "存在撞山风险！巡航海拔 %.1fm 低于安全阈值 %.1fm（最高点 %.1fm + 余量 %.0fm），还差 %.1fm"
                    .format(plannedAsl, requiredAsl, pathPeakAsl.meters, safetyMarginMeters, deficit)
            )
        }
    }
}
