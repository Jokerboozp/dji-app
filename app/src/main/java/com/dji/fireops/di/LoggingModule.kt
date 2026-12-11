package com.dji.fireops.di

import com.dji.fireops.application.AppStorageManager
import com.dji.fireops.logging.RollingFileTimberTree
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object LoggingModule {

    @Provides
    @Singleton
    fun provideRollingFileTimberTree(
        storageManager: AppStorageManager
    ): RollingFileTimberTree = RollingFileTimberTree(storageManager.logsDir())
}
