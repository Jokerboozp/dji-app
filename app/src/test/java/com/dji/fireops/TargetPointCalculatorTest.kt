package com.dji.fireops

import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.validator.LaserMeasureState
import com.dji.fireops.domain.validator.TargetCalculationResult
import com.dji.fireops.domain.validator.TargetPointCalculator
import com.dji.fireops.domain.validator.TargetSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TargetPointCalculatorTest {

    private val calculator = TargetPointCalculator()
    private val aircraft = Wgs84Point(34.2007035, 108.8206850)

    @Test
    fun prefers_valid_laser_measure_over_gimbal_fallback() {
        val laserPt = Wgs84Point(34.2025, 108.8225)
        val res = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 45.0,
            gimbalPitchDegrees = -30.0,
            gimbalYawDegrees = 45.0,
            laserState = LaserMeasureState(isValid = true, distanceMeters = 260.0, targetLocation = laserPt)
        )
        assertTrue(res is TargetCalculationResult.Valid)
        val valid = res as TargetCalculationResult.Valid
        assertEquals(TargetSource.LASER, valid.source)
        assertEquals(laserPt, valid.point)
    }

    @Test
    fun falls_back_to_gimbal_trigonometry_when_laser_invalid() {
        val res = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 90.0,
            gimbalPitchDegrees = -45.0,
            gimbalYawDegrees = 90.0,
            laserState = LaserMeasureState(isValid = false)
        )
        assertTrue(res is TargetCalculationResult.Valid)
        val valid = res as TargetCalculationResult.Valid
        assertEquals(TargetSource.GIMBAL_ESTIMATE, valid.source)
        assertEquals(100.0, valid.horizontalDistanceMeters, 1.5)
        assertTrue(valid.point.longitude > aircraft.longitude)
    }

    @Test
    fun rejects_flat_pitch_zero_height_and_invalid_gps() {
        // Horizontal or upward gimbal pitch (> -5°) diverges -> blocked
        val flatPitch = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = -2.0,
            gimbalYawDegrees = 0.0,
            laserState = LaserMeasureState(isValid = false)
        )
        assertTrue(flatPitch is TargetCalculationResult.Unavailable)

        val zeroHeight = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(0.0),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = -45.0,
            gimbalYawDegrees = 0.0,
            laserState = LaserMeasureState(isValid = false)
        )
        assertTrue(zeroHeight is TargetCalculationResult.Unavailable)

        val badGps = calculator.calculate(
            aircraftLocation = Wgs84Point(0.0, 0.0),
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = -45.0,
            gimbalYawDegrees = 0.0,
            laserState = LaserMeasureState(isValid = false)
        )
        assertTrue(badGps is TargetCalculationResult.Unavailable)
    }

    @Test
    fun tier1_projects_laser_slant_distance_when_direct_target_missing() {
        val res = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = -30.0,
            gimbalYawDegrees = 90.0,
            laserState = LaserMeasureState(
                isValid = true,
                distanceMeters = 200.0,
                targetLocation = null
            )
        )
        assertTrue(res is TargetCalculationResult.Valid)
        val valid = res as TargetCalculationResult.Valid
        assertEquals(TargetSource.LASER, valid.source)
        assertEquals(200.0, valid.slantDistanceMeters ?: 0.0, 0.01)
        assertEquals(173.2, valid.horizontalDistanceMeters, 2.0)
        assertTrue(valid.point.longitude > aircraft.longitude)
    }

    @Test
    fun rejects_upward_pitch_in_laser_fallback_and_non_finite_values() {
        val upwardLaser = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = -0.5,
            gimbalYawDegrees = 0.0,
            laserState = LaserMeasureState(
                isValid = true,
                distanceMeters = 300.0,
                targetLocation = null
            )
        )
        assertTrue(upwardLaser is TargetCalculationResult.Unavailable)

        val nanHeight = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(Double.NaN),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = -45.0,
            gimbalYawDegrees = 0.0,
            laserState = LaserMeasureState(isValid = false)
        )
        assertTrue(nanHeight is TargetCalculationResult.Unavailable)

        val infPitch = calculator.calculate(
            aircraftLocation = aircraft,
            relativeHeight = RelativeHeightMeters(100.0),
            aircraftYawDegrees = 0.0,
            gimbalPitchDegrees = Double.POSITIVE_INFINITY,
            gimbalYawDegrees = 0.0,
            laserState = LaserMeasureState(isValid = false)
        )
        assertTrue(infPitch is TargetCalculationResult.Unavailable)
    }
}
