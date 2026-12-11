package com.dji.fireops

import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.CoordinateConverter.toGcj02
import com.dji.fireops.domain.model.CoordinateConverter.toWgs84
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.AltitudeCheckResult
import com.dji.fireops.domain.validator.AltitudeSafetyValidator
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordinateAndAltitudeSafetyTest {

    private val altitudeValidator = AltitudeSafetyValidator()

    @Test
    fun wgs84_to_gcj02_round_trip_stays_submeter_accurate() {
        val original = Wgs84Point(34.2007035, 108.8206850)
        val gcj = original.toGcj02()
        assertTrue(gcj.latitude != original.latitude)
        val restored = gcj.toWgs84()
        val driftMeters = original.distanceMetersTo(restored)
        assertTrue("Expected < 0.5m drift, got $driftMeters", driftMeters < 0.5)
    }

    @Test
    fun altitude_validator_blocks_mountain_collision_risk_and_missing_takeoff_asl() {
        val risk = altitudeValidator.validate(
            takeoffAltitudeAsl = AslAltitudeMeters(450.0),
            relativeFlightHeight = RelativeHeightMeters(120.0), // 570m ASL
            pathPeakAsl = AslAltitudeMeters(560.0),
            safetyMarginMeters = 25.0 // requires 585m ASL
        )
        assertTrue(risk is AltitudeCheckResult.CollisionRisk)

        val missingTakeoff = altitudeValidator.validate(
            takeoffAltitudeAsl = null,
            relativeFlightHeight = RelativeHeightMeters(200.0),
            pathPeakAsl = AslAltitudeMeters(560.0),
            safetyMarginMeters = 25.0
        )
        assertTrue(missingTakeoff is AltitudeCheckResult.CollisionRisk)

        val safe = altitudeValidator.validate(
            takeoffAltitudeAsl = AslAltitudeMeters(450.0),
            relativeFlightHeight = RelativeHeightMeters(200.0), // 650m ASL
            pathPeakAsl = AslAltitudeMeters(560.0),
            safetyMarginMeters = 25.0 // requires 585m ASL -> clearance 90m
        )
        assertTrue(safe is AltitudeCheckResult.Safe)
        assertTrue((safe as AltitudeCheckResult.Safe).clearanceMeters >= 90.0)
    }
}
