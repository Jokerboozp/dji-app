package com.dji.fireops.domain.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Compile-time isolation of vertical elevation references to prevent mountain collision bugs.
 */
@JvmInline
value class RelativeHeightMeters(val meters: Double)

@JvmInline
value class AslAltitudeMeters(val meters: Double)

@JvmInline
value class EllipsoidHeightMeters(val meters: Double)

/**
 * WGS84 coordinates used by DJI Flight Controller, WPMZ KMZ, KML, REST APIs, EMQX, and Cesium H5.
 */
data class Wgs84Point(
    val latitude: Double,
    val longitude: Double
) {
    fun isValid(): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (abs(latitude) < 1e-6 && abs(longitude) < 1e-6) return false
        return latitude in -90.0..90.0 && longitude in -180.0..180.0
    }

    fun distanceMetersTo(other: Wgs84Point): Double {
        val earthRadius = 6_371_000.0
        val dLat = Math.toRadians(other.latitude - latitude)
        val dLon = Math.toRadians(other.longitude - longitude)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(latitude)) * cos(Math.toRadians(other.latitude)) *
            sin(dLon / 2) * sin(dLon / 2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return earthRadius * c
    }

    fun bearingDegreesTo(other: Wgs84Point): Double {
        val lat1 = Math.toRadians(latitude)
        val lat2 = Math.toRadians(other.latitude)
        val dLon = Math.toRadians(other.longitude - longitude)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        val bearing = Math.toDegrees(atan2(y, x))
        return (bearing + 360.0) % 360.0
    }
}

/**
 * GCJ02 coordinates used exclusively at the AMap rendering and map-pick boundary.
 */
data class Gcj02Point(
    val latitude: Double,
    val longitude: Double
) {
    fun isValid(): Boolean {
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        if (abs(latitude) < 1e-6 && abs(longitude) < 1e-6) return false
        return latitude in -90.0..90.0 && longitude in -180.0..180.0
    }
}
