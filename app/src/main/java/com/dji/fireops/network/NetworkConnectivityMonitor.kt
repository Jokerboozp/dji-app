package com.dji.fireops.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.dji.fireops.domain.port.NetworkConnectivityPort
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Observes OS network availability to drive automatic offline end-order compensation sync
 * and DJI SDK registration retry when intranet connectivity recovers.
 */
@Singleton
class NetworkConnectivityMonitor @Inject constructor(
    @ApplicationContext context: Context
) : NetworkConnectivityPort {
    private val _isNetworkAvailable = MutableStateFlow(true)
    override val isNetworkAvailable: StateFlow<Boolean> = _isNetworkAvailable.asStateFlow()

    private val _networkRecovered = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    override val networkRecovered: SharedFlow<Unit> = _networkRecovered.asSharedFlow()

    init {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val active = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                _isNetworkAvailable.value =
                    active?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true

                cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        val wasOffline = !_isNetworkAvailable.value
                        _isNetworkAvailable.value = true
                        if (wasOffline) {
                            Timber.i("Network recovered; notifying compensation & SDK retry listeners")
                        }
                        _networkRecovered.tryEmit(Unit)
                    }

                    override fun onLost(network: Network) {
                        val hasNet = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                        _isNetworkAvailable.value = hasNet
                    }
                })
            }
        }.onFailure { ex ->
            Timber.w(ex, "NetworkCallback registration failed")
        }
    }
}
