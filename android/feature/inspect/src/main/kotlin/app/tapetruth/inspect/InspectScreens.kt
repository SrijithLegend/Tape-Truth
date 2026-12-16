package app.tapetruth.inspect

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tapetruth.capture.CameraSession
import app.tapetruth.measure.Pt
import app.tapetruth.verdict.Verdict
import kotlinx.coroutines.launch

private fun verdictColor(v: Verdict) = when (v) {
    Verdict.PASS -> Color(0xFF2E7D32)
    Verdict.MARGINAL -> Color(0xFFF9A825)
    Verdict.FAIL -> Color(0xFFC62828)
    Verdict.RETAKE -> Color(0xFF616161)
}

@Composable
fun InspectScreen(onDone: () -> Unit, vm: InspectViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    when (val step = s.step) {
        Step.Setup -> SetupScreen(vm, s)
        is Step.Capturing -> CaptureScreen(vm, s)
        is Step.Review -> ReviewScreen(vm, s, step)
        Step.Result -> ResultScreen(vm, s)
        is Step.Saved -> Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("Saved", style = MaterialTheme.typography.headlineMedium)
            Text("Signed and stored on this phone. It will upload when there is a connection.")
            Button(vm::restart) { Text("New inspection") }
            OutlinedButton(onDone) { Text("Done") }
        }
    }
}

@Composable
private fun SetupScreen(vm: InspectViewModel, s: InspectState) {
    val cfg = vm.config
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("New inspection", style = MaterialTheme.typography.headlineSmall)
        if (vm.profile == null) {
            Text("Device not calibrated", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
            Text("This phone model has no device profile yet, so its readings can't be trusted. Ask an admin to profile it.")
            return@Column
        }
        if (cfg.stale) Text("Config is ${cfg.ageDays} days old — connect to refresh thresholds and card list.", color = MaterialTheme.colorScheme.error)
        OutlinedTextField(s.plate, vm::setPlate, Modifier.fillMaxWidth(), label = { Text("Plate number (or read it on the next screen)") }, singleLine = true)
        Text("Sides and tape colour", style = MaterialTheme.typography.titleMedium)
        for (plan in s.plans) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Checkbox(plan.enabled, { vm.togglePlan(plan.side) })
                Text(plan.side, Modifier.padding(end = 8.dp))
                for (c in cfg.thresholds.rules.keys) FilterChip(plan.colour == c, { vm.setColour(plan.side, c) }, label = { Text(c) })
            }
        }
        Button(vm::start, Modifier.fillMaxWidth(), enabled = s.plans.any { it.enabled }) { Text("Start") }
        Text("Thresholds ${cfg.thresholds.version} · config ${cfg.version}", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CaptureScreen(vm: InspectViewModel, s: InspectState) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = it[Manifest.permission.CAMERA] == true }
    LaunchedEffect(Unit) { if (!granted) perms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)) }
    val plan = vm.activePlan ?: return

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${plan.side.uppercase()} · ${plan.colour} tape", style = MaterialTheme.typography.titleLarge)
        Text("Card: ${s.batchId ?: "looking for QR…"}", style = MaterialTheme.typography.bodySmall)
        if (granted) CameraPreview(vm, s) else Text("Camera permission is needed to measure.")
        Text(s.live.guidance, color = if (s.live.ready) Color(0xFF2E7D32) else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
        s.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(vm::capture, enabled = granted && !s.busy && s.live.ready) { Text(if (s.busy) "Measuring…" else "Capture") }
            OutlinedButton(vm::readPlateFromCamera, enabled = granted) { Text(if (s.plate.isBlank()) "Read plate" else s.plate) }
        }
        if (s.lastAttempt != null && !s.busy) TextButton(vm::recordAsRetake) { Text("Can't get a clean reading — record this side as RETAKE") }
        if (s.busy) CircularProgressIndicator()
    }
}

