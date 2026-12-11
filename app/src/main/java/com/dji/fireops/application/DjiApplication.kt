package com.dji.fireops.application

import android.app.Application
import android.content.Context
import com.amap.api.location.AMapLocationClient
import com.amap.api.maps.MapsInitializer
import com.dji.fireops.logging.RollingFileTimberTree
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

@HiltAndroidApp
class DjiApplication : Application() {

    @Inject
    lateinit var blackboxTree: RollingFileTimberTree

    @Inject
    lateinit var storageManager: AppStorageManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        if (!DjiRuntimeEnvironment.isEmulator && DjiRuntimeEnvironment.supportsArmDjiAbis) {
            try {
                DjiHardwareBootstrap.installClx(this)
                DjiRuntimeEnvironment.isDjiNativeLoaded = true
            } catch (t: Throwable) {
                DjiRuntimeEnvironment.isDjiNativeLoaded = false
                DjiRuntimeEnvironment.nativeInitError = "${t.javaClass.simpleName}: ${t.message}"
            }
        } else {
            DjiRuntimeEnvironment.isDjiNativeLoaded = false
            DjiRuntimeEnvironment.nativeInitError = "Simulation mode active (ABI/Emulator)"
        }
    }

    override fun onCreate() {
        super.onCreate()
        Timber.plant(blackboxTree)
        Timber.i("FireOps Application created: %s", DjiRuntimeEnvironment.summary())

        // Pre-initialize AMap privacy compliance prior to any MapView or AMapLocationClient creation
        runCatching {
            MapsInitializer.updatePrivacyShow(this, true, true)
            MapsInitializer.updatePrivacyAgree(this, true)
            AMapLocationClient.updatePrivacyShow(this, true, true)
            AMapLocationClient.updatePrivacyAgree(this, true)
        }.onFailure { ex ->
            Timber.w(ex, "AMap privacy init warning")
        }

        if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) {
            DjiHardwareBootstrap.initGeoid(this)
        }

        appScope.launch {
            storageManager.cleanupExpiredFiles()
        }
    }
}
