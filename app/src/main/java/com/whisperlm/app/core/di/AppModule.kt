package com.whisperlm.app.core.di

import android.content.Context
import androidx.room.Room
import com.whisperlm.app.core.database.MnemeDatabase
import com.whisperlm.app.ml.llm.LlmEngine
import com.whisperlm.app.ml.llm.Mind
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Lives as long as the app: for work that must not stop when a screen closes. */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AppScope

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    @AppScope
    fun appScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): MnemeDatabase =
        Room.databaseBuilder(context, MnemeDatabase::class.java, MnemeDatabase.NAME).build()

    @Provides
    fun mind(engine: LlmEngine): Mind = engine
}
