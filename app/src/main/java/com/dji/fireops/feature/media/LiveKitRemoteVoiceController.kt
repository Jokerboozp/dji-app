package com.dji.fireops.feature.media

import android.content.Context
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.dji.MegaphoneGateway
import com.dji.fireops.feature.megaphone.MegaphoneSessionController
import dagger.hilt.android.qualifiers.ApplicationContext
import io.livekit.android.ConnectOptions
import io.livekit.android.LiveKit
import io.livekit.android.events.RoomEvent
import io.livekit.android.events.collect
import io.livekit.android.room.Room
import io.livekit.android.room.track.RemoteAudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import livekit.org.webrtc.AudioTrackSink
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

data class RemoteVoiceState(
    val connected: Boolean = false,
    val room: String? = null,
    val detail: String = "未连接",
    val receivedFrames: Long = 0
)

object Pcm16AudioConverter {
    fun toMono16k(
        input: ShortArray,
        sampleRate: Int,
        channels: Int,
        outputRate: Int = 16_000
    ): ShortArray {
        require(sampleRate > 0 && channels > 0) { "Invalid PCM format" }
        val mono = ShortArray(input.size / channels)
        for (i in mono.indices) {
            var sum = 0
            for (channel in 0 until channels) sum += input[i * channels + channel].toInt()
            mono[i] = (sum / channels).toShort()
        }
        if (sampleRate == outputRate) return mono
        val outputSize = (mono.size.toLong() * outputRate / sampleRate).toInt().coerceAtLeast(0)
        return ShortArray(outputSize) { index ->
            val source = index.toDouble() * sampleRate / outputRate
            val left = source.toInt().coerceIn(0, (mono.size - 1).coerceAtLeast(0))
            val right = (left + 1).coerceAtMost((mono.size - 1).coerceAtLeast(0))
            if (mono.isEmpty()) 0 else {
                val fraction = source - left
                (mono[left] * (1.0 - fraction) + mono[right] * fraction).roundToInt().toShort()
            }
        }
    }

    fun toLittleEndianBytes(samples: ShortArray): ByteArray {
        val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach(buffer::putShort)
        return buffer.array()
    }
}

@Singleton
class LiveKitRemoteVoiceController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gatewayClient: MediaGatewayClient,
    private val sessions: MegaphoneSessionController,
    private val megaphone: MegaphoneGateway
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(RemoteVoiceState())
    val state: StateFlow<RemoteVoiceState> = _state.asStateFlow()
    private var room: Room? = null
    private var eventJob: Job? = null
    private var sinkTrack: RemoteAudioTrack? = null

    private val sink = AudioTrackSink { audioData, bitsPerSample, sampleRate, channels, frames, _ ->
        if (bitsPerSample != 16 || channels <= 0 || frames <= 0) return@AudioTrackSink
        val buffer = audioData.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        val samples = ShortArray(frames * channels)
        var index = 0
        while (index < samples.size && buffer.remaining() >= 2) {
            samples[index++] = buffer.short
        }
        val converted = Pcm16AudioConverter.toMono16k(samples, sampleRate, channels)
        megaphone.pushRemotePcm16(Pcm16AudioConverter.toLittleEndianBytes(converted))
        _state.value = _state.value.copy(receivedFrames = _state.value.receivedFrames + 1)
    }

    suspend fun start(deviceId: String): AppResult<Unit> {
        stop()
        return try {
            val provision = gatewayClient.provision(deviceId)
            val liveRoom = LiveKit.create(context.applicationContext)
            room = liveRoom
            observeRoom(liveRoom)
            liveRoom.connect(provision.liveKitUrl, provision.audioToken, ConnectOptions(audio = false, video = false))
            when (val started = sessions.startRemoteRealtime()) {
                is AppResult.Failure -> {
                    stop()
                    started
                }
                is AppResult.Success -> {
                    _state.value = RemoteVoiceState(true, provision.audioRoom, "等待远端音频轨")
                    AppResult.Success(Unit)
                }
            }
        } catch (error: Throwable) {
            stop()
            AppResult.Failure(com.dji.fireops.domain.model.AppError.Network("WebRTC 远程喊话连接失败: ${error.message}", error))
        }
    }

    private fun observeRoom(target: Room) {
        eventJob?.cancel()
        eventJob = scope.launch {
            target.events.collect { event ->
                when (event) {
                    is RoomEvent.TrackSubscribed -> {
                        val track = event.track as? RemoteAudioTrack ?: return@collect
                        sinkTrack?.removeSink(sink)
                        sinkTrack = track
                        track.addSink(sink)
                        _state.value = _state.value.copy(connected = true, detail = "远端音频已接入")
                    }
                    is RoomEvent.TrackUnsubscribed -> {
                        (event.track as? RemoteAudioTrack)?.removeSink(sink)
                        if (sinkTrack === event.track) sinkTrack = null
                    }
                    is RoomEvent.Reconnecting -> _state.value = _state.value.copy(connected = false, detail = "WebRTC 重连中")
                    is RoomEvent.Reconnected -> _state.value = _state.value.copy(connected = true, detail = "WebRTC 已重连")
                    is RoomEvent.Disconnected -> {
                        _state.value = _state.value.copy(connected = false, detail = "WebRTC 已断开")
                        sessions.stopAll()
                    }
                    else -> Unit
                }
            }
        }
    }

    suspend fun stop() {
        sinkTrack?.removeSink(sink)
        sinkTrack = null
        eventJob?.cancel()
        eventJob = null
        runCatching { room?.disconnect() }
        runCatching { room?.release() }
        room = null
        sessions.stopAll()
        _state.value = RemoteVoiceState()
    }
}
