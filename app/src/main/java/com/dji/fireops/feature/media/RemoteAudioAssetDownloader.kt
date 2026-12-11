package com.dji.fireops.feature.media

import com.dji.fireops.domain.port.StoragePort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RemoteAudioAssetDownloader @Inject constructor(
    private val storage: StoragePort,
    private val httpClient: OkHttpClient
) {
    suspend fun download(url: String, expectedSha256: String?, onProgress: suspend (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            require(url.startsWith("https://") || url.startsWith("http://")) { "仅支持 HTTP(S) 音频地址" }
            val targetDir = storage.audioDir()
            val temp = File.createTempFile("remote-audio-", ".download", targetDir)
            try {
                val request = Request.Builder().url(url).header("Accept", "audio/*,application/octet-stream").build()
                httpClient.newBuilder().followRedirects(false).build().newCall(request).execute().use { response ->
                    check(response.isSuccessful) { "音频下载 HTTP ${response.code}" }
                    val body = response.body ?: error("音频下载空响应")
                    val length = body.contentLength()
                    check(length <= MAX_AUDIO_BYTES) { "音频文件超过 20 MiB 限制" }
                    val digest = MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    body.byteStream().use { input ->
                        temp.outputStream().buffered().use { output ->
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                ensureActive()
                                val read = input.read(buffer)
                                if (read < 0) break
                                total += read
                                check(total <= MAX_AUDIO_BYTES) { "音频文件超过 20 MiB 限制" }
                                digest.update(buffer, 0, read)
                                output.write(buffer, 0, read)
                                if (length > 0) onProgress(((total * 70) / length).toInt().coerceIn(0, 70))
                            }
                        }
                    }
                    val actual = digest.digest().joinToString("") { "%02x".format(it) }
                    if (!expectedSha256.isNullOrBlank()) {
                        check(actual.equals(expectedSha256.trim(), ignoreCase = true)) { "音频 SHA-256 校验失败" }
                    }
                    val extension = listOf("wav", "mp3", "opus", "aac", "m4a")
                        .firstOrNull { url.substringBefore('?').endsWith(".$it", ignoreCase = true) } ?: "audio"
                    val target = File(targetDir, "remote-$actual.$extension")
                    if (target.exists()) {
                        temp.delete()
                    } else {
                        check(temp.renameTo(target)) { "保存远程音频失败" }
                    }
                    onProgress(75)
                    target
                }
            } catch (error: Throwable) {
                temp.delete()
                throw error
            }
        }

    private companion object {
        const val MAX_AUDIO_BYTES = 20L * 1024L * 1024L
    }
}
