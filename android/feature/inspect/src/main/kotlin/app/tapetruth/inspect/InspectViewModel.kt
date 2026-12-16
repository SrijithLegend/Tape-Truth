package app.tapetruth.inspect

import android.app.Application
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.tapetruth.capture.CameraSession
import app.tapetruth.capture.CapturedPair
import app.tapetruth.capture.MarkerDetector
import app.tapetruth.config.ConfigRepository
import app.tapetruth.data.InspectionDraft
import app.tapetruth.data.InspectionRepository
import app.tapetruth.data.SideDraft
import app.tapetruth.evidence.CaptureSettings
import app.tapetruth.measure.Capture
import app.tapetruth.measure.Gate
import app.tapetruth.measure.Measurement
import app.tapetruth.measure.Pt
import app.tapetruth.measure.measure
import app.tapetruth.measure.pose
import app.tapetruth.measure.targetDistanceMm
import app.tapetruth.verdict.SideResult
import app.tapetruth.verdict.Verdict
import app.tapetruth.verdict.evaluate
import app.tapetruth.verdict.overall
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.OffsetDateTime
import javax.inject.Inject

data class SidePlan(val side: String, val colour: String = "white", val enabled: Boolean = true)

/** One attempt: the frames, what the detector saw, and what the measurement made of it. */
class Attempt(val pair: CapturedPair, val capture: Capture, val m: Measurement, val batchId: String?, val rotation: Int)

class SideOutcome(val plan: SidePlan, val attempt: Attempt, val result: SideResult)

sealed interface Step {
    data object Setup : Step
    data class Capturing(val index: Int) : Step
    data class Review(val index: Int, val attempt: Attempt) : Step
    data object Result : Step
    data class Saved(val id: String) : Step
}

data class Live(
    val guidance: String = "Starting camera…",
    val ready: Boolean = false,
    val markers: List<List<Pt>> = emptyList(),   // sensor-frame coordinates
    val frameW: Int = 0,
    val frameH: Int = 0,
)

data class InspectState(
    val step: Step = Step.Setup,
    val plate: String = "",
    val plans: List<SidePlan> = listOf(SidePlan("rear", "red"), SidePlan("left", "yellow"), SidePlan("right", "yellow")),
    val batchId: String? = null,
    val live: Live = Live(),
    val outcomes: List<SideOutcome> = emptyList(),
    val lastAttempt: Attempt? = null,
    val busy: Boolean = false,
    val message: String? = null,
)

