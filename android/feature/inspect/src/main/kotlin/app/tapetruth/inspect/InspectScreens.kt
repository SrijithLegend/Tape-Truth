package app.tapetruth.inspect

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.tapetruth.capture.CameraSession
import app.tapetruth.measure.Pt
import app.tapetruth.ui.Asphalt
import app.tapetruth.ui.BigButton
import app.tapetruth.ui.BigOutlinedButton
import app.tapetruth.ui.Fact
import app.tapetruth.ui.MarginalAmber
import app.tapetruth.ui.MarginalText
import app.tapetruth.ui.Muted
import app.tapetruth.ui.Panel
import app.tapetruth.ui.PassGreen
import app.tapetruth.ui.PlateChip
import app.tapetruth.ui.StatusRow
import app.tapetruth.ui.TapeRed
import app.tapetruth.ui.TapeStripe
import app.tapetruth.ui.TopBar
import app.tapetruth.ui.VerdictPill
import app.tapetruth.ui.verdictColor
import app.tapetruth.ui.verdictLabel
import kotlinx.coroutines.launch

/** Quality-gate codes from :core:measure in the words of spec §6.2. */
private fun reasonText(code: String?) = when (code) {
    null -> null
    "CARD_MISSING" -> "Card not found"
    "CARD_UNKNOWN" -> "Card not recognised"
    "CARD_EXPIRED" -> "Card expired"
    "TOO_FAR" -> "Too far from the card"
    "TOO_CLOSE" -> "Too close to the card"
    "TILT" -> "Not held straight"
    "BLUR" -> "Photo blurred"
    "SATURATED" -> "Too bright"
    "LOW_SIGNAL" -> "Too much sunlight"
    "NO_RETRO" -> "Reference patch not readable"
    "COVERAGE" -> "Not enough tape in view"
    "NO_RULE" -> "No threshold for this tape colour"
    else -> code.lowercase().replace('_', ' ').replaceFirstChar { it.uppercase() }
}

private fun side(s: String) = s.replaceFirstChar { it.uppercase() }

private val whiteField @Composable get() =
    OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White, focusedContainerColor = Color.White)

@Composable
fun InspectScreen(onDone: () -> Unit, vm: InspectViewModel = hiltViewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    when (val step = s.step) {
        Step.Setup -> SetupScreen(vm, s, onDone)
        is Step.Capturing -> CaptureScreen(vm, s, step.index, onDone)
        is Step.Review -> ReviewScreen(vm, s, step)
        Step.Result -> ResultScreen(vm, s)
        is Step.Saved -> SavedScreen(vm, s.plate, onDone)
    }
}

// ---- 1. setup ---------------------------------------------------------------------------

@Composable
private fun SetupScreen(vm: InspectViewModel, s: InspectState, onBack: () -> Unit) {
    val cfg = vm.config
    Column(Modifier.fillMaxSize()) {
        TopBar("New inspection", onBack)
        if (vm.profile == null) {
            Column(Modifier.padding(16.dp)) {
                Panel { StatusRow(false, "This phone isn't calibrated", "Its readings can't be trusted until an admin adds a device profile for this model.") }
            }
            return@Column
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (cfg.stale) Panel { StatusRow(false, "Rules are ${cfg.ageDays} days old", "Connect to refresh thresholds and the card list.") }

            Text("Vehicle", style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(s.plate, vm::setPlate, Modifier.fillMaxWidth(), placeholder = { Text("KA01AB1234") },
                label = { Text("Plate number") }, supportingText = { Text("Or read it with the camera on the next screen.") },
                textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), singleLine = true, colors = whiteField)

            Text("Sides to measure", style = MaterialTheme.typography.titleMedium)
            Panel {
                s.plans.forEachIndexed { i, plan ->
                    if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Column(Modifier.padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)) {
                        Row(Modifier.fillMaxWidth().clickable(role = Role.Checkbox) { vm.togglePlan(plan.side) },
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(plan.enabled, { vm.togglePlan(plan.side) })
                            Text(side(plan.side), fontWeight = FontWeight.Bold, color = if (plan.enabled) Asphalt else Muted)
                        }
                        if (plan.enabled) Row(Modifier.padding(start = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (c in cfg.thresholds.rules.keys) TapeColourChip(c, plan.colour == c) { vm.setColour(plan.side, c) }
                        }
                    }
                }
            }
            Text("Judged with ${cfg.thresholds.version}.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.padding(16.dp)) {
            val n = s.plans.count { it.enabled }
            BigButton(if (n == 0) "Choose at least one side" else "Measure $n ${if (n == 1) "side" else "sides"}", vm::start, enabled = n > 0)
        }
    }
}

@Composable
private fun TapeColourChip(colour: String, selected: Boolean, onClick: () -> Unit) {
    val swatch = when (colour) { "white" -> Color.White; "yellow" -> MarginalAmber; "red" -> TapeRed; else -> Color.LightGray }
    FilterChip(selected, onClick, label = { Text(colour.replaceFirstChar { it.uppercase() }) },
        leadingIcon = { Box(Modifier.size(14.dp).background(swatch, CircleShape).border(1.dp, Muted, CircleShape)) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFFDCE3E8)))
}

