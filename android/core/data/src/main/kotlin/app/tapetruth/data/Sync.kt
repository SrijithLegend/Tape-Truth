package app.tapetruth.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.tapetruth.config.ConfigRepository
import app.tapetruth.network.FrameUploader
import app.tapetruth.network.InspectionUpload
import app.tapetruth.network.TapeTruthApi
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SyncScheduler @Inject constructor(@ApplicationContext private val ctx: Context) {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun syncNow() {
        WorkManager.getInstance(ctx).enqueueUniqueWork(
            "sync", ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(online)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS).build(),
        )
    }

    /** Config daily (spec §10.2) and a periodic sync sweep in case a one-off was lost. */
    fun schedulePeriodic() {
        val wm = WorkManager.getInstance(ctx)
        wm.enqueueUniquePeriodicWork("config", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<ConfigRefreshWorker>(1, TimeUnit.DAYS).setConstraints(online).build())
        wm.enqueueUniquePeriodicWork("sync-sweep", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SyncWorker>(6, TimeUnit.HOURS).setConstraints(online).build())
    }
}

/**
 * SyncRecords (spec §10.2): create on server (idempotent per id), PUT frames to presigned URLs,
 * then complete. Network trouble -> retry with backoff; server rejection -> FAILED, kept locally.
 */
@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val dao: InspectionDao,
    private val api: TapeTruthApi,
    private val uploader: FrameUploader,
) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        var retry = false
        for (item in dao.pending()) {
            val i = item.inspection
            try {
                val created = api.createInspection(InspectionUpload(i.record, i.recordHash, i.signature, i.deviceId))
                if (created.status != "COMPLETE") {
                    for (m in item.measurements) {
                        val urls = created.uploadUrls[m.id] ?: continue
                        uploader.put(urls.off, File(m.frameOffPath).asRequestBody(PGM))
                        uploader.put(urls.on, File(m.frameOnPath).asRequestBody(PGM))
                    }
                    api.complete(i.id)
                }
                dao.updateSync(i.id, SyncStatus.COMPLETE, null, created.serverReceivedAt)
            } catch (e: HttpException) {
                if (e.code() in 400..499 && e.code() != 401 && e.code() != 408 && e.code() != 429) {
                    dao.updateSync(i.id, SyncStatus.FAILED, reason(e), null)
                } else retry = true
            } catch (e: IOException) {
                retry = true
            }
        }
        return if (retry) Result.retry() else Result.success()
    }

    companion object {
        private val PGM = "image/x-portable-graymap".toMediaType()

        /** The server's "detail" message (FastAPI), not the raw JSON body. */
        fun reason(e: HttpException): String {
            val body = e.response()?.errorBody()?.string().orEmpty()
            val detail = runCatching { Json.parseToJsonElement(body).jsonObject["detail"] }.getOrNull()
            val text = (detail as? JsonPrimitive)?.content ?: detail?.toString() ?: body
            return "server said ${e.code()}: ${text.take(200)}"
        }
    }
}

@HiltWorker
class ConfigRefreshWorker @AssistedInject constructor(
    @Assisted ctx: Context,
    @Assisted params: WorkerParameters,
    private val config: ConfigRepository,
) : CoroutineWorker(ctx, params) {
    override suspend fun doWork() = if (config.refresh().isSuccess) Result.success() else Result.retry()
}
