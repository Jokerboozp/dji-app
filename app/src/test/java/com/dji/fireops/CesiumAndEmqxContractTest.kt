package com.dji.fireops

import com.dji.fireops.dji.AircraftTelemetrySnapshot
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.telemetry.TelemetryEncoder
import com.dji.fireops.feature.terrain.CesiumJsBridge
import com.dji.fireops.feature.terrain.CesiumPeakParser
import com.dji.fireops.network.mqtt.EmqxTopics
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CesiumAndEmqxContractTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    @Test
    fun cesiumPeakParser_handles_numbers_strings_and_rejects_invalid_bounds() {
        val numericPeak = CesiumPeakParser.parse("""{"lng":108.826,"lat":34.205,"height":1280.5}""", json)
        assertNotNull(numericPeak)
        assertEquals(108.826, numericPeak!!.location.longitude, 1e-6)
        assertEquals(34.205, numericPeak.location.latitude, 1e-6)
        assertEquals(1280.5, numericPeak.peakAltitudeAsl.meters, 1e-3)

        val stringPeak = CesiumPeakParser.parse("""{"lng":"108.825","lat":"34.203","height":"950"}""", json)
        assertNotNull(stringPeak)
        assertEquals(950.0, stringPeak!!.peakAltitudeAsl.meters, 1e-3)

        assertNull(CesiumPeakParser.parse(null, json))
        assertNull(CesiumPeakParser.parse("not-json", json))
        assertNull(CesiumPeakParser.parse("""{"lng":0.0,"lat":0.0,"height":800}""", json))
        assertNull(CesiumPeakParser.parse("""{"lng":108.8,"lat":95.0,"height":800}""", json))
        assertNull(CesiumPeakParser.parse("""{"lng":108.8,"lat":34.2,"height":12000}""", json))
        assertNull(CesiumPeakParser.parse("""{"lng":108.8,"lat":34.2,"height":-900}""", json))
    }

    @Test
    fun cesiumJsBridge_exposes_control_token_and_validates_callbacks() {
        var validCount = 0
        var invalidReason: String? = null
        val bridge = CesiumJsBridge(
            locationJson = """{"startLongitude":"108.82","startLatitude":"34.20"}""",
            json = json,
            onValidPeak = { _, _, _ -> validCount++ },
            onInvalidPeak = { invalidReason = it }
        )

        assertEquals("control", bridge.getToken())
        assertTrue(bridge.getLocation().contains("108.82"))

        bridge.callbackMaxHeight("""{"lng":0,"lat":0,"height":500}""")
        assertEquals(0, validCount)
        assertNotNull(invalidReason)

        bridge.callbackMaxHeight("""{"lng":108.824,"lat":34.203,"height":850}""")
        assertEquals(1, validCount)
    }

    @Test
    fun emqxTopics_and_compactTelemetry_and_runtimeDefaults_match_spec() {
        assertEquals("uav/RC-001/status", EmqxTopics.status("RC-001"))
        assertEquals("uav/RC-001/telemetry", EmqxTopics.telemetry("RC-001"))
        assertEquals("uav/RC-001/cmd", EmqxTopics.cmd("RC-001"))
        assertEquals("uav/RC-001/cmd/ack", EmqxTopics.cmdAck("RC-001"))
        assertEquals("uav/RC-001/ptz", EmqxTopics.ptz("RC-001"))

        val encoder = TelemetryEncoder()
        assertNull(encoder.encode("M30T", AircraftTelemetrySnapshot(location = Wgs84Point(0.0, 0.0)), null, 1L))

        val snap = AircraftTelemetrySnapshot(
            connected = true,
            modelName = "M30T",
            location = Wgs84Point(34.2007035, 108.8206850),
            relativeAltitude = RelativeHeightMeters(120.5),
            takeoffAltitudeAsl = AslAltitudeMeters(450.0),
            yawDegrees = 90.0,
            pitchDegrees = -2.5,
            rollDegrees = 1.0,
            velocityX = 8.25,
            velocityY = 0.0,
            velocityZ = -0.5,
            batteryPercent = 85
        )
        val payload = encoder.encode("UAV-001", snap, currentWaypointIndex = 2, timestampMs = 1765440000000L)
        assertNotNull(payload)
        val bytes = json.encodeToString(payload!!).toByteArray(Charsets.UTF_8).size
        assertTrue("Compact telemetry frame ($bytes B) must stay < 220 B", bytes < 220)

        assertFalse(AppConfig.defaultForRuntime(isSimulation = false, isDebug = false).demoModeEnabled)
        assertTrue(AppConfig.defaultForRuntime(isSimulation = true, isDebug = false).demoModeEnabled)
        assertTrue(AppConfig.defaultForRuntime(isSimulation = false, isDebug = true).demoModeEnabled)
    }
}
