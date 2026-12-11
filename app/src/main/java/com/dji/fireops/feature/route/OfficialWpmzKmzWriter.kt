package com.dji.fireops.feature.route

import android.content.Context
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.WaylineSpec
import com.dji.wpmzsdk.common.data.Template
import com.dji.wpmzsdk.manager.WPMZManager
import dji.sdk.wpmz.value.mission.WaylineAltitudeMode
import dji.sdk.wpmz.value.mission.WaylineCheckError
import dji.sdk.wpmz.value.mission.WaylineCoordinateMode
import dji.sdk.wpmz.value.mission.WaylineCoordinateParam
import dji.sdk.wpmz.value.mission.WaylineDroneInfo
import dji.sdk.wpmz.value.mission.WaylineExitOnRCLostAction
import dji.sdk.wpmz.value.mission.WaylineExitOnRCLostBehavior
import dji.sdk.wpmz.value.mission.WaylineFinishedAction
import dji.sdk.wpmz.value.mission.WaylineFlyToWaylineMode
import dji.sdk.wpmz.value.mission.WaylineLocationCoordinate2D
import dji.sdk.wpmz.value.mission.WaylineMission
import dji.sdk.wpmz.value.mission.WaylineMissionConfig
import dji.sdk.wpmz.value.mission.WaylinePositioningType
import dji.sdk.wpmz.value.mission.WaylineTemplateWaypointInfo
import dji.sdk.wpmz.value.mission.WaylineWaypoint
import dji.sdk.wpmz.value.mission.WaylineWaypointPitchMode
import dji.sdk.wpmz.value.mission.WaylineWaypointTurnMode
import dji.sdk.wpmz.value.mission.WaylineWaypointTurnParam
import dji.sdk.wpmz.value.mission.WaylineWaypointYawMode
import dji.sdk.wpmz.value.mission.WaylineWaypointYawParam
import timber.log.Timber
import java.io.File

/**
 * Isolated wrapper for DJI WPMZManager so x86_64 Simulation mode never loads WPMZ JNI classes.
 */
object OfficialWpmzKmzWriter {

    @Volatile
    private var wpmzInitialized = false

    fun writeKmz(context: Context, spec: WaylineSpec, targetFile: File): AppResult<File> {
        return runCatching {
            if (!wpmzInitialized) {
                WPMZManager.getInstance().init(context)
                wpmzInitialized = true
            }
            val nowSec = System.currentTimeMillis() / 1000.0
            val mission = WaylineMission().apply {
                createTime = nowSec
                updateTime = nowSec
                author = "FireOps"
            }

            val config = WaylineMissionConfig().apply {
                flyToWaylineMode = when (spec.flyToWaylineMode) {
                    1 -> WaylineFlyToWaylineMode.POINT_TO_POINT
                    else -> WaylineFlyToWaylineMode.SAFELY
                }
                finishAction = when (spec.finishAction) {
                    1 -> WaylineFinishedAction.NO_ACTION
                    2 -> WaylineFinishedAction.AUTO_LAND
                    3 -> WaylineFinishedAction.GOTO_FIRST_WAYPOINT
                    else -> WaylineFinishedAction.GO_HOME
                }
                exitOnRCLostBehavior = when (spec.rcLostBehavior) {
                    1 -> WaylineExitOnRCLostBehavior.GO_ON
                    else -> WaylineExitOnRCLostBehavior.EXCUTE_RC_LOST_ACTION
                }
                exitOnRCLostType = when (spec.rcLostAction) {
                    1 -> WaylineExitOnRCLostAction.LANDING
                    2 -> WaylineExitOnRCLostAction.HOVER
                    else -> WaylineExitOnRCLostAction.GO_BACK
                }
                globalTransitionalSpeed = spec.globalTransitionalSpeed
                securityTakeOffHeight = spec.securityTakeOffHeight.meters
                isSecurityTakeOffHeightSet = true
                globalRTHHeight = spec.globalRthHeight.meters
                isGlobalRTHHeightSet = true
                droneInfo = WaylineDroneInfo()
                payloadInfo = arrayListOf()
            }

            val coordParam = WaylineCoordinateParam().apply {
                coordinateMode = WaylineCoordinateMode.WGS84
                positioningType = WaylinePositioningType.GPS
                isWaylinePositioningTypeSet = true
                altitudeMode = WaylineAltitudeMode.RELATIVE_TO_START_POINT
                globalShootHeight = spec.flightHeight.meters
                isGlobalShootHeightSet = true
            }

            val globalYaw = WaylineWaypointYawParam().apply {
                yawMode = WaylineWaypointYawMode.FOLLOW_WAYLINE
            }
            val globalTurn = WaylineWaypointTurnParam().apply {
                turnMode = WaylineWaypointTurnMode.TO_POINT_AND_STOP_WITH_DISCONTINUITY_CURVATURE
            }

            val wpmzWaypoints = spec.waypoints.mapIndexed { idx, pt ->
                WaylineWaypoint().apply {
                    waypointIndex = idx
                    location = WaylineLocationCoordinate2D(pt.latitude, pt.longitude)
                    height = spec.flightHeight.meters
                    useGlobalFlightHeight = true
                    speed = spec.flightSpeedMps
                    useGlobalAutoFlightSpeed = true
                    useStraightLine = true
                    useGlobalTurnParam = true
                    useGlobalYawParam = true
                    yawParam = globalYaw
                    turnParam = globalTurn
                }
            }

            val wpInfo = WaylineTemplateWaypointInfo().apply {
                globalYawParam = globalYaw
                isTemplateGlobalYawParamSet = true
                globalTurnMode = WaylineWaypointTurnMode.TO_POINT_AND_STOP_WITH_DISCONTINUITY_CURVATURE
                isTemplateGlobalTurnModeSet = true
                useStraightLine = true
                globalFlightHeight = spec.flightHeight.meters
                isGlobalFlightHeightSet = true
                pitchMode = WaylineWaypointPitchMode.MANUALLY
                waypoints = wpmzWaypoints
            }

            val template = Template().apply {
                templateId = 0
                coordinateParam = coordParam
                transitionalSpeed = spec.globalTransitionalSpeed
                useGlobalTransitionalSpeed = true
                autoFlightSpeed = spec.flightSpeedMps
                payloadParam = arrayListOf()
                waypointInfo = wpInfo
            }

            WPMZManager.getInstance().generateKMZFile(targetFile.absolutePath, mission, config, template)
            if (!targetFile.exists() || targetFile.length() == 0L) {
                error("WPMZManager 生成 KMZ 文件为空")
            }
            val validation = WPMZManager.getInstance().checkValidation(targetFile.absolutePath)
            val errors = validation?.value.orEmpty().filter { it != WaylineCheckError.NoError }
            if (errors.isNotEmpty()) {
                val msg = errors.joinToString(",") { it.name }
                Timber.e("WPMZ validation failed: %s", msg)
                error("WPMZ 校验未通过: $msg")
            }
            AppResult.Success(targetFile)
        }.getOrElse { ex ->
            Timber.e(ex, "WPMZManager KMZ generation failed")
            AppResult.Failure(AppError.Unknown("生成 WPMZ KMZ 失败: ${ex.message}", ex))
        }
    }
}
