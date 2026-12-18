package app.tapetruth.history

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextAlign
import app.tapetruth.data.SyncStatus
import app.tapetruth.ui.Muted
import app.tapetruth.ui.Panel
import app.tapetruth.ui.PlateChip
import app.tapetruth.ui.TopBar
import app.tapetruth.ui.VerdictPill
import app.tapetruth.ui.verdictColor
import app.tapetruth.ui.verdictLabel
import app.tapetruth.ui.verdictTextColor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import app.tapetruth.data.InspectionRepository
import app.tapetruth.data.InspectionWithMeasurements
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@HiltViewModel
class HistoryViewModel @Inject constructor(private val repo: InspectionRepository) : ViewModel() {
    val plate = MutableStateFlow("")
    val verdict = MutableStateFlow<String?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val items = combine(plate, verdict, ::Pair).flatMapLatest { (p, v) -> repo.observe(p, v) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun retryFailed() { viewModelScope.launch { repo.retryFailed() } }
}

private val TIME = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm").withZone(ZoneId.systemDefault())
private fun time(ms: Long) = TIME.format(Instant.ofEpochMilli(ms))

@Composable
fun HistoryScreen(onBack: () -> Unit, vm: HistoryViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val plate by vm.plate.collectAsStateWithLifecycle()
    val verdict by vm.verdict.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let { writeCsv(ctx, it, items) } }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri -> uri?.let { writePdf(ctx, it, items) } }
    var menu by remember { mutableStateOf(false) }
    val filtered = plate.isNotBlank() || verdict != null

    Column(Modifier.fillMaxSize()) {
        TopBar("Past inspections", onBack, subtitle = if (items.size == 1) "1 inspection" else "${items.size} inspections") {
            Box {
                IconButton({ menu = true }, enabled = items.isNotEmpty()) { Icon(Icons.Default.MoreVert, "Export", tint = Color.White) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text("Export as CSV") }, { menu = false; csv.launch("tape-truth.csv") })
                    DropdownMenuItem({ Text("Export as PDF") }, { menu = false; pdf.launch("tape-truth.pdf") })
                }
            }
        }
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(plate, { vm.plate.value = it.uppercase() }, Modifier.fillMaxWidth(), placeholder = { Text("Search by plate") },
                leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = Color.White, focusedContainerColor = Color.White))
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (v in listOf("PASS", "MARGINAL", "FAIL", "RETAKE")) {
                    FilterChip(verdict == v, { vm.verdict.value = if (verdict == v) null else v }, label = { Text(verdictLabel(v)) },
                        leadingIcon = { Box(Modifier.size(8.dp).background(verdictColor(v), CircleShape)) })
                }
            }
        }
        if (items.isEmpty()) {
            Text(if (filtered) "No inspections match." else "No inspections yet. Saved inspections appear here.",
                Modifier.fillMaxWidth().padding(32.dp), color = Muted, textAlign = TextAlign.Center)
        }
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(items, key = { it.inspection.id }) { Item(it, vm::retryFailed) }
        }
    }
}

@Composable
private fun Item(item: InspectionWithMeasurements, onRetry: () -> Unit) {
    val i = item.inspection
    Panel {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                PlateChip(i.plate)
                Spacer(Modifier.weight(1f))
                VerdictPill(i.overallVerdict)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (m in item.measurements.sortedBy { it.side }) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(m.side.replaceFirstChar { it.uppercase() } + " ", color = Muted, style = MaterialTheme.typography.bodySmall)
                        Text(m.estRa?.let { "%.0f".format(it) } ?: "–", color = verdictTextColor(m.verdict), fontWeight = FontWeight.Bold)
                    }
                }
            }
            val sync = when (i.syncStatus) {
                SyncStatus.COMPLETE -> "Uploaded"
                SyncStatus.PENDING -> "Waiting to upload"
                SyncStatus.FAILED -> "Upload failed" + (i.syncError?.let { ": $it" } ?: "")
            }
            Text("${time(i.capturedAtMs)}  ·  $sync", style = MaterialTheme.typography.bodySmall,
                color = if (i.syncStatus == SyncStatus.FAILED) MaterialTheme.colorScheme.error else Muted, maxLines = 3)
            if (i.syncStatus == SyncStatus.FAILED) {
                TextButton(onRetry, contentPadding = PaddingValues(0.dp)) { Text("Try uploading again") }
            }
        }
    }
}

private fun rows(items: List<InspectionWithMeasurements>) = items.flatMap { iw ->
    iw.measurements.map { m ->
        listOf(iw.inspection.id, iw.inspection.plate, Instant.ofEpochMilli(iw.inspection.capturedAtMs).toString(),
            iw.inspection.lat?.toString() ?: "", iw.inspection.lng?.toString() ?: "", m.side, m.tapeColour,
            m.ratio?.toString() ?: "", m.estRa?.toString() ?: "", m.verdict, iw.inspection.overallVerdict,
            iw.inspection.thresholdVersion, iw.inspection.recordHash)
    }
}

private fun writeCsv(ctx: Context, uri: Uri, items: List<InspectionWithMeasurements>) {
    val header = "inspection_id,plate,captured_at,lat,lng,side,tape_colour,ratio,est_ra,side_verdict,overall_verdict,threshold_version,record_hash"
    val body = rows(items).joinToString("\n") { r -> r.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" } }
    ctx.contentResolver.openOutputStream(uri)?.use { it.write("$header\n$body\n".toByteArray()) }
}

/** One line per inspection, A4 pages, native PdfDocument — no PDF library. */
private fun writePdf(ctx: Context, uri: Uri, items: List<InspectionWithMeasurements>) {
    val doc = PdfDocument()
    val paint = Paint().apply { textSize = 10f }
    val bold = Paint().apply { textSize = 14f; isFakeBoldText = true }
    val lines = items.flatMap { iw ->
        val i = iw.inspection
        listOf("${i.plate}   ${time(i.capturedAtMs)}   ${i.overallVerdict}   (${i.thresholdVersion})") +
            iw.measurements.map { m -> "    ${m.side} ${m.tapeColour}: ${m.verdict}" + (m.estRa?.let { " R_A≈%.0f".format(it) } ?: "") } +
            listOf("    hash ${i.recordHash.take(16)}…", "")
    }
    lines.chunked(60).forEachIndexed { n, chunk ->
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, n + 1).create())
        page.canvas.drawText("Tape-Truth inspections — page ${n + 1}", 40f, 40f, bold)
        chunk.forEachIndexed { k, line -> page.canvas.drawText(line, 40f, 70f + k * 12.5f, paint) }
        doc.finishPage(page)
    }
    ctx.contentResolver.openOutputStream(uri)?.use { doc.writeTo(it) }
    doc.close()
}
