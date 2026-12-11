package com.dji.fireops.domain.model

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Explicit WGS84 <-> GCJ02 conversions enforced at AMap map boundaries.
 */
object CoordinateConverter {

    private const val SEMI_MAJOR_AXIS = 6378245.0
    private const val ECCENTRICITY_SQ = 0.00669342162296594323

    fun Wgs84Point.toGcj02(): Gcj02Point {
        if (!isValid() || isOutOfChina(latitude, longitude)) {
            return Gcj02Point(latitude, longitude)
        }
        val (dLat, dLon) = delta(latitude, longitude)
        return Gcj02Point(latitude + dLat, longitude + dLon)
    }

    fun Gcj02Point.toWgs84(): Wgs84Point {
        if (!isValid() || isOutOfChina(latitude, longitude)) {
            return Wgs84Point(latitude, longitude)
        }
        // Iterative refinement reaches < 0.05m inverse accuracy
        var wgsLat = latitude
        var wgsLon = longitude
        repeat(4) {
            val (dLat, dLon) = delta(wgsLat, wgsLon)
            val estLat = wgsLat + dLat
            val estLon = wgsLon + dLon
            wgsLat += latitude - estLat
            wgsLon += longitude - estLon
        }
        return Wgs84Point(wgsLat, wgsLon)
    }

    private fun delta(lat: Double, lon: Double): Pair<Double, Double> {
        val x = lon - 105.0
        val y = lat - 35.0
        var dLat = transformLat(x, y)
        var dLon = transformLon(x, y)
        val radLat = lat / 180.0 * PI
        var magic = sin(radLat)
        magic = 1 - ECCENTRICITY_SQ * magic * magic
        val sqrtMagic = sqrt(magic)
        dLat = (dLat * 180.0) / ((SEMI_MAJOR_AXIS * (1 - ECCENTRICITY_SQ)) / (magic * sqrtMagic) * PI)
        dLon = (dLon * 180.0) / (SEMI_MAJOR_AXIS / sqrtMagic * cos(radLat) * PI)
        return dLat to dLon
    }

    private fun isOutOfChina(lat: Double, lon: Double): Boolean {
        return lon < 72.004 || lon > 137.8347 || lat < 0.8293 || lat > 55.8271
    }

    private fun transformLat(x: Double, y: Double): Double {
        var ret = -100.0 + 2.0 * x + 3.0 * y + 0.2 * y * y + 0.1 * x * y + 0.2 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(y * PI) + 40.0 * sin(y / 3.0 * PI)) * 2.0 / 3.0
        ret += (160.0 * sin(y / 12.0 * PI) + 320 * sin(y * PI / 30.0)) * 2.0 / 3.0
        return ret
    }

    private fun transformLon(x: Double, y: Double): Double {
        var ret = 300.0 + x + 2.0 * y + 0.1 * x * x + 0.1 * x * y + 0.1 * sqrt(abs(x))
        ret += (20.0 * sin(6.0 * x * PI) + 20.0 * sin(2.0 * x * PI)) * 2.0 / 3.0
        ret += (20.0 * sin(x * PI) + 40.0 * sin(x / 3.0 * PI)) * 2.0 / 3.0
        ret += (150.0 * sin(x / 12.0 * PI) + 300.0 * sin(x / 30.0 * PI)) * 2.0 / 3.0
        return ret
    }
}