/** TextureView preview + marker overlay. Opens the camera when the surface exists, closes it on dispose. */
@Composable
private fun CameraPreview(vm: InspectViewModel, s: InspectState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var session by remember { mutableStateOf<CameraSession?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    DisposableEffect(Unit) { onDispose { vm.unbind(); session?.close() } }

    Box(Modifier.fillMaxWidth().aspectRatio(3f / 4f).onSizeChanged { size = it }) {
        AndroidView({ c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        scope.launch {
                            runCatching { CameraSession.open(ctx, st) }
                                .onSuccess { session = it; vm.bind(it) }
                                .onFailure { error = it.message }
                        }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { vm.unbind(); session?.close(); session = null; return true }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        }, Modifier.fillMaxSize())
        val rot = session?.sensorOrientation ?: 90
        val live = s.live
        Canvas(Modifier.fillMaxSize()) {
            if (live.frameW == 0) return@Canvas
            val (uw, uh) = if (rot % 180 == 0) live.frameW to live.frameH else live.frameH to live.frameW
            val sx = size.width / uw.toFloat()
            val sy = size.height / uh.toFloat()
            for (q in live.markers) {
                val path = Path()
                q.forEachIndexed { i, p ->
                    val u = toUpright(p, live.frameW, live.frameH, rot)
                    if (i == 0) path.moveTo(u.x.toFloat() * sx, u.y.toFloat() * sy) else path.lineTo(u.x.toFloat() * sx, u.y.toFloat() * sy)
                }
                path.close()
                drawPath(path, if (live.ready) Color.Green else Color.Yellow, style = Stroke(4f))
            }
        }
        error?.let { Text(it, Modifier.align(Alignment.Center).padding(16.dp), color = Color.Red) }
    }
}

@Composable
private fun ReviewScreen(vm: InspectViewModel, s: InspectState, step: Step.Review) {
    val a = step.attempt
    val rot = a.rotation
    val bmp = remember(a) { a.pair.on.toUprightBitmap(rot, a.m.tapeMask).asImageBitmap() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Check the tape (tinted red)", style = MaterialTheme.typography.titleLarge)
        Text("Tap a strip to select it if the wrong area is marked.", style = MaterialTheme.typography.bodySmall)
        Image(bmp, "Torch-on frame with detected tape", Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)
            .onSizeChanged { box = it }
            .pointerInput(a) {
                detectTapGestures { o: Offset ->
                    val ux = o.x / box.width * bmp.width
                    val uy = o.y / box.height * bmp.height
                    val p = fromUpright(Pt(ux.toDouble(), uy.toDouble()), a.pair.on.width, a.pair.on.height, rot)
                    vm.tapTape(p.x.toInt(), p.y.toInt())
                }
            })
        a.m.ratio?.let { Text("Ratio %.3f · R_A ≈ %s · %d px · %.2f m".format(it, a.m.estRa?.let { r -> "%.0f".format(r) } ?: "?", a.m.tapePx, (a.m.distanceMm ?: 0.0) / 1000)) }
        s.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(vm::confirm, enabled = a.m.ok) { Text("Confirm") }
            OutlinedButton(vm::retake) { Text("Retake") }
        }
    }
}

@Composable
private fun ResultScreen(vm: InspectViewModel, s: InspectState) {
    val overall = vm.overallVerdict()
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Result", style = MaterialTheme.typography.headlineSmall)
        overall?.let { Text(it.name, style = MaterialTheme.typography.displayMedium, color = verdictColor(it), fontWeight = FontWeight.Bold) }
        for (o in s.outcomes) Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Text("${o.plan.side} · ${o.plan.colour}", fontWeight = FontWeight.Bold)
                Text(o.result.verdict.name + (o.result.reason?.let { " ($it)" } ?: ""), color = verdictColor(o.result.verdict))
                o.attempt.m.estRa?.let { Text("Estimated R_A ≈ %.0f cd/lx/m²".format(it)) }
            }
        }
        OutlinedTextField(s.plate, vm::setPlate, Modifier.fillMaxWidth(), label = { Text("Plate number") }, singleLine = true)
        s.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(vm::save, Modifier.fillMaxWidth(), enabled = !s.busy) { Text(if (s.busy) "Signing…" else "Sign & save") }
        TextButton(vm::restart) { Text("Discard") }
    }
}
