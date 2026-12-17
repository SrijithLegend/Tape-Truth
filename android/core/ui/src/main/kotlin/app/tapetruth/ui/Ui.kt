package app.tapetruth.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Asphalt and conspicuity-tape red/white: the colours of the thing being inspected.
val Asphalt = Color(0xFF1E2A33)
val AsphaltLight = Color(0xFF2B3A45)
val TapeRed = Color(0xFFC8241C)
val Ground = Color(0xFFECEFF1)
val Line = Color(0xFFD5DBE0)
val Muted = Color(0xFF5D6B75)
val PassGreen = Color(0xFF1F7A4D)
val MarginalAmber = Color(0xFFF2B705)
val MarginalText = Color(0xFF8A6100)
val FailRed = Color(0xFFC8241C)
val RetakeGrey = Color(0xFF64707A)
val PlateBlue = Color(0xFF1D4FA3)

private val Scheme = lightColorScheme(
    primary = Asphalt, onPrimary = Color.White, primaryContainer = Color(0xFFDCE3E8), onPrimaryContainer = Asphalt,
    secondary = TapeRed, onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE3E8), onSecondaryContainer = Asphalt,
    background = Ground, onBackground = Asphalt, surface = Color.White, onSurface = Asphalt,
    surfaceVariant = Color(0xFFF3F5F6), onSurfaceVariant = Muted, outline = Color(0xFFB9C3CA), outlineVariant = Line,
    error = FailRed, onError = Color.White,
)

private val Type = Typography().let { t ->
    t.copy(
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.3).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.Bold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.Bold, fontSize = 15.sp),
    )
}

@Composable
fun TapeTruthTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = Scheme,
    typography = Type,
    shapes = Shapes(extraSmall = RoundedCornerShape(4.dp), small = RoundedCornerShape(6.dp), medium = RoundedCornerShape(8.dp)),
    content = content,
)

// ---- verdicts ---------------------------------------------------------------------------

/** Fill colour for a verdict name (PASS / MARGINAL / FAIL / RETAKE). */
fun verdictColor(v: String) = when (v) {
    "PASS" -> PassGreen
    "MARGINAL" -> MarginalAmber
    "FAIL" -> FailRed
    else -> RetakeGrey
}

/** Text colour: amber is too light to read on white. */
fun verdictTextColor(v: String) = if (v == "MARGINAL") MarginalText else verdictColor(v)

fun verdictLabel(v: String) = v.lowercase().replaceFirstChar { it.uppercase() }

@Composable
fun VerdictPill(verdict: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).background(verdictColor(verdict), CircleShape))
        Text(verdictLabel(verdict), color = verdictTextColor(verdict), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
    }
}

// ---- brand pieces -------------------------------------------------------------------------

/** Diagonal red/white band, like the reflective tape on a truck's rear. */
@Composable
fun TapeStripe(modifier: Modifier = Modifier, height: Dp = 6.dp, segment: Dp = 12.dp) {
    Canvas(modifier.fillMaxWidth().height(height).clipToBounds()) {
        drawRect(Color.White)
        val w = segment.toPx()
        val h = size.height
        var x = -h
        while (x < size.width + h) {
            val p = Path().apply {
                moveTo(x, h); lineTo(x + w, h); lineTo(x + w + h, 0f); lineTo(x + h, 0f); close()
            }
            drawPath(p, TapeRed)
            x += w * 2
        }
    }
}

/** Plate number drawn like an Indian HSRP plate: blue IND strip, black-bordered white plate. */
@Composable
fun PlateChip(plate: String, modifier: Modifier = Modifier, large: Boolean = false) {
    val shape = RoundedCornerShape(if (large) 6.dp else 4.dp)
    Row(
        modifier.height(IntrinsicSize.Min).border(if (large) 2.dp else 1.5.dp, Asphalt, shape).background(Color.White, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.fillMaxHeight().background(PlateBlue, RoundedCornerShape(topStart = 4.dp, bottomStart = 4.dp))
            .padding(horizontal = if (large) 6.dp else 4.dp), contentAlignment = Alignment.Center) {
            Text("IND", color = Color.White, fontSize = if (large) 10.sp else 8.sp, fontWeight = FontWeight.Bold)
        }
        Text(
            plate.ifBlank { "No plate" },
            Modifier.padding(horizontal = if (large) 12.dp else 8.dp, vertical = if (large) 6.dp else 2.dp),
            style = TextStyle(fontSize = if (large) 24.sp else 15.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.sp),
            color = if (plate.isBlank()) Muted else Color(0xFF111111),
        )
    }
}

/** Asphalt app bar with the tape stripe along its bottom edge. */
@Composable
fun TopBar(title: String, onBack: (() -> Unit)? = null, subtitle: String? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Column(Modifier.background(Asphalt)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White) }
            } else Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text(title, color = Color.White, style = MaterialTheme.typography.titleLarge)
                subtitle?.let { Text(it, color = Color(0xFFA9B6BF), style = MaterialTheme.typography.bodySmall) }
            }
            actions()
        }
        TapeStripe()
    }
}

/** White panel on the grey ground: the one container style used everywhere. */
@Composable
fun Panel(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = Color.White,
        border = BorderStroke(1.dp, Line)) {
        Column(content = content)
    }
}

/** Status line with a coloured marker: ok = green tick, false = red !, null = grey waiting dot. */
@Composable
fun StatusRow(ok: Boolean?, title: String, detail: String? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val bg = when (ok) { true -> PassGreen; false -> FailRed; null -> RetakeGrey }
        Box(Modifier.size(22.dp).background(bg, CircleShape), contentAlignment = Alignment.Center) {
            Text(when (ok) { true -> "✓"; false -> "!"; null -> "…" }, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
        }
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.Bold)
            detail?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Asphalt) {
    Button(onClick, modifier.fillMaxWidth().height(54.dp), enabled = enabled, shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.buttonColors(containerColor = color)) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun BigOutlinedButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    OutlinedButton(onClick, modifier.fillMaxWidth().height(54.dp), enabled = enabled, shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.5.dp, if (enabled) Asphalt else Line)) {
        Text(text, style = MaterialTheme.typography.labelLarge)
    }
}

/** Small label above a value, for measurement read-outs. */
@Composable
fun Fact(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Asphalt) {
    Column(modifier) {
        Text(label, color = Muted, style = MaterialTheme.typography.bodySmall)
        Text(value, color = valueColor, style = MaterialTheme.typography.titleMedium)
    }
}
