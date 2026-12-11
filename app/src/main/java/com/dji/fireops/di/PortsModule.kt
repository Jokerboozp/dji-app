package com.dji.fireops.di

import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.data.AppPreferencesRepository
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.data.PendingOrderSyncStore
import com.dji.fireops.domain.port.EmqxPort
import com.dji.fireops.domain.port.KmzGeneratorPort
import com.dji.fireops.domain.port.NetworkConnectivityPort
import com.dji.fireops.domain.port.OrderGatewayPort
import com.dji.fireops.domain.port.PendingSyncPort
import com.dji.fireops.domain.port.PreferencesPort
import com.dji.fireops.domain.port.StoragePort
import com.dji.fireops.feature.media.MediaGatewayClient
import com.dji.fireops.feature.media.MediaGatewayPort
import com.dji.fireops.feature.route.WpmzKmzGenerator
import com.dji.fireops.network.NetworkConnectivityMonitor
import com.dji.fireops.network.mqtt.EmqxClientManager
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class PortsModule {

    @Binds
    @Singleton
    abstract fun bindPreferencesPort(impl: AppPreferencesRepository): PreferencesPort

    @Binds
    @Singleton
    abstract fun bindPendingSyncPort(impl: PendingOrderSyncStore): PendingSyncPort

    @Binds
    @Singleton
    abstract fun bindOrderGatewayPort(impl: OrderRepository): OrderGatewayPort

    @Binds
    @Singleton
    abstract fun bindKmzGeneratorPort(impl: WpmzKmzGenerator): KmzGeneratorPort

    @Binds
    @Singleton
    abstract fun bindEmqxPort(impl: EmqxClientManager): EmqxPort

    @Binds
    @Singleton
    abstract fun bindNetworkConnectivityPort(impl: NetworkConnectivityMonitor): NetworkConnectivityPort

    @Binds
    @Singleton
    abstract fun bindStoragePort(impl: AppStorageManager): StoragePort

    @Binds
    @Singleton
    abstract fun bindMediaGatewayPort(impl: MediaGatewayClient): MediaGatewayPort
}
