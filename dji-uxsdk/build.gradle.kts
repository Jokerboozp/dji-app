plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "dji.v5.ux"
    compileSdk = 35
    resourcePrefix = "uxsdk_"

    defaultConfig {
        minSdk = 24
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
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(libs.androidx.annotation)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.multidex)
    implementation(libs.androidx.legacy.support.v4)
    implementation(libs.androidx.recyclerview)
    implementation(libs.okio)
    implementation(libs.wire.runtime)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.common.java8)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.media)
    implementation(libs.androidx.core.ktx)
    implementation(libs.rx3.android)
    implementation(libs.rx3.kotlin)
    implementation(libs.dji.wpmz)
    implementation(libs.lottie)
    implementation(libs.androidx.cardview)
    implementation(libs.google.material)

    implementation(libs.mikepenz.community.material) {
        exclude(group = "com.android.support")
    }
    implementation(libs.mikepenz.google.material) {
        exclude(group = "com.android.support")
    }
    implementation(libs.mikepenz.iconics.views) {
        exclude(group = "com.android.support")
    }
    implementation(libs.mikepenz.iconics.core) {
        exclude(group = "com.android.support")
    }
    implementation(libs.mikepenz.ionicons) {
        exclude(group = "com.android.support")
    }

    api(libs.maplibre.turf)
    api(libs.maplibre.sdk)

    api(libs.play.services.places)
    api(libs.play.services.maps)
    api(libs.play.services.location)
    api(libs.play.services.base)

    compileOnly(libs.dji.sdk.aircraft.provided)
    implementation(libs.dji.sdk.aircraft)
}
