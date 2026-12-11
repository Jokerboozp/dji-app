package com.dji.fireops.application

import android.os.Build

enum class RuntimeMode {
    DJI_HARDWARE,
    SIMULATION
}

/**
 * Resolves whether the app runs against physical DJI MSDK native libraries (arm64-v8a controller)
 * or in local Simulation mode (x86_64 emulator / devices without DJI native libs).
 */
object DjiRuntimeEnvironment {

    @Volatile
    var isDjiNativeLoaded: Boolean = false
        internal set

    @Volatile
    var nativeInitError: String? = null
        internal set

    val isEmulator: Boolean by lazy {
        val fp = (Build.FINGERPRINT ?: "").lowercase()
        val model = (Build.MODEL ?: "").lowercase()
        val mfg = (Build.MANUFACTURER ?: "").lowercase()
        val hw = (Build.HARDWARE ?: "").lowercase()
        val brand = (Build.BRAND ?: "").lowercase()
        val device = (Build.DEVICE ?: "").lowercase()
        fp.isEmpty() ||
            fp.startsWith("generic") ||
            fp.startsWith("unknown") ||
            fp.contains("emulator") ||
            fp.contains("sdk_gphone") ||
            model.contains("google_sdk") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            mfg.contains("genymotion") ||
            hw.contains("goldfish") ||
            hw.contains("ranchu") ||
            (brand.startsWith("generic") && device.startsWith("generic"))
    }

    val supportsArmDjiAbis: Boolean by lazy {
        (Build.SUPPORTED_ABIS ?: emptyArray()).any { abi ->
            abi.equals("arm64-v8a", ignoreCase = true) ||
                abi.equals("armeabi-v7a", ignoreCase = true)
        }
    }

    val mode: RuntimeMode
        get() = if (!isEmulator && supportsArmDjiAbis && isDjiNativeLoaded) {
            RuntimeMode.DJI_HARDWARE
        } else {
            RuntimeMode.SIMULATION
        }

    fun summary(): String {
        val abis = (Build.SUPPORTED_ABIS ?: emptyArray()).joinToString(",")
        return "mode=$mode emulator=$isEmulator abis=[$abis] djiNativeLoaded=$isDjiNativeLoaded" +
            (nativeInitError?.let { " err=$it" } ?: "")
    }
}
