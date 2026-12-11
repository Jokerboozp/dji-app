package com.dji.fireops.application

import android.app.Application
import android.content.Context
import com.cySdkyc.clx.Helper
import dji.v5.common.utils.GeoidManager
import timber.log.Timber

/**
 * Isolates native DJI bootstrap calls so ART never resolves encrypted DJI classes on x86_64 emulators.
 */
object DjiHardwareBootstrap {

    fun installClx(application: Application) {
        Helper.install(application)
    }

    fun initGeoid(context: Context) {
        runCatching {
            GeoidManager.getInstance().init(context)
            Timber.i("GeoidManager initialized")
        }.onFailure { ex ->
            Timber.e(ex, "GeoidManager init failed")
        }
    }
}
