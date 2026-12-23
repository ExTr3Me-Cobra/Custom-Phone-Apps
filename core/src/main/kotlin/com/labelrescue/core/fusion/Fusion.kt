package com.labelrescue.core.fusion

import com.labelrescue.core.barcode.Gs1Structure
import com.labelrescue.core.barcode.PartialResult
import com.labelrescue.core.barcode.RecoveredDigit
import com.labelrescue.core.candidates.CompositePrior
import com.labelrescue.core.candidates.HistoryPrior
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.candidates.RankingPrior
import com.labelrescue.core.candidates.SlotDist
import com.labelrescue.core.candidates.StructurePrior
import com.labelrescue.core.candidates.SuggestionPrior
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.usps.ParsedNumber
import com.labelrescue.core.usps.ServiceHints
import com.labelrescue.core.usps.TrackingFormat
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Where a tracking position can be seen: frame index and box in that frame. */
data class Location(
    val frame: Int, val box: IntRect, val source: Source,
    /** Placed between located neighbours of the same read, not read itself: shown only, never saved for training. */
    val estimated: Boolean = false,
    /** No digit left in this grid cell (white band, worn print): shown crossed out, never saved for training. */
    val blank: Boolean = false,
)

data class PipelineStats(
    val frames: Int = 0,
    val variants: Int = 0,
    val barcodeDecodes: Int = 0,
    val ocrReads: Int = 0,
    val ocrObservations: Int = 0,
    val barcodeMeasurements: Int = 0,
    val millis: Long = 0,
)

/** Everything the pipeline concluded about one label. */
class RecoveryOutput(
    /** Tracking format (unrouted), or null if no number was found. */
    val format: TrackingFormat?,
    /** Fused distribution per tracking position. */
    slots: List<SlotDist>,
    /** Per-source consensus, for display. */
    val perSource: Map<Source, List<SlotDist?>>,
    /** A full decode that passed the check digit, if any. */
    val fullDecode: ParsedNumber?,
    val fullDecodeBy: String?,
    val zip: String?,
    val labelText: String,
    val partial: PartialResult?,
    val locations: Map<Int, Location>,
    val stats: PipelineStats,
    val notes: List<String>,
    /** Detailed development log, if one was requested. */
    val log: DiagnosticLog? = null,
    /** Each OCR read as aligned digits ("OCR/clahe=??34?902…"), for the training report. */
    val reads: List<String> = emptyList(),
    /** Areas to white out on frame 0 before the photo leaves the app, or null if it can't be made safe. */
    val privacyBlank: List<IntRect>? = null,
    /** The frame [privacyBlank] applies to (the sharpest one, processed first). */
    val privacyFrame: Int = 0,
) {
    /** Printed-number positions crossed by a dead print-head line (reads there count for less). */
    var deadCrossed: Set<Int> = emptySet()

    /** Whole or partial numbers always tried when ranking (see RecoveryPipeline.suggestions). */
    var suggestions: List<Map<Int, Char>> = emptyList()
    /** Fused distribution per tracking position (the quick read can firm it up, see RecoveryPipeline). */
    var slots: List<SlotDist> = slots

    /** How many frames were fully processed, whether the rest were skipped, and the answer at each checkpoint. */
    var framesUsed: Int = 0
    /** Where the main 1D barcode is (frame and box), for saving damaged-barcode examples. */
    var barcodeArea: Location? = null
    /** Whether that 1D barcode itself decoded in full (an intact one teaches little). */
    var barcodeRead: Boolean = false
    /** The full decode was read only once and the printed number doesn't back it: check it on USPS.com before taking it. */
    var fullDecodeOnce: Boolean = false
    /** UPS 1Z numbers on the label (barcode, MaxiCode or printed), for a UPS → USPS lookup. */
    var ups: List<com.labelrescue.core.ups.UpsNumber> = emptyList()
    /** UPS Only Label: the label is a plain UPS one with no USPS number on it (UpsSigns.upsOnly); the scan stopped after the text. */
    var upsOnlyLabel = false
    /** Every 18-character 1Z read of the label scan as read (check digit or not), for Sticker And Label Merge. */
    var upsRaw: List<String> = emptyList()
    var framesStoppedEarly: Boolean = false
    var checkpoints: List<RecoveryPipeline.Checkpoint> = emptyList()
    /** Milliseconds per pipeline stage, summed over the frame workers (for the export's speed summary). */
    var stageMs: Map<String, Long> = emptyMap()
    /** Learn mode: where this intact label's barcodes sat relative to its printed text. */
    var layoutSamples: List<com.labelrescue.core.usps.LayoutSample> = emptyList()
    /** Text-reader lines that look like a printed 1Z line, with per-character boxes in frame coordinates (UPS Character Crops). */
    var upsLines: List<com.labelrescue.core.ups.UpsLine> = emptyList()

    /** UPS shipper numbers (1Z characters 3-8) read from a UPS barcode on this label: they name the start of a Ground Saver USPS number. */
    var upsShippers: List<String> = emptyList()

    val recovered: List<RecoveredDigit> get() = partial?.recovered.orEmpty()
    val serviceHints: List<ServiceHints.Hint> get() = ServiceHints.serviceHints(labelText)

    fun prior(history: HistoryStats): RankingPrior = CompositePrior(
        listOf(StructurePrior(serviceHints, listOfNotNull(zip) + ServiceHints.zips(labelText), com.labelrescue.core.usps.PostageCues.found(labelText)), HistoryPrior(history), SuggestionPrior(suggestions),
            com.labelrescue.core.usps.GroundSaver.Prior(upsShippers, upsShippers.isNotEmpty() || Fusion.GROUND_SAVER.containsMatchIn(labelText))),
    )

    /**
     * Exact barcode term: replaces the per-digit barcode factor with the barcode's joint
     * likelihood under its checksum (pairs of digits share a symbol). Null without barcode evidence.
     */
    fun exactEvidence(): ((String) -> Double)? {
        val p = partial ?: return null
        val f = format ?: return null
        if (p.structure.trackingFormat != f) return null
        val marg = p.trackingDigits
        val logZ = p.dataLogZ
        return { number ->
            val t = number.substring(0, f.length)
            val exact = p.logLikelihood(t) - logZ
            var approx = 0.0
            for (i in t.indices) approx += Fusion.W_PARTIAL * ln(Fusion.floored(marg[i].p(t[i]), Fusion.EPS_PARTIAL))
            // A tie-breaker, not an override: a smeared symbol can make the barcode's joint
            // likelihood confidently wrong, so the correction is damped and capped.
            if (exact.isFinite()) (0.5 * (Fusion.W_PARTIAL * exact - approx)).coerceIn(-4.0, 4.0) else -4.0
        }
    }

    companion object {
        fun empty(labelText: String, stats: PipelineStats, notes: List<String>, log: DiagnosticLog? = null) =
            RecoveryOutput(null, emptyList(), emptyMap(), null, null, null, labelText, null, emptyMap(), stats, notes, log)
    }
}