// ---- 2. capture -------------------------------------------------------------------------

@Composable
private fun CaptureScreen(vm: InspectViewModel, s: InspectState, index: Int, onBack: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted = it[Manifest.permission.CAMERA] == true }
    LaunchedEffect(Unit) { if (!granted) perms.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)) }
    val plan = vm.activePlan ?: return
    val total = s.plans.count { it.enabled }

    Column(Modifier.fillMaxSize().background(Color.Black)) {
        TopBar("${side(plan.side)} side, ${plan.colour} tape", onBack, subtitle = "Side ${index + 1} of $total")
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            if (granted) CameraPreview(vm, s) else Text("Allow camera access to measure.", Modifier.padding(24.dp), color = Color.White)
            // Card status, top left.
            Surface(Modifier.align(Alignment.TopStart).padding(12.dp), color = Color.Black.copy(alpha = 0.6f), shape = MaterialTheme.shapes.small) {
                Text(s.batchId?.let { "Card $it" } ?: "Looking for card…", Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    color = Color.White, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Bold)
            }
            // Live guidance, bottom: turns green once distance and angle are right.
            Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp),
                color = if (s.live.ready) PassGreen else Color.Black.copy(alpha = 0.7f), shape = MaterialTheme.shapes.medium) {
                Text(if (s.live.ready) "Hold still and press the button" else s.live.guidance, Modifier.padding(14.dp),
                    color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            }
        }
        s.message?.let {
            Text(it, Modifier.fillMaxWidth().background(Color(0xFF3A1311)).padding(horizontal = 16.dp, vertical = 10.dp),
                color = Color(0xFFFFB4AB), fontWeight = FontWeight.Bold)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                OutlinedButton(vm::readPlateFromCamera, enabled = granted, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.5f))) {
                    Text(s.plate.ifBlank { "Read plate" }, color = Color.White, maxLines = 1)
                }
            }
            Shutter(enabled = granted && !s.busy && s.live.ready, busy = s.busy, onClick = vm::capture)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                // After a failed attempt the inspector may give up on this side; it's recorded as Retake.
                if (s.lastAttempt != null && !s.busy) TextButton(vm::recordAsRetake) { Text("Skip side", color = Color.White) }
            }
        }
    }
}

/** Camera-style shutter: white ring, filled when a capture is possible. */
@Composable
private fun Shutter(enabled: Boolean, busy: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(76.dp).border(4.dp, if (enabled) Color.White else Color.White.copy(alpha = 0.35f), CircleShape).padding(8.dp)
        .background(if (enabled) Color.White else Color.White.copy(alpha = 0.15f), CircleShape)
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Measure", onClick = onClick),
        contentAlignment = Alignment.Center) {
        if (busy) CircularProgressIndicator(Modifier.size(32.dp), color = Asphalt, strokeWidth = 3.dp)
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
                drawPath(path, if (live.ready) Color(0xFF4ADE80) else MarginalAmber, style = Stroke(5f))
            }
        }
        error?.let { Text("Camera unavailable: $it", Modifier.align(Alignment.Center).padding(24.dp), color = Color.White, textAlign = TextAlign.Center) }
    }
}

// ---- 3. review --------------------------------------------------------------------------

