package app.tapetruth.evidence

import app.tapetruth.verdict.Verdict
import app.tapetruth.verdict.overall
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

/**
 * Evidence records (spec §8): canonical JSON -> SHA-256 -> device signature.
 *
 * The exact record string is what gets hashed, signed, stored and uploaded; the server never
 * re-serialises it. Field names match backend/api/main.py InspectionRec.
 */

data class CaptureSettings(val exposureNs: Long, val iso: Int, val whiteBalance: String, val focusDistance: Double, val raw: Boolean)

data class SideEvidence(
    val id: String,
    val side: String,                 // rear | left | right
    val tapeColour: String,           // white | yellow | red
    val cardBatchId: String,
    val ratio: Double?,
    val estRa: Double?,
    val verdict: Verdict,
    val reason: String?,
    val frameOffSha256: String,
    val frameOnSha256: String,
    val capture: CaptureSettings,
    val distanceMm: Double?,
    val tiltDeg: Double?,
    val gates: List<String>,
)

data class InspectionEvidence(
    val id: String,
    val deviceId: String,
    val inspectorId: String,
    val plateNumber: String,
    val lat: Double?,
    val lng: Double?,
    val capturedAt: String,           // ISO-8601 with offset, device clock
    val deviceModel: String,
    val profileVersion: Int,
    val thresholdVersion: String,
    val configVersion: String,
    val sides: List<SideEvidence>,
    val corrects: String? = null,     // id of the record this one corrects; records are never edited
) {
    val overallVerdict get() = overall(sides.map { it.verdict })

    fun toMap(): Map<String, Any?> = mapOf(
        "schema" to 1, "id" to id, "device_id" to deviceId, "inspector_id" to inspectorId,
        "plate_number" to plateNumber, "lat" to lat, "lng" to lng, "captured_at" to capturedAt,
        "device_model" to deviceModel, "profile_version" to profileVersion,
        "threshold_version" to thresholdVersion, "config_version" to configVersion,
        "overall_verdict" to overallVerdict.name, "corrects" to corrects,
        "measurements" to sides.map {
            mapOf(
                "id" to it.id, "side" to it.side, "tape_colour" to it.tapeColour, "card_batch_id" to it.cardBatchId,
                "ratio" to it.ratio, "est_ra" to it.estRa, "verdict" to it.verdict.name, "reason" to it.reason,
                "frame_off_sha256" to it.frameOffSha256, "frame_on_sha256" to it.frameOnSha256,
                "capture" to mapOf("exposure_ns" to it.capture.exposureNs, "iso" to it.capture.iso,
                    "white_balance" to it.capture.whiteBalance, "focus_distance" to it.capture.focusDistance, "raw" to it.capture.raw),
                "pose" to mapOf("distance_mm" to it.distanceMm, "tilt_deg" to it.tiltDeg),
                "gates" to it.gates,
            )
        },
    )
}

data class SignedRecord(val record: String, val recordHash: String, val signature: String)

fun sha256Hex(data: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

/** [sign] is SHA256withECDSA with the device key (Android Keystore on the phone), DER output. */
fun seal(evidence: InspectionEvidence, sign: (ByteArray) -> ByteArray): SignedRecord {
    val record = canonicalJson(evidence.toMap())
    val bytes = record.toByteArray(Charsets.UTF_8)
    return SignedRecord(record, sha256Hex(bytes), Base64.getEncoder().encodeToString(sign(bytes)))
}

fun verify(r: SignedRecord, key: PublicKey): Boolean {
    val bytes = r.record.toByteArray(Charsets.UTF_8)
    if (sha256Hex(bytes) != r.recordHash) return false
    return runCatching {
        Signature.getInstance("SHA256withECDSA").run { initVerify(key); update(bytes); verify(Base64.getDecoder().decode(r.signature)) }
    }.getOrDefault(false)
}

/** Sorted keys, no whitespace. Non-finite doubles become null (JSON has no NaN). */
fun canonicalJson(v: Any?): String = StringBuilder().also { write(it, v) }.toString()

private fun write(sb: StringBuilder, v: Any?) {
    when (v) {
        null -> sb.append("null")
        is String -> quote(sb, v)
        is Boolean, is Int, is Long -> sb.append(v.toString())
        is Double -> if (v.isFinite()) sb.append(v.toString()) else sb.append("null")
        is Map<*, *> -> {
            sb.append('{')
            v.entries.sortedBy { it.key as String }.forEachIndexed { i, (k, x) ->
                if (i > 0) sb.append(',')
                quote(sb, k as String); sb.append(':'); write(sb, x)
            }
            sb.append('}')
        }
        is Iterable<*> -> {
            sb.append('[')
            v.forEachIndexed { i, x -> if (i > 0) sb.append(','); write(sb, x) }
            sb.append(']')
        }
        else -> error("unsupported JSON value: ${v::class}")
    }
}

private fun quote(sb: StringBuilder, s: String) {
    sb.append('"')
    for (c in s) when {
        c == '"' -> sb.append("\\\"")
        c == '\\' -> sb.append("\\\\")
        c < ' ' -> sb.append("\\u%04x".format(c.code))
        else -> sb.append(c)
    }
    sb.append('"')
}
