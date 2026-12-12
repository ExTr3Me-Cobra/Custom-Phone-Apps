package com.labelrescue.core.fusion

import com.labelrescue.core.candidates.SlotDist
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Edge Case Pass (Dec 12): barcode-vs-printed-number agreement and foreign 20-digit barcodes. */
class EdgeCaseTest {
    private val t = "9234690275075500211709"
    private fun slot(d: Char, p: Double): SlotDist {
        val probs = DoubleArray(10) { (1 - p) / 9 }; probs[d - '0'] = p
        return SlotDist("0123456789", probs)
    }
    private fun slots(s: String, p: Double = 0.95) = s.map { slot(it, p) }

    @Test fun textConfirmsMatch() = assertTrue(RecoveryPipeline.textConfirms(t, slots(t)))
    @Test fun clearDisagreementRejected() {
        val wrong = t.substring(0, 21) + '0'
        assertFalse(RecoveryPipeline.textConfirms(t, slots(wrong)))
    }
    @Test fun lowAgreementRejected() {
        // 75% of read digits agree (all weakly read): below the 90% bar.
        val s = t.mapIndexed { i, c -> if (i % 4 == 0) slot(if (c == '1') '2' else '1', 0.6) else slot(c, 0.6) }
        assertFalse(RecoveryPipeline.textConfirms(t, s))
    }
    @Test fun tooFewReadRejected() = assertFalse(RecoveryPipeline.textConfirms(t, t.map { slot(it, 0.3) }))
    @Test fun wrongLengthRejected() = assertFalse(RecoveryPipeline.textConfirms(t, slots(t.drop(1))))
    @Test fun foreign() {
        assertTrue(RecoveryPipeline.looksForeign("00007869300239206384"))
        assertFalse(RecoveryPipeline.looksForeign("92055901755477000000"))
        assertFalse(RecoveryPipeline.looksForeign(t))
    }
}
