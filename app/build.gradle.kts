import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) {
        file.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.dji.fireops"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.dji.fireops"
        minSdk = 24
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        val djiKey = (project.findProperty("DJI_API_KEY") as? String)?.takeIf { it.isNotBlank() }
            ?: localProperties.getProperty("DJI_API_KEY")?.takeIf { it.isNotBlank() }
            ?: "REPLACE_WITH_DJI_APP_KEY"
        val amapKey = (project.findProperty("AMAP_API_KEY") as? String)?.takeIf { it.isNotBlank() }
            ?: localProperties.getProperty("AMAP_API_KEY")?.takeIf { it.isNotBlank() }
            ?: "REPLACE_WITH_AMAP_KEY"
        val maplibreToken = (project.findProperty("MAPLIBRE_TOKEN") as? String)?.takeIf { it.isNotBlank() }
            ?: localProperties.getProperty("MAPLIBRE_TOKEN")?.takeIf { it.isNotBlank() }
            ?: "REPLACE_WITH_MAPLIBRE_TOKEN"

        manifestPlaceholders["DJI_API_KEY"] = djiKey
        manifestPlaceholders["AMAP_API_KEY"] = amapKey
        manifestPlaceholders["MAPLIBRE_TOKEN"] = maplibreToken
        buildConfigField("String", "AMAP_API_KEY", "\"$amapKey\"")
    }

    val releaseStorePath = localProperties.getProperty("RELEASE_STORE_FILE")?.takeIf { it.isNotBlank() }
    val releaseStoreFileObj = releaseStorePath?.let { file(it) }?.takeIf { it.exists() }

    signingConfigs {
        if (releaseStoreFileObj != null) {
            create("releaseCustom") {
                storeFile = releaseStoreFileObj
                storePassword = localProperties.getProperty("RELEASE_STORE_PASSWORD", "")
                keyAlias = localProperties.getProperty("RELEASE_KEY_ALIAS", "")
                keyPassword = localProperties.getProperty("RELEASE_KEY_PASSWORD", "")
            }
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
            ndk {
                // Include x86_64 for local Android emulator testing alongside arm64-v8a controllers
                //noinspection ChromeOsAbiSupport
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = false
            signingConfig = signingConfigs.findByName("releaseCustom") ?: signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            ndk {
                //noinspection ChromeOsAbiSupport
                abiFilters += listOf("arm64-v8a")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-Xjvm-default=all")
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            pickFirsts += listOf(
                "lib/arm64-v8a/libc++_shared.so",
                "lib/armeabi-v7a/libc++_shared.so",
                "lib/x86_64/libc++_shared.so"
            )
            keepDebugSymbols += listOf(
                "*/*/libconstants.so",
                "*/*/libdji_innertools.so",
                "*/*/libdjibase.so",
                "*/*/libDJICSDKCommon.so",
                "*/*/libDJIFlySafeCore-CSDK.so",
                "*/*/libdjifs_jni-CSDK.so",
                "*/*/libDJIRegister.so",
                "*/*/libdjisdk_jni.so",
                "*/*/libDJIUpgradeCore.so",
                "*/*/libDJIUpgradeJNI.so",
                "*/*/libDJIWaypointV2Core-CSDK.so",
                "*/*/libdjiwpv2-CSDK.so",
                "*/*/libFlightRecordEngine.so",
                "*/*/libvideo-framing.so",
                "*/*/libwaes.so",
                "*/*/libagora-rtsa-sdk.so",
                "*/*/libc++.so",
                "*/*/libc++_shared.so",
                "*/*/libmrtc_28181.so",
                "*/*/libmrtc_agora.so",
                "*/*/libmrtc_core.so",
                "*/*/libmrtc_core_jni.so",
                "*/*/libmrtc_data.so",
                "*/*/libmrtc_log.so",
                "*/*/libmrtc_onvif.so",
                "*/*/libmrtc_rtmp.so",
                "*/*/libmrtc_rtsp.so"
            )
        }
        resources {
            excludes += listOf(
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE",
                "META-INF/LICENSE.txt",
                "META-INF/NOTICE",
                "META-INF/NOTICE.txt"
            )
        }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":dji-uxsdk"))

    // Official DJI MSDK & WPMZ
    compileOnly(libs.dji.sdk.aircraft.provided)
    implementation(libs.dji.sdk.aircraft)
    implementation(libs.dji.wpmz)
    implementation(libs.livekit)

    // Kotlin & Coroutines & Serialization
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    // Hilt (KSP)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    // AndroidX & Material UI
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.recyclerview)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.common.java8)
    implementation(libs.androidx.cardview)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.datastore.preferences)

    // Networking: Retrofit + OkHttp + HiveMQ MQTT 5.0
    implementation(libs.retrofit.core)
    implementation(libs.retrofit.kotlinx.serialization)
    implementation(libs.okhttp.core)
    implementation(libs.okhttp.logging)
    implementation(libs.hivemq.mqtt.client)
    implementation(platform(libs.hivemq.mqtt.client.websocket))

    // Glide (KSP + OkHttp3)
    implementation(libs.glide.core)
    implementation(libs.glide.okhttp3)
    ksp(libs.glide.ksp)

    // AMap SDK (3D Map, Location, Search combined)
    implementation(libs.amap.combined)

    // Logging & Debug leak detection
    implementation(libs.timber)
    debugImplementation(libs.leakcanary.android)

    // Unit Tests
    testImplementation(libs.junit4)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.turbine)
}
