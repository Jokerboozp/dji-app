package com.dji.fireops.feature.media

import com.dji.fireops.dji.CameraStreamGateway
import com.dji.fireops.dji.LiveStreamGateway
import com.dji.fireops.dji.MegaphoneGateway
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.port.EmqxPort
import com.dji.fireops.domain.port.PreferencesPort
import com.dji.fireops.feature.flight.MissionOrchestrator
import com.dji.fireops.feature.flight.SortieSessionState
import com.dji.fireops.feature.megaphone.MegaphoneSessionController
import com.dji.fireops.network.mqtt.MediaAckPayload
import com.dji.fireops.network.mqtt.MediaCommandPayload
import com.dji.fireops.network.mqtt.MediaStatusPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

interface MediaOperations {
    suspend fun audio(command: MediaCommandPayload, onProgress: suspend (Int, String) -> Unit): AppResult<Unit>
    suspend fun live(command: MediaCommandPayload): AppResult<Unit>
}

@Singleton
class ManagedMediaOperations @Inject constructor(
    private val sessions: MegaphoneSessionController,
    private val downloader: RemoteAudioAssetDownloader,
    private val remoteVoice: LiveKitRemoteVoiceController,
    private val mission: MissionOrchestrator,
    private val cameras: CameraStreamGateway,
    private val preferences: PreferencesPort
) : MediaOperations {
    override suspend fun audio(command: MediaCommandPayload, onProgress: suspend (Int, String) -> Unit): AppResult<Unit> {
        return when (command.action.uppercase()) {
            "TTS" -> {
                val text = command.text?.trim().orEmpty()
                if (text.isEmpty() || text.length > 500) {
                    AppResult.Failure(AppError.Validation("INVALID_TTS", "TTS 文本为空或超过 500 字"))
                } else {
                    // A one-shot broadcast takes over the speaker; leave the RTC room so stale PCM stops flowing.
                    remoteVoice.stop()
                    sessions.playTts(text) { onProgress(it, "UPLOADING") }
                }
            }
            "PLAY_URL" -> {
                val url = command.url ?: return AppResult.Failure(AppError.Validation("URL_REQUIRED", "缺少音频 URL"))
                try {
                    val file = downloader.download(url, command.sha256) { onProgress(it, "DOWNLOADING") }
                    remoteVoice.stop()
                    sessions.playFile(file) { onProgress(75 + it / 4, "UPLOADING") }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    AppResult.Failure(AppError.Network("远程音频失败: ${error.message}", error))
                }
            }
            "RTC_START" -> remoteVoice.start(mission.rcSerialNumber.value)
            "RTC_STOP", "STOP" -> {
                remoteVoice.stop()
                AppResult.Success(Unit)
            }
            "VOLUME" -> sessions.setVolume(command.volume ?: return AppResult.Failure(
                AppError.Validation("VOLUME_REQUIRED", "缺少音量")
            ))
            "PLAY_MODE" -> sessions.setPlayModeLoop(command.loop ?: false)
            else -> AppResult.Failure(AppError.Validation("UNKNOWN_AUDIO_ACTION", "未知音频动作: ${command.action}"))
        }
    }

    override suspend fun live(command: MediaCommandPayload): AppResult<Unit> {
        val active = mission.sessionState.value as? SortieSessionState.Active
        if (command.action.uppercase() != "STOP" && active == null) {
            return AppResult.Failure(AppError.Validation("NO_ACTIVE_SORTIE", "当前无执行中架次"))
        }
        if (active != null && !command.orderId.isNullOrBlank() && command.orderId != active.order.id) {
            return AppResult.Failure(AppError.Validation("ORDER_MISMATCH", "直播命令架次不匹配"))
        }
        return when (command.action.uppercase()) {
            "START", "RECONNECT" -> mission.reconnectLiveStream()
            "STOP" -> mission.stopLiveStream()
            "SET_QUALITY" -> {
                val quality = command.qualityCode ?: return AppResult.Failure(
                    AppError.Validation("QUALITY_REQUIRED", "缺少画质参数")
                )
                if (quality !in 1..3) return AppResult.Failure(AppError.Validation("QUALITY_INVALID", "画质仅支持 1/2/3"))
                preferences.updateConfig { it.copy(liveQualityCode = quality) }
                mission.reconnectLiveStream()
            }
            "CAMERA_CYCLE" -> {
                cameras.cyclePrimaryLens()
                AppResult.Success(Unit)
            }
            else -> AppResult.Failure(AppError.Validation("UNKNOWN_LIVE_ACTION", "未知直播动作: ${command.action}"))
        }
    }
}

