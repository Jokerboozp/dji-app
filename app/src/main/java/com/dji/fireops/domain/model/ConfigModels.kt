package com.dji.fireops.domain.model

import kotlinx.serialization.Serializable

@Serializable
enum class TlsTrustMode {
    SYSTEM_CA,
    BUNDLED_PRIVATE_CA,
    TRUST_PRIVATE_HOST
}

enum class LiveQualityOption(val code: Int, val label: String) {
    SD(1, "标清 SD"),
    HD(2, "高清 HD"),
    FULL_HD(3, "全高清 FULL_HD");

    companion object {
        fun fromCode(code: Int): LiveQualityOption =
            entries.firstOrNull { it.code == code } ?: HD
    }
}

@Serializable
data class AppConfig(
    val httpBaseUrl: String = "https://192.168.2.63:8443/api",
    val emqxBrokerUrl: String = "mqtts://192.168.2.63:8883",
    val emqxUsername: String = "uav_rc",
    val emqxPassword: String = "",
    val h5BaseUrl: String = "https://192.168.2.63:8445/h5",
    val rtmpHostPrefix: String = "rtmp://192.168.2.63:1939/live/",
    val tlsTrustMode: TlsTrustMode = TlsTrustMode.TRUST_PRIVATE_HOST,
    val demoModeEnabled: Boolean = true,
    val mockRcSn: String = "RC-SIM-001",

    // WPMZ Mission Defaults (aligned with checklist Section 4.3)
    val securityTakeOffHeightMeters: Double = 120.0,
    val globalTransitionalSpeedMps: Double = 10.0,
    val globalRthHeightMeters: Double = 120.0,
    val autoFlightSpeedMps: Double = 10.0,
    val globalFlightHeightMeters: Double = 120.0,
    val flyToWaylineMode: Int = 0,     // 0 = SAFELY, 1 = POINT_TO_POINT
    val finishAction: Int = 0,         // 0 = GO_HOME, 1 = NO_ACTION, 2 = AUTO_LAND, 3 = GOTO_FIRST_WAYPOINT
    val rcLostBehavior: Int = 0,       // 0 = EXECUTE_RC_LOST_ACTION, 1 = GO_ON
    val rcLostAction: Int = 0,         // 0 = GO_BACK, 1 = LANDING, 2 = HOVER

    // Firefighting safety margin
    val fireSafetyMarginMeters: Double = 25.0,

    // Managed LiveKit media plane and RTMP live streaming config
    val managedMediaEnabled: Boolean = true,
    val mediaGatewayUrl: String = "http://192.168.2.63:8090",
    val mediaApiKey: String = "fireops-dev-media-key",
    val liveKitWsUrl: String = "ws://192.168.2.63:7880",
    val liveQualityCode: Int = 2,      // 1=SD, 2=HD, 3=FULL_HD
    val liveAutoBitrate: Boolean = true,
    val liveAutoReconnect: Boolean = true,
    val liveMaxReconnectAttempts: Int = 8,
    val liveBitrateProgress: Int = 50,

    // Remote takeoff confirmation policy
    val remoteTakeoffConfirmRequired: Boolean = false,
    val lastSelectedPilotId: String? = null
) {
    fun rtmpBitrateBps(): Int {
        val clamped = liveBitrateProgress.coerceIn(0, 100)
        return (8 * 1024 * 2048 * (0.1 + 0.9 * clamped / 100.0)).toInt()
    }

    fun sanitized(): AppConfig = copy(
        httpBaseUrl = httpBaseUrl.trim().ifBlank { DEFAULT.httpBaseUrl },
        emqxBrokerUrl = emqxBrokerUrl.trim().ifBlank { DEFAULT.emqxBrokerUrl },
        h5BaseUrl = h5BaseUrl.trim().ifBlank { DEFAULT.h5BaseUrl },
        rtmpHostPrefix = rtmpHostPrefix.trim().ifBlank { DEFAULT.rtmpHostPrefix },
        mockRcSn = mockRcSn.trim().ifBlank { DEFAULT.mockRcSn },
        securityTakeOffHeightMeters = securityTakeOffHeightMeters.coerceIn(20.0, 500.0),
        globalTransitionalSpeedMps = globalTransitionalSpeedMps.coerceIn(1.0, 15.0),
        globalRthHeightMeters = globalRthHeightMeters.coerceIn(20.0, 500.0),
        autoFlightSpeedMps = autoFlightSpeedMps.coerceIn(1.0, 15.0),
        globalFlightHeightMeters = globalFlightHeightMeters.coerceIn(10.0, 500.0),
        flyToWaylineMode = flyToWaylineMode.coerceIn(0, 1),
        finishAction = finishAction.coerceIn(0, 3),
        rcLostBehavior = rcLostBehavior.coerceIn(0, 1),
        rcLostAction = rcLostAction.coerceIn(0, 2),
        fireSafetyMarginMeters = fireSafetyMarginMeters.coerceIn(10.0, 150.0),
        mediaGatewayUrl = mediaGatewayUrl.trim().trimEnd('/').ifBlank { DEFAULT.mediaGatewayUrl },
        liveKitWsUrl = liveKitWsUrl.trim().trimEnd('/').ifBlank { DEFAULT.liveKitWsUrl },
        liveQualityCode = liveQualityCode.coerceIn(1, 3),
        liveMaxReconnectAttempts = liveMaxReconnectAttempts.coerceIn(0, 20),
        liveBitrateProgress = liveBitrateProgress.coerceIn(0, 100)
    )

    companion object {
        val DEFAULT = AppConfig()

        fun defaultForRuntime(isSimulation: Boolean, isDebug: Boolean): AppConfig =
            DEFAULT.copy(demoModeEnabled = isSimulation || isDebug)
    }
}

@Serializable
data class ActiveSessionSnapshot(
    val orderId: String,
    val orderCode: String,
    val sortieModeName: String,
    val activeMissionFileName: String? = null
)
