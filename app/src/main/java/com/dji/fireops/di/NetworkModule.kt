package com.dji.fireops.di

import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.network.http.DynamicBaseUrlInterceptor
import com.dji.fireops.network.http.OpenApiService
import com.dji.fireops.network.tls.TlsSecurityConfig
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = true
    }

    @Provides
    @Singleton
    fun provideOkHttpClient(
        tlsSecurityConfig: TlsSecurityConfig,
        preferences: AppPreferencesRepository
    ): OkHttpClient {
        val tlsBundle = tlsSecurityConfig.dynamicBundle { preferences.config.value }
        val logger = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }
        return OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .sslSocketFactory(tlsBundle.sslSocketFactory, tlsBundle.trustManager)
            .hostnameVerifier(tlsBundle.hostnameVerifier)
            .addInterceptor(DynamicBaseUrlInterceptor { preferences.config.value.httpBaseUrl })
            .addInterceptor(logger)
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(
        okHttpClient: OkHttpClient,
        json: Json
    ): Retrofit {
        return Retrofit.Builder()
            .baseUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json; charset=UTF-8".toMediaType()))
            .build()
    }

    @Provides
    @Singleton
    fun provideOpenApiService(retrofit: Retrofit): OpenApiService {
        return retrofit.create(OpenApiService::class.java)
    }
}
