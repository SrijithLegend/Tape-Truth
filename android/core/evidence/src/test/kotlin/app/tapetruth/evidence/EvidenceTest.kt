package app.tapetruth.evidence

import app.tapetruth.verdict.Verdict
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EvidenceTest {
    private val keys = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val signer: (ByteArray) -> ByteArray = { b -> Signature.getInstance("SHA256withECDSA").run { initSign(keys.private); update(b); sign() } }

    private fun side(s: String, v: Verdict) = SideEvidence(
        "m-$s", s, "white", "DEV-0001", 0.5, 250.0, v, null, "a".repeat(64), "b".repeat(64),
        CaptureSettings(8_000_000, 100, "daylight", 0.6, false), 1740.0, 3.0, emptyList(),
    )

    private val ev = InspectionEvidence(
        "i-1", "d-1", "u-1", "KA01AB1234", 12.97, 77.59, "2027-01-10T09:30:00+05:30", "Pixel 9", 3,
        "thresholds-2027.01", "config-2027.01.0", listOf(side("rear", Verdict.PASS), side("left", Verdict.FAIL)),
    )

    @Test
    fun sealsAndVerifies() {
        val r = seal(ev, signer)
        assertTrue(verify(r, keys.public))
        assertTrue(r.record.contains("\"overall_verdict\":\"FAIL\""))
        assertEquals(r, r.copy())   // deterministic content
        assertEquals(canonicalJson(ev.toMap()), r.record)
    }

    @Test
    fun anyByteChangeFails() {   // spec §14 tamper test
        val r = seal(ev, signer)
        val bytes = r.record.toByteArray()
        for (i in bytes.indices step 7) {
            val t = bytes.copyOf().also { it[i] = (it[i] + 1).toByte() }
            assertFalse(verify(r.copy(record = String(t)), keys.public), "byte $i")
        }
        // attacker recomputes the hash but cannot re-sign
        val forged = r.record.replace("\"FAIL\"", "\"PASS\"")
        assertFalse(verify(SignedRecord(forged, sha256Hex(forged.toByteArray()), r.signature), keys.public))
    }

    @Test
    fun canonicalForm() {
        assertEquals("""{"a":[1,null,"x\"y"],"b":{"c":true,"d":1.5},"z":null}""",
            canonicalJson(mapOf("z" to null, "b" to mapOf("d" to 1.5, "c" to true), "a" to listOf(1, Double.NaN, "x\"y"))))
    }
}
