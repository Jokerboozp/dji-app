package com.dji.fireops

import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.remote.RemoteCommandCoordinator
import com.dji.fireops.network.mqtt.CmdAckCode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteCommandCoordinatorTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; encodeDefaults = true; explicitNulls = false }

    @Test
    fun rejects_expired_duplicate_invalid_and_unhealthy_takeoff_commands() = runBlocking {
        val aircraft = FakeAircraftGateway()
        val emqx = FakeEmqxPort()
        val prefs = FakePreferencesPort()
        val orchestrator = buildTestOrchestrator(aircraft = aircraft, emqx = emqx, prefs = prefs)
        val coordinator = RemoteCommandCoordinator(emqx, orchestrator, aircraft, prefs, json)

        val now = 1_750_000_000_000L

        // 1. Malformed JSON
        coordinator.handleRawCommand("{corrupt", now)
        assertEquals(CmdAckCode.INVALID_PAYLOAD, emqx.publishedAcks.last().code)

        // 2. Expired command (> 15s)
        coordinator.handleRawCommand("""{"reqId":"r1","cmd":"TAKEOFF","orderId":"1829301","ts":${now - 20_000L}}""", now)
        assertEquals(CmdAckCode.CMD_EXPIRED, emqx.publishedAcks.last().code)
        assertFalse(emqx.publishedAcks.last().ok)

        // 3. Invalid GPS (0,0) -> NO_GPS
        aircraft.state.value = aircraft.state.value.copy(location = Wgs84Point(0.0, 0.0))
        coordinator.handleRawCommand("""{"reqId":"r2","cmd":"TAKEOFF","orderId":"1829301","ts":$now}""", now)
        assertEquals(CmdAckCode.NO_GPS, emqx.publishedAcks.last().code)

        // 4. Duplicate reqId r2 -> DUPLICATE_REQ
        aircraft.state.value = aircraft.state.value.copy(location = Wgs84Point(34.2007, 108.8206))
        coordinator.handleRawCommand("""{"reqId":"r2","cmd":"TAKEOFF","orderId":"1829301","ts":$now}""", now)
        assertEquals(CmdAckCode.DUPLICATE_REQ, emqx.publishedAcks.last().code)

        // 5. Disconnected aircraft
        aircraft.state.value = aircraft.state.value.copy(connected = false)
        coordinator.handleRawCommand("""{"reqId":"r3","cmd":"TAKEOFF","orderId":"1829301","ts":$now}""", now)
        assertEquals(CmdAckCode.AIRCRAFT_DISCONNECTED, emqx.publishedAcks.last().code)
    }

    @Test
    fun executes_valid_takeoff_until_physical_liftoff_and_routes_ptz_zoom() = runBlocking {
        val aircraft = FakeAircraftGateway()
        val waypoint = FakeWaypointGateway(autoFlyOnStart = true, aircraft = aircraft)
        val emqx = FakeEmqxPort()
        val prefs = FakePreferencesPort()
        val orchestrator = buildTestOrchestrator(aircraft = aircraft, waypoint = waypoint, emqx = emqx, prefs = prefs)
        val coordinator = RemoteCommandCoordinator(emqx, orchestrator, aircraft, prefs, json)

        val now = 1_750_000_000_000L
        coordinator.handleRawCommand(
            """{"reqId":"r-ok-1","cmd":"TAKEOFF","orderId":"1829301","routeId":"R-1001","ts":$now}""",
            now
        )

        val lastAck = emqx.publishedAcks.last()
        assertTrue(lastAck.ok)
        assertEquals("COMPLETED", lastAck.phase)
        assertEquals(CmdAckCode.OK, lastAck.code)
        assertEquals(100, lastAck.progress)

        // Busy mission rejects concurrent TAKEOFF
        coordinator.handleRawCommand(
            """{"reqId":"r-busy","cmd":"TAKEOFF","orderId":"1829301","ts":$now}""",
            now
        )
        assertEquals(CmdAckCode.MISSION_BUSY, emqx.publishedAcks.last().code)

        // PTZ & Zoom routing
        coordinator.handleRawPtz("""{"act":"GIMBAL","dir":"DOWN"}""")
        assertEquals(-10.0, aircraft.lastGimbalPitchSpeed!!, 1e-4)
        coordinator.handleRawPtz("""{"act":"GIMBAL","dir":"RECENTER"}""")
        assertEquals(1, aircraft.recenterCount)
        coordinator.handleRawPtz("""{"act":"ZOOM","focal":6.0}""")
        assertEquals(6.0, aircraft.lastZoomFactor!!, 1e-4)
    }
}
