package com.dji.fireops.feature.route

import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.Wgs84Point
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Parses GeoJSON Point, LineString, Polygon, Feature, and FeatureCollection into WGS84 waypoints.
 */
@Singleton
class GeoJsonRouteParser @Inject constructor(
    private val json: Json
) {
    fun parseWaypoints(geoJsonRaw: String?): AppResult<List<Wgs84Point>> {
        if (geoJsonRaw.isNullOrBlank()) {
            return AppResult.Failure(AppError.Validation("ROUTE_EMPTY", "航线 GeoJSON 为空"))
        }
        return try {
            val root = json.parseToJsonElement(geoJsonRaw).jsonObject
            val points = mutableListOf<Wgs84Point>()
            extractFromElement(root, points)
            if (points.isEmpty()) {
                AppResult.Failure(AppError.Validation("ROUTE_INVALID", "未从 GeoJSON 中解析到有效 WGS84 航点"))
            } else {
                AppResult.Success(points)
            }
        } catch (ex: Throwable) {
            AppResult.Failure(AppError.Serialization("GeoJSON 航线解析失败: ${ex.message}", ex))
        }
    }

    private fun extractFromElement(obj: JsonObject, out: MutableList<Wgs84Point>) {
        val type = obj["type"]?.jsonPrimitive?.content.orEmpty()
        when (type) {
            "FeatureCollection" -> {
                obj["features"]?.jsonArray?.forEach { feat ->
                    (feat as? JsonObject)?.let { extractFromElement(it, out) }
                }
            }
            "Feature" -> {
                (obj["geometry"] as? JsonObject)?.let { extractFromElement(it, out) }
            }
            "GeometryCollection" -> {
                obj["geometries"]?.jsonArray?.forEach { geom ->
                    (geom as? JsonObject)?.let { extractFromElement(it, out) }
                }
            }
            "Point" -> {
                obj["coordinates"]?.jsonArray?.let { parseCoordTuple(it)?.let(out::add) }
            }
            "LineString", "MultiPoint" -> {
                obj["coordinates"]?.jsonArray?.forEach { item ->
                    (item as? JsonArray)?.let { parseCoordTuple(it)?.let(out::add) }
                }
            }
            "Polygon", "MultiLineString" -> {
                // Take the exterior ring / first line string
                obj["coordinates"]?.jsonArray?.firstOrNull()?.let { ring ->
                    (ring as? JsonArray)?.forEach { item ->
                        (item as? JsonArray)?.let { parseCoordTuple(it)?.let(out::add) }
                    }
                }
            }
            "MultiPolygon" -> {
                obj["coordinates"]?.jsonArray?.firstOrNull()?.let { poly ->
                    (poly as? JsonArray)?.firstOrNull()?.let { ring ->
                        (ring as? JsonArray)?.forEach { item ->
                            (item as? JsonArray)?.let { parseCoordTuple(it)?.let(out::add) }
                        }
                    }
                }
            }
        }
    }

    private fun parseCoordTuple(arr: JsonArray): Wgs84Point? {
        if (arr.size < 2) return null
        val lon = arr[0].jsonPrimitive.doubleOrNull ?: return null
        val lat = arr[1].jsonPrimitive.doubleOrNull ?: return null
        return Wgs84Point(latitude = lat, longitude = lon).takeIf { it.isValid() }
    }
}
