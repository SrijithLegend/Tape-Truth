package app.tapetruth.verdict

/**
 * Verdict engine (spec §7): a pure function of its inputs. Twin of validation/analysis/tapetruth/verdict.py.
 *
 * Declaration order is severity: RETAKE outranks MARGINAL (an unmeasured side can't be called
 * acceptable) but not FAIL (a side that definitely failed is a fail whatever the others say).
 */
enum class Verdict { PASS, MARGINAL, RETAKE, FAIL }

data class Rule(val minRa: Double, val marginalBand: Double)

/** Versioned, e.g. "thresholds-2027.01"; every record names the set that judged it. Keyed by tape colour. */
data class ThresholdSet(val version: String, val rules: Map<String, Rule>)

data class SideResult(val verdict: Verdict, val reason: String? = null)

/** [failures] are quality-gate codes from :core:measure, in gate order. */
fun evaluate(failures: List<String>, estRa: Double?, colour: String, rules: ThresholdSet): SideResult {
    if (failures.isNotEmpty()) return SideResult(Verdict.RETAKE, failures.first())
    val rule = rules.rules[colour]
    if (rule == null || estRa == null) return SideResult(Verdict.RETAKE, "NO_RULE")
    return when {
        estRa >= rule.minRa + rule.marginalBand -> SideResult(Verdict.PASS)
        estRa >= rule.minRa - rule.marginalBand -> SideResult(Verdict.MARGINAL)
        else -> SideResult(Verdict.FAIL)
    }
}

/** Overall verdict is the worst side. */
fun overall(sides: Collection<Verdict>): Verdict = sides.maxBy { it.ordinal }
