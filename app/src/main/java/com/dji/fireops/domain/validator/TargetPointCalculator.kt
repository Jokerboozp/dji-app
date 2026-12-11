package com.dji.fireops.domain.validator

import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

enum class TargetSource(val label: String, val isEstimate: Boolean) {
    LASER("激光测距", false),
    GIMBAL_ESTIMATE("云台三角估算（估算值）", true)
}

data class LaserMeasureState(
    val isValid: Boolean,
    val distanceMeters: Double? = null,
    val targetLocation: Wgs84Point? = null
)

sealed interface TargetCalculationResult {
    data class Valid(
        val point: Wgs84Point,
        val source: TargetSource,
        val horizontalDistanceMeters: Double,
        val slantDistanceMeters: Double?
    ) : TargetCalculationResult

    data class Unavailable(
        val reason: String
    ) : TargetCalculationResult
}

/**
 * Two-tier target coordinate calculator:
 * 1) Prefer valid Laser Rangefinder 3D coordinate / slant projection.
 * 2) Fallback to gimbal pitch/yaw trigonometry assuming flat ground, strictly guarded against divergence.
 */
@Singleton
class TargetPointCalculator @Inject constructor() {

    fun calculate(
        aircraftLocation: Wgs84Point?,
        relativeHeight: RelativeHeightMeters,
        aircraftYawDegrees: Double,
        gimbalPitchDegrees: Double,
        gimbalYawDegrees: Double,
        laserState: LaserMeasureState
    ): TargetCalculationResult {
        if (aircraftLocation == null || !aircraftLocation.isValid()) {
            return TargetCalculationResult.Unavailable("飞机未获取有效卫星定位，暂不可计算目标点")
        }

        // Tier 1: Laser Rangefinder
        if (laserState.isValid) {
            val directPoint = laserState.targetLocation
            if (directPoint != null && directPoint.isValid()) {
                val hDist = aircraftLocation.distanceMetersTo(directPoint)
                return TargetCalculationResult.Valid(
                    point = directPoint,
                    source = TargetSource.LASER,
                    horizontalDistanceMeters = hDist,
                    slantDistanceMeters = laserState.distanceMeters
                )
            }
            val slant = laserState.distanceMeters
            if (slant != null && slant.isFinite() && slant > 0.5 && slant <= MAX_LASER_RANGE_METERS &&
                gimbalPitchDegrees.isFinite() && gimbalYawDegrees.isFinite()
            ) {
                if (gimbalPitchDegrees > MAX_LASER_PITCH_DEGREES) {
                    return TargetCalculationResult.Unavailable(
                        "激光测距无三维坐标且云台仰角过高（${"%.1f".format(gimbalPitchDegrees)}° > -1°），暂不可投影"
                    )
                }
                val depressionRad = Math.toRadians((-gimbalPitchDegrees).coerceIn(1.0, 89.9))
                val horizontalDist = slant * cos(depressionRad)
                val bearing = normalizeBearing(gimbalYawDegrees)
                val projected = offsetPoint(aircraftLocation, horizontalDist, bearing)
                if (projected.isValid()) {
                    return TargetCalculationResult.Valid(
                        point = projected,
                        source = TargetSource.LASER,
                        horizontalDistanceMeters = horizontalDist,
                        slantDistanceMeters = slant
                    )
                }
            }
        }

        // Tier 2: Gimbal Trigonometry Fallback
        if (!relativeHeight.meters.isFinite() || relativeHeight.meters <= MIN_RELATIVE_HEIGHT_METERS) {
            return TargetCalculationResult.Unavailable("飞机相对高度 <= 0m，暂不可估算目标点")
        }
        if (!gimbalPitchDegrees.isFinite() || !gimbalYawDegrees.isFinite()) {
            return TargetCalculationResult.Unavailable("云台姿态数据无效，暂不可计算目标点")
        }
        if (gimbalPitchDegrees > MAX_ALLOWED_PITCH_DEGREES) {
            return TargetCalculationResult.Unavailable(
                "云台俯仰角过高（${"%.1f".format(gimbalPitchDegrees)}° > -5°），投影易发散，暂不可计算"
            )
        }
        if (gimbalPitchDegrees < -90.0) {
            return TargetCalculationResult.Unavailable("云台俯仰角越界（< -90°），暂不可计算")
        }

        val depressionDeg = abs(gimbalPitchDegrees).coerceAtLeast(5.0)
        val horizontalDistance = if (depressionDeg >= 89.5) {
            0.0
        } else {
            relativeHeight.meters / tan(Math.toRadians(depressionDeg))
        }

        if (!horizontalDistance.isFinite() || horizontalDistance > MAX_ESTIMATE_HORIZONTAL_METERS) {
            return TargetCalculationResult.Unavailable("估算水平距离超出合理范围，暂不可计算")
        }

        val effectiveBearing = normalizeBearing(
            if (gimbalYawDegrees.isFinite()) gimbalYawDegrees else aircraftYawDegrees
        )
        val estimatedPoint = offsetPoint(aircraftLocation, horizontalDistance, effectiveBearing)
        if (!estimatedPoint.isValid()) {
            return TargetCalculationResult.Unavailable("目标点坐标计算异常，禁止上报")
        }

        return TargetCalculationResult.Valid(
            point = estimatedPoint,
            source = TargetSource.GIMBAL_ESTIMATE,
            horizontalDistanceMeters = horizontalDistance,
            slantDistanceMeters = null
        )
    }

    private fun normalizeBearing(deg: Double): Double {
        if (!deg.isFinite()) return 0.0
        return ((deg % 360.0) + 360.0) % 360.0
    }

    private fun offsetPoint(origin: Wgs84Point, distanceMeters: Double, bearingDegrees: Double): Wgs84Point {
        if (distanceMeters <= 0.01) return origin
        val angularDistance = distanceMeters / EARTH_RADIUS_METERS
        val lat1 = Math.toRadians(origin.latitude)
        val lon1 = Math.toRadians(origin.longitude)
        val brng = Math.toRadians(bearingDegrees)

        val lat2 = asin(
            sin(lat1) * cos(angularDistance) +
                cos(lat1) * sin(angularDistance) * cos(brng)
        )
        val lon2 = lon1 + atan2(
            sin(brng) * sin(angularDistance) * cos(lat1),
            cos(angularDistance) - sin(lat1) * sin(lat2)
        )
        return Wgs84Point(Math.toDegrees(lat2), Math.toDegrees(lon2))
    }

    companion object {
        private const val EARTH_RADIUS_METERS = 6_371_000.0
        private const val MIN_RELATIVE_HEIGHT_METERS = 0.5
        private const val MAX_ALLOWED_PITCH_DEGREES = -5.0
        private const val MAX_LASER_PITCH_DEGREES = -1.0
        private const val MAX_LASER_RANGE_METERS = 3_000.0
        private const val MAX_ESTIMATE_HORIZONTAL_METERS = 8_000.0
    }
}
