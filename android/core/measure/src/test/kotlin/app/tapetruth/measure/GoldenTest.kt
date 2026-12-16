package app.tapetruth.measure

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.time.LocalDate
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Replays validation/datasets/golden/cases.json (written by the Python core) — phone and lab must agree. */
class GoldenTest {
    private val file = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "validation/datasets/golden/cases.json") }.first { it.exists() }

    private fun pts(o: JsonObject) = o.mapKeys { it.key.toInt() }.mapValues { (_, v) ->
        v.jsonArray.map { p -> p.jsonArray.let { Pt(it[0].jsonPrimitive.double, it[1].jsonPrimitive.double) } }
    }

    private fun frame(c: JsonObject, k: String): Frame {
        val bytes = Base64.getDecoder().decode(c[k]!!.jsonPrimitive.content)
        return Frame(c["width"]!!.jsonPrimitive.int, c["height"]!!.jsonPrimitive.int, IntArray(bytes.size) { bytes[it].toInt() and 0xFF })
    }

    @Test
    fun matchesPython() {
        val cases = Json.parseToJsonElement(file.readText()).jsonArray
        assertTrue(cases.size >= 5)
        for (el in cases) {
            val c = el.jsonObject
            val name = c["name"]!!.jsonPrimitive.content
            val pj = c["profile"]!!.jsonObject
            val profile = DeviceProfile(
                pj["model"]!!.jsonPrimitive.content, pj["flash_lens_offset_mm"]!!.jsonPrimitive.double,
                pj["raw_supported"]!!.jsonPrimitive.content.toBoolean(), pj["black_level"]!!.jsonPrimitive.double,
                pj["white_level"]!!.jsonPrimitive.double,
                pj["gamma_curve"]!!.jsonArray.map { it.jsonArray[0].jsonPrimitive.double to it.jsonArray[1].jsonPrimitive.double },
                pj["geometry_correction"]!!.jsonPrimitive.double, pj["version"]!!.jsonPrimitive.int,
            )
            val bj = c["batch"]!!.jsonObject
            val tap = (c["tap"] as? JsonArray)?.let { it[0].jsonPrimitive.int to it[1].jsonPrimitive.int }
            val cap = Capture(
                frame(c, "off"), frame(c, "on"), pts(c["markers_on"]!!.jsonObject), pts(c["markers_off"]!!.jsonObject),
                c["focal_px"]!!.jsonPrimitive.double, LocalDate.parse(c["captured_on"]!!.jsonPrimitive.content),
                CardBatch(bj["batch_id"]!!.jsonPrimitive.content, bj["patch_ra"]!!.jsonPrimitive.double, LocalDate.parse(bj["expires_on"]!!.jsonPrimitive.content)),
                tap,
            )
            val m = measure(cap, profile, MeasureConfig())
            val e = c["expected"]!!.jsonObject
            assertEquals(e["failures"]!!.jsonArray.map { it.jsonPrimitive.content }, m.failures.map { it.name }, name)
            assertEquals(e["tape_px"]!!.jsonPrimitive.int, m.tapePx, "$name tape_px")
            fun close(key: String, got: Double?) {
                val want = e[key]
                if (want == null || want is JsonNull) { assertEquals(null, got, "$name $key"); return }
                val w = want.jsonPrimitive.double
                assertTrue(got != null && Math.abs(got - w) <= 1e-6 * maxOf(1.0, Math.abs(w)), "$name $key: kotlin=$got python=$w")
            }
            close("distance_mm", m.distanceMm); close("tilt_deg", m.tiltDeg); close("sharpness", m.sharpness)
            close("shift_px", m.shiftPx); close("retro_signal", m.retroSignal); close("diffuse_ratio", m.diffuseRatio)
            close("tape_signal", m.tapeSignal); close("ratio", m.ratio); close("est_ra", m.estRa)
        }
    }

    @Test
    fun targetDistanceExample() {   // spec §6.3: 1.0 cm offset at 0.33 deg -> ~1.74 m
        val p = DeviceProfile("x", 10.0, false, 0.0, 255.0, listOf(0.0 to 0.0, 1.0 to 1.0))
        assertEquals(1736.0, targetDistanceMm(p, MeasureConfig()), 1.0)
    }

    @Test
    fun percentileMatchesNumpy() {
        assertEquals(2.5, percentile(doubleArrayOf(4.0, 1.0, 3.0, 2.0), 50.0))
        assertEquals(3.85, percentile(doubleArrayOf(1.0, 2.0, 3.0, 4.0), 95.0), 1e-12)
    }
}