/** Multi-frame consensus per source, then fusion across sources, per digit position. */
object Fusion {
    /**
     * How much each source counts (exponents on its factor). Fitted by maximum likelihood of the
     * true digit on the real labels, checked leave-one-label-out (held-out log loss 0.094 -> 0.055,
     * digit accuracy 97.8% -> 98.0%), pulled towards 1.0 because there are few labels.
     */
    @JvmField var W_OCR = envW("LR_W_OCR", 1.53)
    @JvmField var W_OCR2 = envW("LR_W_OCR2", 1.0)
    @JvmField var W_DIGIT_MODEL = envW("LR_W_DIGIT", 0.75)
    @JvmField var W_PARTIAL = envW("LR_W_PARTIAL", 1.53)
    @JvmField var W_SELF = envW("LR_W_SELF", 0.91)
    const val EPS_SELF = 0.2
    private fun envW(name: String, default: Double) = System.getenv(name)?.toDoubleOrNull() ?: if (System.getenv("LR_UNIT_WEIGHTS") != null) 1.0 else default

    const val EPS_OCR = 0.08
    const val EPS_PARTIAL = 0.03
    const val EPS_DIGIT_MODEL = 0.25
    const val EPS_OCR2 = 0.08
    /** Floor for the barcode and digit model where the printed digit is clear: they can still tip it, barely. */
    const val EPS_OUTVOTED = 0.6
    /** Two Against One (Dec 18; LR_NO_TWO_VS_ONE=1 off; card test OffTwoAgainstOne): where the barcode's bars and the Digit
     *  Reader name the same digit and the Text Reader another, the Text Reader is the one outvoted at that position (its
     *  floor becomes [EPS_OUTVOTED]; the clear-print rule does not apply there). From exam label 0031: a worn 8 read as 6 and
     *  a worn 9 read as 1 by the Text Reader in nearly every read, while bars and Digit Reader both had the true digits. */
    @JvmField var TWO_AGAINST_ONE = System.getenv("LR_NO_TWO_VS_ONE") == null
    const val TWO_MIN_DIGIT = 0.5
    const val TWO_MIN_BAR = 0.25

