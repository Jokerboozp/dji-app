package com.dji.fireops.network.tls

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslCertificate
import android.net.http.SslError
import android.webkit.SslErrorHandler
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.TlsTrustMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager
import javax.net.ssl.X509TrustManager

data class TlsBundle(
    val sslContext: SSLContext,
    val sslSocketFactory: SSLSocketFactory,
    val trustManager: X509TrustManager,
    val hostnameVerifier: HostnameVerifier,
    val mode: TlsTrustMode
)

/**
 * Unified private intranet TLS trust configuration shared across:
 * OkHttp REST, HiveMQ MQTT 5.0, Glide, and Cesium WebView.
 */
@Singleton
class TlsSecurityConfig @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val systemTrustManager: X509ExtendedTrustManager by lazy {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        tmf.trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()
    }

    private val privateCaTrustManager: X509ExtendedTrustManager? by lazy {
        buildBundledCaTrustManager()
    }

    private val combinedBundledTrustManager: X509ExtendedTrustManager by lazy {
        val priv = privateCaTrustManager
        if (priv == null) systemTrustManager else CompositeX509TrustManager(listOf(priv, systemTrustManager))
    }

    private val defaultHostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()

    fun bundleFor(mode: TlsTrustMode, allowedHosts: Set<String> = emptySet()): TlsBundle {
        val tm: X509TrustManager = when (mode) {
            TlsTrustMode.SYSTEM_CA -> systemTrustManager
            TlsTrustMode.BUNDLED_PRIVATE_CA -> combinedBundledTrustManager
            TlsTrustMode.TRUST_PRIVATE_HOST -> HostScopedPrivateTrustManager(
                delegate = combinedBundledTrustManager,
                allowedHostsProvider = { allowedHosts }
            )
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(tm), SecureRandom())
        }
        val verifier = if (mode == TlsTrustMode.TRUST_PRIVATE_HOST) {
            HostnameVerifier { hostname, session ->
                isAllowedPrivateHost(hostname, allowedHosts) || defaultHostnameVerifier.verify(hostname, session)
            }
        } else {
            defaultHostnameVerifier
        }
        return TlsBundle(
            sslContext = sslContext,
            sslSocketFactory = sslContext.socketFactory,
            trustManager = tm,
            hostnameVerifier = verifier,
            mode = mode
        )
    }

    /**
     * Dynamic TLS bundle backed by live AppConfig provider so runtime Settings changes apply
     * immediately to OkHttp, Glide, and Cesium WebView.
     */
    fun dynamicBundle(configProvider: () -> AppConfig): TlsBundle {
        val tm = DynamicX509TrustManager(configProvider)
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(tm), SecureRandom())
        }
        val verifier = HostnameVerifier { hostname, session ->
            val cfg = configProvider()
            if (cfg.tlsTrustMode == TlsTrustMode.TRUST_PRIVATE_HOST &&
                isAllowedPrivateHost(hostname, extractConfiguredHosts(cfg))
            ) {
                true
            } else {
                defaultHostnameVerifier.verify(hostname, session)
            }
        }
        return TlsBundle(
            sslContext = sslContext,
            sslSocketFactory = sslContext.socketFactory,
            trustManager = tm,
            hostnameVerifier = verifier,
            mode = configProvider().tlsTrustMode
        )
    }

    fun handleWebViewSslError(
        config: AppConfig,
        handler: SslErrorHandler?,
        error: SslError?
    ): Boolean {
        if (handler == null) return false
        return when (config.tlsTrustMode) {
            TlsTrustMode.TRUST_PRIVATE_HOST -> {
                val host = runCatching { URI(error?.url.orEmpty()).host }.getOrNull()
                if (host != null && isAllowedPrivateHost(host, extractConfiguredHosts(config))) {
                    handler.proceed()
                    true
                } else {
                    handler.cancel()
                    false
                }
            }
            TlsTrustMode.BUNDLED_PRIVATE_CA -> {
                val tm = privateCaTrustManager
                val cert = error?.certificate
                val x509 = cert?.let { extractX509Certificate(it) }
                if (tm != null && x509 != null && verifyCertChain(tm, x509)) {
                    handler.proceed()
                    true
                } else {
                    handler.cancel()
                    false
                }
            }
            TlsTrustMode.SYSTEM_CA -> {
                handler.cancel()
                false
            }
        }
    }

    private fun extractX509Certificate(sslCert: SslCertificate): X509Certificate? = runCatching {
        val bundle = SslCertificate.saveState(sslCert)
        val bytes = bundle.getByteArray("x509-certificate") ?: return@runCatching null
        val cf = CertificateFactory.getInstance("X.509")
        cf.generateCertificate(ByteArrayInputStream(bytes)) as? X509Certificate
    }.getOrNull()

    private fun verifyCertChain(tm: X509TrustManager, cert: X509Certificate): Boolean {
        return try {
            tm.checkServerTrusted(arrayOf(cert), cert.publicKey.algorithm)
            true
        } catch (_: CertificateException) {
            false
        }
    }

    fun extractConfiguredHosts(cfg: AppConfig): Set<String> = buildSet {
        listOf(cfg.httpBaseUrl, cfg.emqxBrokerUrl, cfg.h5BaseUrl).forEach { raw ->
            runCatching { URI(raw.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() }?.let { add(it.lowercase()) }
        }
    }

    private fun isAllowedPrivateHost(host: String?, configuredHosts: Set<String>): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.trim().lowercase()
        if (normalized in configuredHosts) return true
        return isPrivateIpOrLocalhost(normalized)
    }

    private fun isPrivateIpOrLocalhost(host: String): Boolean {
        if (host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2") return true
        val ipv4Parts = host.split('.')
        if (ipv4Parts.size == 4 && ipv4Parts.all { it.toIntOrNull() in 0..255 }) {
            val b0 = ipv4Parts[0].toInt()
            val b1 = ipv4Parts[1].toInt()
            return b0 == 10 || (b0 == 172 && b1 in 16..31) || (b0 == 192 && b1 == 168) || b0 == 127
        }
        return false
    }

    private inner class DynamicX509TrustManager(
        private val configProvider: () -> AppConfig
    ) : X509ExtendedTrustManager() {
        private fun delegateForHost(host: String?): X509ExtendedTrustManager {
            val cfg = configProvider()
            return when (cfg.tlsTrustMode) {
                TlsTrustMode.SYSTEM_CA -> systemTrustManager
                TlsTrustMode.BUNDLED_PRIVATE_CA -> combinedBundledTrustManager
                TlsTrustMode.TRUST_PRIVATE_HOST -> HostScopedPrivateTrustManager(
                    delegate = combinedBundledTrustManager,
                    allowedHostsProvider = { extractConfiguredHosts(cfg) },
                    explicitHost = host
                )
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            delegateForHost(socket?.inetAddress?.hostName).checkClientTrusted(chain, authType, socket)
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            delegateForHost(engine?.peerHost).checkClientTrusted(chain, authType, engine)
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            delegateForHost(null).checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            delegateForHost(socket?.inetAddress?.hostHostOrName()).checkServerTrusted(chain, authType, socket)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            delegateForHost(engine?.peerHost).checkServerTrusted(chain, authType, engine)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            delegateForHost(null).checkServerTrusted(chain, authType)
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = combinedBundledTrustManager.acceptedIssuers
    }

    private fun Socket.inetAddressOrNull(): InetAddress? = runCatching { inetAddress }.getOrNull()
    private fun InetAddress.hostHostOrName(): String? = hostName ?: hostAddress

    @SuppressLint("CustomX509TrustManager")
    private inner class HostScopedPrivateTrustManager(
        private val delegate: X509ExtendedTrustManager,
        private val allowedHostsProvider: () -> Set<String>,
        private val explicitHost: String? = null
    ) : X509ExtendedTrustManager() {

        private fun tryDelegateOrAllowPrivate(host: String?, checkBlock: () -> Unit) {
            try {
                checkBlock()
            } catch (ex: CertificateException) {
                val targetHost = host ?: explicitHost
                if (isAllowedPrivateHost(targetHost, allowedHostsProvider())) {
                    return
                }
                throw ex
            }
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            delegate.checkClientTrusted(chain, authType, socket)
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            delegate.checkClientTrusted(chain, authType, engine)
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            delegate.checkClientTrusted(chain, authType)
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) {
            tryDelegateOrAllowPrivate(socket?.inetAddressOrNull()?.hostHostOrName()) {
                delegate.checkServerTrusted(chain, authType, socket)
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) {
            tryDelegateOrAllowPrivate(engine?.peerHost) {
                delegate.checkServerTrusted(chain, authType, engine)
            }
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            tryDelegateOrAllowPrivate(explicitHost) {
                delegate.checkServerTrusted(chain, authType)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = delegate.acceptedIssuers
    }

    @SuppressLint("CustomX509TrustManager")
    private class CompositeX509TrustManager(
        private val managers: List<X509ExtendedTrustManager>
    ) : X509ExtendedTrustManager() {

        private fun checkAny(block: (X509ExtendedTrustManager) -> Unit) {
            var lastError: CertificateException? = null
            for (tm in managers) {
                try {
                    block(tm)
                    return
                } catch (ex: CertificateException) {
                    lastError = ex
                }
            }
            throw (lastError ?: CertificateException("No TrustManager validated certificate"))
        }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            checkAny { it.checkClientTrusted(chain, authType, socket) }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            checkAny { it.checkClientTrusted(chain, authType, engine) }

        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            checkAny { it.checkClientTrusted(chain, authType) }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) =
            checkAny { it.checkServerTrusted(chain, authType, socket) }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) =
            checkAny { it.checkServerTrusted(chain, authType, engine) }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
            checkAny { it.checkServerTrusted(chain, authType) }

        override fun getAcceptedIssuers(): Array<X509Certificate> =
            managers.flatMap { it.acceptedIssuers.toList() }.toTypedArray()
    }

    private fun buildBundledCaTrustManager(): X509ExtendedTrustManager? = runCatching {
        val resId = context.resources.getIdentifier("private_root_ca", "raw", context.packageName)
        if (resId == 0) return@runCatching null
        context.resources.openRawResource(resId).use { input ->
            buildTrustManagerFromCertStream(input)
        }
    }.getOrNull()

    private fun buildTrustManagerFromCertStream(input: InputStream): X509ExtendedTrustManager {
        val cf = CertificateFactory.getInstance("X.509")
        val certs = cf.generateCertificates(input)
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            certs.forEachIndexed { idx, cert ->
                setCertificateEntry("private_ca_$idx", cert)
            }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore)
        }
        return tmf.trustManagers.filterIsInstance<X509ExtendedTrustManager>().first()
    }
}
