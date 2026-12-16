package app.tapetruth.measure

import java.time.LocalDate
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/**
 * Measurement pipeline (spec §6). Line-for-line twin of validation/analysis/tapetruth/measure.py;
 * validation/datasets/golden/cases.json pins the two together.
 *
 * Input is post-detection: raw frame codes plus ArUco marker corners (OpenCV on the phone,
 * cv2.aruco in the lab). No Android imports here.
 */

data class DeviceProfile(
    val model: String,
    val flashLensOffsetMm: Double,
    val rawSupported: Boolean,
    val blackLevel: Double,
    val whiteLevel: Double,                       // max code of the delivered format
    val gammaCurve: List<Pair<Double, Double>>,   // encoded01 -> linear01, ascending; ignored for RAW
    val geometryCorrection: Double = 1.0,
    val version: Int = 1,
)

data class CardBatch(val batchId: String, val patchRa: Double, val expiresOn: LocalDate)

data class MeasureConfig(
    val targetObservationAngleDeg: Double = 0.33,
    val distanceTolerance: Double = 0.15,
    val maxTiltDeg: Double = 20.0,
    val maxSaturatedFraction: Double = 0.01,
    val noiseFloor: Double = 0.01,
    val maxDiffuseRatio: Double = 0.5,
    val maxMarkerShiftPx: Double = 3.0,
    val minSharpness: Double = 0.25,
    val minTapePx: Int = 200,
    val segFraction: Double = 0.3,
    val minComponentPx: Int = 50,
    val minAspect: Double = 2.5,
)

class Frame(val width: Int, val height: Int, val codes: IntArray)

class Capture(
    val off: Frame,
    val on: Frame,
    val markersOn: Map<Int, List<Pt>>,   // id -> 4 corners, ArUco order (TL, TR, BR, BL of the marker)
    val markersOff: Map<Int, List<Pt>>,  // may be empty at night
    val focalPx: Double,
    val capturedOn: LocalDate,
    val batch: CardBatch?,
    val tap: Pair<Int, Int>? = null,     // (x, y) tap-to-confirm on a tape strip
)

enum class Gate(val message: String) {
    CARD_MISSING("Card not recognised — keep all 4 corner markers in view"),
    CARD_UNKNOWN("Card not recognised"),
    CARD_EXPIRED("Card expired"),
    TOO_FAR("Move closer"),
    TOO_CLOSE("Step back"),
    TILT("Hold straighter"),
    BLUR("Hold still"),
    SATURATED("Too bright — step back"),
    LOW_SIGNAL("Too much sunlight — shade the card or move closer"),
    NO_RETRO("Card not reflecting — face the card square-on"),
    COVERAGE("Move closer to the tape"),
}

data class Measurement(
    val failures: List<Gate>,
    val targetDistanceMm: Double,
    val distanceMm: Double? = null,
    val tiltDeg: Double? = null,
    val sharpness: Double? = null,
    val shiftPx: Double? = null,
    val retroSignal: Double? = null,
    val diffuseRatio: Double? = null,
    val tapeSignal: Double? = null,
    val tapePx: Int = 0,
    val ratio: Double? = null,
    val estRa: Double? = null,
    val tapeMask: BooleanArray? = null,
) {
    val ok get() = failures.isEmpty()
    val message get() = failures.firstOrNull()?.message
}

/** §6.3: distance at which flash -> tape -> lens subtends the target observation angle. */
fun targetDistanceMm(p: DeviceProfile, cfg: MeasureConfig) =
    p.flashLensOffsetMm / tan(Math.toRadians(cfg.targetObservationAngleDeg))

/** Live-preview pose (§6.1 step 1): distance from apparent marker size, one-axis tilt from card aspect. */
data class Pose(val distanceMm: Double, val tiltDeg: Double, val homography: DoubleArray)

fun pose(markers: Map<Int, List<Pt>>, focalPx: Double): Pose? {
    val ids = Card.MARKERS.keys.toList()
    if (!markers.keys.containsAll(ids)) return null
    val centers = ids.map { id -> markers.getValue(id).let { c -> Pt(c.sumOf { it.x } / 4, c.sumOf { it.y } / 4) } }
    val h = homography(ids.map(Card::markerCenter), centers)
    val sides = ids.flatMap { id -> val c = markers.getValue(id); (0 until 4).map { k -> dist(c[(k + 1) % 4], c[k]) } }
    val distance = focalPx * Card.MARKER_MM / sides.average()
    val (tl, tr, br, bl) = centers
    val wImg = (dist(tl, tr) + dist(bl, br)) / 2
    val hImg = (dist(tl, bl) + dist(tr, br)) / 2
    val expected = (Card.markerCenter(1).x - Card.markerCenter(0).x) / (Card.markerCenter(3).y - Card.markerCenter(0).y)
    val r = (wImg / hImg) / expected
    return Pose(distance, Math.toDegrees(acos(min(r, 1 / r))), h)
}

private fun dist(a: Pt, b: Pt) = hypot(b.x - a.x, b.y - a.y)

