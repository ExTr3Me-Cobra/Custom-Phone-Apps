package com.labelrescue.core.fusion

import com.labelrescue.core.barcode.PartialResult
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.usps.TrackingFormat
import kotlin.math.ln

/**
 * Combined Evidence Search (Dec 16, behind [RecoveryPipeline.COMBINED_EVIDENCE], on since the Dec 16 Report Card,
 * LR_NO_COMBINED=1 off).
 *
 * The format vote counts reads: every partial read that lines up with a format adds to it, so a
 * stray code read many times (exam 0168: a 13-digit Royal Mail code read in every frame, lined up as
 * part of a 22-digit number) outvotes a number read whole and check-digit-valid in another format
 * (its LT...GB). Here every plausible format's best whole numbers are scored on all evidence at once:
 * the fused per-position evidence (an unread position costs what a blind guess costs), the barcode's
 * joint likelihood, the structure priors (service, ZIP, postage signs) and the format vote as a prior.
 * The vote's winner is kept unless another format explains the label clearly better ([MARGIN]).
 */
object CombinedEvidence {
    /** Log-score lead another format needs over the vote's winner (a factor of ~20). */
    const val MARGIN = 3.0
    /** Formats with less than this share of the vote are not tried. */
    const val MIN_SHARE = 0.02

    class Pick(val format: TrackingFormat, val scores: Map<TrackingFormat, Double>, val best: Map<TrackingFormat, String>)

    fun pickFormat(
        voted: TrackingFormat,
        votes: Map<TrackingFormat, Double>,
        observations: List<Observation>,
        partials: List<PartialResult>,
        labelText: String,
        stats: PipelineStats,
    ): Pick {
        val total = votes.values.filter { it > 0 }.sum()
        if (total <= 0) return Pick(voted, emptyMap(), emptyMap())
        val ocrObs = observations.filter { it.source == Source.OCR }
        val ocr2Obs = observations.filter { it.source == Source.OCR2 }
        val scores = LinkedHashMap<TrackingFormat, Double>()
        val best = LinkedHashMap<TrackingFormat, String>()
        for ((f, v) in votes.entries.sortedByDescending { it.value }.take(4)) {
            val share = v / total
            if (share < MIN_SHARE && f != voted) continue
            val ocr = Fusion.consensus(ocrObs, f)
            val ocr2 = if (ocr2Obs.any { it.format == f }) Fusion.consensus(ocr2Obs, f) else emptyList()
            if (ocr.all { it == null } && ocr2.all { it == null } && partials.none { it.structure.trackingFormat == f }) continue
            val partial = Fusion.partialFor(f, partials, ocr, ocrObs.filter { it.format == f }.map { o -> o.slots.joinToString("") { it?.best?.toString() ?: "?" } })
            val slots = Fusion.fuse(f, ocr, partial, emptyList(), ocr2, Fusion.unanimous(ocrObs + ocr2Obs, f))
            val zip = partial?.zipDigits?.takeIf { z -> z.isNotEmpty() && z.all { it.bestP >= 0.5 } }?.joinToString("") { it.best.toString() }
            val probe = RecoveryOutput(f, slots, emptyMap(), null, null, zip, labelText, partial, emptyMap(), stats, emptyList())
            val top = runCatching {
                CandidateEngine(beam = 400, maxResults = 5).rank(f, slots, probe.prior(HistoryStats.EMPTY), probe.exactEvidence()).best
            }.getOrNull() ?: continue
            scores[f] = top.score + ln(share)
            best[f] = top.tracking
        }
        val mine = scores[voted] ?: return Pick(voted, scores, best)
        val other = scores.filterKeys { it != voted }.maxByOrNull { it.value }
        val pick = if (other != null && other.value >= mine + MARGIN) other.key else voted
        return Pick(pick, scores, best)
    }
}
