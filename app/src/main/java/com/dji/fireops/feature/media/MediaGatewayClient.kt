package com.dji.fireops.feature.media

import com.dji.fireops.domain.port.PreferencesPort
import com.dji.fireops.network.tls.TlsSecurityConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class MediaProvision(
    val deviceId: String,
    val liveKitUrl: String,
    val audioRoom: String,
    val audioToken: String,
    val videoRoom: String,
    val rtmpUrl: String,
    val viewerUrl: String,
    val recordingEnabled: Boolean = true
)

interface MediaGatewayPort {
    suspend fun provision(deviceId: String): MediaProvision
    suspend fun setRecording(deviceId: String, start: Boolean): Boolean
}

@Singleton
class MediaGatewayClient @Inject constructor(
    private val preferences: PreferencesPort,
    private val json: Json,
    tls: TlsSecurityConfig
) : MediaGatewayPort {
    private val client = OkHttpClient.Builder().apply {
        val bundle = tls.dynamicBundle { preferences.config.value }
        sslSocketFactory(bundle.sslSocketFactory, bundle.trustManager)
        hostnameVerifier(bundle.hostnameVerifier)
    }.build()

    override suspend fun provision(deviceId: String): MediaProvision = withContext(Dispatchers.IO) {
        val cfg = preferences.currentConfigSnapshot()
        val url = cfg.mediaGatewayUrl.trimEnd('/') + "/v1/media/devices/" +
            android.net.Uri.encode(deviceId) + "/provision"
        val request = Request.Builder().url(url)
            .header("X-FireOps-Key", cfg.mediaApiKey)
            .header("Accept", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            val responseBody = response.body ?: error("媒体网关空响应")
            val body = responseBody.string()
            check(response.isSuccessful) { "媒体网关 HTTP ${response.code}: ${body.take(240)}" }
            val provision = json.decodeFromString(MediaProvision.serializer(), body)
            provision.copy(liveKitUrl = cfg.liveKitWsUrl.ifBlank { provision.liveKitUrl })
        }
    }

    override suspend fun setRecording(deviceId: String, start: Boolean): Boolean = withContext(Dispatchers.IO) {
        val cfg = preferences.currentConfigSnapshot()
        val action = if (start) "start" else "stop"
        val url = cfg.mediaGatewayUrl.trimEnd('/') + "/v1/media/devices/" +
            android.net.Uri.encode(deviceId) + "/recording/$action"
        val request = Request.Builder().url(url)
            .post(ByteArray(0).toRequestBody(null))
            .header("X-FireOps-Key", cfg.mediaApiKey)
            .build()
        client.newCall(request).execute().use { it.isSuccessful }
    }
}
