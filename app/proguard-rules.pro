# Keep DJI MSDK, WPMZ, UXSDK and JNI boundaries
-keep class dji.** { *; }
-keep class com.dji.** { *; }
-keep class djimrtc.** { *; }
-keep class com.cySdkyc.** { *; }
-keep class dji.v5.common.recorder.** { *; }
-keep class net.sqlcipher.** { *; }
-keep class com.squareup.wire.** { *; }
-keep class okio.** { *; }
-keep class io.reactivex.** { *; }
-keep interface dji.jni.JNIProguardKeepTag
-keep class * implements dji.jni.JNIProguardKeepTag { *; }
-keep interface * extends dji.jni.JNIProguardKeepTag { *; }
-keep interface com.dji.FileUploaderSDK.JNIProguardKeepTag
-keep class * implements com.dji.FileUploaderSDK.JNIProguardKeepTag { *; }
-keep interface * extends com.dji.FileUploaderSDK.JNIProguardKeepTag { *; }

# Keep HiveMQ MQTT 5.0 & Netty & JCTools
-keep class com.hivemq.** { *; }
-keep class io.netty.** { *; }
-keep class org.jctools.** { *; }
-dontwarn io.netty.**
-dontwarn org.jctools.**
-dontwarn sun.misc.Unsafe
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Keep kotlinx.serialization
-keepattributes *Annotation*,InnerClasses,Signature,EnclosingMethod
-keepclassmembers class kotlinx.serialization.json.** { *; }
-keep,includedescriptorclasses class com.dji.fireops.**$$serializer { *; }
-keep @kotlinx.serialization.Serializable class com.dji.fireops.** { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.dji.fireops.** { *; }
-keepclassmembers class com.dji.fireops.** {
    *** Companion;
}
-keepclasseswithmembers class com.dji.fireops.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep Retrofit & OkHttp
-keepattributes Signature,Exceptions
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn retrofit2.**
-dontwarn okhttp3.**

# Keep WebView JSBridge
-keepclassmembers class com.dji.fireops.feature.terrain.CesiumJsBridge {
    @android.webkit.JavascriptInterface <methods>;
}
-keepattributes JavascriptInterface

# Keep AMap SDK & MapLibre
-keep class com.amap.** { *; }
-keep class com.amap.api.** { *; }
-keep class com.autonavi.** { *; }
-keep class com.a.** { *; }
-keep class org.maplibre.** { *; }
-dontwarn com.amap.**
-dontwarn com.amap.api.**
-dontwarn com.autonavi.**
-dontwarn org.maplibre.**

# Keep Glide & Hilt
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule {
    <init>(...);
}
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-dontwarn org.jetbrains.annotations.**
-dontwarn org.slf4j.**
-dontwarn org.dom4j.**
-dontwarn com.google.errorprone.annotations.**