@Composable
private fun ReviewScreen(vm: InspectViewModel, s: InspectState, step: Step.Review) {
    val a = step.attempt
    val rot = a.rotation
    val bmp = remember(a) { a.pair.on.toUprightBitmap(rot, a.m.tapeMask).asImageBitmap() }
    var box by remember { mutableStateOf(IntSize.Zero) }
    val plan = vm.activePlan
    Column(Modifier.fillMaxSize()) {
        TopBar("Check the tape", subtitle = plan?.let { "${side(it.side)} side, ${it.colour} tape" })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Box(Modifier.background(Color.Black)) {
                Image(bmp, "Flash photo with the detected tape tinted red", Modifier.fillMaxWidth().aspectRatio(bmp.width.toFloat() / bmp.height)
                    .onSizeChanged { box = it }
                    .pointerInput(a) {
                        detectTapGestures { o: Offset ->
                            val ux = o.x / box.width * bmp.width
                            val uy = o.y / box.height * bmp.height
                            val p = fromUpright(Pt(ux.toDouble(), uy.toDouble()), a.pair.on.width, a.pair.on.height, rot)
                            vm.tapTape(p.x.toInt(), p.y.toInt())
                        }
                    })
            }
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("The tape found is tinted red. If it picked the wrong area, tap the tape strip in the photo.", color = Muted)
                Panel {
                    Row(Modifier.padding(16.dp)) {
                        Fact("Est. Rₐ", a.m.estRa?.let { "%.0f".format(it) } ?: "–", Modifier.weight(1f))
                        Fact("Ratio", a.m.ratio?.let { "%.3f".format(it) } ?: "–", Modifier.weight(1f))
                        Fact("Tape area", "${a.m.tapePx} px", Modifier.weight(1f))
                        Fact("Distance", a.m.distanceMm?.let { "%.2f m".format(it / 1000) } ?: "–", Modifier.weight(1f))
                    }
                }
                s.message?.let { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
            }
        }
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BigOutlinedButton("Retake", vm::retake, Modifier.weight(1f))
            BigButton("Use this reading", vm::confirm, Modifier.weight(1f), enabled = a.m.ok)
        }
    }
}

// ---- 4. result --------------------------------------------------------------------------

@Composable
private fun ResultScreen(vm: InspectViewModel, s: InspectState) {
    val overall = vm.overallVerdict()
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            overall?.let { v ->
                Column(Modifier.fillMaxWidth().background(if (v.name == "MARGINAL") MarginalText else verdictColor(v.name))
                    .padding(horizontal = 20.dp, vertical = 28.dp)) {
                    Text("Overall result", color = Color.White.copy(alpha = 0.8f))
                    Text(verdictLabel(v.name), color = Color.White, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.ExtraBold)
                    Text(if (s.outcomes.size == 1) "From 1 side" else "Worst of ${s.outcomes.size} sides", color = Color.White.copy(alpha = 0.8f))
                }
            }
            TapeStripe()
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Panel {
                    s.outcomes.forEachIndexed { i, o ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("${side(o.plan.side)} side", fontWeight = FontWeight.Bold)
                                Text(reasonText(o.result.reason) ?: "${o.plan.colour.replaceFirstChar { it.uppercase() }} tape",
                                    color = Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            o.attempt.m.estRa?.takeIf { o.result.reason == null }?.let {
                                Column(Modifier.padding(end = 16.dp), horizontalAlignment = Alignment.End) {
                                    Text("%.0f".format(it), style = MaterialTheme.typography.titleLarge)
                                    Text("cd/lx/m²", color = Muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            VerdictPill(o.result.verdict.name)
                        }
                    }
                }
                Text("Vehicle", Modifier.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(s.plate, vm::setPlate, Modifier.fillMaxWidth(), label = { Text("Plate number") },
                    textStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.ExtraBold),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters), singleLine = true, colors = whiteField)
                s.message?.let { Text(it, color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold) }
            }
        }
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            BigButton(if (s.busy) "Signing…" else "Sign and save", vm::save, enabled = !s.busy)
            TextButton(vm::restart, Modifier.align(Alignment.CenterHorizontally)) { Text("Discard this inspection", color = Muted) }
        }
    }
}

// ---- 5. saved ---------------------------------------------------------------------------

@Composable
private fun SavedScreen(vm: InspectViewModel, plate: String, onDone: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(72.dp).background(PassGreen, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Check, null, Modifier.size(40.dp), tint = Color.White)
        }
        Spacer(Modifier.height(20.dp))
        Text("Saved", style = MaterialTheme.typography.headlineMedium)
        if (plate.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            PlateChip(plate, large = true)
        }
        Spacer(Modifier.height(12.dp))
        Text("Signed and stored on this phone. It uploads automatically when there's a connection.", color = Muted, textAlign = TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        BigButton("Inspect another vehicle", vm::restart)
        Spacer(Modifier.height(12.dp))
        BigOutlinedButton("Back to home", onDone)
    }
}
