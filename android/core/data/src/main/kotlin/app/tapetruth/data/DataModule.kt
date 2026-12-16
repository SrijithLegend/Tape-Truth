package app.tapetruth.data

import android.content.Context
import androidx.room.Room
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object DataModule {
    @Provides @Singleton
    fun db(@ApplicationContext ctx: Context, key: DbKey): AppDatabase {
        System.loadLibrary("sqlcipher")
        return Room.databaseBuilder(ctx, AppDatabase::class.java, "tapetruth.db")
            .openHelperFactory(SupportOpenHelperFactory(key.passphrase()))
            .build()
    }

    @Provides fun dao(db: AppDatabase) = db.inspections()
}