    /**
     * Positions whose printed digit was read the same way in nearly every OCR read: at least
     * [minReads] reads saw a digit there and at least 90% of them the same one. 1 and 7 don't
     * count: a partly erased 6, 8 or 9 reads as those, consistently.
     */
    fun unanimous(obs: List<Observation>, format: TrackingFormat, minReads: Int = 6): Set<Int> {
        val same = obs.filter { it.format == format }
        val out = HashSet<Int>()
        for (i in 0 until format.length) {
            if (format.isLetterPosition(i)) continue
            val reads = same.mapNotNull { o -> o.slots[i]?.takeIf { it.bestP >= 0.5 }?.best }
            if (reads.size < minReads) continue
            val (digit, n) = reads.groupingBy { it }.eachCount().maxBy { it.value }
            if (digit == '1' || digit == '7') continue
            if (n >= 0.9 * reads.size) out += i
        }
        return out
    }

    fun floored(p: Double, eps: Double) = eps / 10 + (1 - eps) * p

    /**
     * Votes per position across observations (frames × variants). Agreement between many reads
     * sharpens the result; disagreement keeps the alternatives.
     */
    fun consensus(obs: List<Observation>, format: TrackingFormat): List<SlotDist?> {
        val same = obs.filter { it.format == format }
        return List(format.length) { i ->
            val alphabet = if (format.isLetterPosition(i)) SlotDist.LETTERS else SlotDist.DIGITS
            val acc = DoubleArray(alphabet.length)
            var w = 0.0
            val frames = HashSet<Int>()
            for (o in same) {
                val s = o.slots[i] ?: continue
                if (s.alphabet != alphabet) continue
                for (k in acc.indices) acc[k] += o.weight * s.probs[k]
                w += o.weight
                frames += o.frame
            }
            if (w <= 0) null else {
                val pseudo = 0.15
                val mixed = DoubleArray(acc.size) { (acc[it] + pseudo / acc.size) / (w + pseudo) }
                // Agreement sharpens only a little across frames: variants of one frame, and burst
                // frames of the same smudge, are not independent reads.
                val gamma = min(1.5, 1 + 0.15 * ln(frames.size.toDouble()))
                SlotDist(alphabet, DoubleArray(mixed.size) { mixed[it].pow(gamma) })
            }
        }
    }

    /**
     * Picks the tracking format the evidence agrees on. The barcode's vote is scaled by how sure
     * it is: a badly damaged barcode can fit the wrong layout with garbage digits, and must not
     * override clear OCR of the printed number.
     */
    fun chooseFormat(obs: List<Observation>, partials: List<PartialResult>, groundSaver: Boolean = false): TrackingFormat? =
        formatScores(obs, partials, groundSaver).maxByOrNull { it.value }?.key

    /** UPS Ground Saver / SurePost / Mail Innovations: UPS hands the parcel to USPS. */
    val GROUND_SAVER = Regex("GROUND\\s*SAVER|SURE\\s*POST|MAIL\\s*INNOVATIONS", RegexOption.IGNORE_CASE)

    fun formatScores(obs: List<Observation>, partials: List<PartialResult>, groundSaver: Boolean = false): Map<TrackingFormat, Double> {
        val score = HashMap<TrackingFormat, Double>()
        // A printed number that aligned to a format is strong evidence of its length.
        for (o in obs) if (o.source != Source.DIGIT_MODEL) score.merge(o.format, 3.0 * o.weight, Double::plus)
        partials.firstOrNull()?.let { score.merge(it.structure.trackingFormat, 4.0 * it.confidence, Double::plus) }
        // The barcode's length is measured from where its bars start and stop (a symbol count),
        // whatever its digits read like: on a badly damaged barcode that is still sound, while the
        // digits' confidence (above) is near zero. The layout measured most often gets a vote.
        partials.filter { it.support >= 3 }.maxByOrNull { it.support }?.let { p ->
            val best = partials.filter { it.structure.symbolCount == p.structure.symbolCount }.maxBy { it.selectionScore }
            score.merge(best.structure.trackingFormat, 5.0, Double::plus)
        }
        // On UPS Ground Saver labels the USPS number has been 26 digits every time (4 of 4 real
        // labels), while OCR often reads only its end (tape, wear) and lines that up as 22 digits:
        // there, 26 wins. A number pasted from usps.com still overrides it.
        // Not when the printed number was read whole, clearly and check-digit-valid as 22 digits in two or
        // more reads: a UPS Mail Innovations label (0164, Dec 12) printed a 22-digit number, read at 99% in
        // every frame, and the 26-digit boost ranked it nowhere.
        if (groundSaver && !clearWhole22(obs)) {
            val best = score.filterKeys { it != TrackingFormat.IMPB_26 }.values.maxOrNull() ?: 0.0
            score[TrackingFormat.IMPB_26] = maxOf((score[TrackingFormat.IMPB_26] ?: 0.0) + 12.0, best * 1.1 + 1.0)
        }
        // The legacy 20-digit layout is rare on current labels: a short partial read aligns to it easily.
        score.computeIfPresent(TrackingFormat.IMPB_20) { _, v -> v * 0.5 }
        return score
    }