@HiltViewModel
class InspectViewModel @Inject constructor(
    private val app: Application,
    private val configRepo: ConfigRepository,
    private val repo: InspectionRepository,
) : AndroidViewModel(app) {
    val state = MutableStateFlow(InspectState())
    val config get() = configRepo.config.value
    val profile get() = config.profileForThisDevice()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val detectorThread = Dispatchers.Default.limitedParallelism(1)
    private val detector by lazy { MarkerDetector() }
    private var camera: CameraSession? = null
    private var analysis: Job? = null

    private val enabledPlans get() = state.value.plans.filter { it.enabled }

    // ---- setup ----
    fun setPlate(p: String) = state.update { it.copy(plate = p.uppercase()) }
    fun togglePlan(side: String) = state.update { s -> s.copy(plans = s.plans.map { if (it.side == side) it.copy(enabled = !it.enabled) else it }) }
    fun setColour(side: String, c: String) = state.update { s -> s.copy(plans = s.plans.map { if (it.side == side) it.copy(colour = c) else it }) }
    fun start() = state.update { it.copy(step = Step.Capturing(0), outcomes = emptyList(), message = null) }
    fun restart() = state.update { InspectState(plans = it.plans) }

    // ---- camera + live guidance (spec §6.1 step 1) ----
    fun bind(session: CameraSession) {
        camera = session
        analysis?.cancel()
        analysis = viewModelScope.launch(detectorThread) {
            session.frames.conflate().collect { tf ->
                if (state.value.busy) return@collect
                val markers = detector.markers(tf.frame)
                if (state.value.batchId == null) detector.batchId(tf.frame)?.let { id -> state.update { it.copy(batchId = id) } }
                state.update { it.copy(live = guide(markers, tf.frame.width, tf.frame.height, session.focalPx)) }
            }
        }
    }

    fun unbind() {
        analysis?.cancel(); analysis = null; camera = null
    }

    private fun guide(markers: Map<Int, List<Pt>>, w: Int, h: Int, focalPx: Double): Live {
        val p = profile ?: return Live("Device not calibrated", false, emptyList(), w, h)
        val cfg = config.measure
        val quads = markers.values.toList()
        val pose = pose(markers, focalPx) ?: return Live("Point at the card — keep all 4 corner markers in view", false, quads, w, h)
        val target = targetDistanceMm(p, cfg)
        val text = when {
            pose.distanceMm > target * (1 + cfg.distanceTolerance) -> "Move closer (%.1f m → %.1f m)".format(pose.distanceMm / 1000, target / 1000)
            pose.distanceMm < target * (1 - cfg.distanceTolerance) -> "Step back (%.1f m → %.1f m)".format(pose.distanceMm / 1000, target / 1000)
            pose.tiltDeg > cfg.maxTiltDeg -> "Hold straighter"
            state.value.batchId == null -> "Hold steady — reading card QR"
            config.cards[state.value.batchId] == null -> "Card not recognised (${state.value.batchId})"
            else -> null
        }
        return Live(text ?: "Ready — hold still and capture", text == null, quads, w, h)
    }

    // ---- capture, review, verdict ----
    fun capture() {
        val session = camera ?: return
        val step = state.value.step as? Step.Capturing ?: return
        val p = profile ?: return
        state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            val result = runCatching {
                val pair = session.capturePair()
                val (mOn, mOff) = withContext(detectorThread) { detector.markers(pair.on) to detector.markers(pair.off) }
                val batchId = state.value.batchId
                val cap = Capture(pair.off, pair.on, mOn, mOff, session.focalPx, LocalDate.now(), batchId?.let { config.cards[it] })
                val m = withContext(Dispatchers.Default) { measure(cap, p, config.measure) }
                Attempt(pair, cap, m, batchId, session.sensorOrientation)
            }
            state.update { s ->
                val a = result.getOrNull()
                when {
                    a == null -> s.copy(busy = false, message = "Capture failed: ${result.exceptionOrNull()?.message}")
                    // Auto-segmentation may miss a strip (e.g. diagonal): let the inspector tap it.
                    a.m.ok || a.m.failures == listOf(Gate.COVERAGE) -> s.copy(busy = false, step = Step.Review(step.index, a), lastAttempt = a)
                    else -> s.copy(busy = false, lastAttempt = a, message = "Retake: ${a.m.message}")
                }
            }
        }
    }

    /** Tap-to-confirm (spec §6.1 step 7): re-segment keeping only the strip under the tap. */
    fun tapTape(x: Int, y: Int) {
        val review = state.value.step as? Step.Review ?: return
        val p = profile ?: return
        val a = review.attempt
        if (x !in 0 until a.pair.on.width || y !in 0 until a.pair.on.height) return
        viewModelScope.launch {
            val c = a.capture
            val cap = Capture(c.off, c.on, c.markersOn, c.markersOff, c.focalPx, c.capturedOn, c.batch, x to y)
            val m = withContext(Dispatchers.Default) { measure(cap, p, config.measure) }
            val next = Attempt(a.pair, cap, m, a.batchId, a.rotation)
            state.update { it.copy(step = Step.Review(review.index, next), lastAttempt = next, message = m.message) }
        }
    }

    fun confirm() {
        val review = state.value.step as? Step.Review ?: return
        if (!review.attempt.m.ok) return
        record(review.index, review.attempt)
    }

    fun retake() = state.update { s ->
        val idx = (s.step as? Step.Review)?.index ?: (s.step as? Step.Capturing)?.index ?: 0
        s.copy(step = Step.Capturing(idx), message = null)
    }

    /** Records the last failed attempt as RETAKE for this side (never a fake pass/fail). */
    fun recordAsRetake() {
        val a = state.value.lastAttempt ?: return
        val idx = (state.value.step as? Step.Capturing)?.index ?: (state.value.step as? Step.Review)?.index ?: return
        record(idx, a)
    }

    private fun record(index: Int, a: Attempt) {
        val plan = enabledPlans[index]
        val r = evaluate(a.m.failures.map { it.name }, a.m.estRa, plan.colour, config.thresholds)
        state.update { s ->
            val outcomes = s.outcomes + SideOutcome(plan, a, r)
            val next = if (index + 1 < enabledPlans.size) Step.Capturing(index + 1) else Step.Result
            s.copy(outcomes = outcomes, step = next, lastAttempt = null, message = null)
        }
    }

    fun overallVerdict(): Verdict? = state.value.outcomes.takeIf { it.isNotEmpty() }?.let { o -> overall(o.map { it.result.verdict }) }

    fun readPlateFromCamera() {
        val session = camera ?: return
        viewModelScope.launch {
            val f = session.latest?.frame ?: return@launch
            readPlate(f, session.sensorOrientation)?.let { setPlate(it) }
                ?: state.update { it.copy(message = "No plate found — type it in") }
        }
    }

    // ---- BuildEvidence + save ----
    fun save() {
        val s = state.value
        val p = profile ?: return
        if (s.plate.isBlank()) { state.update { it.copy(message = "Enter the plate number") }; return }
        state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val loc = currentLocation(app)
            val cfg = config
            val draft = InspectionDraft(
                plate = s.plate, lat = loc?.latitude, lng = loc?.longitude, capturedAt = OffsetDateTime.now(),
                deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}", profileVersion = p.version,
                thresholdVersion = cfg.thresholds.version, configVersion = cfg.version,
                sides = s.outcomes.map { o ->
                    val a = o.attempt
                    SideDraft(
                        o.plan.side, o.plan.colour, a.batchId ?: "UNKNOWN", a.m.ratio, a.m.estRa, o.result.verdict, o.result.reason,
                        a.pair.off, a.pair.on,
                        CaptureSettings(a.pair.settings.exposureNs, a.pair.settings.iso, a.pair.settings.whiteBalance, a.pair.settings.focusDistance, false),
                        a.m.distanceMm, a.m.tiltDeg, a.m.failures.map { it.name },
                    )
                },
            )
            val id = runCatching { repo.save(draft) }
            state.update {
                id.fold({ v -> it.copy(busy = false, step = Step.Saved(v)) }, { e -> it.copy(busy = false, message = "Save failed: ${e.message}") })
            }
        }
    }

    val activePlan: SidePlan?
        get() = when (val st = state.value.step) {
            is Step.Capturing -> enabledPlans.getOrNull(st.index)
            is Step.Review -> enabledPlans.getOrNull(st.index)
            else -> null
        }
}
