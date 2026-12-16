package app.tapetruth.measure

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Row-major image of doubles. */
class Plane(val width: Int, val height: Int, val v: DoubleArray) {
    operator fun get(x: Int, y: Int) = v[y * width + x]
}

/** Linear-interpolated percentile; same definition as numpy's default. Empty input -> NaN. */
fun percentile(values: DoubleArray, q: Double): Double {
    if (values.isEmpty()) return Double.NaN
    val a = values.sortedArray()
    val idx = q / 100.0 * (a.size - 1)
    val lo = floor(idx).toInt()
    val hi = min(lo + 1, a.size - 1)
    return a[lo] + (a[hi] - a[lo]) * (idx - lo)
}

/** Same semantics as numpy.interp: clamps outside the curve. */
fun interp(x: Double, curve: List<Pair<Double, Double>>): Double {
    if (x <= curve.first().first) return curve.first().second
    if (x >= curve.last().first) return curve.last().second
    var i = 1
    while (curve[i].first < x) i++
    val (x0, y0) = curve[i - 1]
    val (x1, y1) = curve[i]
    return y0 + (y1 - y0) * (x - x0) / (x1 - x0)
}

fun linearize(f: Frame, p: DeviceProfile): Plane {
    val out = DoubleArray(f.codes.size) { i ->
        val n = ((f.codes[i] - p.blackLevel) / (p.whiteLevel - p.blackLevel)).coerceIn(0.0, 1.0)
        if (p.rawSupported) n else interp(n, p.gammaCurve)
    }
    return Plane(f.width, f.height, out)
}

/** 3x3 homography, row-major, from a 4-point DLT with h33 = 1. */
fun homography(src: List<Pt>, dst: List<Pt>): DoubleArray {
    val a = Array(8) { DoubleArray(9) }   // augmented [A | b]
    for (k in 0 until 4) {
        val (x, y) = src[k]
        val (u, v) = dst[k]
        a[2 * k] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
        a[2 * k + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
    }
    // Gaussian elimination with partial pivoting.
    for (c in 0 until 8) {
        val p = (c until 8).maxBy { abs(a[it][c]) }
        val t = a[c]; a[c] = a[p]; a[p] = t
        require(abs(a[c][c]) > 1e-12) { "degenerate marker layout" }
        for (r in 0 until 8) if (r != c) {
            val f = a[r][c] / a[c][c]
            for (k in c..8) a[r][k] -= f * a[c][k]
        }
    }
    return DoubleArray(9) { if (it == 8) 1.0 else a[it][8] / a[it][it] }
}

fun project(h: DoubleArray, pts: List<Pt>) = pts.map { (x, y) ->
    val w = h[6] * x + h[7] * y + h[8]
    Pt((h[0] * x + h[1] * y + h[2]) / w, (h[3] * x + h[4] * y + h[5]) / w)
}

/** Pixels whose centre (integer x, y) lies inside or on the convex quad. */
fun quadMask(width: Int, height: Int, q: List<Pt>): BooleanArray {
    val m = BooleanArray(width * height)
    for (y in 0 until height) for (x in 0 until width) {
        var pos = true
        var neg = true
        for (i in 0 until 4) {
            val a = q[i]
            val b = q[(i + 1) % 4]
            val c = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            if (c < 0) pos = false
            if (c > 0) neg = false
        }
        m[y * width + x] = pos || neg
    }
    return m
}

/** 4-connected labelling. labels[i] = 0 for background, 1..n otherwise. Returns (labels, n). */
fun components(binary: BooleanArray, width: Int, height: Int): Pair<IntArray, Int> {
    val labels = IntArray(binary.size)
    val stack = IntArray(binary.size)
    var n = 0
    for (start in binary.indices) {
        if (!binary[start] || labels[start] != 0) continue
        n++
        var sp = 0
        stack[sp++] = start
        labels[start] = n
        while (sp > 0) {
            val i = stack[--sp]
            val x = i % width
            val y = i / width
            fun visit(j: Int) {
                if (binary[j] && labels[j] == 0) { labels[j] = n; stack[sp++] = j }
            }
            if (x > 0) visit(i - 1)
            if (x < width - 1) visit(i + 1)
            if (y > 0) visit(i - width)
            if (y < height - 1) visit(i + width)
        }
    }
    return labels to n
}

/** Strongest edges in the (20% widened) marker box relative to its contrast: ~1 crisp, ~1/k smeared over k px. */
fun sharpness(lin: Plane, corners: List<Pt>): Double {
    val xs = corners.map { it.x }
    val ys = corners.map { it.y }
    val mx = 0.2 * (xs.max() - xs.min())
    val my = 0.2 * (ys.max() - ys.min())
    val x0 = max(0, floor(xs.min() - mx).toInt())
    val x1 = min(lin.width - 1, ceil(xs.max() + mx).toInt())
    val y0 = max(0, floor(ys.min() - my).toInt())
    val y1 = min(lin.height - 1, ceil(ys.max() + my).toInt())
    val region = ArrayList<Double>()
    val grads = ArrayList<Double>()
    for (y in y0..y1) for (x in x0..x1) {
        region += lin[x, y]
        if (x < x1) grads += abs(lin[x + 1, y] - lin[x, y])
        if (y < y1) grads += abs(lin[x, y + 1] - lin[x, y])
    }
    val r = region.toDoubleArray()
    return percentile(grads.toDoubleArray(), 99.0) / (percentile(r, 99.0) - percentile(r, 1.0) + 1e-9)
}
