package com.labelrescue.core.fusion

import com.labelrescue.core.candidates.RankResult
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Sureness Double-Check Model (owner, Dec 6; plan item 1): an honest "how likely is the top answer
 * right" for a scan that did not decode in full. The ranking's own percentage is the top answer's
 * share among the check-digit-valid numbers, which says nothing about whether the evidence itself
 * is wrong: label 20261130-172055 (seed 1) read 100% wrong because the Text Reader was sure of two
 * half-erased digits that the Digit Reader Model and the barcode both read differently.
 *
 * A small logistic model on scan-level signals ([features], named in [NAMES]), fitted on real scans
 * of the owner's photos with a proven number (training/fit_sureness.py, train photos only; judged on
 * the held-out exam photos). Until it is fitted ([W] empty) [check] returns the ranking's share
 * unchanged, so nothing in the app changes.
 */
object Sureness {
    val NAMES = listOf(
        "share",            // the ranking's percentage (top answer's share), 0..1
        "log_margin",       // log(share of #1 / share of #2), capped at 10
        "min_digit",        // lowest fused probability of a top-answer digit
        "mean_log_digit",   // mean log fused probability of the top answer's digits
        "weak_digits",      // positions where the fused probability of the top digit is < 0.9
        "disagree",         // positions where another source is fairly sure (>= 0.3) of a different digit
        "ocr_only",         // positions only the text readers support while another source says otherwise
        "barcode_disagree", // positions where the damaged-barcode reading is fairly sure of a different digit
        "digit_disagree",   // positions where the Digit Reader Model is fairly sure of a different digit
        "checkpoint_agree", // share of checkpoints whose top answer is this one
        "quick",            // 1 when the printed number read clearly (quick path)
        "dead_crossed",     // positions crossed by a dead print-head line
        "checksum_filled",  // digits the barcode checksum filled in
    )

    /** Fitted weights (bias first, then one per [NAMES]); empty = not fitted yet.
     *  Fitted Dec 7 on PC job 34427c (186 scans, 42 packages, lambda 30): exam photos wrong at >= 90%: 3 -> 0. */
    @JvmField var W: DoubleArray = doubleArrayOf(-1.15148, 1.53485, 0.08442, 0.31460, 0.56074, -0.00415, -0.00869,
        -0.12808, -0.02387, -0.23190, 0.92394, 0.00785, -0.01239, -0.00393)

    /**
     * Refit of Dec 17 (PC job 780d6b: 314 scans, 73 packages, 4 burst seeds, lambda 30; bias lowered by 0.5 so the one
     * held-out wrong answer it left at 92% falls under 90% with room). Each package held out: wrong at >= 90%: 0 (as
     * with the first weights); right answers held under 90%: 40 instead of 71. On since Dec 17 (Report Card card-20261217-142751: same
     * answers, no confident-wrong, 2 more right answers at >= 90%, none lost); LR_SURENESS_FIRST=1 = the Dec 7 weights.
     */
    @JvmField val W_REFIT: DoubleArray = doubleArrayOf(0.22397, 1.44044, 0.11704, 0.65678, 1.19816, -0.03002, -0.03625,
        -0.44650, -0.03436, -0.26563, 0.25025, 0.33272, -0.03874, -0.01471)
    /**
     * Refit of Dec 19 (PC job 1de3bc: 437 scans, 101 packages, 4 burst seeds, lambda 10; after the new reader switches and
     * 28 more packages). Each package held out: wrong at >= 90%: 0 (highest wrong answer 71%); right answers held under 90%:
     * 31, where the Dec 17 weights hold 65 of the same scans under 90%. LR_SURENESS_DEC17=1 = the Dec 17 weights.
     */
    @JvmField val W_REFIT2: DoubleArray = doubleArrayOf(-2.16234, 2.30229, 0.16317, 1.27860, 1.87628, 0.00875, -0.02423,
        -0.14229, -0.01654, -0.30441, 3.71711, 0.18850, 0.00649, 0.00438)
    @JvmField val W_FIRST: DoubleArray = W.copyOf()
    /** Switches between the Dec 7 weights and the newest refit. */
    @JvmStatic fun useRefit(on: Boolean) { W = if (on) W_REFIT2 else W_FIRST }
    /** Dec 17 weights instead of the Dec 19 refit (Report Card test OffSurenessRefit2). */
    @JvmStatic fun useDec17() { W = W_REFIT }
    init { W = if (System.getenv("LR_SURENESS_FIRST") != null) W_FIRST else if (System.getenv("LR_SURENESS_DEC17") != null) W_REFIT else W_REFIT2 }

    private val TEXT = setOf(Source.OCR, Source.OCR2)