    /** Two or more text reads of a whole 22-digit number, every digit >= 90%, check digit valid, all the same. */
    fun clearWhole22(obs: List<Observation>): Boolean {
        val reads = obs.filter { o -> o.source != Source.DIGIT_MODEL && o.format == TrackingFormat.IMPB_22 &&
            o.slots.size == 22 && o.slots.all { it != null && it.bestP >= 0.9 } }
            .map { o -> o.slots.joinToString("") { it!!.best.toString() } }
            .filter { it.startsWith("9") && com.labelrescue.core.usps.CheckDigits.isValidMod10(it) }
        return reads.groupingBy { it }.eachCount().values.any { it >= 2 }
    }

    /** The best barcode reading for [format], unless it is far less likely than the best overall. */
    fun partialFor(
        format: TrackingFormat, partials: List<PartialResult>, ocr: List<SlotDist?> = emptyList(),
        /** Raw printed reads of any length ("9261?2904…", '?' unknown): a torn number line is read as a shorter format. */
        reads: List<String> = emptyList(),
    ): PartialResult? {
        val best = partials.firstOrNull() ?: return null
        val fits = partials.filter { it.structure.trackingFormat == format && it.selectionScore >= best.selectionScore - 4 }
        val first = fits.firstOrNull() ?: return null
        // Several layouts of this length (e.g. "26" and "420+ZIP5+26"): take the one the printed
        // digits agree with, when it agrees clearly more (a torn routed barcode was read as a bare
        // "26" with every digit shifted by the routing part, against 17 clear printed digits).
        fun agree(p: PartialResult): Int {
            val t = p.trackingDigits.map { it.best }
            val byConsensus = t.indices.count { i -> ocr.getOrNull(i)?.let { o -> o.bestP >= 0.6 && o.best == t[i] } == true }
            val byRead = reads.maxOfOrNull { r -> r.trimStart('?').withIndex().count { (i, c) -> c != '?' && i < t.size && c == t[i] } } ?: 0
            return maxOf(byConsensus, byRead)
        }
        val byOcr = fits.maxByOrNull { agree(it) } ?: first
        return if (agree(byOcr) >= agree(first) + 4) byOcr else first
    }

    /** Fuses OCR consensus and partial-barcode digits into one distribution per position. */
    fun fuse(
        format: TrackingFormat,
        ocr: List<SlotDist?>,
        partial: PartialResult?,
        digitModel: List<SlotDist?> = emptyList(),
        ocr2: List<SlotDist?> = emptyList(),
        /** Positions where the printed digit was read the same way almost every time (see [unanimous]). */
        printedClear: Set<Int> = emptySet(),
        /** Damaged digits scored against the label's own clear digits (see [SelfTemplates]). */
        selfTemplate: List<SlotDist?> = emptyList(),
    ): List<SlotDist> {
        val bar = partial?.takeIf { it.structure.trackingFormat == format }?.trackingDigits
        return List(format.length) { i ->
            val alphabet = if (format.isLetterPosition(i)) SlotDist.LETTERS else SlotDist.DIGITS
            val p = DoubleArray(alphabet.length) { 1.0 }
            // Each source's factor is raised to its weight (W_*), fitted on real labels by
            // training/fit_fusion.py; the products are taken in logs to keep them in range.
            val dmS = digitModel.getOrNull(i)?.takeIf { it.alphabet == alphabet }; val barS = bar?.getOrNull(i); val ocrS = ocr.getOrNull(i)
            val two = TWO_AGAINST_ONE && ocrS != null && dmS != null && barS != null && dmS.best == barS.best && ocrS.best != dmS.best &&
                dmS.bestP >= TWO_MIN_DIGIT && barS.bestP >= TWO_MIN_BAR
            ocr.getOrNull(i)?.let { s -> for (k in p.indices) p[k] *= Math.pow(floored(s.probs[k], if (two) EPS_OUTVOTED else EPS_OCR), W_OCR) }
            // A clearly printed digit, read the same way in nearly every read, outweighs a damaged
            // barcode symbol or a digit-model guess at that spot (a real label: a clear 6 lost to
            // the barcode's 1 and the model's 0).
            val clear = i in printedClear && !two
            digitModel.getOrNull(i)?.takeIf { it.alphabet == alphabet }?.let { s -> for (k in p.indices) p[k] *= Math.pow(floored(s.probs[k], if (clear) EPS_OUTVOTED else EPS_DIGIT_MODEL), W_DIGIT_MODEL) }
            ocr2.getOrNull(i)?.takeIf { it.alphabet == alphabet }?.let { s -> for (k in p.indices) p[k] *= Math.pow(floored(s.probs[k], EPS_OCR2), W_OCR2) }
            // The barcode weight was fitted alongside the main OCR; where OCR didn't read this position,
            // it isn't there to balance a confidently wrong barcode symbol, so the barcode counts once.
            val wBar = if (ocr.getOrNull(i) != null) W_PARTIAL else 1.0
            bar?.getOrNull(i)?.let { s -> for (k in p.indices) p[k] *= Math.pow(floored(s.probs[k], if (clear) EPS_OUTVOTED else EPS_PARTIAL), wBar) }
            selfTemplate.getOrNull(i)?.takeIf { it.alphabet == alphabet }?.let { s -> for (k in p.indices) p[k] *= Math.pow(floored(s.probs[k], EPS_SELF), W_SELF) }
            SlotDist(alphabet, p)
        }
    }

