package com.dji.fireops.feature.telemetry

import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.network.mqtt.TelemetryPayload
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Pure encoder converting telemetry snapshots into compact numeric payloads for EMQX QoS 0.
 * Strictly drops invalid GPS / (0,0) coordinates — zero fake (0,0) frames are ever emitted.
 */
@Singleton
class TelemetryEncoder @Inject constructor() {

    fun encode(
        droneCode: String,
        snapshot: AircraftTelemetrySnapshot,
        currentWaypointIndex: Int?,
        timestampMs: Long = System.currentTimeMillis()
    ): TelemetryPayload? {
        val loc = snapshot.location ?: return null
        if (!loc.isValid()) return null

        val relMeters = snapshot.relativeAltitude.meters.takeIf { it.isFinite() } ?: 0.0
        val takeoffAsl = snapshot.takeoffAltitudeAsl?.meters?.takeIf { it.isFinite() } ?: 0.0
        val aslMeters = takeoffAsl + relMeters

        return TelemetryPayload(
            d = droneCode.ifBlank { snapshot.modelName },
            m = 2,
            lng = (loc.longitude * 1e7).roundToLong(),
            lat = (loc.latitude * 1e7).roundToLong(),
            rAlt = (relMeters * 1000.0).roundToInt(),
            alt = (aslMeters * 1000.0).roundToInt(),
            yaw = (safeFinite(snapshot.yawDegrees) * 10.0).roundToInt(),
            pit = (safeFinite(snapshot.pitchDegrees) * 10.0).roundToInt(),
            rol = (safeFinite(snapshot.rollDegrees) * 10.0).roundToInt(),
            vx = (safeFinite(snapshot.velocityX) * 100.0).roundToInt(),
            vy = (safeFinite(snapshot.velocityY) * 100.0).roundToInt(),
            vz = (safeFinite(snapshot.velocityZ) * 100.0).roundToInt(),
            bat = snapshot.batteryPercent?.coerceIn(0, 100),
            wp = currentWaypointIndex,
            ts = timestampMs
        )
    }

    private fun safeFinite(v: Double): Double = if (v.isFinite()) v else 0.0
}
