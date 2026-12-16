package app.tapetruth.verdict

import kotlin.test.Test
import kotlin.test.assertEquals

class VerdictTest {
    private val ts = ThresholdSet("t", mapOf("white" to Rule(250.0, 25.0)))

    @Test
    fun thresholdEdges() {   // just above, at, just below each edge (spec §14)
        val got = listOf(275.0, 274.9, 250.0, 225.0, 224.9).map { evaluate(emptyList(), it, "white", ts).verdict }
        assertEquals(listOf(Verdict.PASS, Verdict.MARGINAL, Verdict.MARGINAL, Verdict.MARGINAL, Verdict.FAIL), got)
    }

    @Test
    fun retakes() {
        assertEquals(SideResult(Verdict.RETAKE, "BLUR"), evaluate(listOf("BLUR", "TILT"), 999.0, "white", ts))
        assertEquals(SideResult(Verdict.RETAKE, "NO_RULE"), evaluate(emptyList(), 300.0, "blue", ts))
        assertEquals(SideResult(Verdict.RETAKE, "NO_RULE"), evaluate(emptyList(), null, "white", ts))
    }

    @Test
    fun overallIsWorst() {
        assertEquals(Verdict.MARGINAL, overall(listOf(Verdict.PASS, Verdict.MARGINAL)))
        assertEquals(Verdict.RETAKE, overall(listOf(Verdict.MARGINAL, Verdict.RETAKE)))
        assertEquals(Verdict.FAIL, overall(listOf(Verdict.RETAKE, Verdict.FAIL, Verdict.PASS)))
    }
}
