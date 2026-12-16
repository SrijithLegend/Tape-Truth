package app.tapetruth

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import app.tapetruth.data.SyncScheduler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Named

@HiltAndroidApp
class TapeTruthApp : Application(), Configuration.Provider {
    @Inject lateinit var workerFactory: HiltWorkerFactory
    @Inject lateinit var sync: SyncScheduler

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        sync.schedulePeriodic()
        sync.syncNow()
    }
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Named("apiUrl") fun apiUrl(): String = BuildConfig.API_URL
}
