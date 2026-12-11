package com.dji.fireops.feature.telemetry

import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.dji.WaypointGateway
import com.dji.fireops.domain.port.EmqxPort
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.feature.flight.WaylineSubState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Publishes compact 500ms QoS 0 telemetry exclusively while a sortie session is Active,
 * dynamically tracking the latest Active session state so multi-sortie switches never use stale metadata.
 */
@Singleton
class TelemetryPublisher @Inject constructor(
    private val aircraftGateway: AircraftGateway,
    private val waypointGateway: WaypointGateway,
    private val encoder: TelemetryEncoder,
    private val emqxClientManager: EmqxPort
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var publishJob: Job? = null

    @Volatile
    private var latestActive: SortieSessionState.Active? = null

    fun syncWithSession(state: SortieSessionState) {
        if (state is SortieSessionState.Active) {
            latestActive = state
            if (publishJob?.isActive == true) return
            publishJob = scope.launch {
                Timber.i("TelemetryPublisher started (500ms QoS 0) for order=%s", state.order.code)
                while (isActive) {
                    val active = latestActive ?: break
                    val snapshot = aircraftGateway.telemetrySnapshot.value
                    val wpIdx = when (active.waylineState) {
                        is WaylineSubState.NotApplicable -> null
                        else -> waypointGateway.executingWaylineInfo.value.currentWaypointIndex
                    }
                    val payload = encoder.encode(
                        droneCode = active.order.droneCode,
                        snapshot = snapshot,
                        currentWaypointIndex = wpIdx
                    )
                    if (payload != null) {
                        emqxClientManager.publishTelemetry(payload)
                    }
                    delay(500L)
                }
            }
        } else {
            latestActive = null
            if (publishJob != null) {
                publishJob?.cancel()
                publishJob = null
                Timber.i("TelemetryPublisher stopped immediately (state=%s)", state::class.simpleName)
            }
        }
    }
}
