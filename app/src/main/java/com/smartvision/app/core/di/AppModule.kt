package com.smartvision.app.core.di

import android.content.Context
import androidx.room.Room
import com.smartvision.app.data.database.DiagnosticLogDao
import com.smartvision.app.data.database.RecentDestinationDao
import com.smartvision.app.data.database.SmartVisionDatabase
import com.smartvision.app.data.repositories.SettingsRepositoryImpl
import com.smartvision.app.domain.repositories.SettingsRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryBindingsModule {
    @Binds
    @Singleton
    abstract fun bindSettingsRepository(impl: SettingsRepositoryImpl): SettingsRepository
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun provideSmartVisionDatabase(@ApplicationContext context: Context): SmartVisionDatabase =
        Room.databaseBuilder(context, SmartVisionDatabase::class.java, "smartvision.db")
            .fallbackToDestructiveMigration()
            .build()

    @Provides
    fun provideDiagnosticLogDao(db: SmartVisionDatabase): DiagnosticLogDao = db.diagnosticLogDao()

    @Provides
    fun provideRecentDestinationDao(db: SmartVisionDatabase): RecentDestinationDao = db.recentDestinationDao()
}