@Singleton
class MediaCommandCoordinator @Inject constructor(
    private val emqx: EmqxPort,
    private val operations: ManagedMediaOperations,
    private val live: LiveStreamGateway,
    private val mission: MissionOrchestrator,
    private val megaphone: MegaphoneGateway,
    private val remoteVoice: LiveKitRemoteVoiceController,
    private val json: Json
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val processedReqIds = LinkedHashSet<String>()
    private val reqLock = Any()

    init {
        scope.launch { emqx.incomingAudioCommands.collect { raw -> scope.launch { handle(raw, live = false) } } }
        scope.launch { emqx.incomingLiveCommands.collect { raw -> scope.launch { handle(raw, live = true) } } }
        scope.launch {
            while (isActive) {
                val liveState = live.liveState.value
                val runtime = mission.liveRuntime.value
                val audio = megaphone.megaphoneState.value
                val rtc = remoteVoice.state.value
                emqx.publishMediaStatus(
                    MediaStatusPayload(
                        liveState = runtime.phase,
                        liveStreaming = liveState.isStreaming,
                        liveFps = liveState.fps,
                        liveBitrateBps = liveState.vbps,
                        liveReconnectAttempts = runtime.reconnectAttempts,
                        liveLastError = runtime.lastError ?: liveState.lastError,
                        audioState = audio.statusText,
                        rtcConnected = rtc.connected,
                        rtcRoom = rtc.room
                    )
                )
                delay(2_000)
            }
        }
    }

    private suspend fun handle(raw: String, live: Boolean) {
        val command = runCatching { json.decodeFromString(MediaCommandPayload.serializer(), raw) }.getOrNull()
            ?: return
        if (command.reqId.isBlank() || command.action.isBlank()) return
        val duplicate = synchronized(reqLock) {
            val exists = !processedReqIds.add(command.reqId)
            while (processedReqIds.size > 512) processedReqIds.remove(processedReqIds.first())
            exists
        }
        if (duplicate) {
            ack(command, live, accepted = true, state = "DUPLICATE", message = "重复命令已忽略")
            return
        }
        if (abs(System.currentTimeMillis() - command.ts) > COMMAND_TTL_MS) {
            ack(command, live, accepted = false, state = "EXPIRED", message = "命令已过期")
            return
        }
        ack(command, live, accepted = true, state = "ACCEPTED", message = "命令已受理")
        val result = if (live) {
            operations.live(command)
        } else {
            operations.audio(command) { progress, state -> ack(command, false, true, state, progress) }
        }
        when (result) {
            is AppResult.Success -> ack(command, live, true, "COMPLETED", 100, "执行完成")
            is AppResult.Failure -> ack(command, live, false, "FAILED", 0, result.error.message)
        }
    }

    private fun ack(
        command: MediaCommandPayload,
        live: Boolean,
        accepted: Boolean,
        state: String,
        progress: Int = 0,
        message: String = ""
    ) {
        val payload = MediaAckPayload(command.reqId, action = command.action, accepted = accepted, state = state, progress = progress, message = message)
        if (live) emqx.publishLiveAck(payload) else emqx.publishAudioAck(payload)
    }

    private companion object {
        const val COMMAND_TTL_MS = 15_000L
    }
}
