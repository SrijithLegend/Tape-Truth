package app.tapetruth.network

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

/** Holds the JWT. Plain app-private prefs: the token is short-lived and device-bound by the server. */
@Singleton
class TokenStore @javax.inject.Inject constructor(@ApplicationContext ctx: Context) {
    private val prefs = ctx.getSharedPreferences("auth", Context.MODE_PRIVATE)
    var token: String?
        get() = prefs.getString("token", null)
        set(v) = prefs.edit().putString("token", v).apply()
}

@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false }

    @Provides @Singleton
    fun api(@Named("apiUrl") baseUrl: String, tokens: TokenStore): TapeTruthApi {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val t = tokens.token
                chain.proceed(if (t == null) chain.request() else chain.request().newBuilder().header("Authorization", "Bearer $t").build())
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .build()
        return Retrofit.Builder().baseUrl(baseUrl).client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build().create(TapeTruthApi::class.java)
    }

    @Provides @Singleton
    fun uploader(): FrameUploader {
        val client = OkHttpClient.Builder().writeTimeout(60, TimeUnit.SECONDS).build()
        return object : FrameUploader {
            override suspend fun put(url: String, body: RequestBody) = withContext(Dispatchers.IO) {
                client.newCall(Request.Builder().url(url).put(body).build()).execute().use {
                    if (!it.isSuccessful) throw IOException("upload failed: HTTP ${it.code}")
                }
            }
        }
    }
}
