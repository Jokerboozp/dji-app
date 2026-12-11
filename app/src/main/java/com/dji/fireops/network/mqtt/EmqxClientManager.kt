package com.dji.fireops.network.mqtt

import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.port.EmqxPort
import com.dji.fireops.network.tls.TlsSecurityConfig
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.MqttClientSslConfig
import com.hivemq.client.mqtt.MqttGlobalPublishFilter
import com.hivemq.client.mqtt.MqttWebSocketConfig
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt5.Mqtt5AsyncClient
import com.hivemq.client.mqtt.mqtt5.message.publish.Mqtt5Publish
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.min

/**
 * Application-level singleton managing MQTT 5.0 connectivity to EMQX via HiveMQ Client,
 * with LWT offline will, single global publish router (no duplicate callbacks),
 * credential/config reconnect, QoS separation, and Emulator Sandbox loopback.
 */
@Singleton
class EmqxClientManager @Inject constructor(
    private val tlsSecurityConfig: TlsSecurityConfig,
    private val json: Json
) : EmqxPort {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var mqttClient: Mqtt5AsyncClient? = null
    private var reconnectJob: Job? = null
    private var currentRcSn: String = ""
    private var currentConfig: AppConfig = AppConfig.DEFAULT
    private var lastKnownStatus: DeviceStatusPayload? = null
    private var manualDisconnect = false

    private val _connectionState = MutableStateFlow(EmqxConnectionState.DISCONNECTED)
    override val connectionState: StateFlow<EmqxConnectionState> = _connectionState.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _activeClientId = MutableStateFlow("rc_pending")
    val activeClientId: StateFlow<String> = _activeClientId.asStateFlow()

    private val _activeEndpoint = MutableStateFlow(AppConfig.DEFAULT.emqxBrokerUrl)
    val activeEndpoint: StateFlow<String> = _activeEndpoint.asStateFlow()

    private val _lastStatusJson = MutableStateFlow("")
    val lastStatusJson: StateFlow<String> = _lastStatusJson.asStateFlow()

    private val _lastTelemetryJson = MutableStateFlow("")
    val lastTelemetryJson: StateFlow<String> = _lastTelemetryJson.asStateFlow()

    private val _lastTelemetryBytes = MutableStateFlow(0)
    val lastTelemetryBytes: StateFlow<Int> = _lastTelemetryBytes.asStateFlow()

    private val _telemetryPublishedCount = MutableStateFlow(0L)
    val telemetryPublishedCount: StateFlow<Long> = _telemetryPublishedCount.asStateFlow()

    private val _exchangeLogs = MutableStateFlow<List<EmqxExchangeLog>>(emptyList())
    val exchangeLogs: StateFlow<List<EmqxExchangeLog>> = _exchangeLogs.asStateFlow()

    private val _incomingCommands = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val incomingCommands: SharedFlow<String> = _incomingCommands.asSharedFlow()

    private val _incomingPtz = MutableSharedFlow<String>(extraBufferCapacity = 64)
    override val incomingPtz: SharedFlow<String> = _incomingPtz.asSharedFlow()
    private val _incomingAudioCommands = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val incomingAudioCommands: SharedFlow<String> = _incomingAudioCommands.asSharedFlow()
    private val _incomingLiveCommands = MutableSharedFlow<String>(extraBufferCapacity = 32)
    override val incomingLiveCommands: SharedFlow<String> = _incomingLiveCommands.asSharedFlow()

    override fun connectOrUpdate(rcSn: String, config: AppConfig) {
        val cleanSn = rcSn.trim().ifBlank { config.mockRcSn }
        val sanitized = config.sanitized()
        val endpointChanged = currentConfig.emqxBrokerUrl != sanitized.emqxBrokerUrl ||
            currentConfig.emqxUsername != sanitized.emqxUsername ||
            currentConfig.emqxPassword != sanitized.emqxPassword ||
            currentConfig.tlsTrustMode != sanitized.tlsTrustMode ||
            currentConfig.demoModeEnabled != sanitized.demoModeEnabled ||
            currentRcSn != cleanSn

        currentRcSn = cleanSn
        currentConfig = sanitized
        _activeClientId.value = "rc_$cleanSn"
        _activeEndpoint.value = if (sanitized.demoModeEnabled) {
            "sandbox://emqx-loopback (${sanitized.emqxBrokerUrl})"
        } else {
            sanitized.emqxBrokerUrl
        }

        if (sanitized.demoModeEnabled) {
            reconnectJob?.cancel()
            disconnectRealClientOnly()
            manualDisconnect = false
            _lastError.value = null
            _connectionState.value = EmqxConnectionState.SANDBOX_LOOPBACK
            Timber.i("EMQX sandbox loopback active as clientId=rc_%s", cleanSn)
            publishStatus(lastKnownStatus ?: defaultOnlineIdleStatus())
            return
        }

        if (!endpointChanged && _connectionState.value == EmqxConnectionState.CONNECTED) {
            return
        }

        manualDisconnect = false
        reconnectJob?.cancel()
        connectRealBrokerWithBackoff()
    }

    override fun disconnectAndTriggerWillPreview() {
        manualDisconnect = true
        reconnectJob?.cancel()
        disconnectRealClientOnly()
        _connectionState.value = EmqxConnectionState.DISCONNECTED
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        val lwtPayload = buildLwtJson()
        _lastStatusJson.value = lwtPayload
        recordLog("PUB(LWT)", EmqxTopics.status(sn), 1, lwtPayload)
        Timber.w("EMQX disconnected; LWT offline payload triggered for rc_%s", sn)
    }

    override fun publishStatus(payload: DeviceStatusPayload) {
        lastKnownStatus = payload
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        val topic = EmqxTopics.status(sn)
        val raw = json.encodeToString(payload)
        _lastStatusJson.value = raw
        recordLog("PUB", topic, 1, raw)

        if (currentConfig.demoModeEnabled) {
            return
        }
        val client = mqttClient ?: return
        if (_connectionState.value != EmqxConnectionState.CONNECTED) return

        client.publishWith()
            .topic(topic)
            .qos(MqttQos.AT_LEAST_ONCE)
            .retain(true)
            .payload(raw.toByteArray(StandardCharsets.UTF_8))
            .send()
            .whenComplete { _, err ->
                if (err != null) {
                    Timber.w(err, "EMQX status publish failed")
                }
            }
    }

    override fun publishTelemetry(payload: TelemetryPayload) {
        val state = _connectionState.value
        if (state != EmqxConnectionState.CONNECTED && state != EmqxConnectionState.SANDBOX_LOOPBACK) {
            return
        }
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        val topic = EmqxTopics.telemetry(sn)
        val raw = json.encodeToString(payload)
        val bytes = raw.toByteArray(StandardCharsets.UTF_8)
        _lastTelemetryJson.value = raw
        _lastTelemetryBytes.value = bytes.size
        _telemetryPublishedCount.value += 1

        if (currentConfig.demoModeEnabled) {
            return
        }
        val client = mqttClient ?: return
        client.publishWith()
            .topic(topic)
            .qos(MqttQos.AT_MOST_ONCE)
            .retain(false)
            .payload(bytes)
            .send()
    }

    override fun publishCommandAck(ack: RemoteCommandAckPayload) {
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        val topic = EmqxTopics.cmdAck(sn)
        val raw = json.encodeToString(ack)
        recordLog("PUB", topic, 1, raw)

        if (currentConfig.demoModeEnabled) {
            return
        }
        val client = mqttClient ?: return
        if (_connectionState.value != EmqxConnectionState.CONNECTED) return

        client.publishWith()
            .topic(topic)
            .qos(MqttQos.AT_LEAST_ONCE)
            .retain(false)
            .payload(raw.toByteArray(StandardCharsets.UTF_8))
            .send()
    }

    override fun publishAudioAck(ack: MediaAckPayload) =
        publishMediaMessage(EmqxTopics.audioAck(currentRcSn.ifBlank { currentConfig.mockRcSn }), json.encodeToString(ack))

    override fun publishLiveAck(ack: MediaAckPayload) =
        publishMediaMessage(EmqxTopics.liveAck(currentRcSn.ifBlank { currentConfig.mockRcSn }), json.encodeToString(ack))

    override fun publishMediaStatus(payload: MediaStatusPayload) =
        publishMediaMessage(EmqxTopics.mediaStatus(currentRcSn.ifBlank { currentConfig.mockRcSn }), json.encodeToString(payload))

    private fun publishMediaMessage(topic: String, raw: String) {
        recordLog("PUB", topic, 1, raw)
        if (currentConfig.demoModeEnabled) return
        val client = mqttClient ?: return
        if (_connectionState.value != EmqxConnectionState.CONNECTED) return
        client.publishWith().topic(topic).qos(MqttQos.AT_LEAST_ONCE).retain(false)
            .payload(raw.toByteArray(StandardCharsets.UTF_8)).send()
    }

    fun injectSimulatedMediaCommand(rawJson: String, live: Boolean = false) {
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        val topic = if (live) EmqxTopics.liveCmd(sn) else EmqxTopics.audioCmd(sn)
        recordLog("SUB", topic, 1, rawJson)
        if (live) _incomingLiveCommands.tryEmit(rawJson) else _incomingAudioCommands.tryEmit(rawJson)
    }

    fun injectSimulatedCommand(rawJson: String) {
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        recordLog("SUB", EmqxTopics.cmd(sn), 1, rawJson)
        _incomingCommands.tryEmit(rawJson)
    }

    fun injectSimulatedPtz(rawJson: String) {
        val sn = currentRcSn.ifBlank { currentConfig.mockRcSn }
        recordLog("SUB", EmqxTopics.ptz(sn), 0, rawJson)
        _incomingPtz.tryEmit(rawJson)
    }

    private fun connectRealBrokerWithBackoff() {
        reconnectJob = scope.launch {
            var attempt = 0
            while (isActive && !manualDisconnect && !currentConfig.demoModeEnabled) {
                attempt++
                _connectionState.value = EmqxConnectionState.CONNECTING
                val ok = tryConnectOnce()
                if (ok) {
                    Timber.i("EMQX connected on attempt #%d (%s)", attempt, currentConfig.emqxBrokerUrl)
                    break
                }
                val backoffMs = min(30_000L, 1_000L * (1L shl min(attempt - 1, 5)))
                Timber.w("EMQX initial connect failed, retrying in %d ms", backoffMs)
                delay(backoffMs)
            }
        }
    }

    private fun tryConnectOnce(): Boolean = runCatching {
        disconnectRealClientOnly()
        val parsed = parseBrokerUri(currentConfig.emqxBrokerUrl)
        val allowedHosts = tlsSecurityConfig.extractConfiguredHosts(currentConfig)
        val tlsBundle = tlsSecurityConfig.bundleFor(currentConfig.tlsTrustMode, allowedHosts)
        val clientId = "rc_$currentRcSn"
        val willTopic = EmqxTopics.status(currentRcSn)
        val willPayload = buildLwtJson().toByteArray(StandardCharsets.UTF_8)

        val builder = MqttClient.builder()
            .useMqttVersion5()
            .identifier(clientId)
            .serverHost(parsed.host)
            .serverPort(parsed.port)
            .automaticReconnect()
            .initialDelay(1, TimeUnit.SECONDS)
            .maxDelay(30, TimeUnit.SECONDS)
            .applyAutomaticReconnect()
            .addConnectedListener {
                _connectionState.value = EmqxConnectionState.CONNECTED
                _lastError.value = null
                mqttClient?.let { activeClient ->
                    subscribeDownlinkTopics(activeClient)
                    publishStatus(lastKnownStatus ?: defaultOnlineIdleStatus())
                }
                Timber.i("EMQX listener: connected (%s)", currentConfig.emqxBrokerUrl)
            }
            .addDisconnectedListener { ctx ->
                if (!manualDisconnect && !currentConfig.demoModeEnabled) {
                    _connectionState.value = EmqxConnectionState.CONNECTING
                    _lastError.value = ctx.cause.message ?: ctx.cause.javaClass.simpleName
                }
                Timber.w(ctx.cause, "EMQX listener: disconnected")
            }

        if (parsed.useTls) {
            val sslConfig = MqttClientSslConfig.builder()
                .trustManagerFactory(SingleTrustManagerFactory(tlsBundle.trustManager))
                .hostnameVerifier(tlsBundle.hostnameVerifier)
                .build()
            builder.sslConfig(sslConfig)
        }
        if (parsed.useWebSocket) {
            builder.webSocketConfig(
                MqttWebSocketConfig.builder()
                    .serverPath(parsed.wsPath)
                    .build()
            )
        }

        val client = builder.buildAsync()
        // Register exactly ONE global publish callback per client instance to prevent duplicate callbacks across reconnects
        client.publishes(MqttGlobalPublishFilter.SUBSCRIBED) { publish: Mqtt5Publish ->
            routeIncomingPublish(publish)
        }
        mqttClient = client

        val connectBuilder = client.connectWith()
            .cleanStart(true)
            .keepAlive(20)
            .willPublish()
            .topic(willTopic)
            .qos(MqttQos.AT_LEAST_ONCE)
            .retain(true)
            .payload(willPayload)
            .applyWillPublish()

        if (currentConfig.emqxUsername.isNotBlank()) {
            connectBuilder.simpleAuth()
                .username(currentConfig.emqxUsername)
                .password(currentConfig.emqxPassword.toByteArray(StandardCharsets.UTF_8))
                .applySimpleAuth()
        }

        connectBuilder.send().get(10, TimeUnit.SECONDS)
        true
    }.getOrElse { ex ->
        _connectionState.value = EmqxConnectionState.ERROR
        _lastError.value = ex.message ?: ex.javaClass.simpleName
        Timber.e(ex, "EMQX connection error")
        false
    }

    private fun routeIncomingPublish(publish: Mqtt5Publish) {
        val topic = publish.topic.toString()
        val payload = String(publish.payloadAsBytes, StandardCharsets.UTF_8)
        when (topic) {
            EmqxTopics.cmd(currentRcSn) -> {
                recordLog("SUB", topic, 1, payload)
                _incomingCommands.tryEmit(payload)
            }
            EmqxTopics.ptz(currentRcSn) -> {
                recordLog("SUB", topic, 0, payload)
                _incomingPtz.tryEmit(payload)
            }
            EmqxTopics.audioCmd(currentRcSn) -> {
                recordLog("SUB", topic, 1, payload)
                _incomingAudioCommands.tryEmit(payload)
            }
            EmqxTopics.liveCmd(currentRcSn) -> {
                recordLog("SUB", topic, 1, payload)
                _incomingLiveCommands.tryEmit(payload)
            }
        }
    }

    private fun subscribeDownlinkTopics(client: Mqtt5AsyncClient) {
        val cmdTopic = EmqxTopics.cmd(currentRcSn)
        val ptzTopic = EmqxTopics.ptz(currentRcSn)

        client.subscribeWith()
            .topicFilter(cmdTopic)
            .qos(MqttQos.AT_LEAST_ONCE)
            .send()

        client.subscribeWith()
            .topicFilter(ptzTopic)
            .qos(MqttQos.AT_MOST_ONCE)
            .send()

        client.subscribeWith()
            .topicFilter(EmqxTopics.audioCmd(currentRcSn))
            .qos(MqttQos.AT_LEAST_ONCE)
            .send()

        client.subscribeWith()
            .topicFilter(EmqxTopics.liveCmd(currentRcSn))
            .qos(MqttQos.AT_LEAST_ONCE)
            .send()
    }

    private fun disconnectRealClientOnly() {
        runCatching { mqttClient?.disconnect() }
        mqttClient = null
    }

    private fun defaultOnlineIdleStatus(): DeviceStatusPayload = DeviceStatusPayload(
        online = true,
        aircraftConnected = false,
        motorsOn = false,
        isFlying = false,
        model = "未知机型",
        state = DeviceStateEnum.IDLE.name,
        liveStreaming = false,
        ts = System.currentTimeMillis()
    )

    private fun buildLwtJson(): String = json.encodeToString(
        DeviceStatusPayload(
            online = false,
            aircraftConnected = false,
            motorsOn = false,
            isFlying = false,
            state = DeviceStateEnum.OFFLINE.name,
            liveStreaming = false,
            ts = 0L
        )
    )

    private fun recordLog(direction: String, topic: String, qos: Int, preview: String) {
        val entry = EmqxExchangeLog(
            timestampMs = System.currentTimeMillis(),
            direction = direction,
            topic = topic,
            qos = qos,
            payloadPreview = preview.take(400)
        )
        _exchangeLogs.value = (listOf(entry) + _exchangeLogs.value).take(60)
    }

    internal data class ParsedBroker(
        val host: String,
        val port: Int,
        val useTls: Boolean,
        val useWebSocket: Boolean,
        val wsPath: String
    )

    internal fun parseBrokerUri(raw: String): ParsedBroker {
        val uri = URI(raw.trim())
        val scheme = (uri.scheme ?: "mqtts").lowercase()
        val useTls = scheme == "mqtts" || scheme == "wss" || scheme == "ssl"
        val useWs = scheme == "ws" || scheme == "wss"
        val defaultPort = when (scheme) {
            "mqtt", "tcp" -> 1883
            "mqtts", "ssl" -> 8883
            "ws" -> 8083
            "wss" -> 8084
            else -> 8883
        }
        val port = if (uri.port > 0) uri.port else defaultPort
        val host = uri.host ?: "127.0.0.1"
        val path = uri.path?.takeIf { it.isNotBlank() } ?: "/mqtt"
        return ParsedBroker(host, port, useTls, useWs, path)
    }

    private class SingleTrustManagerFactory(
        private val trustManager: javax.net.ssl.X509TrustManager
    ) : javax.net.ssl.TrustManagerFactory(
        object : javax.net.ssl.TrustManagerFactorySpi() {
            override fun engineInit(ks: java.security.KeyStore?) = Unit
            override fun engineInit(spec: javax.net.ssl.ManagerFactoryParameters?) = Unit
            override fun engineGetTrustManagers(): Array<javax.net.ssl.TrustManager> = arrayOf(trustManager)
        },
        null,
        "FireOpsCustom"
    )
}
