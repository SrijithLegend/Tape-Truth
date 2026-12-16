package app.tapetruth.history

import android.content.Context
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

@HiltViewModel
class HistoryViewModel @Inject constructor(repo: InspectionRepository) : ViewModel() {
    val plate = MutableStateFlow("")
    val verdict = MutableStateFlow<String?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    val items = combine(plate, verdict, ::Pair).flatMapLatest { (p, v) -> repo.observe(p, v) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
}

private val TIME = DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm").withZone(ZoneId.systemDefault())
private fun time(ms: Long) = TIME.format(Instant.ofEpochMilli(ms))

fun verdictColor(v: String) = when (v) {
    "PASS" -> Color(0xFF2E7D32)
    "MARGINAL" -> Color(0xFFF9A825)
    "FAIL" -> Color(0xFFC62828)
    else -> Color(0xFF616161)
}

@Composable
fun HistoryScreen(vm: HistoryViewModel = hiltViewModel()) {
    val items by vm.items.collectAsStateWithLifecycle()
    val plate by vm.plate.collectAsStateWithLifecycle()
    val verdict by vm.verdict.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> uri?.let { writeCsv(ctx, it, items) } }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri -> uri?.let { writePdf(ctx, it, items) } }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(plate, { vm.plate.value = it }, Modifier.fillMaxWidth(), label = { Text("Plate") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (v in listOf("PASS", "MARGINAL", "FAIL", "RETAKE")) {
                FilterChip(verdict == v, { vm.verdict.value = if (verdict == v) null else v }, label = { Text(v.lowercase()) })
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ csv.launch("tape-truth.csv") }, enabled = items.isNotEmpty()) { Text("Export CSV") }
            OutlinedButton({ pdf.launch("tape-truth.pdf") }, enabled = items.isNotEmpty()) { Text("Export PDF") }
        }
        if (items.isEmpty()) Text("No inspections yet.", Modifier.padding(top = 24.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(items, key = { it.inspection.id }) { Row(it) }
        }
    }
}

@Composable
private fun Row(item: InspectionWithMeasurements) {
    val i = item.inspection
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(i.plate, fontWeight = FontWeight.Bold)
                Text(i.overallVerdict, color = verdictColor(i.overallVerdict), fontWeight = FontWeight.Bold)
            }
            Text("${time(i.capturedAtMs)} · ${i.syncStatus.name.lowercase()}" + (i.syncError?.let { " — $it" } ?: ""),
                style = MaterialTheme.typography.bodySmall)
            for (m in item.measurements.sortedBy { it.side }) {
                Text("${m.side} (${m.tapeColour}): ${m.verdict}" + (m.estRa?.let { " · R_A ≈ %.0f".format(it) } ?: "") +
                    (m.reason?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall)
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