    /**
     * Barcode Dispute (Dec 22; ON, LR_NO_BC_DISPUTE=1 off; card test OffBarcodeDispute): the printed digits are read by the Text Reader
     * and the Digit Reader from the same ink, so on a damaged digit they can agree and both be wrong; the barcode is a second,
     * separate print of the number. When the damaged-barcode reading is sure ([DISPUTE_P]) of other digits at some positions
     * and the number with those digits put in passes the check digit, there are two valid numbers on the label: the answer
     * may not be shown above [DISPUTE_CAP] and the scan is not settled. Label 20261130-172055: print reads ...033140, the
     * barcode ...653140 (a 6 without its top, a 5 without its bar); whether the scan came out right hung on which way the
     * Digit Reader leaned on the half 6. On 454 right scans of data job 20261222-010357-aac73a it fires on none.
     */
    @JvmField var BC_DISPUTE = System.getenv("LR_NO_BC_DISPUTE") == null
    const val DISPUTE_P = 0.6
    const val DISPUTE_CAP = 0.75

    /** The other valid number the barcode stands for, or null when it does not dispute [number]. */
    @JvmStatic fun barcodeDispute(out: RecoveryOutput, number: String): String? {
        if (!BC_DISPUTE || number.isEmpty() || !number.all { it.isDigit() }) return null
        val bc = out.perSource[Source.BARCODE_PARTIAL] ?: return null
        val alt = StringBuilder(number); var n = 0
        for (i in number.indices) {
            val d = bc.getOrNull(i) ?: continue
            if (d.best != number[i] && d.bestP >= DISPUTE_P) { alt[i] = d.best; n++ }
        }
        return if (n > 0 && com.labelrescue.core.usps.CheckDigits.isValidMod10(alt)) alt.toString() else null
    }

    fun features(out: RecoveryOutput, r: RankResult): DoubleArray? {
        val best = r.best ?: return null
        val n = best.number
        val slots = out.slots
        if (slots.size != n.length) return null
        val second = r.candidates.getOrNull(1)?.confidence ?: 0.0
        var minP = 1.0; var sumLog = 0.0; var weak = 0
        var disagree = 0; var ocrOnly = 0; var bcDis = 0; var dmDis = 0
        for (i in n.indices) {
            val c = n[i]
            val p = slots[i].p(c)
            minP = min(minP, p); sumLog += ln(max(p, 1e-9)); if (p < 0.9) weak++
            var textFor = false; var otherAgainst = false; var otherFor = false
            for ((src, list) in out.perSource) {
                val d = list.getOrNull(i) ?: continue
                val against = d.best != c && d.bestP >= 0.3
                if (src in TEXT) { if (d.best == c) textFor = true; continue }
                if (against) otherAgainst = true
                if (d.best == c) otherFor = true
                if (against && src == Source.BARCODE_PARTIAL) bcDis++
                if (against && src == Source.DIGIT_MODEL) dmDis++
            }
            if (otherAgainst) disagree++
            if (textFor && otherAgainst && !otherFor) ocrOnly++
        }
        val cps = out.checkpoints.filter { it.top != null }
        val agree = if (cps.isEmpty()) 1.0 else cps.count { it.top == best.tracking }.toDouble() / cps.size
        return doubleArrayOf(
            best.confidence,
            min(10.0, ln(max(best.confidence, 1e-9) / max(second, 1e-9))),
            minP, sumLog / n.length, weak.toDouble(), disagree.toDouble(), ocrOnly.toDouble(),
            bcDis.toDouble(), dmDis.toDouble(), agree,
            if (out.notes.any { "read clearly" in it }) 1.0 else 0.0,
            out.deadCrossed.size.toDouble(), out.recovered.size.toDouble(),
        )
    }

    /**
     * The checked chance that the top answer is right, 0..1 (never above the ranking's own share:
     * the check can only lower a percentage, never raise it). Null when there is no top answer.
     */
    fun check(out: RecoveryOutput, r: RankResult): Double? {
        val best = r.best ?: return null
        val cap = if (barcodeDispute(out, best.number) != null) DISPUTE_CAP else 1.0
        if (W.size != NAMES.size + 1) return min(cap, best.confidence)
        val f = features(out, r) ?: return min(cap, best.confidence)
        var z = W[0]; for (i in f.indices) z += W[i + 1] * f[i]
        return min(cap, min(best.confidence, 1.0 / (1.0 + exp(-z))))
    }

    /**
     * [r] with the top answer's percentage replaced by [check] (what the app shows and the Report Card judges).
     * Only for the app's own ranking: once the user picks or pastes digits the evidence is theirs, so leave it.
     */
    fun applyTo(out: RecoveryOutput, r: RankResult): RankResult {
        val best = r.best ?: return r
        val c = check(out, r) ?: return r
        if (c >= best.confidence) return r
        return r.copy(candidates = listOf(best.copy(confidence = c)) + r.candidates.drop(1))
    }
}
