package app.tapetruth.data

import android.content.Context
import app.tapetruth.evidence.CaptureSettings
import app.tapetruth.evidence.InspectionEvidence
import app.tapetruth.evidence.SideEvidence
import app.tapetruth.evidence.seal
import app.tapetruth.evidence.sha256Hex
import app.tapetruth.measure.Frame
import app.tapetruth.verdict.Verdict
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

class SideDraft(
    val side: String,
    val tapeColour: String,
    val cardBatchId: String,
    val ratio: Double?,
    val estRa: Double?,
    val verdict: Verdict,
    val reason: String?,
    val off: Frame,
    val on: Frame,
    val capture: CaptureSettings,
    val distanceMm: Double?,
    val tiltDeg: Double?,
    val gates: List<String>,
)

class InspectionDraft(
    val plate: String,
    val lat: Double?,
    val lng: Double?,
    val capturedAt: OffsetDateTime,
    val deviceModel: String,
    val profileVersion: Int,
    val thresholdVersion: String,
    val configVersion: String,
    val sides: List<SideDraft>,
    val corrects: String? = null,
)

/** 8-bit PGM: lossless, trivially readable by OpenCV in the lab (cv2.imread). */
fun Frame.toPgm(): ByteArray {
    val header = "P5\n$width $height\n255\n".toByteArray()
    return header + ByteArray(codes.size) { codes[it].toByte() }
}

/** BuildEvidence + local save (spec §5, §8): frames first, their hashes go inside the signed record. */
@Singleton
class InspectionRepository @Inject constructor(
    @ApplicationContext private val ctx: Context,
    private val dao: InspectionDao,
    private val session: Session,
    private val signer: DeviceSigner,
    private val sync: SyncScheduler,
) {
    fun observe(plate: String = "", verdict: String? = null) = dao.observe(plate.trim().uppercase(), verdict)
    fun unsyncedCount() = dao.unsyncedCount()

    /** Server rejections are final per attempt; once the cause is fixed (device re-registered, server back), send again. */
    suspend fun retryFailed() { dao.retryFailed(); sync.syncNow() }

    suspend fun save(d: InspectionDraft): String = withContext(Dispatchers.IO) {
        val user = checkNotNull(session.user.value) { "sign in first" }
        val id = UUID.randomUUID().toString()
        val sides = d.sides.map { s ->
            val mId = UUID.randomUUID().toString()
            val dir = File(ctx.filesDir, "frames/$id/$mId").apply { mkdirs() }
            val off = s.off.toPgm().also { File(dir, "off.pgm").writeBytes(it) }
            val on = s.on.toPgm().also { File(dir, "on.pgm").writeBytes(it) }
            SideEvidence(mId, s.side, s.tapeColour, s.cardBatchId, s.ratio, s.estRa, s.verdict, s.reason,
                sha256Hex(off), sha256Hex(on), s.capture, s.distanceMm, s.tiltDeg, s.gates) to dir
        }
        val plate = d.plate.filterNot(Char::isWhitespace).uppercase()
        val ev = InspectionEvidence(id, user.deviceId, user.id, plate, d.lat, d.lng, d.capturedAt.toString(),
            d.deviceModel, d.profileVersion, d.thresholdVersion, d.configVersion, sides.map { it.first }, d.corrects)
        val sealed = seal(ev, signer::sign)
        dao.insert(
            InspectionEntity(id, plate, d.lat, d.lng, d.capturedAt.toInstant().toEpochMilli(), ev.overallVerdict.name,
                d.thresholdVersion, d.corrects, sealed.record, sealed.recordHash, sealed.signature, user.deviceId),
            sides.map { (s, dir) ->
                MeasurementEntity(s.id, id, s.side, s.tapeColour, s.ratio, s.estRa, s.verdict.name, s.reason,
                    File(dir, "off.pgm").path, File(dir, "on.pgm").path)
            },
        )
        sync.syncNow()
        id
    }

    companion object {
        fun formatTime(ms: Long): String = Instant.ofEpochMilli(ms).toString()
    }
}
