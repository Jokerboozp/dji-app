package com.dji.fireops.di

import com.dji.fireops.application.DjiRuntimeEnvironment
import com.dji.fireops.application.RuntimeMode
import com.dji.fireops.dji.AircraftGateway
import com.dji.fireops.dji.CameraStreamGateway
import com.dji.fireops.dji.DjiSdkGateway
import com.dji.fireops.dji.LiveStreamGateway
import com.dji.fireops.dji.MegaphoneGateway
import com.dji.fireops.dji.WaypointGateway
import com.dji.fireops.dji.real.RealAircraftGateway
import com.dji.fireops.dji.real.RealCameraStreamGateway
import com.dji.fireops.dji.real.RealDjiSdkGateway
import com.dji.fireops.dji.real.RealLiveStreamGateway
import com.dji.fireops.dji.real.RealMegaphoneGateway
import com.dji.fireops.dji.real.RealWaypointGateway
import com.dji.fireops.dji.sim.SimulatedAircraftGateway
import com.dji.fireops.dji.sim.SimulatedCameraStreamGateway
import com.dji.fireops.dji.sim.SimulatedDjiSdkGateway
import com.dji.fireops.dji.sim.SimulatedLiveStreamGateway
import com.dji.fireops.dji.sim.SimulatedMegaphoneGateway
import com.dji.fireops.dji.sim.SimulatedWaypointGateway
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DjiModule {

    @Provides
    @Singleton
    fun provideDjiSdkGateway(
        real: Provider<RealDjiSdkGateway>,
        sim: Provider<SimulatedDjiSdkGateway>
    ): DjiSdkGateway = if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) real.get() else sim.get()

    @Provides
    @Singleton
    fun provideAircraftGateway(
        real: Provider<RealAircraftGateway>,
        sim: Provider<SimulatedAircraftGateway>
    ): AircraftGateway = if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) real.get() else sim.get()

    @Provides
    @Singleton
    fun provideCameraStreamGateway(
        real: Provider<RealCameraStreamGateway>,
        sim: Provider<SimulatedCameraStreamGateway>
    ): CameraStreamGateway = if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) real.get() else sim.get()

    @Provides
    @Singleton
    fun provideWaypointGateway(
        real: Provider<RealWaypointGateway>,
        sim: Provider<SimulatedWaypointGateway>
    ): WaypointGateway = if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) real.get() else sim.get()

    @Provides
    @Singleton
    fun provideLiveStreamGateway(
        real: Provider<RealLiveStreamGateway>,
        sim: Provider<SimulatedLiveStreamGateway>
    ): LiveStreamGateway = if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) real.get() else sim.get()

    @Provides
    @Singleton
    fun provideMegaphoneGateway(
        real: Provider<RealMegaphoneGateway>,
        sim: Provider<SimulatedMegaphoneGateway>
    ): MegaphoneGateway = if (DjiRuntimeEnvironment.mode == RuntimeMode.DJI_HARDWARE) real.get() else sim.get()
}