fun measure(cap: Capture, p: DeviceProfile, cfg: MeasureConfig = MeasureConfig()): Measurement {
    val target = targetDistanceMm(p, cfg)
    val failures = mutableListOf<Gate>()

    // Card gate: geometry needs all 4 markers in the torch-ON frame.
    val pose = pose(cap.markersOn, cap.focalPx) ?: return Measurement(listOf(Gate.CARD_MISSING), target)
    val batch = cap.batch
    if (batch == null) failures += Gate.CARD_UNKNOWN
    else if (cap.capturedOn.isAfter(batch.expiresOn)) failures += Gate.CARD_EXPIRED

    // Pose gate.
    if (pose.distanceMm > target * (1 + cfg.distanceTolerance)) failures += Gate.TOO_FAR
    else if (pose.distanceMm < target * (1 - cfg.distanceTolerance)) failures += Gate.TOO_CLOSE
    if (pose.tiltDeg > cfg.maxTiltDeg) failures += Gate.TILT

    val linOff = linearize(cap.off, p)
    val linOn = linearize(cap.on, p)
    val w = linOn.width
    val hgt = linOn.height

    // Blur gate: marker edge sharpness + frame alignment (OFF markers may be absent at night).
    val ids = Card.MARKERS.keys
    val sharp = ids.minOf { sharpness(linOn, cap.markersOn.getValue(it)) }
    val shift = ids.filter { it in cap.markersOff }.maxOfOrNull { id ->
        val a = cap.markersOn.getValue(id)
        val b = cap.markersOff.getValue(id)
        (0 until 4).maxOf { k -> dist(a[k], b[k]) }
    } ?: 0.0
    if (sharp < cfg.minSharpness || shift > cfg.maxMarkerShiftPx) failures += Gate.BLUR

    val diff = DoubleArray(w * hgt) { max(linOn.v[it] - linOff.v[it], 0.0) }
    val retro = quadMask(w, hgt, project(pose.homography, Card.RETRO_PATCH.inset().corners()))
    val diffuse = quadMask(w, hgt, project(pose.homography, Card.DIFFUSE_PATCH.inset().corners()))
    val card = quadMask(w, hgt, project(pose.homography, Card.outline(Card.CARD_MARGIN_MM)))

    // Tape segmentation v1: brightest region of the difference image, long strips only.
    val outsideVals = diff.filterIndexed { i, _ -> !card[i] }.toDoubleArray()
    val thr = if (outsideVals.isEmpty()) Double.POSITIVE_INFINITY
    else max(cfg.segFraction * percentile(outsideVals, 99.5), cfg.noiseFloor)
    val (labels, n) = components(BooleanArray(w * hgt) { diff[it] > thr && !card[it] }, w, hgt)
    val tape = BooleanArray(w * hgt)
    val tap = cap.tap
    if (tap != null) {
        val lab = labels[tap.second * w + tap.first]
        if (lab != 0 && labels.count { it == lab } >= cfg.minComponentPx) labels.forEachIndexed { i, l -> if (l == lab) tape[i] = true }
    } else {
        // ponytail: bbox aspect misses diagonal strips; tap-to-confirm covers those.
        val count = IntArray(n + 1)
        val x0 = IntArray(n + 1) { Int.MAX_VALUE }; val x1 = IntArray(n + 1) { -1 }
        val y0 = IntArray(n + 1) { Int.MAX_VALUE }; val y1 = IntArray(n + 1) { -1 }
        labels.forEachIndexed { i, l ->
            if (l == 0) return@forEachIndexed
            val x = i % w; val y = i / w
            count[l]++
            x0[l] = min(x0[l], x); x1[l] = max(x1[l], x); y0[l] = min(y0[l], y); y1[l] = max(y1[l], y)
        }
        val keep = BooleanArray(n + 1) { l ->
            if (l == 0 || count[l] < cfg.minComponentPx) false
            else {
                val bw = (x1[l] - x0[l] + 1).toDouble(); val bh = (y1[l] - y0[l] + 1).toDouble()
                max(bw, bh) / min(bw, bh) >= cfg.minAspect
            }
        }
        labels.forEachIndexed { i, l -> if (keep[l]) tape[i] = true }
    }
    val tapePx = tape.count { it }

    // Saturation gate on raw ON codes.
    fun satFraction(mask: BooleanArray): Double? {
        var total = 0; var sat = 0
        for (i in mask.indices) if (mask[i]) { total++; if (cap.on.codes[i] >= p.whiteLevel) sat++ }
        return if (total == 0) null else sat.toDouble() / total
    }
    if (listOf(tape, retro).any { (satFraction(it) ?: 0.0) > cfg.maxSaturatedFraction }) failures += Gate.SATURATED

    // Signal gate: retro patch return must clear the noise floor and clearly beat the diffuse patch.
    fun median(mask: BooleanArray) = diff.filterIndexed { i, _ -> mask[i] }.toDoubleArray().let { if (it.isEmpty()) 0.0 else percentile(it, 50.0) }
    val retroSignal = median(retro)
    val diffuseRatio = if (retroSignal > 0) median(diffuse) / retroSignal else Double.POSITIVE_INFINITY
    if (retroSignal < cfg.noiseFloor) failures += Gate.LOW_SIGNAL
    else if (diffuseRatio > cfg.maxDiffuseRatio) failures += Gate.NO_RETRO

    if (tapePx < cfg.minTapePx) failures += Gate.COVERAGE

    var tapeSignal: Double? = null
    var ratio: Double? = null
    var estRa: Double? = null
    if (tapePx > 0 && retroSignal > 0) {
        tapeSignal = median(tape)
        ratio = tapeSignal / retroSignal
        if (batch != null) estRa = ratio * batch.patchRa * p.geometryCorrection
    }
    return Measurement(failures, target, pose.distanceMm, pose.tiltDeg, sharp, shift, retroSignal, diffuseRatio,
        tapeSignal, tapePx, ratio, estRa, tape)
}
