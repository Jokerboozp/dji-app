package com.dji.fireops.feature.route

import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.Wgs84Point
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Generates standard WGS84 KML route files for POST /open/rcUploadRoute.
 */
@Singleton
class KmlRouteSerializer @Inject constructor() {

    fun toKmlString(routeName: String, waypoints: List<Wgs84Point>, altitudeMeters: Double = 120.0): String {
        val safeName = escapeXml(routeName.ifBlank { "FireOps_Route" })
        val coords = waypoints.joinToString("\n          ") { pt ->
            String.format(Locale.US, "%.8f,%.8f,%.1f", pt.longitude, pt.latitude, altitudeMeters)
        }
        val placemarks = waypoints.mapIndexed { index, pt ->
            """
            |    <Placemark>
            |      <name>WP${index + 1}</name>
            |      <Point>
            |        <coordinates>${String.format(Locale.US, "%.8f,%.8f,%.1f", pt.longitude, pt.latitude, altitudeMeters)}</coordinates>
            |      </Point>
            |    </Placemark>""".trimMargin()
        }.joinToString("\n")

        return """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<kml xmlns="http://www.opengis.net/kml/2.2">
            |  <Document>
            |    <name>$safeName</name>
            |    <Placemark>
            |      <name>$safeName</name>
            |      <LineString>
            |        <tessellate>1</tessellate>
            |        <altitudeMode>relativeToGround</altitudeMode>
            |        <coordinates>
            |          $coords
            |        </coordinates>
            |      </LineString>
            |    </Placemark>
            |$placemarks
            |  </Document>
            |</kml>
        """.trimMargin()
    }

    fun writeKmlFile(
        outputDir: File,
        orderId: String,
        routeName: String,
        waypoints: List<Wgs84Point>,
        altitudeMeters: Double = 120.0
    ): AppResult<File> {
        if (waypoints.size < 2) {
            return AppResult.Failure(AppError.Validation("KML_MIN_POINTS", "生成 KML 航线至少需要 2 个有效航点"))
        }
        val invalid = waypoints.firstOrNull { !it.isValid() }
        if (invalid != null) {
            return AppResult.Failure(AppError.Validation("KML_INVALID_COORD", "KML 航点包含非法 WGS84 坐标"))
        }
        return runCatching {
            if (!outputDir.exists()) outputDir.mkdirs()
            val file = File(outputDir, "order_${orderId}_route_${System.currentTimeMillis()}.kml")
            file.writeText(toKmlString(routeName, waypoints, altitudeMeters), Charsets.UTF_8)
            AppResult.Success(file)
        }.getOrElse { ex ->
            AppResult.Failure(AppError.Unknown("写入 KML 文件失败: ${ex.message}", ex))
        }
    }

    fun reverseWaypoints(waypoints: List<Wgs84Point>): List<Wgs84Point> = waypoints.reversed()

    fun removeWaypointAt(waypoints: List<Wgs84Point>, index: Int): List<Wgs84Point> {
        if (index !in waypoints.indices) return waypoints
        return waypoints.filterIndexed { i, _ -> i != index }
    }

    fun insertWaypointAt(waypoints: List<Wgs84Point>, index: Int, point: Wgs84Point): List<Wgs84Point> {
        if (!point.isValid()) return waypoints
        val safeIdx = index.coerceIn(0, waypoints.size)
        return waypoints.toMutableList().apply { add(safeIdx, point) }
    }

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
