package com.dji.fireops.feature.megaphone

import com.dji.fireops.dji.MegaphoneGateway
import com.dji.fireops.domain.model.AppResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Serializes local, MQTT and WebRTC audio so two sources never drive the speaker together. */
@Singleton
class MegaphoneSessionController @Inject constructor(
    private val gateway: MegaphoneGateway
) {
    private val mutex = Mutex()
    private var activeJob: Job? = null

    suspend fun startLocalRealtime(): AppResult<Unit> {
        stopAll()
        return mutex.withLock {
            activeJob = currentCoroutineContext().job
            gateway.startRealtimeSpeak().also {
                if (it is AppResult.Failure) runCatching { gateway.stopRealtimeSpeak() }
            }
        }
    }

    suspend fun startRemoteRealtime(): AppResult<Unit> {
        stopAll()
        return mutex.withLock {
            activeJob = currentCoroutineContext().job
            gateway.startRemoteRealtimeSpeak().also {
                if (it is AppResult.Failure) runCatching { gateway.stopRealtimeSpeak() }
            }
        }
    }

    suspend fun playTts(text: String, onProgress: suspend (Int) -> Unit = {}): AppResult<Unit> {
        stopAll()
        return runCatching {
            mutex.withLock {
                activeJob = currentCoroutineContext().job
                gateway.pushTtsText(text).collect { onProgress(it) }
            }
            AppResult.Success(Unit)
        }.getOrElse {
            if (it is CancellationException) throw it
            AppResult.Failure(com.dji.fireops.domain.model.AppError.Unknown(it.message ?: "TTS 播放失败"))
        }
    }

    suspend fun playFile(file: java.io.File, onProgress: suspend (Int) -> Unit = {}): AppResult<Unit> {
        stopAll()
        return runCatching {
            mutex.withLock {
                activeJob = currentCoroutineContext().job
                gateway.pushRecordedAudio(file, file.name).collect { progress -> onProgress(progress) }
            }
            AppResult.Success(Unit)
        }.getOrElse {
            if (it is CancellationException) throw it
            AppResult.Failure(com.dji.fireops.domain.model.AppError.Unknown(it.message ?: "音频播放失败"))
        }
    }

    suspend fun setVolume(volume: Int): AppResult<Unit> = gateway.setVolume(volume)

    suspend fun setPlayModeLoop(loop: Boolean): AppResult<Unit> = gateway.setPlayModeLoop(loop)

    suspend fun stopAll() {
        activeJob?.cancel()
        activeJob = null
        runCatching { gateway.stopRealtimeSpeak() }
        runCatching { gateway.stopPlay() }
    }
}
