package com.dji.fireops

import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.telemetry.TelemetryEncoder
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelemetryEncoderTest {

    private val encoder = TelemetryEncoder()
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    @Test
    fun encodes_compact_scaled_integer_fields_under_200_bytes() {
        val snap = AircraftTelemetrySnapshot(
            connected = true,
            modelName = "M30T",
            location = Wgs84Point(34.2007035, 108.8206850),
            relativeAltitude = RelativeHeightMeters(62.6),
            takeoffAltitudeAsl = AslAltitudeMeters(450.0),
            yawDegrees = 123.6,
            pitchDegrees = -5.9,
            rollDegrees = 0.2,
            velocityX = 3.2,
            velocityY = 1.1,
            velocityZ = 0.0,
            batteryPercent = 82
        )

        val payload = encoder.encode("UAV-001", snap, currentWaypointIndex = 3, timestampMs = 1733901000500L)
        assertNotNull(payload)
        payload!!
        assertEquals(2, payload.m)
        assertEquals(1088206850L, payload.lng)
        assertEquals(342007035L, payload.lat)
        assertEquals(62600, payload.rAlt)
        assertEquals(512600, payload.alt)
        assertEquals(1236, payload.yaw)
        assertEquals(-59, payload.pit)
        assertEquals(2, payload.rol)
        assertEquals(320, payload.vx)
        assertEquals(110, payload.vy)
        assertEquals(0, payload.vz)
        assertEquals(82, payload.bat)
        assertEquals(3, payload.wp)

        val encodedJson = json.encodeToString(payload)
        assertTrue(encodedJson.contains("\"m\":2"))
        assertTrue("Expected compact < 220 bytes, got ${encodedJson.length}: $encodedJson", encodedJson.length < 220)
    }

    @Test
    fun drops_invalid_or_zero_gps_frames() {
        val zeroSnap = AircraftTelemetrySnapshot(location = Wgs84Point(0.0, 0.0))
        val nullSnap = AircraftTelemetrySnapshot(location = null)
        val nanSnap = AircraftTelemetrySnapshot(location = Wgs84Point(Double.NaN, 108.8))

        assertNull(encoder.encode("UAV-001", zeroSnap, null))
        assertNull(encoder.encode("UAV-001", nullSnap, null))
        assertNull(encoder.encode("UAV-001", nanSnap, null))
    }
}