    /** Best place to show each position: the clearest OCR read, else the barcode symbol. */
    fun locations(
        format: TrackingFormat,
        obs: List<Observation>,
        partial: PartialResult?,
        barcodeBox: (PartialResult, Int) -> Location?,
    ): Map<Int, Location> {
        val out = HashMap<Int, Location>()
        for (i in 0 until format.length) {
            var best: Observation? = null; var bestScore = 0.0
            for (o in obs) {
                if (o.format != format || o.source != Source.OCR) continue
                val b = o.boxes[i] ?: continue
                if (b.isEmpty) continue
                val sc = o.weight * o.boxQuality[i] * max(0.2, o.slots[i]?.bestP ?: 0.3)
                if (sc > bestScore) { bestScore = sc; best = o }
            }
            val loc = if (best != null) Location(best.frame, best.boxes[i]!!, Source.OCR)
            else between(format, obs, i)
                ?: if (partial != null && partial.structure.trackingFormat == format) barcodeBox(partial, i) else null
            if (loc != null) out[i] = loc
        }
        return out
    }

    /**
     * A position no read boxed, placed between the nearest boxed digits on both sides of one read
     * (at most [MAX_SPAN] positions apart, same frame). Without it the picker showed the barcode
     * symbol holding that digit, a tall strip of bars that looks like nothing.
     */
    fun between(format: TrackingFormat, obs: List<Observation>, i: Int): Location? {
        var best: Location? = null; var bestW = 0.0
        for (o in obs) {
            if (o.format != format || o.source != Source.OCR) continue
            val a = (i - 1 downTo max(0, i - MAX_SPAN + 1)).firstOrNull { o.boxes.getOrNull(it)?.isEmpty == false } ?: continue
            val b = (i + 1..min(format.length - 1, a + MAX_SPAN)).firstOrNull { o.boxes.getOrNull(it)?.isEmpty == false } ?: continue
            val ba = o.boxes[a]!!; val bb = o.boxes[b]!!
            // Both neighbours on one line, about the same size: otherwise the read's boxes aren't a row.
            if (kotlin.math.abs(ba.centerY - bb.centerY) > 0.5 * ba.height || bb.height > 1.5 * ba.height || ba.height > 1.5 * bb.height) continue
            if (bb.left <= ba.right) continue
            val f = (i - a).toDouble() / (b - a)
            fun lerp(x: Int, y: Int) = (x + (y - x) * f).roundToInt()
            val box = IntRect(lerp(ba.left, bb.left), lerp(ba.top, bb.top), lerp(ba.right, bb.right), lerp(ba.bottom, bb.bottom))
            if (o.weight > bestW) { bestW = o.weight; best = Location(o.frame, box, Source.OCR, estimated = true) }
        }
        return best
    }

    private const val MAX_SPAN = 4

    /** Data-slot index (0-based among data symbols) holding tracking digit [t]. */
    fun slotForTrackingDigit(st: Gs1Structure, t: Int): Int {
        val di = st.routingDigits + t - (t % 2)
        return st.slots.indexOfFirst { it is Gs1Structure.Slot.Pair && it.digitIndex == di }
    }
}
