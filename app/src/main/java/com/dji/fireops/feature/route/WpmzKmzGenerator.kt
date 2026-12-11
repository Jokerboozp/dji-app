package com.dji.fireops.feature.route

import android.content.Context
import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.application.DjiRuntimeEnvironment
import com.dji.fireops.application.RuntimeMode
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.WaylineSpec
import com.dji.fireops.domain.port.KmzGeneratorPort
import dagger.hilt.android.qualifiers.ApplicationContext
import timber.log.Timber
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates uniquely named WPMZ .kmz wayline files in app-private storage.
 * Uses OfficialWpmzKmzWriter on arm64 hardware and builds a standard WPMZ KMZ archive in Simulation mode.
 */
@Singleton
class WpmzKmzGenerator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storageManager: AppStorageManager
) : KmzGeneratorPort {
    override fun generateKmz(spec: WaylineSpec): AppResult<File> {
        validateSpec(spec)?.let { return AppResult.Failure(it) }

        val kmzFile = File(
            storageManager.kmzDir(),
            "order_${spec.orderId}_route_${spec.routeId}_${System.currentTimeMillis()}.kmz"
        )

        Timber.i(
            "Generating KMZ: order=%s route=%s waypoints=%d height=%.1fm speed=%.1fm/s mode=%s",
            spec.orderId,
            spec.routeId,
            spec.waypoints.size,
            spec.flightHeight.meters,
            spec.flightSpeedMps,
            DjiRuntimeEnvironment.mode
        )

        return if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) {
            OfficialWpmzKmzWriter.writeKmz(context, spec, kmzFile)
        } else {
            generateStandardWpmzArchive(spec, kmzFile)
        }
    }

    /**
     * Generates a structurally compliant WPMZ archive (wpmz/template.kml + wpmz/waylines.wpml)
     * so SimulationFlightEngine & unit tests inspect exact WPMZ parameters without native ARM .so.
     */
    fun generateStandardWpmzArchive(spec: WaylineSpec, targetFile: File): AppResult<File> =
        Companion.generateStandardWpmzArchive(spec, targetFile)

    companion object {
        fun validateSpec(spec: WaylineSpec): AppError? {
            if (spec.waypoints.size < 2) {
                return AppError.Validation("KMZ_MIN_POINTS", "生成 KMZ 航线至少需要 2 个航点")
            }
            if (spec.waypoints.any { !it.isValid() }) {
                return AppError.Validation("KMZ_INVALID_COORD", "KMZ 航线包含非法 WGS84 坐标")
            }
            return null
        }

        fun generateStandardWpmzArchive(spec: WaylineSpec, targetFile: File): AppResult<File> {
            validateSpec(spec)?.let { return AppResult.Failure(it) }
            return runCatching {
                targetFile.parentFile?.mkdirs()
                val flyModeStr = if (spec.flyToWaylineMode == 1) "pointToPoint" else "safely"
                val finishStr = when (spec.finishAction) {
                    1 -> "noAction"
                    2 -> "autoLand"
                    3 -> "gotoFirstWaypoint"
                    else -> "goHome"
                }
                val rcBehaviorStr = if (spec.rcLostBehavior == 1) "goContinue" else "executeLostAction"
                val rcActionStr = when (spec.rcLostAction) {
                    1 -> "goLanding"
                    2 -> "hover"
                    else -> "goBack"
                }

                val placemarks = spec.waypoints.mapIndexed { idx, pt ->
                    """
                    |      <Placemark>
                    |        <Point>
                    |          <coordinates>${String.format(Locale.US, "%.8f,%.8f", pt.longitude, pt.latitude)}</coordinates>
                    |        </Point>
                    |        <wpml:index>$idx</wpml:index>
                    |        <wpml:executeHeight>${String.format(Locale.US, "%.1f", spec.flightHeight.meters)}</wpml:executeHeight>
                    |        <wpml:waypointSpeed>${String.format(Locale.US, "%.1f", spec.flightSpeedMps)}</wpml:waypointSpeed>
                    |        <wpml:waypointHeadingParam>
                    |          <wpml:waypointHeadingMode>followWayline</wpml:waypointHeadingMode>
                    |        </wpml:waypointHeadingParam>
                    |        <wpml:waypointTurnParam>
                    |          <wpml:waypointTurnMode>toPointAndStopWithDiscontinuityCurvature</wpml:waypointTurnMode>
                    |        </wpml:waypointTurnParam>
                    |        <wpml:useStraightLine>1</wpml:useStraightLine>
                    |      </Placemark>""".trimMargin()
                }.joinToString("\n")

                val wpmlContent = """
                    |<?xml version="1.0" encoding="UTF-8"?>
                    |<kml xmlns="http://www.opengis.net/kml/2.2" xmlns:wpml="http://www.dji.com/wpmz/1.0.2">
                    |  <Document>
                    |    <wpml:missionConfig>
                    |      <wpml:flyToWaylineMode>$flyModeStr</wpml:flyToWaylineMode>
                    |      <wpml:finishAction>$finishStr</wpml:finishAction>
                    |      <wpml:exitOnRCLost>$rcBehaviorStr</wpml:exitOnRCLost>
                    |      <wpml:executeRCLostAction>$rcActionStr</wpml:executeRCLostAction>
                    |      <wpml:takeOffSecurityHeight>${String.format(Locale.US, "%.1f", spec.securityTakeOffHeight.meters)}</wpml:takeOffSecurityHeight>
                    |      <wpml:globalTransitionalSpeed>${String.format(Locale.US, "%.1f", spec.globalTransitionalSpeed)}</wpml:globalTransitionalSpeed>
                    |      <wpml:globalRTHHeight>${String.format(Locale.US, "%.1f", spec.globalRthHeight.meters)}</wpml:globalRTHHeight>
                    |    </wpml:missionConfig>
                    |    <Folder>
                    |      <wpml:templateId>0</wpml:templateId>
                    |      <wpml:waylineId>0</wpml:waylineId>
                    |      <wpml:executeHeightMode>relativeToStartPoint</wpml:executeHeightMode>
                    |      <wpml:autoFlightSpeed>${String.format(Locale.US, "%.1f", spec.flightSpeedMps)}</wpml:autoFlightSpeed>
                    |      <wpml:globalHeight>${String.format(Locale.US, "%.1f", spec.flightHeight.meters)}</wpml:globalHeight>
                    |$placemarks
                    |    </Folder>
                    |  </Document>
                    |</kml>
                """.trimMargin()

                ZipOutputStream(BufferedOutputStream(FileOutputStream(targetFile))).use { zos ->
                    zos.putNextEntry(ZipEntry("wpmz/template.kml"))
                    zos.write(wpmlContent.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                    zos.putNextEntry(ZipEntry("wpmz/waylines.wpml"))
                    zos.write(wpmlContent.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
                AppResult.Success(targetFile)
            }.getOrElse { ex ->
                AppResult.Failure(AppError.Unknown("生成模拟 KMZ 存档失败: ${ex.message}", ex))
            }
        }
    }
}
