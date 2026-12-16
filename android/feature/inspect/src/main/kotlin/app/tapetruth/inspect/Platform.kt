package app.tapetruth.inspect

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.location.LocationManagerCompat
import app.tapetruth.measure.Frame
import app.tapetruth.measure.Pt
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** Grey bitmap of a frame, upright for a portrait screen, with [mask] pixels tinted. */
fun Frame.toUprightBitmap(rotation: Int, mask: BooleanArray? = null): Bitmap {
    val px = IntArray(codes.size) { i ->
        val v = codes[i]
        if (mask != null && mask[i]) 0xFF000000.toInt() or (255 shl 16) or ((v / 3) shl 8) or (v / 3)
        else 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
    }
    val raw = Bitmap.createBitmap(px, width, height, Bitmap.Config.ARGB_8888)
    if (rotation % 360 == 0) return raw
    val m = android.graphics.Matrix().apply { postRotate(rotation.toFloat()) }
    return Bitmap.createBitmap(raw, 0, 0, width, height, m, true)
}

/** Sensor-frame point -> upright (rotated) image point. Back cameras are 90 or 270. */
fun toUpright(p: Pt, w: Int, h: Int, rotation: Int): Pt = when (rotation % 360) {
    90 -> Pt(h - p.y, p.x)
    180 -> Pt(w - p.x, h - p.y)
    270 -> Pt(p.y, w - p.x)
    else -> p
}

fun fromUpright(p: Pt, w: Int, h: Int, rotation: Int): Pt = when (rotation % 360) {
    90 -> Pt(p.y, h - p.x)
    180 -> Pt(w - p.x, h - p.y)
    270 -> Pt(w - p.y, p.x)
    else -> p
}

/** Best-effort fix for the record; null if denied or no fix within the timeout (location is context, not required). */
@SuppressLint("MissingPermission")
suspend fun currentLocation(ctx: Context, timeoutMs: Long = 5000): Location? = runCatching {
    val lm = ctx.getSystemService(LocationManager::class.java)
    val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull { lm.isProviderEnabled(it) }
        ?: return null
    withTimeoutOrNull(timeoutMs) {
        suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            LocationManagerCompat.getCurrentLocation(lm, provider, signal, Executors.newSingleThreadExecutor()) { cont.resume(it) }
        }
    } ?: lm.getLastKnownLocation(provider)
}.getOrNull()

private val PLATE = Regex("[A-Z]{2}\\d{1,2}[A-Z]{0,3}\\d{4}")

/** Indian-format plate from a frame via on-device ML Kit OCR, or null. */
suspend fun readPlate(frame: Frame, rotation: Int): String? {
    val img = InputImage.fromBitmap(frame.toUprightBitmap(0), rotation)
    val text = suspendCancellableCoroutine { cont ->
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(img)
            .addOnSuccessListener { cont.resume(it.text) }
            .addOnFailureListener { cont.resume("") }
    }
    return text.lines().map { it.uppercase().filter(Char::isLetterOrDigit) }
        .firstNotNullOfOrNull { PLATE.find(it)?.value }
}
