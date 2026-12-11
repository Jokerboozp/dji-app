package com.dji.fireops

import com.dji.fireops.dji.WaypointExecuteState
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.PilotInfo
import com.dji.fireops.feature.flight.FinishReason
import com.dji.fireops.feature.flight.SortieMode
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.feature.flight.WaylineSubState
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissionOrchestratorStateMachineTest {

    @Test
    fun normal_sortie_converges_passive_fc_takeover_and_finish_then_ends_without_zero_coords() = runBlocking {
        val aircraft = FakeAircraftGateway()
        val waypoint = FakeWaypointGateway(autoFlyOnStart = true, aircraft = aircraft)
        val live = FakeLiveStreamGateway()
        val orders = FakeOrderGateway()
        val emqx = FakeEmqxPort()
        val pending = FakePendingSyncPort()
        val orchestrator = buildTestOrchestrator(
            aircraft = aircraft,
            waypoint = waypoint,
            live = live,
            orders = orders,
            pendingSync = pending,
            emqx = emqx
        )

        val order = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data.first()
        val res = orchestrator.startNormalOrReconSortie(
            order = order,
            pilot = PilotInfo("P-101", "Zhang"),
            routeId = order.routeList.first().id
        )
        assertTrue(res is AppResult.Success)
        assertTrue(live.liveState.value.isStreaming)

        val active = orchestrator.sessionState.value as SortieSessionState.Active
        assertEquals(SortieMode.WAYLINE, active.sortieMode)
        assertTrue(active.waylineState is WaylineSubState.Executing)

        // Simulate pilot flipping physical RC switch (passive FC INTERRUPTED)
        waypoint.execState.value = WaypointExecuteState.INTERRUPTED
        delay(80)
        val takeoverState = orchestrator.sessionState.value as SortieSessionState.Active
        assertEquals(WaylineSubState.Paused, takeoverState.waylineState)
        assertTrue(takeoverState.manualTakeover)
        assertTrue(emqx.publishedStatuses.any { it.state == "MANUAL_TAKEOVER" })

        // Simulate wayline naturally finishing
        waypoint.execState.value = WaypointExecuteState.FINISHED
        delay(80)
        val finishedState = orchestrator.sessionState.value as SortieSessionState.Active
        assertEquals(WaylineSubState.Finished(FinishReason.COMPLETED), finishedState.waylineState)
        assertTrue(emqx.publishedStatuses.any { it.state == "FINISHED" })

        // End order cleanly
        val endRes = orchestrator.endOrder(EndOrderRequest(order.id, "0"))
        assertTrue(endRes is AppResult.Success)
        assertFalse(live.liveState.value.isStreaming)
        assertTrue(orchestrator.sessionState.value is SortieSessionState.Ended)
        assertEquals("IDLE", emqx.publishedStatuses.last().state)
        assertTrue(emqx.publishedTelemetry.none { it.lat == 0L && it.lng == 0L })
    }

    @Test
    fun offline_end_order_enqueues_pending_sync_and_retries_cleanly() = runBlocking {
        val orders = FakeOrderGateway()
        val pending = FakePendingSyncPort()
        val emqx = FakeEmqxPort()
        val live = FakeLiveStreamGateway()
        val orchestrator = buildTestOrchestrator(
            live = live,
            orders = orders,
            pendingSync = pending,
            emqx = emqx
        )

        val order = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data.first()
        orchestrator.startNormalOrReconSortie(order, PilotInfo("P-101", "Zhang"), order.routeList.first().id)

        // End while offline
        val endRes = orchestrator.endOrder(
            EndOrderRequest(order.id, "1", endAnomalousReason = "信号中断"),
            simulateOfflineFailure = true
        )
        assertTrue(endRes is AppResult.Failure)
        assertFalse(live.liveState.value.isStreaming)
        val endedState = orchestrator.sessionState.value as SortieSessionState.Ended
        assertTrue(endedState.syncPending)
        assertEquals(1, pending.pendingItems.value.size)

        // Recover connectivity & retry
        val synced = orchestrator.retryPendingEndOrders()
        assertEquals(1, synced)
        assertTrue(pending.pendingItems.value.isEmpty())
    }

    @Test
    fun firefighting_collision_risk_blocks_sortie_before_api_sync() = runBlocking {
        val orders = FakeOrderGateway()
        val aircraft = FakeAircraftGateway()
        aircraft.state.value = aircraft.state.value.copy(
            takeoffAltitudeAsl = com.dji.fireops.domain.model.AslAltitudeMeters(450.0)
        )
        val orchestrator = buildTestOrchestrator(aircraft = aircraft, orders = orders)
        val fireOrder = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data
            .first { it.id == "1829302" }

        // 450 + 120 - 25 (safetyMargin) = 545m < 620m peak -> CollisionRisk!
        val res = orchestrator.startFirefightingSortie(
            order = fireOrder,
            pilot = PilotInfo("P-102", "Li"),
            firePoint = com.dji.fireops.domain.model.Wgs84Point(34.20592, 108.82641),
            peakInfo = com.dji.fireops.domain.model.PeakInfo(
                com.dji.fireops.domain.model.Wgs84Point(34.204, 108.825),
                com.dji.fireops.domain.model.AslAltitudeMeters(620.0)
            ),
            flightHeight = com.dji.fireops.domain.model.RelativeHeightMeters(120.0),
            flightSpeedMps = 10.0
        )

        assertTrue(res is AppResult.Failure)
        assertEquals(
            "ALTITUDE_COLLISION_RISK",
            ((res as AppResult.Failure).error as? com.dji.fireops.domain.model.AppError.Validation)?.code
        )
        val failed = orchestrator.sessionState.value as SortieSessionState.Failed
        assertEquals(com.dji.fireops.feature.flight.MissionStage.PREPARE_KMZ, failed.stage)
        assertEquals(0, orders.updateStatusCallCount)
        assertEquals(0, orders.newFlightCallCount)
    }

    @Test
    fun firefighting_safe_sortie_calls_newFlight_with_firepoint_and_peak() = runBlocking {
        val orders = FakeOrderGateway()
        val aircraft = FakeAircraftGateway()
        aircraft.state.value = aircraft.state.value.copy(
            takeoffAltitudeAsl = com.dji.fireops.domain.model.AslAltitudeMeters(500.0)
        )
        val orchestrator = buildTestOrchestrator(aircraft = aircraft, orders = orders)
        val fireOrder = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data
            .first { it.id == "1829302" }

        val targetFire = com.dji.fireops.domain.model.Wgs84Point(34.20592, 108.82641)
        val peak = com.dji.fireops.domain.model.PeakInfo(
            com.dji.fireops.domain.model.Wgs84Point(34.204, 108.825),
            com.dji.fireops.domain.model.AslAltitudeMeters(580.0)
        )
        // 500 + 120 - 25 = 595m >= 580m -> SAFE
        val res = orchestrator.startFirefightingSortie(
            order = fireOrder,
            pilot = PilotInfo("P-102", "Li"),
            firePoint = targetFire,
            peakInfo = peak,
            flightHeight = com.dji.fireops.domain.model.RelativeHeightMeters(120.0),
            flightSpeedMps = 12.0
        )

        assertTrue(res is AppResult.Success)
        assertEquals(1, orders.updateStatusCallCount)
        assertEquals(1, orders.newFlightCallCount)
        assertEquals(targetFire, orders.lastNewFlightFirePoint)
        assertEquals(peak, orders.lastNewFlightPeak)
        assertTrue(orchestrator.sessionState.value is SortieSessionState.Active)
    }

    @Test
    fun new_sortie_skips_markOrderExecuting_and_increments_newFlight() = runBlocking {
        val orders = FakeOrderGateway()
        val waypoint = FakeWaypointGateway(autoFlyOnStart = true)
        val orchestrator = buildTestOrchestrator(waypoint = waypoint, orders = orders)
        val order = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data.first()

        val firstRes = orchestrator.startNormalOrReconSortie(
            order, PilotInfo("P-101", "Zhang"), order.routeList.first().id, isNewSortie = false
        )
        assertTrue(firstRes is AppResult.Success)
        assertEquals(1, orders.updateStatusCallCount)
        assertEquals(1, orders.newFlightCallCount)

        val secondRes = orchestrator.startNormalOrReconSortie(
            order, PilotInfo("P-101", "Zhang"), order.routeList.last().id, isNewSortie = true
        )
        assertTrue(secondRes is AppResult.Success)
        assertEquals(1, orders.updateStatusCallCount)
        assertEquals(2, orders.newFlightCallCount)
        assertTrue(waypoint.stopCount >= 1)
    }

    @Test
    fun routeless_recon_order_enters_manual_recon_mode() = runBlocking {
        val orders = FakeOrderGateway()
        val orchestrator = buildTestOrchestrator(orders = orders)
        val reconOrder = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data
            .first { it.id == "1829304" }

        val res = orchestrator.startNormalOrReconSortie(reconOrder, PilotInfo("P-101", "Zhang"), null)
        assertTrue(res is AppResult.Success)
        val active = orchestrator.sessionState.value as SortieSessionState.Active
        assertEquals(com.dji.fireops.feature.flight.SortieMode.MANUAL_RECON, active.sortieMode)
        assertEquals(com.dji.fireops.feature.flight.WaylineSubState.NotApplicable, active.waylineState)
    }

    @Test
    fun remote_takeoff_guards_reject_no_pilot_firefighting_routeless_and_road_traffic() = runBlocking {
        val orders = FakeOrderGateway()
        val allDemo = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data
        val normalTemplate = allDemo.first { it.id == "1829301" }
        val fireOrder = allDemo.first { it.id == "1829302" }
        val routelessRecon = allDemo.first { it.id == "1829304" }
        val roadBlocked = allDemo.first { it.id == "1829305" }
        orders.overrideOrders = listOf(
            normalTemplate.copy(id = "NO_PILOT_ORD", pilotInfoList = emptyList()),
            fireOrder,
            routelessRecon,
            roadBlocked
        )
        val orchestrator = buildTestOrchestrator(orders = orders)

        val noPilot = orchestrator.startRemoteTakeoff("NO_PILOT_ORD", "R-1001") { _, _ -> }
        assertTrue(noPilot is AppResult.Failure)
        assertEquals(
            com.dji.fireops.network.mqtt.CmdAckCode.NO_PILOT,
            ((noPilot as AppResult.Failure).error as? com.dji.fireops.domain.model.AppError.Validation)?.code
        )

        val fireReject = orchestrator.startRemoteTakeoff("1829302", null) { _, _ -> }
        assertTrue(fireReject is AppResult.Failure)
        assertEquals(
            com.dji.fireops.network.mqtt.CmdAckCode.ROUTE_INVALID,
            ((fireReject as AppResult.Failure).error as? com.dji.fireops.domain.model.AppError.Validation)?.code
        )

        val routelessReject = orchestrator.startRemoteTakeoff("1829304", null) { _, _ -> }
        assertTrue(routelessReject is AppResult.Failure)
        assertEquals(
            com.dji.fireops.network.mqtt.CmdAckCode.ROUTE_INVALID,
            ((routelessReject as AppResult.Failure).error as? com.dji.fireops.domain.model.AppError.Validation)?.code
        )

        val roadReject = orchestrator.startRemoteTakeoff("1829305", "R-1001") { _, _ -> }
        assertTrue(roadReject is AppResult.Failure)
        assertEquals(
            com.dji.fireops.network.mqtt.CmdAckCode.AIRSPACE_UNAPPROVED,
            ((roadReject as AppResult.Failure).error as? com.dji.fireops.domain.model.AppError.Validation)?.code
        )
    }

    @Test
    fun remote_takeoff_times_out_when_aircraft_never_lifts_off() = kotlinx.coroutines.test.runTest {
        val orders = FakeOrderGateway()
        val aircraft = FakeAircraftGateway()
        val waypoint = FakeWaypointGateway(autoFlyOnStart = false, aircraft = aircraft)
        val orchestrator = buildTestOrchestrator(aircraft = aircraft, waypoint = waypoint, orders = orders)

        val res = orchestrator.startRemoteTakeoff("1829301", "R-1001") { _, _ -> }
        assertTrue(res is AppResult.Failure)
        assertEquals(
            com.dji.fireops.network.mqtt.CmdAckCode.TAKEOFF_TIMEOUT,
            ((res as AppResult.Failure).error as? com.dji.fireops.domain.model.AppError.Validation)?.code
        )
    }

    @Test
    fun software_pause_keeps_manualTakeover_false_while_unrequested_interrupt_triggers_takeover() = runBlocking {
        val orders = FakeOrderGateway()
        val aircraft = FakeAircraftGateway()
        val waypoint = FakeWaypointGateway(autoFlyOnStart = true, aircraft = aircraft)
        val emqx = FakeEmqxPort()
        val orchestrator = buildTestOrchestrator(aircraft = aircraft, waypoint = waypoint, orders = orders, emqx = emqx)
        val order = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data.first()

        orchestrator.startNormalOrReconSortie(order, PilotInfo("P-101", "Zhang"), order.routeList.first().id)

        // 1) Software pause -> INTERRUPTED within 3s window -> stays manualTakeover = false
        val pauseRes = orchestrator.pauseWayline()
        assertTrue(pauseRes is AppResult.Success)
        kotlinx.coroutines.delay(80)
        val pausedState = orchestrator.sessionState.value as SortieSessionState.Active
        assertFalse(pausedState.manualTakeover)
        assertEquals("PAUSED", emqx.publishedStatuses.last().state)

        // Resume then simulate unrequested pilot stick switch -> manualTakeover = true
        assertTrue(orchestrator.resumeWayline() is AppResult.Success)
        aircraft.state.value = aircraft.state.value.copy(flightModeName = "GPS_SPORT")
        waypoint.execState.value = com.dji.fireops.dji.WaypointExecuteState.INTERRUPTED

        var observedTakeover = false
        repeat(40) {
            val st = orchestrator.sessionState.value as? SortieSessionState.Active
            if (st?.manualTakeover == true) {
                observedTakeover = true
                return@repeat
            }
            kotlinx.coroutines.delay(25)
        }
        assertTrue("Expected passive INTERRUPTED with GPS_SPORT to mark manualTakeover=true", observedTakeover)
        assertEquals("MANUAL_TAKEOVER", emqx.publishedStatuses.last().state)
    }

    @Test
    fun end_order_offline_publishes_idle_immediately_before_pending_sync() = runBlocking {
        val orders = FakeOrderGateway()
        val pending = FakePendingSyncPort()
        val emqx = FakeEmqxPort()
        val orchestrator = buildTestOrchestrator(orders = orders, pendingSync = pending, emqx = emqx)
        val order = (orders.getTaskOrderList("RC-TEST-001") as AppResult.Success).data.first()

        orchestrator.startNormalOrReconSortie(order, PilotInfo("P-101", "Zhang"), order.routeList.first().id)
        emqx.publishedStatuses.clear()

        val endRes = orchestrator.endOrder(EndOrderRequest(order.id, "0"), simulateOfflineFailure = true)
        assertTrue(endRes is AppResult.Failure)
        assertEquals("IDLE", emqx.publishedStatuses.last().state)
        assertEquals(1, pending.pendingItems.value.size)
    }
}
