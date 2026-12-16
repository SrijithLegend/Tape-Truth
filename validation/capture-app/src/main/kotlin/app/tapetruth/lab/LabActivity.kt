package app.tapetruth.lab

import android.Manifest
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Bundle
import android.view.TextureView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.tapetruth.capture.CameraSession
import app.tapetruth.capture.CapturedPair
import app.tapetruth.measure.Frame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Phase 0 lab capture tool (spec §12): no verdicts, no polish. Each tap writes one sample folder
 * in the format validation/analysis/analyze.py reads:
 *   <files>/samples/<sample_id>/{off.pgm, on.pgm, meta.json}
 * Pull with:  adb pull /sdcard/Android/data/app.tapetruth.lab/files/samples
 * then add readings.csv (sample_id, meter_ra, colour, batch_id) beside the folders.
 *
 * Same CameraSession as the real app, so the lab measures exactly what the app will capture.
 */
class LabActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Surface(Modifier.fillMaxSize().safeDrawingPadding()) { Lab() } } }
    }
}

private fun Frame.toPgm() = "P5\n$width $height\n255\n".toByteArray() + ByteArray(codes.size) { codes[it].toByte() }

private fun save(dir: File, sampleId: String, p: CapturedPair, focalPx: Double, sensorOrientation: Int) {
    val d = File(dir, sampleId).apply { mkdirs() }
    File(d, "off.pgm").writeBytes(p.off.toPgm())
    File(d, "on.pgm").writeBytes(p.on.toPgm())
    File(d, "meta.json").writeText(
        """{"model":"${Build.MODEL}","manufacturer":"${Build.MANUFACTURER}","focal_px":$focalPx,""" +
            """"captured_at":"${LocalDateTime.now()}","raw":false,"exposure_ns":${p.settings.exposureNs},""" +
            """"iso":${p.settings.iso},"focus_distance":${p.settings.focusDistance},"white_balance":"${p.settings.whiteBalance}",""" +
            """"torch_gap_ms":${p.gapMs},"sensor_orientation":$sensorOrientation,"width":${p.on.width},"height":${p.on.height}}""",
    )
}

@Composable
private fun Lab() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var granted by remember { mutableStateOf(false) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { perm.launch(Manifest.permission.CAMERA) }
    var session by remember { mutableStateOf<CameraSession?>(null) }
    var prefix by remember { mutableStateOf("tape01") }
    var count by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val dir = File(ctx.getExternalFilesDir(null), "samples")
    DisposableEffect(Unit) { onDispose { session?.close() } }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Tape-Truth Lab · ${Build.MODEL}", style = MaterialTheme.typography.titleLarge)
        if (granted) AndroidView({ c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        scope.launch { runCatching { CameraSession.open(c, st) }.onSuccess { session = it }.onFailure { status = "Camera: ${it.message}" } }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { session?.close(); session = null; return true }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        }, Modifier.fillMaxWidth().aspectRatio(3f / 4f))
        OutlinedTextField(prefix, { prefix = it.filter { ch -> ch.isLetterOrDigit() || ch == '-' || ch == '_' } }, Modifier.fillMaxWidth(),
            label = { Text("Tape sample ID") }, singleLine = true)
        Button({
            val s = session ?: return@Button
            busy = true
            scope.launch {
                status = runCatching {
                    val p = s.capturePair()
                    val id = "${prefix}_${Build.MODEL.filter(Char::isLetterOrDigit)}_${LocalDateTime.now().format(DateTimeFormatter.ofPattern("HHmmss"))}"
                    withContext(Dispatchers.IO) { save(dir, id, p, s.focalPx, s.sensorOrientation) }
                    count++
                    "Saved $id (torch gap ${p.gapMs} ms)"
                }.getOrElse { "Failed: ${it.message}" }
                busy = false
            }
        }, enabled = session != null && !busy) { Text(if (busy) "Capturing…" else "Capture pair") }
        Text("$count saved this session → ${dir.path}")
        Text(status)
    }
}
