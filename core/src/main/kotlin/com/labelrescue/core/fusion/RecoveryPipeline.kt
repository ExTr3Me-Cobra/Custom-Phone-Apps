package com.labelrescue.core.fusion

import com.labelrescue.core.privacy.Redactor
import com.labelrescue.core.ups.UpsNumber
import com.labelrescue.core.ups.UpsBurstFusion
import com.labelrescue.core.ups.UpsRanker

import com.labelrescue.core.barcode.BarcodeDecoder
import com.labelrescue.core.barcode.BarStraightener
import com.labelrescue.core.barcode.BarcodeBounds
import com.labelrescue.core.barcode.BarcodeLocator
import com.labelrescue.core.image.DeadLines
import com.labelrescue.core.barcode.BarcodeRead
import com.labelrescue.core.barcode.Code128Partial
import com.labelrescue.core.barcode.DataMatrixRescue
import com.labelrescue.core.barcode.PartialResult
import com.labelrescue.core.barcode.SymbolEvidence
import com.labelrescue.core.candidates.SlotDist
import com.labelrescue.core.image.Affine
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.image.Variants
import com.labelrescue.core.ml.DetectedRegion
import com.labelrescue.core.ml.Models
import com.labelrescue.core.usps.TrackingFormat
import com.labelrescue.core.ocr.OcrInterpreter
import com.labelrescue.core.ocr.OcrPage
import com.labelrescue.core.ocr.TextRecognizer
import com.labelrescue.core.usps.ImpbParser
import com.labelrescue.core.usps.ParsedNumber
import java.util.concurrent.ExecutionException
import kotlin.math.abs
import kotlin.math.max
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class Progress(val phase: String, val done: Int, val total: Int)

class CancelledException : RuntimeException("cancelled")

/**
 * Runs every layer on every frame and combines the evidence:
 * full barcode decodes (all decoders × all variants), the partial Code 128 decoder, DataMatrix
 * retries on many crops, and OCR of the printed number; then multi-frame consensus and fusion.
 * A full decode with a valid check digit ends the search immediately.
 */
class RecoveryPipeline(
    private val decoders: List<BarcodeDecoder>,
    text: TextRecognizer?,
    private val partialDecoder: Code128Partial = Code128Partial(),
    /** Optional on-device models (digit classifier, restoration, region detector). */
    private val models: Models = Models.NONE,
    /** Optional second OCR engine for the number line (PaddleOCR); fused as its own source. */
    text2: TextRecognizer? = null,
    /** Optional detailed log for development. */
    private val log: DiagnosticLog? = null,
) {
    /** Time spent per stage, summed over the frame workers (for the log: where a slow scan went). */
    private val stageMs = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private fun <T> timed(stage: String, f: () -> T): T {
        val t = System.nanoTime()
        try { return f() } finally { stageMs.getOrPut(stage) { java.util.concurrent.atomic.AtomicLong() }.addAndGet((System.nanoTime() - t) / 1_000_000) }
    }
    private val text: TextRecognizer? = text?.let { t -> TextRecognizer { img -> timed("text reading") { t.recognize(img) } } }
    /**
     * Audit A2 counter (log only, answers unchanged): Damaged Barcode Solver measuring per pass and variant
     * ("bars/gray" = calls, ms, readings kept), and with LR_MEASURE_DUP=1 how many measured images were
     * pixel-identical to one already measured in the same frame (the duplicate work A2 would remove).
     */
    private val measureStats = java.util.concurrent.ConcurrentHashMap<String, LongArray>()
    private val measureDups = java.util.concurrent.atomic.AtomicInteger()
    /** Data Matrix Repair time spent so far in this scan, all frames together ([DM_ONE_BUDGET]). */
    private val rescueSpent = java.util.concurrent.atomic.AtomicLong()
    private val measureSeen = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<Int, Long>>()
    /** The raw PaddleOCR page reader, for the shared-boxes read (audit A3, [SHARED_BOXES]). */
    private val paddlePage: com.labelrescue.core.ocr.PaddlePage? = text as? com.labelrescue.core.ocr.PaddlePage
    private val text2: TextRecognizer? = text2?.let { t -> TextRecognizer { img -> timed("text reading (2nd)") { t.recognize(img) } } }
    /**
     * Live scan view (owner, Dec 14): the digits read so far, at every checkpoint and every ~0.8 s while the
     * printed number is read. Called on the scan's thread; must return quickly. Null: no snapshots are made.
     */
    /**
     * Milliseconds this run has sat paused so far (the app's background Training Pass waits inside [run]'s
     * cancelled() while a new scan's answer pass runs). The DataMatrix rescue's time budget doesn't count it,
     * so a pause never cuts the training data short. 0 (the answer pass): plain wall time.
     */
    @Volatile var pausedMs: () -> Long = { 0L }
    private fun budgetNow() = System.currentTimeMillis() - pausedMs()
    @Volatile var live: ((LiveDigits) -> Unit)? = null
    /** Live view of Step 2 (barcode area x cleanup being read), at most every ~0.5 s. Null: none made. */
    @Volatile var step2: ((Step2View) -> Unit)? = null
    private val step2At = java.util.concurrent.atomic.AtomicLong(0)
    private fun emitStep2(fi: Int, area: Int, areas: Int, k: Int, n: Int, name: String, img: GrayImage, twoD: Boolean = false) {
        val l = step2 ?: return
        val now = System.currentTimeMillis(); val last = step2At.get()
        if (now - last < 500 || !step2At.compareAndSet(last, now)) return
        runCatching {
            val f = 360.0 / maxOf(img.width, img.height)
            l(Step2View(fi, area, areas, k, n, cleanupWords(name), if (f < 1) img.scaledBy(f) else img, twoD))
        }
    }
    /** Live view of UPS digit gathering, at most every ~0.3 s while 1Z reads arrive. Null: none made. */
    @Volatile var upsLive: ((UpsLive) -> Unit)? = null
    private val upsRaw = java.util.Collections.synchronizedList(ArrayList<String>())
    /** Reads starting "12" seen before any UPS sign: not shown or offered as 1Z numbers until one appears ([noteUps]). */
    private val upsLoose = ArrayList<String>()
    @Volatile private var upsSignLive = false
    /** The not-UPS sign that ruled UPS out for this scan (PostageCues.notUps), or null. */
    @Volatile private var upsRuledOut: String? = null
    @Volatile private var stickerTried = false
    /** Label text of the Quick Read's photos (Sticker First looks at it). */
    @Volatile private var firstLookText = ""
    /** Upright Bars: a photo of this scan had its USPS barcode area placed by the label's own text = the label is upright on every photo of the scan. */
    @Volatile private var uprightSeen = false
    @Volatile private var upsBarcode: String? = null
    private val upsLiveAt = java.util.concurrent.atomic.AtomicLong(0)
    /** The mid-scan website hook of this scan ([Options.onLeader]), and whether its UPS check was already offered. */
    @Volatile private var leaderHook: ((Leaders) -> Unit)? = null
    private val upsLeaderSent = java.util.concurrent.atomic.AtomicBoolean(false)
    /**
     * Whichever number the scan is sure of first gets its website check first (owner, Dec 16). The USPS side has
     * its own offers (a barcode read once, a steady leader); this is the UPS side: a 1Z number with a valid check
     * digit that the barcode gave, or that [UPS_LEADER_READS] printed reads spelled out the same way, is offered
     * for a ups.com look-up while the scan goes on (ups.com names the USPS number for SurePost / Ground Saver).
     */
    private fun upsLeaderCheck() {
        val hook = leaderHook ?: return
        if (upsLeaderSent.get()) return
        // A barcode-read 1Z ends a User Mode scan by itself within a few frames (upsStopCheck: the UPS look-up then opens
        // at once), unless a USPS barcode was seen too; only then, or without that stop, is it offered here.
        val n = upsBarcode?.takeIf { (!stopOnUps || decodeVotes.isNotEmpty()) && com.labelrescue.core.ups.UpsNumber.isValid(it) }
            ?: synchronized(upsRaw) { upsRaw.filter { it.length == 18 }.groupingBy { it }.eachCount() }
                .filter { it.value >= UPS_LEADER_READS && com.labelrescue.core.ups.UpsNumber.isValid(it.key) }.maxByOrNull { it.value }?.key
            ?: return
        if (!upsLeaderSent.compareAndSet(false, true)) return
        log?.line("mid-scan website check (UPS): $n (scan continues)")
        runCatching { hook(Leaders(listOf(n), listOf(1.0), emptyList(), ups = true)) }
    }
    private fun noteUps(text: String?, barcode: String? = null) {
        // A "12..." read counts as a 1Z only once the label has shown a UPS sign (a UPS barcode, a read spelled "1Z", a UPS
        // word): until then it waits (Dec 17: an "ID # 12..." line made the live view gather a UPS number on a USPS-only label).
        val raw = if (text == null) emptyList() else runCatching {
            if (!upsSignLive && (barcode != null || UpsBurstFusion.rawReads(text, literalZ = true).isNotEmpty() || com.labelrescue.core.ups.UpsSigns.present(text))) upsSignLive = true
            val all = UpsBurstFusion.rawReads(text)
            if (upsSignLive) synchronized(upsLoose) { (upsLoose + all).also { upsLoose.clear() } } else { synchronized(upsLoose) { upsLoose += all }; emptyList() }
        }.getOrDefault(emptyList())
        if (barcode != null) upsSignLive = true
        if (raw.isEmpty() && barcode == null) return
        upsRaw += raw; if (barcode != null && upsBarcode == null) upsBarcode = barcode
        upsLeaderCheck()
        val l = upsLive ?: return
        val now = System.currentTimeMillis(); val last = upsLiveAt.get()
        if (barcode == null && (now - last < 300 || !upsLiveAt.compareAndSet(last, now))) return
        upsLiveAt.set(now)
        runCatching {
            val rs = synchronized(upsRaw) { upsRaw.filter { it.length == 18 } }
            val vote = CharArray(18) { '·' }; val agree = DoubleArray(18)
            for (i in 0 until 18) rs.groupingBy { it[i] }.eachCount().maxByOrNull { it.value }?.let { vote[i] = it.key; agree[i] = it.value.toDouble() / rs.size }
            l(UpsLive(rs.takeLast(12), String(vote), agree, upsBarcode))
        }
    }
    private var liveAt = 0L
    private fun emitLive(out: RecoveryOutput, frames: Int, top: String?, confidence: Double, leaders: List<Pair<String, Double>>) {
        val l = live ?: return
        val f = out.format ?: return
        liveAt = System.currentTimeMillis()
        runCatching {
            l(LiveDigits(frames, f.routingLength, out.slots.joinToString("") { it.best.toString() },
                out.slots.map { it.bestP }.toDoubleArray(), out.locations, top, confidence, leaders))
        }
    }
    /** A quick snapshot (no ranking) while frames are read, at most every 0.8 s. */
    private fun liveSnapshot(results: List<FrameWork>, work: List<GrayImage>) {
        if (live == null || System.currentTimeMillis() - liveAt < 600) return
        runCatching { combine(results.toList(), work, PipelineStats(), System.currentTimeMillis(), null, ArrayList()) }
            .getOrNull()?.let { emitLive(it, results.size, null, 0.0, emptyList()) }
    }

    /** "text reading 61.2 s, barcode decoders 40.1 s, ..." (summed over threads), longest first. */
    fun stageTimes(): String = stageMs.entries.sortedByDescending { it.value.get() }.joinToString { "${it.key} ${"%.1f".format(it.value.get() / 1000.0)} s" }

    data class Options(
        val barcodeCrop: NormRect? = null,
        val numberCrop: NormRect? = null,
        /** Process at most this many frames fully (all are tried for a quick full decode). */
        val maxFrames: Int = 16,
        /** On a full decode, still read and locate the printed digits (training examples). */
        val learnFromIntact: Boolean = false,
        /** Skip the remaining frames once the ranked answer is settled (see [STOP_CONFIDENCE]). */
        val earlyStop: Boolean = true,
        /** Always use the lighter mode (tests: what it costs in accuracy). */
        val forceLite: Boolean = false,
        /**
         * User mode: a UPS 1Z number read cleanly by barcode ([UPS_STOP_READS] times, check digit
         * valid) ends the scan right there: that number tracks the package.
         */
        val stopOnUps: Boolean = false,
        /** User mode: answer with the best so far after this long (once [MIN_FRAMES] are done). */
        val timeBudgetMs: Long = Long.MAX_VALUE,
        /**
         * User mode: give up early when nothing points to a USPS number (no candidate at all after
         * the printed-number stage, the audit frame's barcodes and one more batch): a label torn
         * away took about 2 minutes to say "nothing readable" before the UPS sticker question.
         */
        val giveUpWhenEmpty: Boolean = false,
        /** Time limit for one frame's DataMatrix rescue (45 s in developer mode since Dec 11: 300 s on a UPS label; Report Card repairs all fit in 30 s). */
        val rescueBudgetMs: Long = RESCUE_BUDGET_MS,
        /**
         * Barcode work (measuring, decoders on variants, 2D codes) only on this many of the
         * sharpest frames, plus the full-resolution one; the other frames get the text reading.
         * The barcode evidence repeats from frame to frame far more than the text's does.
         */
        val barcodeFrames: Int = Int.MAX_VALUE,
        /** Barcode positions learned from intact labels (null: the built-in layout rules only). */
        val layout: com.labelrescue.core.usps.LearnedLayout? = null,
        /**
         * Mid-scan website check (owner, Dec 12; tightened the same day), called from the scan thread with one number at a
         * time: a barcode read once with a valid check digit, or the ranked top guess once it has led at
         * [MID_CHECK_CONFIDENCE] or more on [MID_CHECK_STEADY] checkpoints in a row (each number offered once). The scan
         * keeps going; the app looks it up on USPS.com and cancels the scan only when usps.AutoTake takes it (mid-scan:
         * a real package going to 05641, or one the scan was sure of; never the picker).
         */
        val onLeader: ((Leaders) -> Unit)? = null,
        /**
         * Developer Mode: a dual label's 1Z is wanted too. A scan the Scan Planner ends on the barcode before any printed
         * text was read (Barcode Peek) first reads the sharpest photos' text, so the printed 1Z and the UPS signs go with
         * the answer (UPS Report Card, Dec 17: four dual labels ended without their 1Z). Not needed with
         * [learnFromIntact]: that reads the photo's text at a barcode ending anyway.
         */
        val upsToo: Boolean = false,
    )

    companion object {
        /** A 20-digit number not starting with 9 (USPS IMpb starts 92-95): may be another carrier's barcode. */
        fun looksForeign(t: String): Boolean = t.length == 20 && t.all { it.isDigit() } && !t.startsWith("9")
        /** True when the printed-number [slots] back the barcode number [t] (see confirmedByText). */
        fun textConfirms(t: String, slots: List<SlotDist>): Boolean {
            if (slots.size != t.length) return false
            val read = slots.indices.filter { slots[it].bestP >= 0.5 }
            if (read.size < t.length / 2) return false
            if (read.count { it >= t.length - 8 } < 6) return false
            if (read.any { slots[it].bestP >= 0.8 && slots[it].best != t[it] }) return false
            return read.count { slots[it].best == t[it] } >= 0.9 * read.size
        }

        /**
         * Read dead print-head columns as unknown in the barcode. Off: on the real labels it gained
         * nothing over the gap-closing passes (and a mask wider than the line itself cost the one
         * label it fired on its answer). Kept for comparison runs (LR_DEAD_MASK=1).
         */
        @JvmStatic var DEAD_MASK = System.getenv("LR_DEAD_MASK") != null
        /** Pixels of blur masked either side of a dead line in the barcode. */
        @JvmStatic var MASK_BLUR = System.getenv("LR_MASK_BLUR")?.toDouble() ?: 0.0
        /** Discount printed digits a dead print-head line crosses (a switch for comparison runs). */
        @JvmStatic var DEAD_DIGITS = System.getenv("LR_NO_DEAD_DIGITS") == null
        /** Score damaged digits against the label's own clear digits (Same-Label Digit Matcher). RETIRED Dec 7: no
         *  difference in two Report Cards (Dec 6, Dec 7); LR_SELF turns it back on for a retest. */
        @JvmStatic var SELF_TEMPLATES = System.getenv("LR_SELF") != null
        /** Printed 1/7 reads need the digit model's agreement (a switch for comparison runs). */
        @JvmStatic var STROKE_CHECK = System.getenv("LR_NO_STROKE") == null
        /** Re-read DataMatrix codes ZXing couldn't, with damaged codewords as erasures (a switch for comparison runs). */
        @JvmStatic var DATAMATRIX_RESCUE = System.getenv("LR_NO_DM_RESCUE") == null && System.getenv("LR_NO_FULL") == null
        /** Tests only: never take a full decode, so intact labels exercise the recovery too. */
        @JvmStatic var NO_FULL_DECODE = System.getenv("LR_NO_FULL") != null
        /** Damaged Barcode Solver: bar measuring + partial Code 128 decode (a switch for Report Card on/off runs). */
        @JvmStatic var BARCODE_SOLVER = System.getenv("LR_NO_SOLVER") == null
        /**
         * Scan Planner (Dec 17, owner: "the most optimized tool order for every damaged label scenario, and a way for the app
         * to pick it"). The same tools and the same proof rules; the order is picked from cheap looks at the label, cheapest
         * and most likely proof first, and every proof is taken the moment it exists.
         *  1. First look, right after Phase 1: Quick Read and Barcode Peek side by side (Barcode Peek = the barcode readers
         *     alone, no measuring, on the located bars of the sharpest photos; two photos reading the same number is proof).
         *  2. Barcode Order (the peek read the barcode once): the other photos' bars at once, then the printed number on the
         *     first photos confirms the read (before: the read was only looked at after a photo's whole barcode work).
         *  3. Printed number on the first photos. Then:
         *     - 2D Code Order (no barcode read, an ink square that may be a Data Matrix on the audit photo): that photo's 2D
         *       readers and Data Matrix Repair now, before the printed number is read on every photo and before any bar
         *       measuring (that pass always runs in the barcode step, so reading it first adds no work);
         *     - Printed Number Order (no ink square): as before.
         *  4. Settle Before Repair (PLAN_SETTLE_FIRST; ON, owner Dec 17, after a full export where Data Matrix Repair found
         *     nothing 18 of 18 times and three 99% printed numbers waited 9-32 s for it): when the audit photo's barcode readings
         *     settle the answer, its Data Matrix Repair (7-40 s on the phone) is skipped, or stopped when it runs beside
         *     them (ALL_CORES). First version (settled at 80%): 3 of 128 exam scans showed the right number at 82-92% where
         *     Data Matrix Repair had proven it. Second version (Dec 17): only when the answer is at least [SETTLE_SURE]
         *     sure after the Sureness Double-Check Model, before and after the barcode readings; a printed number that
         *     sure after the first photos also holds the 2D Code Order back to that point.
         * Nothing is dropped: an order that proves nothing ends in the same work as before.
         * ON since Dec 17 (Report Card card-20261217-065200: every answer, rank and sureness the same on 128 exam scans,
         * 8.5 -> 6.2 s per scan; Data Matrix Repair labels 61% faster). LR_NO_PLAN=1 off; LR_PLAN_OFF=peek,2d,now leaves
         * parts out; LR_NO_PLAN_SETTLE=1 leaves step 4 out.
         */
        @JvmStatic var PLAN = System.getenv("LR_NO_PLAN") == null
        private val PLAN_OFF = (System.getenv("LR_PLAN_OFF") ?: "").split(",").map { it.trim() }.toSet()
        /** Scan Planner parts (for telling their effects apart in a test). */
        @JvmStatic var PLAN_PEEK = "peek" !in PLAN_OFF
        @JvmStatic var PLAN_2D_FIRST = "2d" !in PLAN_OFF
        @JvmStatic var PLAN_SETTLE_FIRST = System.getenv("LR_NO_PLAN_SETTLE") == null
        @JvmStatic var PLAN_CONFIRM_NOW = "now" !in PLAN_OFF
        /**
         * All-Core Barcode Step (Dec 17): the first (audit) photo's barcode step ran alone on one core while the others
         * waited (phone, Export Last Label 120303: 25 s: 9 s measuring area after area, 4 s readers, 2 s 2D crops, 7 s
         * Data Matrix Repair). Its areas are now read side by side and its 2D pass runs beside them; the readings are
         * put together in the old order, so the evidence is the same. ON (Report Card card-20261217-122954: same
         * answers, -5% on the PC, where other scans keep the cores busy); LR_NO_ALL_CORES=1 off.
         */
        @JvmStatic var ALL_CORES = System.getenv("LR_NO_ALL_CORES") == null
        /** Barcode Peek: how many of the sharpest photos, and which cleanups (cheap ones only). */
        const val PEEK_FRAMES = 4
        private val PEEK_VARIANTS = setOf("gray", "clahe")
        /** Barcode-as-ruler flattened number line (Dec 7); off until the PC keep-or-drop says otherwise (LR_FLATTEN on). */
        @JvmStatic var FLATTEN = System.getenv("LR_FLATTEN") != null
        /** Bar Straightener fallback pass (Dec 14; ON since Dec 17: 6 more of 208 Damaged Barcode Crops read, 0 wrong; LR_NO_BAR_STRAIGHT=1 off). */
        @JvmStatic var BAR_STRAIGHTENER = System.getenv("LR_NO_BAR_STRAIGHT") == null
        /** Debug (ML Kit Shape Lab): folder the Bar Straightener's strips are written to as PGM. */
        @JvmStatic val STRIP_DUMP: String? = System.getenv("LR_STRIP_DUMP")
        /** Digit boxes from the label's fitted digit grid (a switch for comparison runs). */
        @JvmStatic var DIGIT_GRID = System.getenv("LR_NO_GRID") == null
        /** Learn step: Digit Crop boxes settled on the printed digits ([DigitGrid.settle]); off = the clean ink split only. */
        @JvmStatic var SETTLE_GRID = System.getenv("LR_NO_SETTLE") == null
        /** Digit grid slid part by part onto the gaps between digits (DigitGrid.shiftByGaps), for the digit model and the Digit Crops shown; off = the fitted grid as is. */
        @JvmStatic var SHIFT_GRID = System.getenv("LR_NO_SHIFT") == null
        /**
         * Audit A3 (ON since Dec 17: same answers, 7% faster; LR_NO_SHARED_BOXES=1 off): the whole-frame CLAHE read reuses the gray read's
         * line boxes (one text-finder pass per frame instead of two), but only when the gray read
         * found a number line; otherwise CLAHE gets its own full pass. LR_SHARED_BOXES=1 = on.
         */
        @JvmStatic var SHARED_BOXES = System.getenv("LR_NO_SHARED_BOXES") == null
        /**
         * Audit A13: the audit frame (barcode batch 1) also stops at the scan's time limit (the full limit, not less;
         * the other frames already do). Off = it always runs fully. LR_AUDIT_DEADLINE=1 = on.
         */
        @JvmStatic var AUDIT_DEADLINE = System.getenv("LR_AUDIT_DEADLINE") == "1"
        /** Audit A2 counter: also count pixel-identical measured images (costs a hash per variant; log only). */
        @JvmStatic var MEASURE_DUP = System.getenv("LR_MEASURE_DUP") == "1"
        /**
         * Audit A1: Data Matrix Repair gets one time limit for the whole scan (all frames together, the same
         * rescueBudgetMs a frame had alone), and the frame's tiles holding an ink square found on the whole frame
         * go first (every tile is still tried while time is left). Off = each frame its own limit, fixed tile order.
         * LR_DM_ONE_BUDGET=1 = on.
         */
        /**
         * Tile Readers On Every Core (Dec 17): the 2D pass's tiles are cut, filtered and read by the readers side by side;
         * the reads are then taken tile by tile in the old order (3.1 s of a 5.7 s 2D Code Order on the phone). On since Dec 17
         * (Report Card card-20261217-152743: every row identical; lab -4% on scans that reach the 2D pass). LR_NO_TILE_CORES=1 = off.
         */
        @JvmStatic var TILE_CORES = System.getenv("LR_NO_TILE_CORES") == null
        /**
         * Phase 1 On Every Core (Dec 18): Phase 1's barcode readers read every photo side by side; the reads are then taken
         * photo by photo in the old order (found-first, second-read rule and UPS stop unchanged), so a scan ends on the same
         * photo with the same answer. Phone: 14 photos one after another took ~2.3 s. ON (card-20261218-053238: same answers, -7%); LR_NO_PHASE1_CORES=1 = off.
         */
        @JvmStatic var PHASE1_CORES = System.getenv("LR_NO_PHASE1_CORES") == null
        /**
         * Data Matrix Repair On Every Core (Dec 17): the repair's tries on a photo area (the whole area, each ink
         * square alone and with thin gaps filled, each square's re-reads) run side by side, and the first result in
         * the old order is taken: same answer, less waiting (7-42 s on one core on the phone). On since Dec 17 (Report Card
         * card-20261217-142751: identical answers and sureness, -5% time); LR_NO_DM_CORES=1 = off.
         */
        @JvmStatic var DM_CORES = System.getenv("LR_NO_DM_CORES") == null
        /**
         * Lines given the close re-read per photo (owner, Dec 18: spare CPU for accuracy?). 2 as always; LR_CLOSE_LINES=3
         * re-reads a third one (card test OnThreeCloseLines).
         */
        @JvmStatic var CLOSE_LINES = System.getenv("LR_CLOSE_LINES")?.toIntOrNull()?.coerceIn(2, 4) ?: 2
        /** Number Line Picker (LR_NO_LINE_PICK=1 off): see [OcrInterpreter.numberLineScore]. */
        @JvmStatic var LINE_PICK = System.getenv("LR_NO_LINE_PICK") == null
        /** Early Leader Check (LR_NO_EARLY_OFFER=1 off): the first photos' checkpoint may start the mid-scan website check (phone only: needs [Options.onLeader]). */
        @JvmStatic var EARLY_OFFER = System.getenv("LR_NO_EARLY_OFFER") == null
        const val EARLY_OFFER_SHARE = 0.98
        /**
         * Re-Alignment On Every Core (LR_NO_REALIGN_CORES=1 off): the two re-alignment passes of the combining step lay
         * every text read over the fused digits again; each read is independent, so they go side by side and are
         * joined in the old order (same result). Phone scan 104938: 2.5 s per pass on one core, ~23 of 46 s in all.
         */
        @JvmStatic var REALIGN_CORES = System.getenv("LR_NO_REALIGN_CORES") == null
        /** Combine Once (Dec 18; LR_NO_COMBINE_ONCE=1 off; card test OffCombineOnce): see [checkpoint]. */
        @JvmStatic var COMBINE_ONCE = System.getenv("LR_NO_COMBINE_ONCE") == null
        /**
         * Digit Reader On Every Core (LR_NO_DIGIT_CORES=1 off; efficiency audit Dec 18): the combining step placed and read
         * each photo's digits (Digit Locator, digit grid, Digit Reader) one photo after another on the scan's own thread
         * while the other cores idled (~11% of a damaged scan's CPU, all on one core). Each photo is independent: they go
         * side by side, results and log lines joined in the old order (same result).
         */
        @JvmStatic var DIGIT_CORES = System.getenv("LR_NO_DIGIT_CORES") == null
        @JvmStatic var DM_ONE_BUDGET = System.getenv("LR_DM_ONE_BUDGET") == "1"
        private fun pixelHash(g: GrayImage, salt: Int): Long {
            var h = 1469598103934665603L xor (g.width.toLong() shl 32 or g.height.toLong()) xor salt.toLong()
            for (y in 0 until g.height) for (x in 0 until g.width) h = (h xor g[x, y].toLong()) * 1099511628211L
            return h
        }
        /** Clean barcode reads of one UPS number that end a user-mode scan. */
        const val UPS_STOP_READS = 2
        /** Printed 1Z reads that must agree character for character (check digit valid) before ups.com is asked mid-scan. */
        const val UPS_LEADER_READS = 2
        /**
         * USPS first (owner, Dec 12): a UPS stop waits until this many frames had every fast decoder,
         * and never happens once any USPS barcode was read (a USPS answer goes straight to USPS
         * tracking; the UPS route costs a ups.com visit and a redirect). 4 of 6 UPS stops in the
         * Dec 12 Report Card had a readable USPS barcode that UPS beat to the stop.
         */
        const val UPS_STOP_MIN_FRAMES = 3
        /** Time limit for one frame's DataMatrix rescue. */
        const val RESCUE_BUDGET_MS = 20_000L
        /** Frames read at once (capped by the cores). The app raises it on phones with many cores. */
        @JvmStatic var MAX_WORKERS = 4
        /** Frames processed before the first checkpoint. */
        const val MIN_FRAMES = 4
        /** Adaptive burst (Dec 7): text-read the sharpest [TEXT_FIRST] frames first; the rest only when needed (LR_NO_ADAPTIVE off). */
        @JvmStatic var ADAPTIVE_TEXT = System.getenv("LR_NO_ADAPTIVE") == null
        const val TEXT_FIRST = 4
        /** Number Line Early Stop (Dec 7, speed): a number line's other variants (sharpen, threshold, restored, deskew,
         *  rotations) are skipped once [LINE_STOP_READS] clean reads (every digit sure, check digit right) from at least
         *  two variants agree and no sure digit on that line disagrees (user mode only; LR_NO_LINE_STOP off). */
        @JvmStatic var LINE_STOP = System.getenv("LR_NO_LINE_STOP") == null
        /** Reuse text reads within a scan (audit A4). */
        @JvmStatic var READ_CACHE = System.getenv("LR_NO_READ_CACHE") == null
        /** UPS Report Card only: decoded 1Z barcodes/MaxiCodes are ignored, so the printed-text UPS tools are what's judged. */
        @JvmStatic var UPS_SYMBOLS_HIDDEN = false
        /** UPS Burst Fusion (1Z line voted over the burst frames). */
        @JvmStatic var UPS_FUSION = System.getenv("LR_NO_UPS_FUSION") == null
        /** UPS Barcode Repair (Code 128 measuring under the 1Z check digit). OFF (Dec 13 UPS Report Card: tie on 38 UPS
         *  photos, off 25% faster, rule 4); LR_UPS_REPAIR=1 turns it on to re-test it on damaged UPS barcodes. */
        @JvmStatic var UPS_REPAIR = System.getenv("LR_UPS_REPAIR") != null
        /** Label Corner Finder extra frame (Dec 13): an unsure scan (top under 90% at the last checkpoint; 0031 stopped at a wrong 84%) also reads the label straightened
         *  upright from the full-resolution photo, as one extra frame at the end. Never replaces a photo; never in learn
         *  mode (no Digit Crops from a resampled image). ON since Dec 17 (LR_NO_WARP_FRAME=1 off; was LR_WARP_FRAME=1 on). */
        @JvmStatic var WARP_FRAME = System.getenv("LR_NO_WARP_FRAME") == null
        /** Printed Line Mesh (Dec 16): with WARP_FRAME, a photo without a found label outline is straightened from its printed lines and
         *  barcode bars (image/LineMesh.kt). OFF until the PC keep-or-drop (LR_LINE_MESH=1 on, needs LR_WARP_FRAME=1). */
        @JvmStatic var LINE_MESH = System.getenv("LR_LINE_MESH") != null
        /** Combined Evidence Search (Dec 16): when the format vote is close enough to matter, rank the top voted formats on all
         *  evidence at once (reads, barcode partials, check digit, priors) and switch only if another format's best number is
         *  clearly (MARGIN) more likely. ON since the Dec 16 card (+1 label per seed, 0 broke, 7% faster); LR_NO_COMBINED=1 off. */
        @JvmStatic var COMBINED_EVIDENCE = System.getenv("LR_NO_COMBINED") == null
        /** Ground Saver Keeps 26 (Dec 18; LR_NO_GS_KEEP26=1 off; card test OffGroundSaverKeeps26): on a UPS Ground Saver label the
         *  format vote's 26 digits (Fusion.formatScores: 26 every time on real labels, unless a whole 22-digit number was read
         *  clearly twice) is not overturned to 22 by Combined Evidence Search. Found on three clean 26-digit labels whose
         *  scan settled on the first 22 digits (the text reader had dropped repeated digits, so the 26-digit reading scored badly). */
        @JvmStatic var GS_KEEP_26 = System.getenv("LR_NO_GS_KEEP26") == null
        /** 1Z Means 26: a printed 1Z number read on the label counts like the words SurePost / Ground Saver for the USPS number's
         *  length (26 digits) when neither those words nor a UPS area were found. LR_NO_1Z_26=1 = off. */
        @JvmStatic var ONE_Z_26 = System.getenv("LR_NO_1Z_26") == null
        /** UPS Only Label (UpsSigns.upsOnly): a plain UPS label ends after the printed text with "UPS label, no USPS number";
         *  ON (Dec 23; LR_NO_UPS_ONLY=1 off; card test OffUpsOnlyLabel). */
        @JvmStatic var UPS_ONLY = System.getenv("LR_NO_UPS_ONLY") == null
        /** ZIP Hint: a ZIP known from a "420 ZIP" barcode read (strong) or the printed address (mild) steers the ZIP symbols of the damaged USPS barcode. LR_NO_ZIP_HINT=1 = off. */
        @JvmStatic var ZIP_HINT = System.getenv("LR_NO_ZIP_HINT") == null
        private val ZIP_ONLY = Regex("420(\\d{5}|\\d{9})")
        /** USPS Barcode Area Only (Dec 18; LR_NO_USPS_AREA_ONLY=1 off; card test OffUspsBarcodeAreaOnly): when the label's text
         *  places the USPS barcode (LabelZones.usps) and a located barcode area sits there, bar measurements taken elsewhere on the
         *  photo are not evidence for the USPS number. From exam package ...653140 (0068 / 0069): the UPS barcode block was not
         *  recognised by its text, its 1Z barcode was measured as a damaged USPS barcode and its digits (...631694) were laid over
         *  the USPS number's last digits. Full barcode readers still read every area. */
        @JvmStatic var USPS_AREA_ONLY = System.getenv("LR_NO_USPS_AREA_ONLY") == null
        /** Upright Bars (Dec 19; LR_NO_UPRIGHT_BARS=1 off; card test OffUprightBars). */
        @JvmStatic var UPRIGHT_BARS = System.getenv("LR_NO_UPRIGHT_BARS") == null
        /** Sticker Hand-Over (Dec 19; LR_NO_STICKER_HANDOVER=1 off; card test OffStickerHandOver). */
        @JvmStatic var STICKER_HANDOVER = System.getenv("LR_NO_STICKER_HANDOVER") == null
        /** Label Dropped Character Fill (Dec 24): a label's 1Z line read one character short is filled in from the shipper list + check digit. ON (LR_NO_LABEL_DROP_FILL=1 off; UPS card job 20261224-061346-a488d9: 94 right of 102 against 92, only photo 0039 changed). */
        @JvmStatic var LABEL_DROP_FILL = System.getenv("LR_NO_LABEL_DROP_FILL") == null
        /**
         * Sticker First (Dec 20; LR_NO_STICKER_FIRST=1 off; card test OffStickerFirst): the first look's text shows a sticker's
         * print and nothing of USPS (no USPS word, no long digit run, no barcode read) -> the Sticker Hand-Over runs right
         * there instead of after the whole label scan; 3+ agreeing reads end a User Mode scan.
         */
        @JvmStatic var STICKER_FIRST = System.getenv("LR_NO_STICKER_FIRST") == null
        private val USPS_SIGN = Regex("(?i)USPS|U\\.S\\. ?POSTAGE|PRIORITY MAIL|GROUND ADVANTAGE|(?:[0-9] ?){18,}")
        private val STICKER_PRINT = Regex("(?i)(?<![0-9A-Z])1Z[0-9A-Z]{12}(?![0-9A-Z])")
        const val LINE_STOP_READS = 3
        private val LINE_FIRST = listOf("gray", "clahe", "upscale2x", "upscale3x")
        /** "Sure" for a Text Reader digit here: its share tops out at 0.95 (DigitConfusion), so SlotDist.CERTAIN (0.97)
         *  never held and the stop never fired (PC pair Dec 7: identical times). 0.9 = a read the engine is >= ~92% sure of. */
        const val LINE_SURE = 0.9

        /** The number an observation reads with every position sure and a right check digit, else null. */
        internal fun cleanRead(o: Observation): String? {
            if (o.slots.any { it == null || it.bestP < LINE_SURE }) return null
            val s = String(CharArray(o.slots.size) { o.slots[it]!!.best })
            val t = s.substring(o.format.routingLength)
            val ok = if (o.format == TrackingFormat.S10) com.labelrescue.core.usps.CheckDigits.isValidS10(t)
                     else com.labelrescue.core.usps.CheckDigits.isValidMod10(t)
            return if (ok) s else null
        }

        /** True when a line's reads so far settle it: see [LINE_STOP]. */
        internal fun lineSettled(obs: List<Observation>): Boolean {
            val clean = obs.mapNotNull { o -> cleanRead(o)?.let { o to it } }
            val best = clean.groupBy { it.first.format to it.second }.maxByOrNull { it.value.size } ?: return false
            val (fmt, num) = best.key
            if (best.value.size < LINE_STOP_READS || best.value.map { it.first.variant.removePrefix("paddle-") }.distinct().size < 2) return false
            // Any sure digit elsewhere on this line that says something else keeps every variant.
            return obs.none { o -> o.format == fmt && o.slots.withIndex().any { (i, d) -> d != null && d.bestP >= LINE_SURE && d.best != num[i] } } &&
                clean.all { it.second == num || it.first.format != fmt }
        }
        /** After the first frames, the ranking's share and the Sureness-checked confidence that let the other frames
         *  wait (the checked one tops out near 0.92 on real scans, so 0.9 would almost never fire). */
        const val TEXT_FIRST_SHARE = 0.95
        const val TEXT_FIRST_SURE = 0.75
        /** Settle Before Repair: Data Matrix Repair is left out only at this sureness (share and Sureness Double-Check Model both). */
        const val SETTLE_SURE = 0.95
        /** A scan projected to take longer than this (a slow phone) switches to the lighter mode. */
        const val SLOW_BUDGET_MS = 25_000L
        /** 2D-code retries on crops: only the sharpest few frames (a code that won't decode there won't on blurrier ones). */
        const val TILE_FRAMES = 3
        /** Image variants kept in the lighter mode. */
        val LITE_VARIANTS = setOf("gray", "clahe", "threshold", "upscale2x", "upscale3x")
        /** Stop when two checkpoints in a row agree on the top answer and it has at least this confidence. */
        const val STOP_CONFIDENCE = 0.8
        /** Top guess share at which it is looked up on USPS.com mid-scan ([Options.onLeader]; owner, Dec 12: 90%). */
        const val MID_CHECK_CONFIDENCE = 0.9
        /** Checkpoints in a row the top guess must lead at [MID_CHECK_CONFIDENCE] before a mid-scan look-up. */
        const val MID_CHECK_STEADY = 2
        /** Image variants of the quick read of the printed number. */
        val QUICK_VARIANTS = setOf("gray", "clahe", "sharpen", "upscale2x", "upscale3x")
        // Audit A12: the names each call keeps, passed to Variants.make so the rest are never built.
        private val GRAY = setOf("gray")
        private val GRAY_CLAHE = setOf("gray", "clahe")
        private val TWO_D_VARIANTS = setOf("gray", "clahe", "threshold", "upscale2x", "upscale3x")
        private fun lineOnly(lite: Boolean, ocrOnly: Boolean): Set<String>? = when {
            lite && ocrOnly -> LITE_VARIANTS intersect QUICK_VARIANTS
            lite -> LITE_VARIANTS
            ocrOnly -> QUICK_VARIANTS
            else -> null
        }
        private fun barcodeOnly(whole: Boolean, lite: Boolean): Set<String>? = when {
            whole && lite -> GRAY_CLAHE intersect LITE_VARIANTS
            whole -> GRAY_CLAHE
            lite -> LITE_VARIANTS
            else -> null
        }
        /** The quick read stops the scan when at least this many reads agree exactly. */
        const val QUICK_READS = 5
        /** Each digit's probability after a clear quick read. */
        const val QUICK_DIGIT = 0.99
    }

    /** UPS 1Z numbers seen in this run (barcodes, MaxiCode, printed text). */
    private val upsFound = java.util.concurrent.ConcurrentHashMap<String, UpsNumber>()
    /** Shipper numbers of the 1Z numbers a UPS barcode or MaxiCode spelled on this label (never a printed read). */
    private fun barcodeShippers(): List<String> = (upsFound.values
        .filter { !it.corrected && (it.source.contains("barcode", true) || it.source.contains("MaxiCode", true)) }.map { it.shipper } + synchronized(hiddenShippers) { hiddenShippers.toList() }).distinct()
    /** Test mode "UPS symbols hidden" (the USPS reading of a dual label is graded on its own): the UPS barcode's shipper number is still kept, as the app would have it. */
    private val hiddenShippers: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())
    /** ZIP codes spelled by a "420 ZIP" barcode read on this label (the UPS postal barcode, or a USPS barcode's own start). */
    private val zipReads: MutableSet<String> = java.util.Collections.synchronizedSet(LinkedHashSet())

    private class LocatedEvidence(val ev: SymbolEvidence, val frame: Int, val toFrame: Affine)

    private class Found(val parsed: ParsedNumber, val by: String)

    /** What one frame contributed. */
    /** An OCR page kept for the re-alignment pass. */
    private class PageRec(val page: OcrPage, val toFrame: Affine, val frame: Int, val variant: String, val source: Source)

    private class FrameWork(
        val frame: Int,
        /** Not read: past the adaptive frame limit on a slow phone. */
        val skipped: Boolean = false,
        val pages: MutableList<PageRec> = ArrayList(),
        /** Frame-0 full-page OCR lines in frame coordinates, for whiting out names and addresses. */
        val privacyLines: MutableList<Pair<com.labelrescue.core.ocr.OcrLine, IntRect?>> = ArrayList(),
        val observations: MutableList<Observation> = ArrayList(),
        val evidence: MutableList<LocatedEvidence> = ArrayList(),
        var labelText: String = "",
        /** Dead print-head columns found at the barcode (frame coordinates), for the printed digits too. */
        var deadLines: List<DeadLines.Line> = emptyList(),
        /** The barcode's bars (left, right) where [deadLines] were found: lines are compared across frames relative to them. */
        var deadBars: Pair<Int, Int>? = null,
        /** True once dead columns were looked for (found at the barcode or from the number line). */
        @Volatile var deadChecked: Boolean = false,
        var variants: Int = 0,
        var ocrReads: Int = 0,
        var barcodeDecodes: Int = 0,
        var measurements: Int = 0,
        /** Where the UPS and the USPS barcode sit on this frame, from the printed text. */
        var zones: com.labelrescue.core.usps.LabelZones = com.labelrescue.core.usps.LabelZones.NONE,
        /** Kept from the text stage for the barcode stage: page OCR lines, number-line boxes, detector regions. */
        var grayLines: List<Pair<com.labelrescue.core.ocr.OcrLine, IntRect?>> = emptyList(),
        var lineBoxes: MutableList<IntRect> = ArrayList(),
        var detected: List<DetectedRegion> = emptyList(),
    )

    private class FoundException(val found: Found, val labelText: String, val frame: Int) : RuntimeException()

    /** Bar readings that must agree before UPS Barcode Repair's word counts (and 3x the runner-up). */
    private val UPS_PICK_VOTES = 3

    /**
     * Printed 1Z reads that contradict each other (Dec 17: 22X541 for 22X54J, both pass the check digit, the wrong one was
     * shown at 93%): two different check-digit-valid reads can't both be right, so none stays sure. Ordered by the
     * UPS Shipper Patterns, then by how often each was read; the winner is capped under 0.9 unless it was read 3+ times
     * and 3x as often as the next, the others drop to 0.6. Under 0.9, UPS Ranked Reading and UPS Barcode Repair still run.
     */
    private fun settleUpsContest(text: String) {
        // Every printed answer counts as a rival, also one that needed a look-alike fix (Dec 17: 2FA502YH read clean at 93%,
        // the true YW only as a corrected read at 80%).
        val printed = upsFound.values.filter { it.source == "printed text" && it.measuredConfidence == null }
        if (printed.size < 2) return
        val count = UpsBurstFusion.rawReads(text).groupingBy { it }.eachCount()
        val scored = printed.map { Triple(it, com.labelrescue.core.ups.UpsPatterns.let { p -> if (p.ON) p.score(it.tracking) else 0 }, count[it.tracking] ?: 0) }
            .sortedWith(compareByDescending<Triple<UpsNumber, Int, Int>> { it.second }.thenByDescending { it.third }.thenBy { it.first.corrected })
        val (win, second) = scored[0] to scored[1]
        val clear = !win.first.corrected && win.second >= second.second && win.third >= 3 && win.third >= 3 * maxOf(1, second.third)
        upsFound[win.first.tracking] = UpsNumber(win.first.tracking, win.first.source, win.first.corrected, if (clear) 0.93 else if (win.first.corrected) 0.80 else 0.89)
        // The losers are taken as misreads (sorted after the winner whatever its own flag).
        for (o in scored.drop(1)) upsFound[o.first.tracking] = UpsNumber(o.first.tracking, o.first.source, true, 0.6)
        log?.line("UPS printed reads disagree: " + scored.joinToString { "${it.first.tracking} (signs ${it.second}, read ${it.third} x)" } + " -> ${win.first.tracking}${if (clear) "" else ", not sure"}")
    }
    private class UpsStopException(val ups: UpsNumber) : RuntimeException()
    /** Clean UPS barcode reads by number: the frames they came from (two readers on one frame count once). */
    private val upsReads = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    /** Bar measurements from the UPS barcode area, for UPS Barcode Repair when no reader decodes it. */
    private val upsEvidence = java.util.concurrent.ConcurrentLinkedQueue<com.labelrescue.core.barcode.SymbolEvidence>()
    @Volatile private var stopOnUps = false
    /** Scan Planner: the printed-number reading so far (set once stage 1 has a checkpoint), for confirming a barcode read at once. */
    @Volatile private var textSoFar: RecoveryOutput? = null
    /** Scan Planner: photos whose 2D pass (2D readers + Data Matrix Repair) already ran in the 2D Code Order: its milliseconds. */
    private val twoDTried = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    /** The dead print-head columns that 2D pass knew of (a later pass with other columns is not a repeat). */
    private val twoDDead = java.util.concurrent.ConcurrentHashMap<Int, List<DeadLines.Line>>()
    private val twoDSkipped: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * Text reads of this scan, so a read done once (the quick read, then Stage 1 on the same frame
     * and area) is not done again (efficiency audit A4). Same image in, same page out.
     * LR_NO_READ_CACHE=1 = off.
     */
    private class ReadKey(val frame: GrayImage, val tag: String) {
        override fun equals(other: Any?) = other is ReadKey && other.frame === frame && other.tag == tag
        override fun hashCode() = System.identityHashCode(frame) * 31 + tag.hashCode()
    }
    private val readCache = java.util.concurrent.ConcurrentHashMap<ReadKey, com.labelrescue.core.ocr.OcrPage>()
    private fun cachedRead(frame: GrayImage, tag: String, w: FrameWork, read: () -> com.labelrescue.core.ocr.OcrPage): com.labelrescue.core.ocr.OcrPage {
        if (!READ_CACHE) { w.ocrReads++; return read() }
        val k = ReadKey(frame, tag)
        readCache[k]?.let { return it }
        w.ocrReads++
        return read().also { readCache[k] = it }
    }

    fun run(
        frames: List<GrayImage>,
        opt: Options = Options(),
        progress: (Progress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): RecoveryOutput {
        val t0 = System.currentTimeMillis()
        readCache.clear(); measureStats.clear(); measureDups.set(0); rescueSpent.set(0); measureSeen.clear(); upsRaw.clear(); synchronized(upsLoose) { upsLoose.clear() }; upsSignLive = false; upsBarcode = null; upsLiveAt.set(0); upsReads.clear(); stopOnUps = opt.stopOnUps; leaderHook = opt.onLeader; upsLeaderSent.set(false); DigitLocator.resetTimes(); decodeVotes.clear(); pendingFound.clear(); stageMs.clear(); textSoFar = null; twoDTried.clear(); twoDSkipped.clear(); twoDDead.clear()
        return (try { runAll(frames, opt, progress, cancelled) } catch (e: UpsStopException) {
            val sticker = e.ups.source.contains("sticker", true)
            log?.line(if (sticker) "UPS number ${e.ups.tracking} read off the sticker: done (user mode)" else "UPS number ${e.ups.tracking} read cleanly by barcode ${UPS_STOP_READS}+ times: done (user mode)")
            RecoveryOutput(null, emptyList(), emptyMap(), null, null, null, "", null, emptyMap(),
                PipelineStats(frames = frames.size, millis = System.currentTimeMillis() - t0), listOf(if (sticker) "UPS number read off the sticker." else "UPS number read by barcode."), log,
            ).also { o -> o.ups = upsFound.values.sortedWith(compareBy<UpsNumber> { it.corrected }.thenByDescending { it.confidence }) }
        }).also { o -> o.stageMs = stageMs.mapValues { it.value.get() } }
    }

    private fun runAll(
        frames: List<GrayImage>,
        opt: Options = Options(),
        progress0: (Progress) -> Unit = {},
        cancelled: () -> Boolean = { false },
    ): RecoveryOutput {
        val t0 = System.currentTimeMillis()
        // One bar for the whole scan, in percent, that never moves back.
        val shown = AtomicInteger(0)
        fun progress(phase: String, pct: Int) {
            val v = shown.updateAndGet { maxOf(it, pct.coerceIn(0, 100)) }
            progress0(Progress(phase, v, 100))
        }
        var stats = PipelineStats(frames = frames.size)
        val notes = ArrayList<String>()
        fun check() { if (cancelled()) throw CancelledException() }
        upsFound.clear(); upsEvidence.clear(); upsRuledOut = null; stickerTried = false; firstLookText = ""; uprightSeen = false; zipReads.clear(); hiddenShippers.clear()
        // Not a UPS label (owner, Dec 17): a sign no UPS label has ever carried (PostageCues.notUps: Vinted, EasyPost, IMI...)
        // drops every guessed UPS number, unless the label shows a real UPS sign (a UPS barcode or MaxiCode read, a printed
        // 1Z read as it stands, a UPS service word, the 9261 29 start): then UPS wins and the clash is logged.
        fun ruleOutUps(o: RecoveryOutput, text: String) {
            if (upsRuledOut != null) return
            val cue = runCatching { com.labelrescue.core.usps.PostageCues.notUps(text) }.getOrNull() ?: return
            val strong = upsBarcode != null || upsFound.values.any { !it.corrected } || com.labelrescue.core.ups.UpsSigns.present(text) ||
                com.labelrescue.core.ups.UpsSigns.uspsStart(runCatching { if (o.format != null) rankQuick(o)?.best?.tracking else null }.getOrNull())
            if (strong) { log?.line("not-UPS sign \"${cue.name}\" on a label with a UPS sign: UPS kept (look at this label)"); return }
            upsRuledOut = cue.name
            log?.line("not a UPS label: \"${cue.name}\" (never seen on a UPS label); ${upsFound.size} guessed UPS numbers dropped, UPS reading skipped")
            upsFound.clear()
        }
        fun withUps(o: RecoveryOutput): RecoveryOutput {
            val printed = UpsNumber.find(o.labelText, "printed text", allowCorrection = true)
            for (u in printed) upsFound.putIfAbsent(u.tracking, u)
            settleUpsContest(o.labelText)
            ruleOutUps(o, o.labelText)
            if (upsRuledOut != null) { upsFound.clear(); o.ups = emptyList(); return o }
            // Sticker Hand-Over (owner, Dec 19: a UPS sticker scanned with the label camera gave nothing): the text shows a
            // sticker's print (1Z + 12 characters in one piece; labels print the 1Z in spaced groups) and no 1Z is read as it
            // stands -> the UPS Sticker reader looks at the sharpest photos, once per scan.
            val stickerText = text
            if (STICKER_HANDOVER && !stickerTried && stickerText != null && upsFound.values.none { !it.corrected } && STICKER_PRINT.containsMatchIn(o.labelText)) {
                stickerTried = true
                progress("Finishing: reading the UPS sticker", 97)
                val r = timed("UPS sticker hand-over") { runCatching { frames.take(2).firstNotNullOfOrNull { com.labelrescue.core.ups.UpsSticker.read(stickerText, it) } }.getOrNull() }
                log?.line("sticker hand-over: the text shows a UPS sticker's print -> UPS Sticker reader: " + (r?.let { "${it.number.tracking} (${it.agreeing} of ${it.reads} reads; ${it.number.source})" } ?: "nothing read"))
                if (r != null) { upsFound.entries.removeAll { it.value.corrected }; upsFound[r.number.tracking] = r.number }
            }
            // Label Dropped Character Fill: nothing read the 1Z as it stands, and at least two lines read it one character short.
            if (LABEL_DROP_FILL && upsFound.values.none { !it.corrected }) {
                val shippers = com.labelrescue.core.ups.UpsPatterns.KNOWN_SHIPPERS + com.labelrescue.core.usps.GroundSaver.SHIPPERS.keys
                val votes = runCatching { UpsNumber.findDropped(o.labelText, shippers) }.getOrDefault(emptyMap()).entries.sortedByDescending { it.value }
                val best = votes.firstOrNull()
                if (best != null && best.value >= 2 && (votes.size == 1 || votes[1].value < best.value)) {
                    upsFound.putIfAbsent(best.key, UpsNumber(best.key, "printed text, one character lost by the reader: filled in from the shipper list and the check digit", true, 0.55))
                    log?.line("label dropped character fill: ${best.key} (${best.value} lines read it one character short)")
                }
            }
            // UPS Barcode Repair (Dec 17 rebuild), a fallback: only when no reader decoded the 1Z barcode or MaxiCode.
            if (UPS_REPAIR && upsEvidence.isNotEmpty() && upsFound.values.none { it.source.contains("barcode", true) || it.source.contains("MaxiCode") }) {
                val ev = upsEvidence.toList().takeLast(400)
                fun back(n: String, why: String) {
                    val old = upsFound[n]
                    val sure = if (old != null && !old.corrected) 0.96 else 0.88
                    upsFound[n] = UpsNumber(n, (old?.source?.substringBefore(" + ") ?: "printed look-alike") + " + UPS Barcode Repair", measuredConfidence = sure)
                    // The bars chose: the other printed answers can no longer be sure.
                    for ((k, v) in upsFound.entries.toList()) if (k != n && v.confidence > 0.6) upsFound[k] = UpsNumber(k, v.source, v.corrected, 0.6)
                    log?.line("UPS Barcode Repair backs $n ($why)")
                }
                // 1. The bars judge between the printed candidates and their look-alike twins.
                val cands = upsFound.keys.toList().let { ks -> ks + ks.flatMap { com.labelrescue.core.ups.UpsPatterns.twins(it) }.filter { UpsNumber.isValid(it) } }.distinct()
                val pick = timed("UPS barcode repair") { runCatching { com.labelrescue.core.ups.UpsBarcodeRepair.pick(cands, ev) }.getOrNull() }
                log?.line("UPS Barcode Repair judge: ${cands.size} candidates, ${ev.size} readings -> " + (pick?.let { "${it.number} votes ${it.votes} runner-up ${it.runnerUp} of ${it.measurings}" } ?: "no verdict"))
                val picked = pick != null && pick.votes >= UPS_PICK_VOTES && pick.votes >= 3 * maxOf(1, pick.runnerUp)
                if (picked) back(pick!!.number, "${pick.votes} bar readings to ${pick.runnerUp}")
                // 2. The bars alone (beam search under both checks): several measurings spelling the same 18 characters.
                if (!picked) {
                    val r = timed("UPS barcode repair") { runCatching { com.labelrescue.core.ups.UpsBarcodeRepair.repair(ev) }.getOrNull() }
                    log?.line("UPS Barcode Repair: ${upsEvidence.size} readings -> ${r?.let { "${it.number} ${"%.2f".format(it.confidence)} votes ${it.votes} of ${it.measurings}; next ${it.altVotes.values.maxOrNull() ?: 0}" } ?: "nothing"}")
                    if (r != null && r.votes >= UPS_PICK_VOTES && r.votes >= 3 * maxOf(1, r.altVotes.values.maxOrNull() ?: 0)) {
                        if (upsFound.containsKey(r.number)) back(r.number, "${r.votes} bar readings spell it")
                        else upsFound.putIfAbsent(r.number, UpsNumber(r.number, "UPS Barcode Repair", corrected = true, measuredConfidence = minOf(0.85, 0.40 + 0.05 * r.votes)))
                    }
                }
            }
            o.ups = upsFound.values.sortedWith(compareBy<UpsNumber> { it.corrected }.thenByDescending { it.confidence })
            if (o.ups.isNotEmpty()) log?.line("UPS numbers: " + o.ups.joinToString { "${it.tracking} (${it.source}${if (it.corrected) ", corrected" else ""}${if (it.isUspsHandoff) ", Ground Saver/SurePost → USPS" else ""})" })
            return o
        }
        fun done(f: Found, label: String, fi: Int): RecoveryOutput {
            val p = f.parsed
            val fmt = p.format.trackingFormat
            val slots = p.tracking.mapIndexed { i, c -> SlotDist.known(c, if (fmt.isLetterPosition(i)) SlotDist.LETTERS else SlotDist.DIGITS) }
            notes += "Full decode by ${f.by}; check digit valid."
            log?.line("FULL DECODE ${p.raw} by ${f.by} (check digit valid) -> tracking ${p.tracking}")
            val frame = frames.getOrNull(fi)
            val area = frame?.let { mainBarcode(it)?.let { r -> Location(fi, r, Source.BARCODE) } }
            val oneD = f.by.contains("code 128")
            fun mark(o: RecoveryOutput) = o.also { it.barcodeArea = area; it.barcodeRead = oneD }
            if (opt.learnFromIntact && text != null && frame != null && fmt != TrackingFormat.S10) {
                // Intact label: the barcode proved the number, so the printed digits are labeled
                // training examples. Read and line them up against the known number.
                progress("Finishing: saving the digits for training", 98)
                val l = learnIntact(fi, frame, fmt, p.tracking)
                notes += "Learn mode: ${l.locations.size} of ${fmt.length} printed digits located for training."
                log?.line("learn from intact label: ${l.locations.size} digits located; reads: " + l.reads.joinToString(" | "))
                val layout = learnLayout(frame, p, l)
                return mark(withUps(RecoveryOutput(
                    fmt, slots, mapOf(Source.OCR to l.ocr), p, f.by, p.zip, listOf(label, l.labelText).filter { it.isNotBlank() }.joinToString("\n"),
                    null, l.locations, stats.copy(millis = System.currentTimeMillis() - t0), notes, log, l.reads, l.privacy, fi,
                ))).also { it.layoutSamples = layout }
            }
            return mark(withUps(RecoveryOutput(fmt, slots, emptyMap(), p, f.by, p.zip, label, null, emptyMap(), stats.copy(millis = System.currentTimeMillis() - t0), notes, log)))
        }
        log?.section("Recovery")
        log?.line("frames: " + frames.joinToString { "${it.width}x${it.height}" })
        log?.line("options: barcodeCrop=${opt.barcodeCrop} numberCrop=${opt.numberCrop} maxFrames=${opt.maxFrames}")
        log?.line("decoders: ${decoders.size}, OCR: ${text != null}, 2nd OCR: ${text2 != null}, models: ${models.names}")

        // Phase 1: quick full decode on every frame as-is.
        val p1Cores = if (PHASE1_CORES && !NO_FULL_DECODE) minOf(Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_WORKERS), frames.size) else 1
        val p1Pool = if (p1Cores > 1) Executors.newFixedThreadPool(p1Cores) else null
        val p1Ahead = p1Pool?.let { ex ->
            frames.map { fr -> ex.submit<Pair<GrayImage, List<List<BarcodeRead>>>> {
                val img = fr.limited(2400)
                img to decoders.mapIndexed { di, d ->
                    if (cancelled()) return@submit img to emptyList()
                    val td = System.nanoTime()
                    timed("barcode decoders") { try { d.decode(img) } catch (e: Exception) { emptyList() } }.also {
                        phase1Ms.getOrPut("${di + 1}:${d.javaClass.simpleName.ifEmpty { "decoder" }}") { java.util.concurrent.atomic.AtomicLong() }.addAndGet((System.nanoTime() - td) / 1_000_000)
                    }
                }
            } }.also { log?.line("phase 1 on every core: ${frames.size} photos on $p1Cores threads") }
        }
        p1Pool?.shutdown()
        try {
        for ((fi, frame) in frames.withIndex()) {
            check()
            progress("Looking for a readable barcode", 5 * fi / frames.size.coerceAtLeast(1))
            val pre = p1Ahead?.get(fi)?.let { fu -> try { fu.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }
            val p1Img = pre?.first ?: frame.limited(2400)
            pre?.second?.takeIf { it.size == decoders.size }?.let { readAhead.set(it); p1Timed.set(true) }
            try { fullDecode(p1Img, "frame ${fi + 1}") } finally { readAhead.remove(); p1Timed.remove() }?.let { f -> log?.line("phase 1 reader times (frames 1-${fi + 1}): ${phase1Times()}"); return done(f, "", fi).also { if (looksForeign(f.parsed.tracking) || decodeVotes.keys.any { it != f.parsed.tracking }) it.fullDecodeOnce = true } }
            stats = stats.copy(barcodeDecodes = stats.barcodeDecodes + decoders.size)
            if (fi + 1 >= minOf(UPS_STOP_MIN_FRAMES, frames.size)) upsStopCheck()
        }
        } finally { p1Ahead?.forEach { it.cancel(true) }; p1Pool?.shutdownNow() }

        log?.line("phase 1 reader times (${frames.size} frames, no read): ${phase1Times()}")

        // Phase 2: every layer on every frame, sharpest first, in parallel. Checkpoints after every
        // couple of frames rank the evidence so far; once the answer is settled the rest are skipped.
        var work: List<GrayImage> = frames.take(opt.maxFrames)
        // Only a frame clearly bigger than the rest (the burst's full-resolution photo) counts.
        val sizes = work.map { it.width.toLong() * it.height }.sorted()
        largestPixels = if (sizes.isNotEmpty() && sizes.last() > 1.5 * sizes[sizes.size / 2]) sizes.last() else 0L
        val total = work.size
        val order = work.indices.sortedByDescending { com.labelrescue.core.image.Filters.sharpness(work[it]) }
        log?.line("processing order (sharpest first): " + order.joinToString { "f$it" })
        // Quick read: a clearly printed number needs no barcode work. The printed number alone, on
        // the two sharpest frames; if enough reads agree exactly (and the check digit holds), done.
        // A full decode taken: two different valid numbers decoded on one label, or a bare 20-digit number (other carriers'
        // barcodes pass the USPS check digit too), are still the answer, but checked on USPS.com first.
        fun taken(f: Found, label: String, fi: Int): RecoveryOutput {
            val t = f.parsed.tracking
            val other = decodeVotes.keys.firstOrNull { it != t }
            val doubtful = other != null || looksForeign(t)
            if (doubtful) log?.line("barcode $t: ${if (other != null) "another number ($other) was also decoded" else "20 digits, may be another carrier's"}; checked on USPS.com first")
            return done(f, label, fi).also { if (doubtful) it.fullDecodeOnce = true }
        }
        val largest = order.filter { isLargest(work[it]) }
        // Scan Planner: which order this label gets (see PLAN). "printed number" = the order as it was.
        val plan = PLAN && opt.earlyStop && opt.barcodeCrop == null
        var held: Found? = null
        if (opt.earlyStop && text != null && opt.barcodeCrop == null) {
            progress("Reading the printed number", 5)
            quickRead(work, order.take(2), opt, stats, t0, notes)?.let { return withUps(it) }
            // Scan Planner first look, after the Quick Read said no: Barcode Peek on the sharpest photos, on every core.
            // (Beside the Quick Read it cost the clean-print labels a second each: Scan Order Lab, Dec 17.)
            val tPeek = System.currentTimeMillis()
            if (plan && PLAN_PEEK) {
                check()
                progress("Checking the barcode on the sharpest photos", 6)
                val pp = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_WORKERS))
                fun peek(fs: List<Int>): Found? = fs.map { fi -> pp.submit<Found?> { peekBarcodes(fi, work[fi].limited(2400)) { cancelled() } } }
                    .mapNotNull { runCatching { it.get() }.getOrNull() }.firstOrNull()
                val peeked = try {
                    // Barcode Order: read once on the sharpest photos -> the other photos' bars at once (a second read is proof).
                    peek(order.take(PEEK_FRAMES)) ?: if (pendingFound.isNotEmpty() && order.size > PEEK_FRAMES) peek(order.drop(PEEK_FRAMES)) else null
                } finally { pp.shutdownNow() }
                peeked?.let { f ->
                    log?.line("scan planner: Barcode Peek read the barcode on two photos (${System.currentTimeMillis() - tPeek} ms)")
                    // Developer Mode without learn-from-intact: the 1Z isn't read yet -> the first photos' text first (below).
                    if (!opt.upsToo || opt.learnFromIntact || text == null || upsFound.isNotEmpty()) return taken(f, "", order[0])
                    held = f
                    log?.line("scan planner: Developer Mode, no 1Z read yet: the sharpest photos' printed text is read before the scan ends")
                }
            }
            val stickerText = text
            if (STICKER_HANDOVER && STICKER_FIRST && !stickerTried && stickerText != null && pendingFound.isEmpty() && decodeVotes.isEmpty() && upsFound.values.none { !it.corrected }
                && STICKER_PRINT.containsMatchIn(firstLookText) && !USPS_SIGN.containsMatchIn(firstLookText)) {
                stickerTried = true
                progress("Reading the UPS sticker", 8)
                val r = timed("UPS sticker hand-over") { runCatching { frames.take(2).firstNotNullOfOrNull { com.labelrescue.core.ups.UpsSticker.read(stickerText, it) } }.getOrNull() }
                log?.line("sticker first: the first look shows a UPS sticker's print and no USPS sign -> UPS Sticker reader: " + (r?.let { "${it.number.tracking} (${it.agreeing} of ${it.reads} reads; ${it.number.source})" } ?: "nothing read"))
                if (r != null) {
                    upsFound.entries.removeAll { it.value.corrected }; upsFound[r.number.tracking] = r.number
                    if (stopOnUps && r.agreeing >= 3) { log?.line("sticker first: ${r.agreeing} reads agree: done"); throw UpsStopException(r.number) }
                }
            }
            if (plan) {
                upsStopCheck()
                log?.line("scan planner: first look (Quick Read: no; Barcode Peek ${System.currentTimeMillis() - tPeek} ms: ${if (!PLAN_PEEK) "off" else if (pendingFound.isEmpty()) "no read" else "read once"})")
            }
        }

        val stop = AtomicBoolean(false)
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_WORKERS)
        val pool = Executors.newFixedThreadPool(threads)
        val results = ArrayList<FrameWork>()
        val checkpoints = ArrayList<Checkpoint>()
        var stoppedEarly = false
        var upsOnlyStop = false
        val lite = AtomicBoolean(opt.forceLite)
        fun <T> await(fu: java.util.concurrent.Future<T>): T? = try { fu.get() } catch (e: ExecutionException) {
            when (val c = e.cause) {
                is FoundException -> throw c
                is CancelledException -> throw c
                else -> throw (c ?: e)
            }
        }
        try {
            // Stage 1, the printed number: text reading on every frame (no barcode work), in parallel.
            val textDone = AtomicInteger(0)
            progress("Step 1 of 2: reading the printed number", 5)
            val byFrame = HashMap<Int, FrameWork>()
            fun readText(frames: List<Int>) {
                val fs = frames.map { fi ->
                    val rank = order.indexOf(fi)
                    pool.submit<FrameWork> {
                        val r = processFrame(fi, work[fi], opt, collectPrivacy = fi == order[0], rank = rank, lite = lite.get(), barcodes = false) { stop.get() || cancelled() }
                        val n = textDone.incrementAndGet()
                        progress("Step 1 of 2: reading the printed number ($n of $total photos)", 5 + 35 * n / total)
                        r
                    }
                }
                for (fu in fs) await(fu)?.let { results += it; byFrame[it.frame] = it; liveSnapshot(results, work) }
            }
            // Adaptive burst (Dec 7, speed): the sharpest few frames first. When their answer is already very sure
            // after the Sureness Double-Check Model, the rest wait: they are read only if the audit barcode frame
            // doesn't confirm it (below). Doubtful scans read every frame, as before.
            // Mid-scan website check (defined here so the first photos' checkpoint can offer its leader too).
            val offered = HashSet<String>()
            var steadyTop: String? = null
            var steady = 0
            fun offer(cp: Checkpoint, sureNow: Boolean = false) {
                val hook = opt.onLeader ?: return
                val zips = cp.out?.let { o -> (listOfNotNull(o.zip) + com.labelrescue.core.usps.ServiceHints.zips(o.labelText)).map { it.take(5) }.distinct() }.orEmpty()
                if (cp.top != null && cp.confidence >= MID_CHECK_CONFIDENCE) {
                    steady = if (sureNow) MID_CHECK_STEADY else if (cp.top == steadyTop) steady + 1 else 1
                    steadyTop = cp.top
                } else { steadyTop = null; steady = 0 }
                val top = cp.leaders.firstOrNull()?.takeIf { steady >= MID_CHECK_STEADY && it.first == cp.top }
                val sets = pendingFound.keys.toList().map { listOf(it to 1.0) } + listOfNotNull(top?.let { listOf(it) })
                for (set in sets) if (set.any { it.first !in offered }) {
                    offered += set.map { it.first }
                    log?.line("mid-scan website check: " + set.joinToString { "${it.first} ${(it.second * 100).toInt()}%" } + " (scan continues)")
                    runCatching { hook(Leaders(set.map { it.first }, set.map { it.second }, zips)) }
                }
            }
            var textLater = emptyList<Int>()
            held?.let { f -> readText(order.take(TEXT_FIRST)); throw FoundException(f, results.joinToString("\n") { it.labelText }, order[0]) }
            if (ADAPTIVE_TEXT && opt.earlyStop && order.size > TEXT_FIRST) {
                readText(order.take(TEXT_FIRST))
                val first = checkpoint(results.size, results, work)
                // Scan Planner: a barcode read once (Barcode Peek) that the first photos' printed number confirms: done.
                if (plan) { textSoFar = first.out; confirmedByText(first.out)?.let { throw FoundException(it, first.out?.labelText.orEmpty(), order[0]) } }
                // Scan Planner: no barcode was read, and an ink square that may be a Data Matrix is on the audit photo ->
                // 2D Code Order: its 2D readers and Data Matrix Repair now, before the printed number is read on every photo
                // and before any bar measuring. That pass always runs in the barcode step, so reading it first adds no work.
                // (Scan Order Lab, Dec 17: 7 of 8 Data Matrix Repairs came from the audit photo; three photos up front cost
                // the hard labels 20-30 s, because their barcode step reaches the time limit after the audit photo.)
                val first2d = order.take(1)
                val sure = first.out?.let { o -> if (o.format == null) null else rankQuick(o)?.let { r -> Sureness.check(o, r) } } ?: 0.0
                // Settle Before Repair: a printed number this sure waits for the audit photo's barcode readings first.
                val hold2d = PLAN_SETTLE_FIRST && first.top != null && first.confidence >= SETTLE_SURE && sure >= SETTLE_SURE
                // Early Leader Check: a printed number this sure after the first photos goes to the website now, not after
                // the 2D pass and the audit photo (phone scan 155318: 99% at 14 s, looked up at 47 s). Otherwise the
                // checkpoint counts as the first of the two steady ones.
                if (EARLY_OFFER) offer(first, sureNow = first.confidence >= EARLY_OFFER_SHARE && sure >= SETTLE_SURE)
                if (plan && hold2d) log?.line("scan planner: printed number ${first.top} ${(sure * 100).toInt()}% sure: the 2D pass waits for the audit photo's barcode readings (Settle Before Repair)")
                val squares = if (!plan || !PLAN_2D_FIRST || hold2d || pendingFound.isNotEmpty() || !DATAMATRIX_RESCUE) 0 else timed("scan planner") {
                    first2d.sumOf { fi -> runCatching { com.labelrescue.core.barcode.DataMatrixRescue.inkSquares(work[fi]).count { !com.labelrescue.core.barcode.DataMatrixRescue.hasBullseye(work[fi], it) } }.getOrDefault(0) }
                }
                if (plan) log?.line("scan planner: printed number ${first.top} ${(first.confidence * 100).toInt()}% after $TEXT_FIRST photos, " +
                    (if (pendingFound.isNotEmpty()) "barcode read once" else "$squares ink squares on ${first2d.joinToString { "f$it" }}") + " -> ${if (squares > 0) "2D Code Order" else "Printed Number Order"}")
                if (squares > 0) {
                    progress("Reading the 2D code first", 12)
                    val t2 = System.currentTimeMillis()
                    val fs = first2d.map { fi ->
                        pool.submit<Unit> {
                            // On a copy of the photo's work, so nothing the barcode step will find is set early. The dead
                            // print-head columns Data Matrix Repair reads as unknown are looked for the way the scan would
                            // find them later (above the number line first, then at the barcode's bars); if the barcode step
                            // ends up with other columns, its 2D pass runs again (twoDOnce).
                            val real = byFrame[fi]; val tf = budgetNow()
                            val w = FrameWork(fi, deadLines = real?.deadLines.orEmpty(), deadBars = real?.deadBars).also { it.labelText = first.out?.labelText ?: real?.labelText.orEmpty() }
                            val stopNow = { if (stop.get() || cancelled()) throw CancelledException() }
                            if (w.deadLines.isEmpty() && real != null && !real.deadChecked && DEAD_DIGITS) runCatching {
                                val obs = real.observations.filter { first.out?.format == null || it.format == first.out?.format }
                                obs.maxByOrNull { o -> o.boxes.count { it != null } }?.boxes?.filterNotNull()?.filter { !it.isEmpty }?.reduceOrNull { a, b -> a.union(b) }
                                    ?.let { line -> deadLinesAbove(work[fi], line)?.let { (lines, bars) -> w.deadLines = lines; w.deadBars = bars } }
                            }
                            runCatching { barcodeWork(fi, work[fi], opt, w, real?.grayLines.orEmpty(), ArrayList(real?.lineBoxes.orEmpty()), real?.detected.orEmpty(), order.indexOf(fi), lite.get(), stopNow, { _, _ -> }, discoverOnly = true) }
                            twoDDead[fi] = w.deadLines
                            try {
                                twoDPass(fi, work[fi], opt, w, order.indexOf(fi), lite.get(), if (opt.timeBudgetMs >= Long.MAX_VALUE / 4) Long.MAX_VALUE else t0 + opt.timeBudgetMs,
                                    stopNow, { img, where -> fullDecode(img, where)?.let { throw FoundException(it, first.out?.labelText.orEmpty(), fi) } }) { stop.get() || cancelled() }
                            } finally { twoDTried[fi] = budgetNow() - tf }
                        }
                    }
                    for (fu in fs) await(fu)
                    log?.line("scan planner: 2D Code Order found nothing valid in ${System.currentTimeMillis() - t2} ms; on with the printed number")
                }
                if (first.top != null && first.confidence >= TEXT_FIRST_SHARE && sure >= TEXT_FIRST_SURE) {
                    textLater = order.drop(TEXT_FIRST)
                    log?.line("adaptive burst: ${first.top} ${(sure * 100).toInt()}% sure after $TEXT_FIRST frames: other ${textLater.size} frames read only if the barcode audit disagrees")
                } else readText(order.drop(TEXT_FIRST))
            } else readText(order)
            var afterText = checkpoint(results.size, results, work)
            if (plan) textSoFar = afterText.out
            checkpoints += afterText
            log?.line("stage 1 (printed number, ${results.size} frames, ${(System.currentTimeMillis() - t0) / 1000} s): ${afterText.top} ${(afterText.confidence * 100).toInt()}%")

            // Stage 2, the barcodes, sharpest frames first (the full-resolution photo early: its 2D
            // code is the only one big enough to read). The first is an audit run always: barcode
            // measurement checks every digit at once, so a confidently wrong text read is caught.
            // Then frame by frame while the answer isn't settled.
            val bOrder = (order.take(1) + largest + order.drop(1)).distinct()
                .filterIndexed { k, fi -> k < opt.barcodeFrames || fi in largest }
            var bDone = 0
            val bStart = budgetNow() // paused time (background Training Pass) doesn't make the phone look slow
            // The scan's time limit, also inside each frame's barcode work (the audit frame, batch 1, runs fully unless AUDIT_DEADLINE).
            val deadline = if (opt.timeBudgetMs >= Long.MAX_VALUE / 4) Long.MAX_VALUE else t0 + opt.timeBudgetMs
            var limit = bOrder.size
            // UPS Only Label: every photo's text says plain UPS (no USPS word, no dual-label 1Z), no barcode was read as a
            // USPS number and the printed-number read is nothing like one -> no barcode step; the UPS number is the result.
            if (UPS_ONLY && pendingFound.isEmpty() && (afterText.top?.startsWith("9") != true || afterText.confidence < 0.3) &&
                com.labelrescue.core.ups.UpsSigns.upsOnly(results.map { w -> w.labelText + "\n" + w.pages.joinToString("\n") { it.page.text } })) {
                upsOnlyStop = true; limit = 0
                log?.line("UPS only label: \"UPS GROUND\" and a printed 1Z, no USPS word on any photo, no dual-label 1Z -> no barcode step, no USPS number")
                progress("Finishing: UPS label, no USPS number on it", 96)
            }
            var k = 0
            confirmedByText(afterText.out)?.let { throw FoundException(it, afterText.out?.labelText.orEmpty(), order[0]) }
            offer(afterText)
            while (k < minOf(limit, bOrder.size)) {
                check()
                val todo = minOf(limit, bOrder.size)
                progress(
                    if (k == 0) "Step 2 of 2: checking barcodes (sharpest photo first, the slowest)"
                    else "Step 2 of 2: checking barcodes ($k of $todo photos)",
                    40 + 55 * k / todo,
                )
                // In parallel batches; the first batch is the audit frame alone.
                val batch = if (k == 0) bOrder.take(1) else bOrder.subList(k, minOf(limit, k + threads))
                // Settle Before Repair (off; owner decides): asked by the audit photo once its barcode readings are in. True =
                // they settle the answer at [SETTLE_SURE], so its Data Matrix Repair is left out (or stopped).
                var auditCp: Checkpoint? = null
                val settle: (() -> Boolean)? = if (!(plan && PLAN_SETTLE_FIRST && k == 0)) null else { ->
                    val early = checkpoint(results.size, results, work)
                    val sureNow = early.out?.let { o -> if (o.format == null) null else rankQuick(o)?.let { r -> Sureness.check(o, r) } } ?: 0.0
                    val sureText = afterText.out?.let { o -> if (o.format == null) null else rankQuick(o)?.let { r -> Sureness.check(o, r) } } ?: 0.0
                    (pendingFound.isEmpty() && early.top != null && early.top == afterText.top && early.confidence >= SETTLE_SURE && afterText.confidence >= SETTLE_SURE &&
                        sureNow >= SETTLE_SURE && sureText >= SETTLE_SURE).also {
                        if (it) { auditCp = early; log?.line("scan planner: the audit photo's barcode readings settle ${early.top} ${(sureNow * 100).toInt()}% sure: Data Matrix Repair left out (Settle Before Repair)") }
                    }
                }
                val fs = batch.map { fi ->
                    val w = byFrame[fi] ?: FrameWork(fi)
                    val rank = order.indexOf(fi)
                    pool.submit<Unit> { barcodeStage(w, work[fi], opt, rank, lite.get(), if (k == 0 && !AUDIT_DEADLINE) Long.MAX_VALUE else deadline, 0, if (k == 0) threads else 1, settle) { stop.get() || cancelled() } }
                }
                for (fu in fs) await(fu)
                k += batch.size; bDone += batch.size
                progress("Step 2 of 2: checking barcodes ($bDone of ${minOf(limit, bOrder.size)} photos)", 40 + 55 * bDone / minOf(limit, bOrder.size))
                if (k == 1 && bOrder.size > 1) {
                    // Adaptive, from the audit frame's time: a slow phone gets the lighter mode and fewer frames.
                    // (A 2D pass done first in the 2D Code Order still counts as the audit photo's time.)
                    val first = budgetNow() - bStart + (twoDTried[bOrder[0]]?.takeIf { twoDSkipped.contains(bOrder[0]) } ?: 0L)
                    val projected = first * ((bOrder.size - 1 + threads - 1) / threads)
                    if (projected > SLOW_BUDGET_MS) {
                        lite.set(true)
                        limit = (1 + (SLOW_BUDGET_MS / (first * 0.5) * threads).toInt()).coerceIn(minOf(bOrder.size, 2), bOrder.size)
                        log?.line("adaptive: audit frame's barcodes took $first ms (rest ~${projected / 1000} s): lighter mode, $limit of ${bOrder.size} frames")
                    } else log?.line("adaptive: audit frame's barcodes took $first ms (rest ~${projected / 1000} s): full mode")
                }
                // A barcode read once, which the printed number (read before any barcode work) confirms: done.
                confirmedByText(afterText.out)?.let { throw FoundException(it, afterText.out?.labelText.orEmpty(), order[0]) }
                var cp = auditCp ?: checkpoint(results.size, results, work)
                val dispute = cp.top?.let { t -> cp.out?.let { o -> Sureness.barcodeDispute(o, t) } }
                if (textLater.isNotEmpty() && !(cp.top != null && cp.top == afterText.top && cp.confidence >= STOP_CONFIDENCE && dispute == null)) {
                    if (dispute != null) log?.line("barcode dispute: the barcode stands for $dispute, the print for ${cp.top}: both pass the check digit")
                    log?.line("adaptive burst: barcode audit gives ${cp.top} ${(cp.confidence * 100).toInt()}%, not settled: reading the other ${textLater.size} frames")
                    readText(textLater); textLater = emptyList()
                    afterText = checkpoint(results.size, results, work)
                    if (plan) textSoFar = afterText.out
                    cp = afterText
                }
                checkpoints += cp
                offer(cp)
                val prev = checkpoints.getOrNull(checkpoints.size - 2)
                log?.line("stage 2 after $bDone barcode frames: ${cp.top} ${(cp.confidence * 100).toInt()}%")
                if (opt.giveUpWhenEmpty && cp.top == null && afterText.top == null && k >= minOf(bOrder.size, 1 + threads)) {
                    stoppedEarly = true
                    log?.line("nothing to read: no USPS candidate after $bDone barcode frames (${(System.currentTimeMillis() - t0) / 1000} s), giving up")
                    break
                }
                if (System.currentTimeMillis() - t0 > opt.timeBudgetMs) {
                    stoppedEarly = true
                    log?.line("time limit: answering after $bDone barcode frames (${(System.currentTimeMillis() - t0) / 1000} s)")
                    break
                }
                // Settled: the same number before and after the latest barcode frames, very sure.
                if (opt.earlyStop && prev != null && cp.top != null && cp.top == prev.top && cp.confidence >= STOP_CONFIDENCE) {
                    stoppedEarly = k < bOrder.size
                    log?.line("settled after $bDone barcode frames: ${cp.top} ${(cp.confidence * 100).toInt()}% (same before)")
                    progress("Answer settled: finishing", 96)
                    break
                }
            }
            // Label Corner Finder extra frame (WARP_FRAME): only when the answer isn't settled.
            val last = checkpoints.lastOrNull()
            if (WARP_FRAME && !upsOnlyStop && !opt.learnFromIntact && work.isNotEmpty() && (last?.top == null || last.confidence < 0.9) &&
                System.currentTimeMillis() < deadline) {
                val src = order.firstOrNull { isLargest(work[it]) } ?: order.first()
                val img = timed("label warp") {
                    runCatching {
                        val q = com.labelrescue.core.image.LabelCorners.find(work[src])
                            ?: if (LINE_MESH) com.labelrescue.core.image.LineMesh.find(work[src], { log?.line("label warp: printed line mesh on f$src: $it") }) else null
                        q?.let { com.labelrescue.core.image.LabelCorners.warp(work[src], it) }
                    }.getOrNull()
                }
                if (img == null) log?.line("label warp: no label outline${if (LINE_MESH) " or printed line mesh" else ""} found on f$src")
                else {
                    val fi = work.size
                    work = work + img
                    log?.line("label warp: f$src straightened to ${img.width}x${img.height}, read as extra frame f$fi")
                    progress("Reading the straightened label", 95)
                    val w = processFrame(fi, img, opt, collectPrivacy = false, rank = 0, lite = lite.get(), barcodes = false) { cancelled() }
                    results += w
                    barcodeStage(w, img, opt, 0, lite.get(), deadline) { cancelled() }
                    val cp = checkpoint(results.size, results, work)
                    checkpoints += cp
                    log?.line("after the straightened label: ${cp.top} ${(cp.confidence * 100).toInt()}% (was ${last?.top} ${((last?.confidence ?: 0.0) * 100).toInt()}%)")
                }
            }
        } catch (e: FoundException) {
            stop.set(true); pool.shutdownNow()
            return taken(e.found, e.labelText, e.frame)
        } finally {
            stop.set(true)
            pool.shutdownNow()
        }
        check()
        progress("Finishing: ranking the answers", 97)
        stats = stats.copy(
            variants = results.sumOf { it.variants }, ocrReads = results.sumOf { it.ocrReads },
            barcodeDecodes = stats.barcodeDecodes + results.sumOf { it.barcodeDecodes },
            barcodeMeasurements = results.sumOf { it.measurements },
        )
        val out = withUps((if (upsOnlyStop) RecoveryOutput.empty(results.joinToString("\n") { it.labelText }, stats, notes + "UPS label: no USPS tracking number on it.", log)
            .also { it.upsOnlyLabel = true } else combine(results, work, stats, t0, log, notes)).also { o ->
            // The number-line reads too: a UPS 1Z line is often read there and not in the page text.
            val lineText = results.flatMap { it.pages }.joinToString("\n") { it.page.text }
            for (u in UpsNumber.find(lineText, "printed text", allowCorrection = true)) upsFound.putIfAbsent(u.tracking, u)
            settleUpsContest(o.labelText + "\n" + lineText)
            ruleOutUps(o, o.labelText + "\n" + lineText)
            // Without any UPS sign on the label (UPS words, a UPS barcode or barcode area, a clean printed 1Z, the 9261 29
            // start), a "12..." read does not count as a "1Z..." read: only reads with a real Z do.
            val upsSigned = upsBarcode != null || upsFound.values.any { !it.corrected } || results.any { it.zones.ups != null } ||
                com.labelrescue.core.ups.UpsSigns.present(o.labelText + "\n" + lineText) ||
                com.labelrescue.core.ups.UpsSigns.uspsStart(runCatching { if (o.format != null) rankQuick(o)?.best?.tracking else null }.getOrNull())
            if (!upsSigned) {
                val loose = results.flatMap { it.pages }.sumOf { UpsBurstFusion.rawReads(it.page.text).size - UpsBurstFusion.rawReads(it.page.text, literalZ = true).size }
                if (loose > 0) log?.line("UPS reading: no UPS sign on this label; $loose reads starting \"12\" are not taken as 1Z numbers")
            }
            o.upsRaw = results.flatMap { it.pages }.flatMap { UpsBurstFusion.rawReads(it.page.text, literalZ = !upsSigned) }.take(300)
            // UPS Burst Fusion: no proven or clean printed read -> vote the 1Z line over the frames.
            if (UPS_FUSION && upsRuledOut == null && upsFound.values.none { !it.corrected && !it.source.contains("repair", true) }) {
                val reads = results.flatMap { it.pages }.groupBy { it.frame }.values
                    .map { ps -> ps.flatMap { UpsBurstFusion.rawReads(it.page.text, literalZ = !upsSigned) }.distinct() }.filter { it.size == 1 }.map { it[0] }
                UpsBurstFusion.fuse(reads)?.let { f ->
                    log?.line("UPS Burst Fusion: ${f.reads} frames -> ${f.number}${if (f.swapped) " (one contested swap)" else ""}")
                    upsFound.putIfAbsent(f.number, UpsNumber(f.number, "UPS Burst Fusion", corrected = f.swapped, measuredConfidence = f.confidence))
                }
            }
            // UPS Ranked Reading: nothing sure yet -> every raw 1Z read and the digit model's reads of the
            // package digits vote per position; the best numbers passing the check digit go to UPS.com.
            if (UpsRanker.ON && upsRuledOut == null && upsFound.values.none { it.confidence >= 0.9 }) {
                val pages = results.flatMap { it.pages }
                val reads = pages.flatMap { UpsBurstFusion.rawReads(it.page.text, literalZ = !upsSigned) }
                val digits = models.digits
                // The digit model's lines too only on a label with a UPS sign or a real 1Z read (their window is as loose as a "12" read).
                val votes = if (digits == null || (!upsSigned && reads.isEmpty())) emptyList() else pages.flatMap { pr ->
                    val frame = work.getOrNull(pr.frame) ?: return@flatMap emptyList()
                    pr.page.lines.mapNotNull { l ->
                        val cs = l.elements.flatMap { it.symbols }.filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
                        val s = UpsRanker.window(cs.map { it.text[0].uppercaseChar() }) ?: return@mapNotNull null
                        val m = 2
                        val boxes = (10 until 18).map { i -> pr.toFrame.mapRect(cs[s + i].box!!).takeIf { b -> !b.isEmpty && b.left >= m && b.top >= m && b.right <= frame.width - m && b.bottom <= frame.height - m } }
                        val blank = if (DigitGrid.BLANK_CELLS) DigitGrid.blankCells(frame, boxes) else emptySet()
                        boxes.mapIndexedNotNull { k, b -> b?.takeIf { k !in blank }?.let { (10 + k) to digits.classify(frame, it) } }.toMap().takeIf { it.isNotEmpty() }
                    }
                }.take(24)
                if (reads.isNotEmpty() || votes.isNotEmpty()) {
                    val ranked = timed("UPS ranked reading") { UpsRanker.rank(reads, votes) }
                    log?.line("UPS Ranked Reading: ${reads.size} raw reads, ${votes.size} digit-model lines -> " + ranked.joinToString { "${it.number} ${"%.0f".format(100 * it.share)}%" })
                    for (r in ranked.take(3)) upsFound.putIfAbsent(r.number, UpsNumber(r.number, "UPS Ranked Reading", corrected = true, measuredConfidence = r.confidence))
                }
            }
        o.upsLines = results.flatMap { it.pages }.flatMap { pr ->
            pr.page.lines.filter { it.text.replace(" ", "").contains("1Z", ignoreCase = true) }.map { l ->
                com.labelrescue.core.ups.UpsLine(pr.frame, l.elements.flatMap { it.symbols }
                    .filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
                    .map { it.text[0].uppercaseChar() to pr.toFrame.mapRect(it.box!!) })
            }
        }.filter { it.chars.size >= 18 }.take(8)
        })
        unconfirmed(out)?.let { (f, backed) ->
            // Not backed by the printed number: still the answer, but the app checks it on USPS.com first
            // (taken only under the auto-take rule, else the person is asked; owner, Dec 12).
            return done(f, out.labelText, 0).also { it.fullDecodeOnce = !backed }
        }
        if (!stoppedEarly && out.format != null) {
            val r = rankQuick(out)
            checkpoints += Checkpoint(results.size, r?.best?.tracking, r?.best?.confidence ?: 0.0)
        }
        out.framesUsed = results.size
        // The damaged barcode the partial decoder read (else the widest barcode-shaped area found).
        out.barcodeArea = out.partial?.let { p -> results.flatMap { it.evidence }.firstOrNull { it.ev === p.evidence } }?.let { le ->
            val ev = le.ev
            val x0 = ev.slotX.firstOrNull() ?: 0.0; val x1 = ev.slotX.lastOrNull() ?: 0.0
            val r = IntRect((x0 - 12 * ev.moduleWidth).toInt(), ev.yTop - 6, (x1 + 26 * ev.moduleWidth).toInt(), ev.yBottom + 6)
            Location(le.frame, le.toFrame.mapRect(r), Source.BARCODE_PARTIAL)
        } ?: results.firstOrNull()?.let { w -> mainBarcode(work[w.frame], w.zones)?.let { Location(w.frame, it, Source.BARCODE) } }
        out.framesStoppedEarly = stoppedEarly
        out.checkpoints = checkpoints
        log?.line("time by stage (summed over up to $MAX_WORKERS workers): ${stageTimes()}")
        DigitLocator.timeLine()?.let { log?.line(it) }
        if (measureStats.isNotEmpty()) log?.line("barcode measuring by pass/variant (calls, ms, readings): " +
            measureStats.entries.sortedByDescending { it.value[1] }.joinToString { "${it.key} ${it.value[0]}/${it.value[1]}/${it.value[2]}" } +
            if (MEASURE_DUP) "; pixel-identical repeats ${measureDups.get()}" else "")
        log?.line("checkpoints: " + checkpoints.joinToString { "${it.frames}f=${it.top} ${(it.confidence * 100).toInt()}%" })
        return out
    }

    private class Learned(
        val locations: Map<Int, Location>, val ocr: List<SlotDist?>, val reads: List<String>,
        val labelText: String, val privacy: List<IntRect>?,
        val lines: List<Pair<com.labelrescue.core.ocr.OcrLine, IntRect?>> = emptyList(),
        val numberLines: List<IntRect> = emptyList(),
    )

    /**
     * Learn mode: finds exactly which barcode on the intact label holds the USPS number (and which
     * the UPS 1Z number), by decoding each barcode-shaped area on its own, and measures where they
     * sit relative to the printed text. Those positions guide the search on damaged labels.
     */
    /**
     * Learn mode: the UPS MaxiCode (bullseye square) left of and above the 1Z line. Tries square
     * boxes of a few sizes across that area; the smallest box holding a bullseye wins.
     */
    private fun findMaxiCode(frame: GrayImage, upsLine: IntRect, bounds: IntRect): IntRect? {
        val h = maxOf(12, upsLine.height)
        for (side in listOf(6 * h, 8 * h, 10 * h, 12 * h)) {
            val step = maxOf(4, side / 4)
            var top = upsLine.top - side
            while (top >= upsLine.top - 14 * h) {
                var left = upsLine.left - upsLine.width / 4
                while (left <= upsLine.left + 6 * h) {
                    val box = IntRect(left, top, left + side, top + side).intersect(bounds)
                    if (!box.isEmpty && box.width >= side * 3 / 4 && box.height >= side * 3 / 4 &&
                        com.labelrescue.core.barcode.DataMatrixRescue.hasBullseye(frame, box)) return box
                    left += step
                }
                top -= step
            }
        }
        return null
    }

    private fun learnLayout(frame: GrayImage, p: ParsedNumber, l: Learned): List<com.labelrescue.core.usps.LayoutSample> {
        val anchors = com.labelrescue.core.usps.LabelZones.anchors(l.lines, l.numberLines)
        if (anchors.number == null && anchors.uspsLine == null && anchors.upsLine == null) {
            log?.line("layout: no printed anchors found, nothing learned"); return emptyList()
        }
        val bounds = IntRect(0, 0, frame.width, frame.height)
        var uspsBar: IntRect? = null; var upsBar: IntRect? = null
        for (r in BarcodeLocator.locate(frame, 8).filter { !it.vertical }) {
            if (uspsBar != null && (upsBar != null || anchors.upsLine == null)) break
            val box = r.rect.inflate(r.rect.width / 10 + 6, r.rect.height / 6 + 4).intersect(bounds)
            if (box.isEmpty) continue
            val crop = frame.crop(box)
            val texts = decoders.flatMap { d -> try { d.decode(crop) } catch (e: Exception) { emptyList() } }.map { it.text }
            if (uspsBar == null && texts.any { t -> ImpbParser.extractFromPayload(t).any { it.tracking == p.tracking } }) uspsBar = r.rect
            else if (upsBar == null && texts.any { t -> UpsNumber.find(t, "").isNotEmpty() }) upsBar = r.rect
        }
        val maxi = anchors.upsLine?.let { findMaxiCode(frame, it, bounds) }
        val samples = com.labelrescue.core.usps.LayoutSample.fromLabel(anchors, uspsBar, upsBar, com.labelrescue.core.usps.LayoutFamily.of(p.tracking) ?: p.mailerId ?: "", maxi)
        log?.line("layout: USPS barcode ${uspsBar ?: "not located"}, UPS barcode ${upsBar ?: "none"}, MaxiCode ${maxi ?: "none"}; anchors $anchors; learned ${samples.size} position(s)")
        return samples
    }

    /**
     * Reads the printed number of a label whose barcode decoded, aligned to the known number, and
     * keeps for each position the clearest box where OCR read exactly the known digit.
     */
    private fun learnIntact(fi: Int, frame: GrayImage, fmt: TrackingFormat, tracking: String): Learned {
        val tr = text ?: return Learned(emptyMap(), emptyList(), emptyList(), "", null)
        val known = tracking.mapIndexed { i, c -> SlotDist.known(c, if (fmt.isLetterPosition(i)) SlotDist.LETTERS else SlotDist.DIGITS) }
        val ref = OcrInterpreter.Reference(fmt, known)
        val obs = ArrayList<Observation>()
        val partial = ArrayList<Observation>()
        val privacyLines = ArrayList<Pair<com.labelrescue.core.ocr.OcrLine, IntRect?>>()
        val lineBoxes = ArrayList<IntRect>()
        var labelText = ""
        for (v in Variants.make(frame, null, Variants.Options(maxSide = 2000, rotations = emptyList(), includeThreshold = false), GRAY)) {
            val page = tr.recognize(v.image)
            labelText = page.text
            for (l in page.lines) privacyLines += l to l.box?.let { v.toFrame.mapRect(it) }
            obs += OcrInterpreter.interpret(page, v.toFrame, fi, v.name, Source.OCR, ref)
            partial += OcrInterpreter.partialReads(page, v.toFrame, fi, v.name, fmt, tracking)
            for (b in OcrInterpreter.numberLineBoxes(page)) lineBoxes += v.toFrame.mapRect(b)
        }
        for (lb in lineBoxes.take(2)) {
            val r = lb.inflate(lb.width / 12 + 6, lb.height + 4).intersect(IntRect(0, 0, frame.width, frame.height))
            if (r.isEmpty) continue
            for (v in Variants.make(frame, r, Variants.Options(maxSide = 2400, upscaleBelow = 1600, rotations = emptyList(), includeThreshold = false), GRAY_CLAHE)) {
                val pg = tr.recognize(v.image)
                obs += OcrInterpreter.interpret(pg, v.toFrame, fi, v.name, Source.OCR, ref)
                partial += OcrInterpreter.partialReads(pg, v.toFrame, fi, v.name, fmt, tracking)
            }
        }
        val same = obs.filter { it.format == fmt }
        val locations = HashMap<Int, Location>()
        for (i in tracking.indices) {
            var best: Observation? = null; var bestScore = 0.0
            for (o in same) {
                val b = o.boxes.getOrNull(i) ?: continue
                if (b.isEmpty || o.slots[i]?.best != tracking[i]) continue
                val sc = o.weight * o.boxQuality[i] * (o.slots[i]?.bestP ?: 0.0)
                if (sc > bestScore) { bestScore = sc; best = o }
            }
            if (best != null) locations[i] = Location(fi, best.boxes[i]!!, Source.OCR)
        }
        // Number line read only in chunks (label 0139): place the chunks' digits by matching them
        // into the proven number, for positions no whole-line read located.
        var partialObs: Observation? = null
        if (partial.isNotEmpty() && locations.size < tracking.length) {
            val slots = MutableList<SlotDist?>(fmt.length) { null }
            val boxes = MutableList<IntRect?>(fmt.length) { null }
            val quality = MutableList(fmt.length) { 0.0 }
            for (i in tracking.indices) {
                val o = partial.filter { it.boxes[i] != null }.maxByOrNull { it.weight } ?: continue
                slots[i] = o.slots[i]; boxes[i] = o.boxes[i]; quality[i] = o.boxQuality[i]
            }
            partialObs = Observation(Source.OCR, fmt, slots, 0.5, fi, "partial", boxes, quality)
            var added = 0
            for (i in tracking.indices) if (i !in locations) boxes[i]?.let { locations[i] = Location(fi, it, Source.OCR); added++ }
            log?.line("learn: partial reads placed $added more digit(s) (${partial.size} chunk(s))")
        }
        // Training crops from the digit grid (the barcode proved every digit, so every read box of
        // the right digit is an anchor).
        val gridSource = if (same.isEmpty()) listOfNotNull(partialObs) else same
        if (DIGIT_GRID) gridSource.sortedByDescending { o -> o.weight * o.boxes.indices.count { o.boxes[it] != null && o.slots[it]?.best == tracking[it] } }.firstOrNull()?.let { o ->
            DigitGrid.fit(frame, tracking.length, o.boxes, { log?.line("learn: no digit grid ($it); OCR boxes used") }) { i -> o.slots.getOrNull(i)?.best == tracking[i] }?.let { g0 ->
                // Learning only: the printed glyphs beat a straight grid on an angled or curved label.
                val g = if (SETTLE_GRID) DigitGrid.settle(frame, g0) { log?.line("learn: $it") }
                    else DigitGrid.refineByInk(frame, g0, why = { log?.line("learn: ink refine skipped: $it") })?.also { log?.line("learn: digit grid moved onto the printed digits") } ?: g0
                log?.line("learn: digit grid, pitch %.1f px".format(g[1].centerX - g[0].centerX))
                // Only digits OCR read as the barcode's digit become examples (a misread one may be
                // damaged print): their boxes move onto the grid.
                val inside = IntRect(0, 0, frame.width, frame.height)
                for (i in locations.keys.toList()) { val b = g[i].intersect(inside); if (!b.isEmpty) locations[i] = Location(fi, b, Source.OCR) }
            }
        }
        val reads = same.map { "${it.source}/${it.variant}=" + it.slots.joinToString("") { s -> s?.best?.toString() ?: "?" } }
        return Learned(locations, if (same.isNotEmpty()) Fusion.consensus(same, fmt) else emptyList(), reads, labelText,
            Redactor.blankBoxes(privacyLines, frame.width, frame.height), privacyLines, lineBoxes)
    }

    /** The widest barcode-shaped horizontal area in [frame] (padded a little), or null. */
    private fun mainBarcode(frame: GrayImage, zones: com.labelrescue.core.usps.LabelZones = com.labelrescue.core.usps.LabelZones.NONE): IntRect? {
        val area = frame.width.toDouble() * frame.height
        zones.usps?.let { u -> BarcodeLocator.locate(frame.crop(u), 6).filter { !it.vertical }.maxByOrNull { it.rect.width }?.let { return IntRect(u.left + it.rect.left, u.top + it.rect.top, u.left + it.rect.right, u.top + it.rect.bottom) } }
        return BarcodeLocator.locate(frame, 6).filter { r ->
            !zones.inUps(r.rect) && !r.vertical && r.rect.width * r.rect.height.toDouble() <= 0.25 * area && r.rect.width >= 1.4 * r.rect.height
        }.maxByOrNull { it.rect.width }?.rect
    }

    /**
     * The quick read (see [run]): the result if the printed number is clear, else null. Clear:
     * at least [QUICK_READS] OCR reads give exactly the same complete number, from 2+ frames, none
     * gives another complete number, the check digit holds, and the ranking agrees at 98%+.
     */
    private fun quickRead(work: List<GrayImage>, frames: List<Int>, opt: Options, stats: PipelineStats, t0: Long, notes: MutableList<String>): RecoveryOutput? {
        val t = System.currentTimeMillis()
        val pool = Executors.newFixedThreadPool(frames.size.coerceAtLeast(1))
        val results = try {
            frames.map { fi -> pool.submit<FrameWork> { processFrame(fi, work[fi], opt, collectPrivacy = fi == frames.first(), ocrOnly = true) { false } } }
                .map { it.get() }
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        } finally {
            pool.shutdownNow()
        }
        firstLookText = results.joinToString("\n") { it.labelText }
        val complete = results.flatMap { it.observations }.filter { it.source == Source.OCR && it.slots.all { s -> s != null && s.bestP >= 0.5 } }
        val byNumber = complete.groupBy { o -> o.format to o.slots.joinToString("") { it!!.best.toString() } }
        val (key, agreeing) = byNumber.maxByOrNull { it.value.size } ?: run { log?.line("quick read: no complete number read (${System.currentTimeMillis() - t} ms)"); return null }
        val (format, number) = key
        val parsed = ImpbParser.parse(number)
        val frameCount = agreeing.map { it.frame }.distinct().size
        val others = complete.size - agreeing.size
        val why = when {
            agreeing.size < QUICK_READS -> "only ${agreeing.size} reads agree"
            frameCount < minOf(2, frames.size) -> "reads from one frame only"
            others > 0 -> "$others reads give another number"
            parsed == null || !parsed.checkValid -> "check digit fails"
            format != TrackingFormat.S10 && parsed.channel !in ImpbParser.CHANNELS && format.trackingFormat != TrackingFormat.IMPB_20 -> "doesn't start like a USPS number"
            else -> null
        }
        if (why != null) {
            log?.line("quick read: $number not clear enough ($why), reading everything (${System.currentTimeMillis() - t} ms)")
            return null
        }
        val out = combine(results, work, stats, t0, log, notes)
        val ranked = if (out.format != null) rankQuick(out) else null
        // A dead print-head line through a printed digit makes every read of it wrong the same
        // way: agreement isn't enough there. The digit model (trained on dead lines) must agree.
        val unconfirmed = out.deadCrossed.filter { i -> out.perSource[Source.DIGIT_MODEL]?.getOrNull(i)?.let { it.best != number[i] || it.bestP < 0.6 } ?: true }
        if (unconfirmed.isNotEmpty()) {
            log?.line("quick read: $number, but dead print-head lines cross digits ${unconfirmed.joinToString { "${it + 1}" }} and the digit model doesn't confirm them: reading everything")
            return null
        }
        if (ranked?.best?.tracking != number || out.format != format) {
            log?.line("quick read: $number, but the ranking says ${ranked?.best?.tracking} ${((ranked?.best?.confidence ?: 0.0) * 100).toInt()}%: reading everything")
            return null
        }
        // Five or more identical complete reads from two frames, with the check digit holding:
        // each digit is at least 99% sure (a misread would have to repeat in every read and still
        // pass the check digit).
        out.slots = out.slots.mapIndexed { i, sd -> val c = number[i]; if (sd.p(c) >= QUICK_DIGIT) sd else SlotDist.likely(c, QUICK_DIGIT, sd.alphabet) }
        log?.line("quick read: printed number clear, ${agreeing.size} reads from $frameCount frames agree: $number (${System.currentTimeMillis() - t} ms); barcodes not needed")
        notes += "Printed number read clearly (${agreeing.size} reads agree); the barcode wasn't needed."
        out.framesUsed = results.size
        out.framesStoppedEarly = true
        out.checkpoints = listOf(Checkpoint(results.size, number, rankQuick(out)?.best?.confidence ?: 0.0))
        out.barcodeArea = results.firstOrNull()?.let { w -> mainBarcode(work[w.frame], w.zones)?.let { Location(w.frame, it, Source.BARCODE) } }
        return out
    }

    /** Ranked answer after the first [frames] processed frames (for early stop and the training report). */
    class Checkpoint(val frames: Int, val top: String?, val confidence: Double, internal val out: RecoveryOutput? = null,
                     val leaders: List<Pair<String, Double>> = emptyList())

    /** A mid-scan website check: the guesses (best first), their shares, and the ZIPs read on the label so far. */
    /** [ups]: the numbers are UPS 1Z numbers for ups.com (else USPS numbers for USPS.com). */
    class Leaders(val numbers: List<String>, val confidences: List<Double>, val zips: List<String>, val ups: Boolean = false)

    /**
     * What the combining step reads, as a fingerprint: every photo's reads, barcode readings, pages, label text, dead
     * print-head lines and zones (by identity), and the photos themselves. Equal fingerprints = nothing new came in.
     */
    private fun evidenceMark(results: List<FrameWork>, work: List<GrayImage>): List<Any?> {
        val m = ArrayList<Any?>(results.size * 8 + work.size + 1)
        m += work.size
        for (w in work) m += System.identityHashCode(w)
        for (r in results.toList()) {
            m += r.frame; m += r.observations.size; m += r.evidence.size; m += r.pages.size
            var h = 17L
            for (o in r.observations.toList()) h = h * 31 + System.identityHashCode(o)
            for (e in r.evidence.toList()) h = h * 31 + System.identityHashCode(e)
            for (pg in r.pages.toList()) h = h * 31 + System.identityHashCode(pg)
            m += h; m += r.labelText; m += System.identityHashCode(r.deadLines); m += r.deadBars; m += System.identityHashCode(r.zones)
        }
        return m
    }
    private val lastCheckpoint = java.util.concurrent.atomic.AtomicReference<Triple<List<Any?>, Checkpoint, List<Pair<String, Double>>>?>(null)

    private fun checkpoint(n: Int, results: List<FrameWork>, work: List<GrayImage>): Checkpoint {
        // Combine Once (LR_NO_COMBINE_ONCE=1 off): with nothing new since the last combining step, its result stands
        // (on the phone one combining step takes 2-7 s; the same evidence was combined again after a sure first look).
        val mark = if (COMBINE_ONCE) evidenceMark(results, work) else null
        if (mark != null) lastCheckpoint.get()?.let { (m, cp, top3) ->
            if (m == mark && cp.frames == n) {
                log?.line("combine once: nothing new since the last combining step, its result stands")
                cp.out?.let { emitLive(it, n, cp.top, cp.confidence, top3) }
                return cp
            }
        }
        return checkpointNow(n, results, work, mark)
    }

    private fun checkpointNow(n: Int, results: List<FrameWork>, work: List<GrayImage>, mark: List<Any?>?): Checkpoint {
        val out = combine(results.toList(), work, PipelineStats(), System.currentTimeMillis(), null, ArrayList())
        val r = if (out.format != null) rankQuick(out) else null
        val top3 = r?.candidates.orEmpty().take(3).map { it.tracking to it.confidence }
        emitLive(out, n, r?.best?.tracking, r?.best?.confidence ?: 0.0, top3)
        return Checkpoint(n, r?.best?.tracking, r?.best?.confidence ?: 0.0, out,
            r?.candidates.orEmpty().take(1).map { it.tracking to it.confidence }).also { if (mark != null) lastCheckpoint.set(Triple(mark, it, top3)) }
    }

    /** The app's ranking without the learned history prior (which the core doesn't have). */
    private fun rankQuick(out: RecoveryOutput) = runCatching {
        com.labelrescue.core.candidates.CandidateEngine(beam = 400, maxResults = 20).rank(
            out.format!!, out.slots,
            out.prior(com.labelrescue.core.candidates.HistoryStats.EMPTY),
            out.exactEvidence(),
        )
    }.getOrNull()

    /** Combines the evidence of [results] into one output. [log] null for a quiet checkpoint. */
    /** [f] over [items], side by side on every core when [on] (results in the items' order). */
    private fun <T, R> everyCore(items: List<T>, on: Boolean, f: (T) -> R): List<R> {
        val n = Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_WORKERS).coerceAtMost(items.size)
        if (!on || n < 2) return items.map(f)
        val pool = Executors.newFixedThreadPool(n)
        try {
            return items.map { pool.submit<R> { f(it) } }.map { it.get() }
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun combine(
        results: List<FrameWork>, work: List<GrayImage>, stats0: PipelineStats, t0: Long,
        log: DiagnosticLog?, notes: MutableList<String>,
    ): RecoveryOutput {
        var stats = stats0
        val observations = results.flatMap { it.observations }
        val evidence = results.flatMap { it.evidence }
        // Label text from every frame (distinct lines): one frame often misses the service banner.
        val labelText = results.flatMap { it.labelText.lines() }.map { it.trim() }.filter { it.isNotEmpty() }
            .distinct().joinToString("\n")

        val zipHints = if (!ZIP_HINT) emptyList() else synchronized(zipReads) { zipReads.map { it to 40.0 } } + com.labelrescue.core.usps.ServiceHints.zips(labelText).map { it to 4.0 }
        val partials = timed("barcode partial decode") { partialDecoder.decodeAll(evidence.map { it.ev }, zipHints) }
        log?.partials(partials)
        val oneZ = ONE_Z_26 && !Fusion.GROUND_SAVER.containsMatchIn(labelText) && results.none { it.zones.ups != null } && com.labelrescue.core.ups.UpsSigns.printedOneZ(labelText)
        if (oneZ) log?.line("1Z means 26: a printed 1Z number was read (no service words, no UPS area): the USPS number is taken as a SurePost / Ground Saver one")
        val groundSaver = Fusion.GROUND_SAVER.containsMatchIn(labelText) || results.any { it.zones.ups != null } || oneZ
        val votes = Fusion.formatScores(observations, partials, groundSaver)
        var format = Fusion.chooseFormat(observations, partials, groundSaver)
        log?.formatVote(votes, format)
        if (COMBINED_EVIDENCE && format != null && votes.size > 1) {
            val pick = CombinedEvidence.pickFormat(format, votes, observations, partials, labelText, stats)
            log?.line("combined evidence: " + pick.scores.entries.joinToString { "${it.key}=${"%.1f".format(it.value)} (${pick.best[it.key]})" } + " -> ${pick.format}")
            if (GS_KEEP_26 && groundSaver && format == TrackingFormat.IMPB_26 && pick.format == TrackingFormat.IMPB_22 && !Fusion.clearWhole22(observations))
                log?.line("ground saver keeps 26: Combined Evidence Search wanted 22 digits, no whole 22-digit number was read clearly twice")
            else format = pick.format
        }
        stats = stats.copy(ocrObservations = observations.size, millis = System.currentTimeMillis() - t0)
        if (format == null) {
            notes += "No tracking number found. Try cropping to the number, more light, or type the digits."
            return RecoveryOutput.empty(labelText, stats, notes, log)
        }
        var ocrObs = observations.filter { it.source == Source.OCR }
        var ocr2Obs = observations.filter { it.source == Source.OCR2 }
        // Printed digits a dead print-head line runs through: every read of them is wrong the same
        // way, so agreement there proves nothing (see [crossedDigits]).
        val crossed = crossedDigits(results, work, ocrObs, format)
        if (crossed.isNotEmpty()) log?.line("dead print-head lines cross printed digits at positions ${crossed.sorted().joinToString { "${it + 1}" }}: their reads count for less")
        fun clearSet(obs: List<Observation>) = Fusion.unanimous(obs, format) - crossed
        var ocr = soften(Fusion.consensus(ocrObs, format), crossed)
        var ocr2 = if (ocr2Obs.any { it.format == format }) soften(Fusion.consensus(ocr2Obs, format), crossed) else emptyList()
        // The barcode layout for this format that the printed digits agree with (a torn routed
        // barcode also fits a bare layout, shifted by the "420 ZIP" digits).
        val partial: PartialResult? = Fusion.partialFor(format, partials, ocr, ocrObs.map { o -> o.slots.joinToString("") { it?.best?.toString() ?: "?" } })
        var digitModel: List<SlotDist?> = emptyList()
        var slots = Fusion.fuse(format, ocr, partial, digitModel, ocr2, clearSet(ocrObs + ocr2Obs))
        // Re-align every OCR read against the fused evidence (twice): reads that dropped a digit
        // stop shifting the rest, and the consensus sharpens.
        val pages = results.flatMap { it.pages }
        var finalReads: List<String> = (ocrObs + ocr2Obs).filter { it.format == format }
            .map { "${it.source}/${it.variant}=" + it.slots.joinToString("") { s -> s?.best?.toString() ?: "?" } }
        // The barcode's digits can't be shifted, so when there is a barcode reading it alone is the
        // alignment reference on the first pass (the first fused result already contains the
        // shifted reads and would reinforce them).
        val barcodeRef = partial?.takeIf { it.structure.trackingFormat == format }?.trackingDigits
        if (pages.isNotEmpty()) for (pass in 1..2) {
            val refSlots = if (pass == 1 && barcodeRef != null) barcodeRef else slots
            val again = timed("re-alignment") { everyCore(pages, REALIGN_CORES) { pr ->
                val ref = OcrInterpreter.Reference(format, refSlots, xWeight = if (pr.source == Source.OCR2) 0.35 else 1.0)
                OcrInterpreter.interpret(pr.page, pr.toFrame, pr.frame, pr.variant, pr.source, ref)
            }.flatten() }
            ocrObs = again.filter { it.source == Source.OCR }
            ocr2Obs = again.filter { it.source == Source.OCR2 }
            timed("re-alignment fusing") {
                ocr = soften(Fusion.consensus(ocrObs, format), crossed)
                ocr2 = if (ocr2Obs.isNotEmpty()) soften(Fusion.consensus(ocr2Obs, format), crossed) else emptyList()
                slots = Fusion.fuse(format, ocr, partial, digitModel, ocr2, clearSet(ocrObs + ocr2Obs))
            }
            finalReads = again.map { "${it.source}/${it.variant}=" + it.slots.joinToString("") { s -> s?.best?.toString() ?: "?" } }
            log?.line("re-alignment pass $pass: " + finalReads.joinToString(" | "))
        }
        // Digit classifier (optional), on the re-aligned ML Kit glyph boxes only (first-pass boxes
        // can be shifted by a dropped digit), and only boxes fully inside the frame: a cut-off
        // digit at the edge gets classified as something confidently wrong.
        var strokes: Set<Int> = emptySet()
        val digits = models.digits
        if (digits != null && format != TrackingFormat.S10) {
            val perFrame = ocrObs.filter { it.format == format }.groupBy { it.frame }.entries.toList()
            val read = everyCore(perFrame, DIGIT_CORES && DigitLocator.TAP == null) { (fi, os) ->
                val said = ArrayList<String>()   // this photo's log lines, written out in photo order below
                val obs: Observation? = run {
                val frame = work.getOrNull(fi) ?: return@run null
                val o = os.maxBy { o -> o.weight * o.boxes.count { it != null } }
                val m = 2
                // Every digit's box from the label's digit grid (fitted to the clear digits), where it fits.
                DigitLocator.TAP?.invoke(fi, frame, o.boxes)
                val located = DigitLocator.located(frame, o.boxes, format.length, TrackingFormat.groups(format.length)) { said.add("digit locator f$fi: $it") }
                if (located != null) said.add("digit locator f$fi: %d of %d digits marked, gap %.2f".format(located.fit.places.count { it.mark >= 0.5 }, format.length, located.fit.gapRatio))
                val grid = located?.boxes ?: (if (DIGIT_GRID) DigitGrid.fit(frame, format.length, o.boxes, { said.add("digit model f$fi: no digit grid ($it)") }) { i -> (ocr.getOrNull(i)?.bestP ?: 0.0) >= 0.8 } else null)
                    ?.let { g -> if (!SHIFT_GRID) g else DigitGrid.shiftByGaps(frame, g, results.firstOrNull { it.frame == fi }?.deadLines.orEmpty()) { said.add("digit model f$fi: $it") } ?: g }
                if (grid != null) said.add("digit grid f$fi: pitch %.1f px".format(grid[1].centerX - grid[0].centerX))
                val boxes = (grid ?: o.boxes).map { b -> b?.takeIf { !it.isEmpty && it.left >= m && it.top >= m && it.right <= frame.width - m && it.bottom <= frame.height - m } }
                val found = boxes.map { b -> b?.let { com.labelrescue.core.ml.CharCrop.glyphAt(frame, it) } }
                val glyphs = distinctGlyphs(boxes, found)
                // A position whose glyph went to its neighbour has no glyph of its own to read: no vote.
                // A cell with no digit left (white band, worn print) gives no vote: the model would read noise.
                val blank = if (DigitGrid.BLANK_CELLS && grid != null) DigitGrid.blankCells(frame, boxes) else emptySet()
                val ds = boxes.mapIndexed { i, b -> b?.takeIf { i !in blank }?.takeIf { found[i] == null || glyphs[i] != null || System.getenv("LR_DEDUPE_RAW") != null }?.let { SlotDist(SlotDist.DIGITS, timed("digit model") { digits.classify(frame, it, glyphs[i]) }) } }
                // A frame whose reads mostly contradict clearly printed digits is reading noise
                // (a very faded photo comes out as runs of 4s and 9s): left out.
                val clear = ds.indices.filter { i -> ocr.getOrNull(i)?.let { it.bestP >= 0.9 } == true && ds[i] != null }
                val agree = clear.count { i -> ds[i]!!.best == ocr[i]!!.best }
                if (System.getenv("LR_NO_FRAMEFILTER") == null && clear.size >= 4 && agree < 0.5 * clear.size) { said.add("digit model: f$fi left out (agrees with $agree of ${clear.size} clear printed digits)"); return@run null }
                if (ds.count { it != null } >= format.length / 2) Observation(Source.DIGIT_MODEL, format, ds, 0.5, fi, "digit-model", o.boxes, o.boxQuality) else null
                }
                obs to said
            }
            if (log != null) for ((_, said) in read) for (l in said) log.line(l)
            val modelObs = read.mapNotNull { it.first }
            if (modelObs.isNotEmpty()) {
                digitModel = Fusion.consensus(modelObs, format)
                // A faded or half-erased 6, 8 or 9 leaves a vertical stroke that OCR reads as "1" (or
                // "7"), the same way in every read, so their agreement proves nothing. Where the digit
                // model (trained on damaged digits) doesn't see that stroke digit too, the OCR read
                // counts for less and the barcode and check digit decide.
                strokes = if (!STROKE_CHECK) emptySet() else ocr.indices.filter { i ->
                    val o = ocr[i] ?: return@filter false
                    val m = digitModel.getOrNull(i) ?: return@filter false
                    (o.best == '1' || o.best == '7') && m.best != o.best && i !in crossed
                }.toSet()
                if (strokes.isNotEmpty()) {
                    log?.line("printed 1/7 the digit model doesn't confirm at positions ${strokes.sorted().joinToString { "${it + 1}" }}: OCR counts for less there")
                    ocr = soften(ocr, strokes); ocr2 = soften(ocr2, strokes)
                }
                slots = Fusion.fuse(format, ocr, partial, digitModel, ocr2, clearSet(ocrObs + ocr2Obs) - strokes)
                log?.line("digit model: " + modelObs.joinToString(" | ") { "f${it.frame}=" + it.slots.joinToString("") { s -> s?.best?.toString() ?: "?" } })
            }
        }
        // Damaged digits against the clear digits on the same label (fading, half-erased strokes).
        var selfT: List<SlotDist?> = emptyList()
        if (SELF_TEMPLATES && format != TrackingFormat.S10) {
            val fusedNow = slots
            val anchorOf = { i: Int -> fusedNow[i].takeIf { it.bestP >= 0.97 && i !in crossed && i !in strokes && ocr.getOrNull(i)?.best == it.best }?.best }
            val perFrame = ocrObs.filter { it.format == format }.groupBy { it.frame }.mapNotNull { (fi, os) ->
                val frame = work.getOrNull(fi) ?: return@mapNotNull null
                val o = os.maxBy { o -> o.weight * o.boxes.count { it != null } }
                timed("self templates") { try { SelfTemplates.read(frame, format, o.boxes, anchorOf) } catch (e: Exception) { null } }
            }
            if (perFrame.isNotEmpty()) {
                selfT = List(format.length) { i ->
                    val rows = perFrame.mapNotNull { it.getOrNull(i) }
                    if (rows.isEmpty()) null else {
                        // Mean log probability over frames (one frame's view, not independent votes).
                        val l = DoubleArray(10) { d -> rows.sumOf { kotlin.math.ln(it[d].coerceAtLeast(1e-6)) } / rows.size }
                        val m = l.max(); SlotDist(SlotDist.DIGITS, DoubleArray(10) { kotlin.math.exp(l[it] - m) })
                    }
                }
                if (selfT.any { it != null }) {
                    slots = Fusion.fuse(format, ocr, partial, digitModel, ocr2, clearSet(ocrObs + ocr2Obs) - strokes, selfT)
                    log?.line("same-label templates: " + selfT.mapIndexed { i, s -> s?.let { "#${i + 1}=${it.best}:${(it.bestP * 100).toInt()}" } }.filterNotNull().joinToString(" "))
                }
            }
        }
        val perSource = HashMap<Source, List<SlotDist?>>()
        if (selfT.any { it != null }) perSource[Source.SELF_TEMPLATE] = selfT
        if (ocrObs.any { it.format == format }) perSource[Source.OCR] = ocr
        if (ocr2.isNotEmpty()) perSource[Source.OCR2] = ocr2
        if (digitModel.isNotEmpty()) perSource[Source.DIGIT_MODEL] = digitModel
        if (partial != null && partial.structure.trackingFormat == format) {
            perSource[Source.BARCODE_PARTIAL] = partial.trackingDigits
            notes += "Damaged barcode read as ${partial.structure.name}; ${partial.recovered.size} digits filled in or checked by the barcode checksums."
        }
        val locs0 = Fusion.locations(format, ocrObs + observations.filter { it.source == Source.OCR }, partial) { p, t -> barcodeLocation(p, t, evidence) }
        // The digit crops shown and saved: all from one frame's digit grid, when it fits.
        val locs = gridLocations(format, ocrObs.filter { it.format == format }, work, results, { i -> (ocr.getOrNull(i)?.bestP ?: 0.0) >= 0.8 }) ?: locs0
        val zip = partial?.zipDigits?.takeIf { z -> z.isNotEmpty() && z.all { it.bestP >= 0.5 } }?.joinToString("") { it.best.toString() }
        notes += "${ocrObs.count { it.format == format }} printed-number reads, ${evidence.size} barcode measurements" +
            (if (models.names.isNotEmpty()) "; models: ${models.names.joinToString()}" else "") + "."
        log?.line("barcode layout used: ${partial?.structure?.name ?: "none"}; zip=$zip (zip digits " +
            partial?.zipDigits.orEmpty().joinToString(" ") { "${it.best}:${(it.bestP * 100).toInt()}" } + ")")
        log?.positions(format, perSource, slots)
        log?.line("label service: ${com.labelrescue.core.usps.ServiceHints.explain(labelText)}; stats: $stats")
        com.labelrescue.core.ups.UpsSigns.which(labelText)?.let { log?.line("UPS sign in the label text: \"$it\"") }
        val pf = results.firstOrNull()?.frame ?: 0
        val privacy = results.firstOrNull()?.let { Redactor.blankBoxes(it.privacyLines, work[pf].width, work[pf].height) }
        log?.line("privacy: " + (privacy?.let { "${it.size} text areas whited out on frame ${pf + 1}" } ?: "no safe photo (no OCR line positions)"))
        return RecoveryOutput(format, slots, perSource, null, null, zip, labelText, partial, locs, stats, notes, log, finalReads, privacy, pf)
            .also { it.upsShippers = barcodeShippers() }
            .also { it.deadCrossed = crossed; it.suggestions = if (System.getenv("LR_NO_SUGGEST") == null) suggestions(format, partial, ocr, groundSaver) else emptyList() }
    }

    /**
     * Positions of the printed number crossed by a dead print-head line, in any frame. The lines
     * come from the barcode stage (the ruled lines around the barcode) or, if that didn't run
     * (the quick read), from the barcode just above the number line. A dead column runs the whole
     * label, so it's extended down through the number.
     */
    private fun crossedDigits(results: List<FrameWork>, work: List<GrayImage>, ocrObs: List<Observation>, format: TrackingFormat): Set<Int> {
        val out = HashSet<Int>()
        if (!DEAD_DIGITS) return out
        for (w in results) {
            val frame = work.getOrNull(w.frame) ?: continue
            val obs = ocrObs.filter { it.frame == w.frame && it.format == format }
            if (obs.isEmpty()) continue
            if (!w.deadChecked) {
                synchronized(w) {
                    if (!w.deadChecked) {
                        if (w.deadLines.isEmpty()) {
                            val line = obs.maxBy { o -> o.boxes.count { it != null } }.boxes.filterNotNull().filter { !it.isEmpty }.reduceOrNull { a, b -> a.union(b) }
                            if (line != null) deadLinesAbove(frame, line)?.let { (lines, bars) -> w.deadLines = lines; w.deadBars = bars }
                        }
                        w.deadChecked = true
                    }
                }
            }
            // A dead element is on the label, so it's in every photo at the same place on the barcode;
            // a gap one photo shows alone is noise (blur, a crop edge).
            val dead = confirmed(w, results)
            if (dead.isEmpty()) continue
            for (o in obs) for ((i, b) in o.boxes.withIndex()) {
                if (b == null || b.isEmpty) continue
                val cy = (b.top + b.bottom) / 2
                val inset = b.width * 0.12
                if (dead.any { ln -> val x = ln.xAt(cy); x + ln.width / 2.0 >= b.left + inset && x - ln.width / 2.0 <= b.right - inset }) out += i
            }
        }
        return out
    }

    /**
     * Whole numbers always worth ranking, whatever the fused digits say: the barcode's own best
     * reading, that reading with any one symbol (digit pair) left open, and the printed number as
     * OCR read it. On a faded label the barcode was right at 20 of 22 digits but the fused digits
     * (outvoted by misread print) never put its number in the list.
     */
    private fun suggestions(format: TrackingFormat, partial: PartialResult?, ocr: List<SlotDist?>, groundSaver: Boolean = false): List<Map<Int, Char>> {
        val out = ArrayList<Map<Int, Char>>()
        // UPS Ground Saver: every known USPS number on one starts 9261290 (UPS's USPS mailer
        // prefix), and its start is often the part that's lost. Tried with the rest as read.
        if (groundSaver && format == TrackingFormat.IMPB_26) {
            val pre = "9261290".withIndex().associate { (i, c) -> i to c }
            out += pre
            val read = ocr.mapIndexedNotNull { i, s2 -> s2?.takeIf { i >= 7 && it.bestP >= 0.5 }?.let { i to it.best } }.toMap()
            out += pre + read
        }
        val p = partial?.takeIf { it.structure.trackingFormat == format }
        if (p != null) {
            val best = p.trackingDigits.mapIndexed { i, s -> i to s.best }.toMap()
            out += best
            val bySlot = best.keys.groupBy { Fusion.slotForTrackingDigit(p.structure, it) }
            for ((_, pos) in bySlot) out += best - pos.toSet()
        }
        val read = ocr.mapIndexedNotNull { i, s -> s?.takeIf { it.bestP >= 0.5 }?.let { i to it.best } }.toMap()
        if (read.size >= format.length - 4) out += read
        return out
    }

    /**
     * The glyph each position's box points at, with no glyph used twice: a faded digit's box
     * snaps onto its neighbour's ink, and the neighbour was then read for both positions. Where
     * two positions land on the same glyph, the one whose box is centered nearer keeps it; the
     * other is read from its own box.
     */
    private fun distinctGlyphs(boxes: List<IntRect?>, found: List<IntRect?>): List<IntRect?> {
        val g = found.toMutableList()
        // Off: on the real labels the dedupe cost more than the duplicates did (both ways of
        // handling the losing position ranked the true number lower). Kept for comparison runs.
        if (System.getenv("LR_DEDUPE") == null) return g
        for (i in g.indices) for (j in i + 1 until g.size) {
            val a = g[i] ?: continue; val b = g[j] ?: continue
            val ov = a.intersect(b)
            if (ov.isEmpty || ov.width < 0.5 * minOf(a.width, b.width)) continue
            val di = abs(boxes[i]!!.centerX - a.centerX); val dj = abs(boxes[j]!!.centerX - b.centerX)
            if (di <= dj) g[j] = null else g[i] = null
        }
        return g
    }

    /** Dead columns from the barcode above a number line [line] (frame coordinates), with the bars' extent. */
    private fun deadLinesAbove(frame: GrayImage, line: IntRect): Pair<List<DeadLines.Line>, Pair<Int, Int>>? {
        val lw = line.width
        val area = IntRect(line.left - lw / 6, line.top - (lw * 0.45).toInt(), line.right + lw / 6, line.top).intersect(IntRect(0, 0, frame.width, frame.height))
        if (area.isEmpty) return null
        val b = BarcodeBounds.find(frame, area) ?: return null
        return DeadLines.find(frame, IntRect(b.barsLeft, b.rect.top, b.barsRight, b.rect.bottom)).lines to (b.barsLeft to b.barsRight)
    }

    /** [w]'s dead lines that another frame also shows, at the same place relative to the bars. */
    private fun confirmed(w: FrameWork, results: List<FrameWork>): List<DeadLines.Line> {
        val bars = w.deadBars ?: return emptyList()
        fun rel(ln: DeadLines.Line, b: Pair<Int, Int>) = (ln.x0 - b.first) / (b.second - b.first).coerceAtLeast(1)
        val others = results.filter { it !== w && it.deadBars != null && it.deadLines.isNotEmpty() }
        val tol = max(0.004, 2.5 / (bars.second - bars.first).coerceAtLeast(1))
        return w.deadLines.filter { ln -> others.any { o -> o.deadLines.any { abs(rel(it, o.deadBars!!) - rel(ln, bars)) <= tol } } }
    }

    /**
     * Flattens OCR distributions at [crossed] positions (square root of each probability): the read
     * stays the favourite, but no longer outweighs the barcode or the digit model.
     */
    private fun soften(slots: List<SlotDist?>, crossed: Set<Int>): List<SlotDist?> {
        if (crossed.isEmpty()) return slots
        return slots.mapIndexed { i, sd -> if (sd == null || i !in crossed) sd else SlotDist(sd.alphabet, DoubleArray(sd.probs.size) { kotlin.math.sqrt(sd.probs[it]) }) }
    }

    private val restorer: ((GrayImage) -> GrayImage)? = models.restore?.let { m -> { img: GrayImage -> m.restore(img) } }

    /** All layers on one frame. Throws [FoundException] on a verified full decode. */
    /**
     * [rank] is the frame's place in the sharpest-first order. [lite]: the lighter mode for slow
     * phones (no tilted variants, fewer image variants, the second OCR on the two main ones only).
     */
    private fun processFrame(
        fi: Int, frame: GrayImage, opt: Options, collectPrivacy: Boolean, rank: Int = 0, lite: Boolean = false,
        /** The quick read: the printed number only (no barcodes, no second OCR, a few image variants). */
        ocrOnly: Boolean = false,
        /** False: the text stage (every text layer, no barcode work; see [barcodeStage]). */
        barcodes: Boolean = true,
        stopped: () -> Boolean,
    ): FrameWork {
        val w = FrameWork(fi)
        fun check() { if (stopped()) throw CancelledException() }
        fun full(img: GrayImage, where: String) {
            w.barcodeDecodes += decoders.size
            fullDecode(img, where)?.let { throw FoundException(it, w.labelText, fi) }
            upsStopCheck()
        }

        // OCR: whole frame first, to find the number line and the label text.
        val numberRegion = opt.numberCrop?.toPixels(frame.width, frame.height)
        val lineBoxes = ArrayList<IntRect>()
        val lineScore = HashMap<IntRect, Int>()
        val grayLines = ArrayList<Pair<com.labelrescue.core.ocr.OcrLine, IntRect?>>()
        if (text != null) {
            val ocrBase = Variants.make(frame, numberRegion, Variants.Options(maxSide = 2000, rotations = emptyList(), includeThreshold = false), GRAY_CLAHE)
            var grayBoxes: List<IntRect>? = null
            var grayHasLine = false
            for (v in ocrBase) {
                check()
                val tag = "full ${v.name} $numberRegion"
                val pp = paddlePage
                val shared = SHARED_BOXES && pp != null && !(READ_CACHE && readCache.containsKey(ReadKey(frame, tag)))
                val gb = grayBoxes
                val page = when {
                    shared && v.name == "gray" -> cachedRead(frame, tag, w) {
                        timed("text reading") { pp!!.detect(v.image).also { grayBoxes = it }.let { pp.readBoxes(v.image, it) } } }
                    shared && v.name == "clahe" && gb != null && grayHasLine -> cachedRead(frame, "$tag gray boxes", w) {
                        log?.line("f$fi CLAHE page read on the gray page's ${gb.size} line boxes (shared boxes)")
                        timed("text reading") { pp!!.readBoxes(v.image, gb) } }
                    else -> cachedRead(frame, tag, w) { text.recognize(v.image) }
                }
                if (v.name == "gray") grayHasLine = OcrInterpreter.numberLineBoxes(page).isNotEmpty()
                w.variants++
                if (v.name == "gray") {
                    w.labelText = page.text; log?.line("f$fi label text:\n" + page.text)
                    for (l in page.lines) grayLines += l to l.box?.let { v.toFrame.mapRect(it) }
                }
                if (collectPrivacy) for (l in page.lines) w.privacyLines += l to l.box?.let { v.toFrame.mapRect(it) }
                val obs = OcrInterpreter.interpret(page, v.toFrame, fi, v.name)
                w.observations += obs
                w.pages += PageRec(page, v.toFrame, fi, v.name, Source.OCR)
                noteUps(page.text)
                log?.ocr(fi, "ML Kit full ${v.name}", page, obs)
                for ((b, sc) in OcrInterpreter.numberLinesScored(page)) { val fb = v.toFrame.mapRect(b); lineBoxes += fb; lineScore[fb] = maxOf(sc, lineScore[fb] ?: 0) }
            }
        }

        // Region detector (optional): barcode, number text, ZIPs and service banner.
        val detected = if (models.regions != null && opt.barcodeCrop == null) models.regions.detect(frame) else emptyList()
        for (d in detected.filter { it.kind == DetectedRegion.Kind.TRACKING_TEXT }.take(2)) lineBoxes += d.box
        if (text != null) {
            // Re-read the ZIP and service banner areas zoomed in, for the label context.
            val extra = StringBuilder()
            for (d in detected.filter { it.kind == DetectedRegion.Kind.ZIP || it.kind == DetectedRegion.Kind.SERVICE_BANNER }.take(4)) {
                val r = d.box.inflate(d.box.width / 10 + 4, d.box.height / 3 + 4).intersect(IntRect(0, 0, frame.width, frame.height))
                if (r.isEmpty) continue
                val crop = frame.crop(r).let { if (it.height < 60) it.scaledBy(2.0) else it }
                extra.append('\n').append(text.recognize(crop).text)
                w.ocrReads++
            }
            if (extra.isNotEmpty()) w.labelText += extra.toString()
        }

        if (ocrOnly || !barcodes) {
            val z = com.labelrescue.core.usps.LabelZones.find(grayLines, lineBoxes, frame.width, frame.height, opt.layout)
            lineBoxes.removeAll { z.centerInUps(it) }
            w.zones = z
        }
        w.grayLines = grayLines; w.lineBoxes = lineBoxes; w.detected = detected
        if (!ocrOnly && barcodes && (rank < opt.barcodeFrames || isLargest(frame))) barcodeWork(fi, frame, opt, w, grayLines, lineBoxes, detected, rank, lite, ::check, ::full, stopped = stopped)
        else if (!ocrOnly && barcodes) log?.line("f$fi barcode work skipped (not among the ${opt.barcodeFrames} sharpest frames)")

        // OCR again, zoomed onto the number line, with every variant (and the second engine).
        if (text != null || text2 != null) {
            // Number Line Picker: the two lines that look most like a tracking number get the close
            // re-read (an order ID or reference line printed above it used to take both places).
            val picked = if (LINE_PICK) lineBoxes.sortedByDescending { lineScore[it] ?: 0 } else lineBoxes
            if (LINE_PICK && picked.take(2) != lineBoxes.take(2)) log?.line("f$fi number line picker: re-reading the lines that look like a tracking number (scores ${picked.take(2).joinToString { "${lineScore[it] ?: 0}" }}), not the first two of ${lineBoxes.size}")
            val lines = (picked.map { it.inflate(it.width / 12 + 6, it.height + 4) } + listOfNotNull(numberRegion)).take(CLOSE_LINES)
            for (lr in lines) {
                val r = lr.intersect(IntRect(0, 0, frame.width, frame.height))
                if (r.isEmpty) continue
                val lineVariants = Variants.make(frame, r, Variants.Options(maxSide = 2400, upscaleBelow = 1600, rotations = if (lite || ocrOnly) emptyList() else listOf(-2.0, 2.0), restore = if (lite || ocrOnly) null else restorer, only = lineOnly(lite, ocrOnly)))
                    .filter { !lite || it.name in LITE_VARIANTS }
                    .filter { !ocrOnly || it.name in QUICK_VARIANTS }
                    .let { vs -> if (LINE_STOP) vs.sortedBy { v -> LINE_FIRST.indexOf(v.name).let { if (it < 0) 99 else it } } else vs }
                val lineStart = w.observations.size
                for (v in lineVariants) {
                    check()
                    if (LINE_STOP && opt.earlyStop && !lite && !ocrOnly && v.name !in LINE_FIRST &&
                        lineSettled(w.observations.subList(lineStart, w.observations.size))) {
                        log?.line("f$fi number line settled: other variants skipped")
                        break
                    }
                    w.variants++
                    if (text != null) {
                        val page = cachedRead(frame, "line ${v.name} $r", w) { text.recognize(v.image) }
                        val obs = OcrInterpreter.interpret(page, v.toFrame, fi, v.name)
                        w.observations += obs
                        w.pages += PageRec(page, v.toFrame, fi, v.name, Source.OCR)
                        noteUps(page.text)
                        log?.ocr(fi, "ML Kit line ${v.name}", page, obs)
                    }
                    // The second OCR (the slower one): every variant normally (on a close call each
                    // one counts: a real label flipped when some were dropped), only the two main
                    // ones in the lighter mode for slow phones, none in the quick read.
                    if (text2 != null && !ocrOnly && (!lite || v.name == "gray" || v.name == "clahe")) {
                        val page = text2.recognize(v.image)
                        w.ocrReads++
                        val obs = OcrInterpreter.interpret(page, v.toFrame, fi, "paddle-${v.name}", Source.OCR2)
                        w.observations += obs
                        w.pages += PageRec(page, v.toFrame, fi, "paddle-${v.name}", Source.OCR2)
                        noteUps(page.text)
                        log?.ocr(fi, "PaddleOCR line ${v.name}", page, obs)
                    }
                }
            }
            // The barcode as a ruler (Dec 7, owner: labels over a box corner): the strip under each barcode's bars,
            // flattened, read as one line. Its map back to the frame is only approximate, so its reads carry no
            // digit boxes (no Digit Crops from it). Off unless FLATTEN (keep-or-drop on the PC first).
            // A fallback (owner, Dec 16): only on a frame whose number line wasn't read whole by the normal reads.
            val lineWhole = w.observations.any { o -> (o.source == Source.OCR || o.source == Source.OCR2) && o.slots.all { it != null } }
            if (FLATTEN && !ocrOnly && !lineWhole) for (reg in com.labelrescue.core.barcode.BarcodeLocator.locate(frame).filter { !it.vertical }.take(2)) {
                check()
                val strip = timed("flattened number line") { com.labelrescue.core.image.BarcodeFlatten.numberStrip(frame, reg.rect) } ?: continue
                val img = if (strip.image.height < 64) strip.image.scaledBy(64.0 / strip.image.height) else strip.image
                val back = Affine(strip.image.width.toDouble() / img.width, 0.0, 0.0, 0.0, strip.image.height.toDouble() / img.height, 0.0).then(strip.toFrame)
                for ((engine, src, tag) in listOfNotNull(text?.let { Triple(it, Source.OCR, "flat") }, text2?.let { Triple(it, Source.OCR2, "paddle-flat") })) {
                    val page = engine.recognize(img)
                    w.ocrReads++
                    val obs = OcrInterpreter.interpret(page, back, fi, tag, src).map { o -> Observation(o.source, o.format, o.slots, o.weight, o.frame, o.variant) }
                    w.observations += obs
                    log?.ocr(fi, "flattened number line ($tag)", page, obs)
                }
            }
        }

        return w
    }

    /** The barcode stage for a frame the text stage read ([w], filled further). */
    private fun barcodeStage(w: FrameWork, frame: GrayImage, opt: Options, rank: Int, lite: Boolean, deadline: Long, part: Int = 0, cores: Int = 1, settle: (() -> Boolean)? = null, stopped: () -> Boolean) {
        fun check() { if (stopped()) throw CancelledException() }
        fun full(img: GrayImage, where: String) {
            synchronized(w) { w.barcodeDecodes += decoders.size }
            fullDecode(img, where)?.let { throw FoundException(it, w.labelText, w.frame) }
            // Scan Planner: a read the printed number already confirms is taken now, not after this photo's whole barcode work.
            if (PLAN && PLAN_CONFIRM_NOW && pendingFound.isNotEmpty()) textSoFar?.let { confirmedByText(it) }?.let { throw FoundException(it, textSoFar?.labelText.orEmpty(), w.frame) }
            upsStopCheck()
        }
        // part 0: everything; 1: all but the 2D pass; 2: the 2D pass alone (Scan Planner: settle check in between).
        if (part == 2) twoDOnce(w.frame, frame, opt, w, rank, lite, deadline, ::check, ::full, stopped)
        else barcodeWork(w.frame, frame, opt, w, w.grayLines, w.lineBoxes, w.detected, rank, lite, ::check, ::full, deadline, stopped, twoD = part == 0, cores = cores, settle = settle)
    }

    /** The barcode layers of [processFrame]: located areas, partial measurements, 2D codes. */
    private fun barcodeWork(
        fi: Int, frame: GrayImage, opt: Options, w: FrameWork,
        grayLines: List<Pair<com.labelrescue.core.ocr.OcrLine, IntRect?>>, lineBoxes: MutableList<IntRect>,
        detected: List<DetectedRegion>, rank: Int, lite: Boolean,
        check: () -> Unit, full: (GrayImage, String) -> Unit,
        deadline: Long = Long.MAX_VALUE, stopped: () -> Boolean = { false }, twoD: Boolean = true,
        /** Scan Planner: only find the barcode areas and the dead print-head columns at the bars (nothing is read). */
        discoverOnly: Boolean = false,
        /** All-Core Barcode Step: more than 1 = this photo's areas (and its 2D pass) side by side on that many threads. */
        cores: Int = 1,
        /** Settle Before Repair: asked once the areas are read; true = the 2D pass is left out (stopped when it runs beside them). */
        settle: (() -> Boolean)? = null,
    ) {
        // The scan's time limit (User Mode): past it, the frame's remaining barcode work is skipped.
        // The loop only checked it between batches, so one batch could run for minutes (Dec 11: 305 s).
        fun late() = System.currentTimeMillis() > deadline
        // Where the barcodes are, from the printed text: the USPS barcode between "USPS TRACKING #"
        // and the number, the UPS one under "TRACKING #: 1Z…" (left out: it isn't the USPS number).
        val zones = if (opt.barcodeCrop == null) com.labelrescue.core.usps.LabelZones.find(grayLines, lineBoxes, frame.width, frame.height, opt.layout)
        else com.labelrescue.core.usps.LabelZones.NONE
        w.zones = zones
        if (zones.usps != null && !zones.learned) uprightSeen = true
        // The UPS "TRACKING #: 1Z…" line has enough digits to pass for the number line: drop it.
        lineBoxes.removeAll { zones.centerInUps(it) }
        if (zones.ups != null || zones.usps != null || zones.fedex != null) log?.line("f$fi label layout${if (zones.learned) " (learned)" else ""}: USPS barcode area ${zones.usps ?: "?"}, UPS barcode area ${zones.ups ?: "none"}" + (zones.fedex?.let { ", FedEx block $it (left out)" } ?: ""))

        // Barcode regions: user crop, the USPS barcode area, detected/located barcodes, the area above
        // the number line, the whole frame.
        val regions = ArrayList<Pair<IntRect, Boolean>>()
        opt.barcodeCrop?.let { regions += it.toPixels(frame.width, frame.height) to false }
        zones.usps?.let { regions += it to false }
        for (d in detected.filter { it.kind == DetectedRegion.Kind.BARCODE }.take(2)) {
            val b = d.box
            regions += b.inflate(b.width / 8 + 8, b.height / 4 + 4) to (b.height > b.width * 1.5)
        }
        if (opt.barcodeCrop == null) {
            for (r in BarcodeLocator.locate(frame)) regions += r.rect to r.vertical
            lineBoxes.firstOrNull()?.let { lb ->
                val lw = lb.width
                regions += IntRect(lb.left - lw / 6, lb.top - (lw * 0.45).toInt(), lb.right + lw / 6, lb.top + lb.height / 3) to false
            }
        }
        regions += IntRect(0, 0, frame.width, frame.height) to false
        val chosenRegions = dedupe(regions, frame)
        log?.line("f$fi barcode regions: " + chosenRegions.joinToString { "${it.first}${if (it.second) " vertical" else ""}" } +
            (if (detected.isNotEmpty()) "; detector: " + detected.joinToString { "${it.kind}@${it.box}" } else ""))
        val droppedUps = java.util.concurrent.atomic.AtomicInteger()
        val droppedElsewhere = java.util.concurrent.atomic.AtomicInteger()
        val droppedBackwards = java.util.concurrent.atomic.AtomicInteger()
        // USPS Barcode Area Only: the text-placed USPS barcode area (a quarter taller), when a located barcode area's middle lies in it.
        val uspsOnly: IntRect? = zones.usps?.takeIf { USPS_AREA_ONLY }?.let { u ->
            val m = u.height / 4; val z = IntRect(u.left, u.top - m, u.right, u.bottom + m)
            z.takeIf { chosenRegions.any { (r, _) -> !(r.width == frame.width && r.height == frame.height) && (r.left + r.right) / 2 in z.left..z.right && (r.top + r.bottom) / 2 in z.top..z.bottom } }
        }
        var areas = 0
        // One area's readings, kept apart until they are put with the photo's evidence in area order.
        class AreaOut { val evidence = ArrayList<LocatedEvidence>(); val ups = ArrayList<com.labelrescue.core.barcode.SymbolEvidence>() }
        fun AreaOut.flush() { w.evidence += evidence; upsEvidence += ups; evidence.clear(); ups.clear() }
        fun read(img: GrayImage, outer: Affine, rect: IntRect, whole: Boolean, tag: String, dead: List<DeadLines.Line> = emptyList(), area: Int, out: AreaOut, check: () -> Unit) {
            // Only an area reaching the UPS block can give a UPS reading (each one is kept only if
            // its middle is inside the block): elsewhere measuring the UPS barcode is wasted time
            // (9.5 s on a dual label, Dec 15). A margin covers the +-3 degree turns.
            val nearUps = zones.ups != null && rect.inflate(rect.width / 10 + 8, rect.height / 10 + 8).let { r -> listOfNotNull(zones.ups, zones.fedex, zones.upsSort).any { u -> !u.intersect(r).isEmpty } }
            val vs = Variants.make(img, null, Variants.Options(maxSide = 2400, upscaleBelow = 900, rotations = if (lite) emptyList() else listOf(-3.0, 3.0), restore = if (whole || lite) null else restorer, only = barcodeOnly(whole, lite)))
                .filter { !whole || it.name == "gray" || it.name == "clahe" }
                .filter { !lite || it.name in LITE_VARIANTS }
            for ((k, v) in vs.withIndex()) {
                check()
                if (late()) break
                synchronized(w) { w.variants++ }
                emitStep2(fi, area, areas, k + 1, vs.size, v.name, v.image)
                full(v.image, "frame ${fi + 1} $tag${v.name}")
                val toFrame = v.toFrame.then(outer)
                // Dead print-head columns, if found, are read as unknown rather than white.
                val tm = System.nanoTime()
                val ms = if (!BARCODE_SOLVER) emptyList() else timed("barcode measuring") {
                    if (dead.isEmpty()) partialDecoder.measure(v.image)
                    else partialDecoder.measure(v.image) { x, y -> DeadLines.covers(dead, toFrame.mapX(x + 0.5, y + 0.5).toInt(), toFrame.mapY(x + 0.5, y + 0.5).toInt(), MASK_BLUR) }
                }
                if (BARCODE_SOLVER) {
                    val st = measureStats.getOrPut("${tag.trim().ifEmpty { "region" }}/${v.name}") { LongArray(3) }
                    synchronized(st) { st[0]++; st[1] += (System.nanoTime() - tm) / 1_000_000; st[2] += ms.size }
                    if (MEASURE_DUP && !measureSeen.add(fi to pixelHash(v.image, dead.size))) measureDups.incrementAndGet()
                }
                log?.measurements(fi, "$rect $tag${v.name}", ms)
                if (BARCODE_SOLVER && UPS_REPAIR && zones.ups != null && nearUps) for (ev in timed("UPS barcode measuring") { partialDecoder.measureUps(v.image) }) {
                    val x0 = ev.slotX.firstOrNull() ?: 0.0; val x1 = ev.slotX.lastOrNull() ?: 0.0
                    if (zones.centerInUps(toFrame.mapRect(IntRect(x0.toInt(), ev.yTop, x1.toInt() + 1, ev.yBottom + 1)))) out.ups += ev
                }
                for (ev in ms) {
                    val t = toFrame
                    if (zones.ups != null) {
                        val x0 = ev.slotX.firstOrNull() ?: 0.0; val x1 = ev.slotX.lastOrNull() ?: 0.0
                        if (zones.centerInUps(t.mapRect(IntRect(x0.toInt(), ev.yTop, x1.toInt() + 1, ev.yBottom + 1)))) { droppedUps.incrementAndGet(); continue }
                    }
                    if (uspsOnly != null) {
                        val x0 = ev.slotX.firstOrNull() ?: 0.0; val x1 = ev.slotX.lastOrNull() ?: 0.0
                        val er = t.mapRect(IntRect(x0.toInt(), ev.yTop, x1.toInt() + 1, ev.yBottom + 1))
                        val cy = (er.top + er.bottom) / 2; val cx = (er.left + er.right) / 2
                        if (cy !in uspsOnly.top..uspsOnly.bottom || cx !in uspsOnly.left..uspsOnly.right) { droppedElsewhere.incrementAndGet(); continue }
                    }
                    // Upright Bars: the label's own text placed the USPS barcode area on this photo, so the photo is upright and
                    // a barcode cannot run right to left; a reading measured backwards is noise (exam photo 0254).
                    if (UPRIGHT_BARS && ev.reversed && ((zones.usps != null && !zones.learned) || uprightSeen)) { droppedBackwards.incrementAndGet(); continue }
                    out.evidence += LocatedEvidence(ev, fi, t)
                }
                synchronized(w) { w.measurements++ }
            }
        }
        // First the barcodes' own extent, quiet zones cleaned: located areas often reach the box's
        // or label's edges, and the damaged-barcode decoder anchors on where the bars start and
        // stop (a real label with dead print-head lines read fully only from such a crop).
        val bars = ArrayList<BarcodeBounds.Bounds>()
        for ((rect, vertical) in chosenRegions) {
            if (vertical || zones.inUps(rect)) continue
            val b = BarcodeBounds.find(frame, rect) ?: continue
            // Only where the area is much bigger than the barcode (a whole label, box edges): an area
            // already tight around it gives the same reading, and a second one only double-counts.
            if (rect.width < b.rect.width * 1.2 && rect.height < b.rect.height * 1.5) continue
            if (zones.inUps(b.rect) || bars.any { o -> val i = o.rect.intersect(b.rect); !i.isEmpty && i.width.toLong() * i.height > 0.8 * b.rect.width.toLong() * b.rect.height }) continue
            bars += b
            if (bars.size >= 2) break
        }
        areas = bars.size + chosenRegions.size
        fun discover(b: BarcodeBounds.Bounds): DeadLines.Found {
            val dead = DeadLines.find(frame, IntRect(b.barsLeft, b.rect.top, b.barsRight, b.rect.bottom))
            log?.line("f$fi barcode bars ${b.barsLeft}..${b.barsRight} in ${b.rect}" + if (dead.lines.isNotEmpty()) "; ${dead.lines.size} dead print-head columns at x " + dead.lines.joinToString { "%.0f(%d px)".format(it.x0, it.width) } else "")
            if (dead.lines.isNotEmpty() && w.deadLines.isEmpty()) { w.deadLines = dead.lines; w.deadBars = b.barsLeft to b.barsRight }
            return dead
        }
        // Every area's work as a job, in the old order (bars first, then the areas).
        val side = cores > 1 && !discoverOnly && ALL_CORES
        // Side by side: the dead print-head columns of every bar first, in order (the 2D pass and the first-found rule need them).
        val deadOf = if (side) bars.associateWith { discover(it) } else emptyMap()
        val jobs = ArrayList<(AreaOut, () -> Unit) -> Unit>()
        for ((n, b) in bars.withIndex()) jobs += { out, chk ->
            chk()
            if (!late()) {
                val dead = deadOf[b] ?: discover(b)
                // Only lines seen in the ruled lines both above and below: one line alone can have breaks.
                if (!discoverOnly) read(BarcodeBounds.cleanCrop(frame, b), Affine.translate(b.rect.left.toDouble(), b.rect.top.toDouble()), b.rect, false, "bars ", if (DEAD_MASK && dead.bands == 2) dead.lines else emptyList(), n + 1, out, chk)
            }
        }
        if (!discoverOnly) for ((n, region) in chosenRegions.withIndex()) jobs += { out, chk ->
            val (rect, vertical) = region
            chk()
            if (!late()) {
                val (img, outer) = regionImage(frame, rect, vertical)
                val whole = rect.width == frame.width && rect.height == frame.height
                if (zones.inUps(rect)) {
                    // The UPS barcode: read it whole (for the UPS number) but don't measure it as USPS.
                    full(frame.crop(rect), "frame ${fi + 1} UPS area")
                    log?.line("f$fi $rect is the UPS barcode area: not read as the USPS number")
                } else read(img, outer, rect, whole, "", emptyList(), bars.size + n + 1, out, chk)
            }
        }
        var twoDJob: java.util.concurrent.Future<*>? = null
        var sidePool: java.util.concurrent.ExecutorService? = null
        val sideStop = AtomicBoolean(false)
        // What a side-by-side job threw first (a proof, a stop): it stops the other jobs and is what the photo's step throws.
        val sideErr = java.util.concurrent.atomic.AtomicReference<Throwable?>(null)
        fun sideJob(body: () -> Unit): () -> Unit = {
            try { body() } catch (t: Throwable) {
                if (!(sideStop.get() && (t is CancelledException || t is InterruptedException))) sideErr.compareAndSet(null, t)
                sideStop.set(true); throw t
            }
        }
        if (!side) {
            val out = AreaOut()
            for (job in jobs) { job(out, check); out.flush() }
            if (discoverOnly) return
        } else {
            val ex = Executors.newFixedThreadPool(cores); sidePool = ex
            val chk = { if (sideStop.get()) throw CancelledException(); check() }
            log?.line("f$fi all-core barcode step: ${jobs.size} areas${if (twoD) " and the 2D pass" else ""} on $cores threads")
            try {
                // The 2D pass beside the areas (its dead print-head columns are known by now).
                if (twoD) twoDJob = ex.submit(sideJob { twoDOnce(fi, frame, opt, w, rank, lite, deadline, chk, full) { sideStop.get() || stopped() } })
                val outs = jobs.map { job -> val out = AreaOut(); out to ex.submit(sideJob { job(out, chk) }) }
                for ((out, fu) in outs) { sideAwait(fu); out.flush() }
            } catch (e: Throwable) { sideStop.set(true); ex.shutdownNow(); throw sideErr.get() ?: e }
        }
        // Whatever ends the rest of this step (a proof found by the Bar Straightener, a stop, an error), the side pool's
        // threads end with it: a pool left running kept the Benchmark's JVM alive after its last label (Dec 18).
        try {
        // Bar Straightener (Dec 14, off until a Report Card on/off): each bar read along its own
        // slant over its whole height (median, so spots and scratches drop out), then one clean
        // sharpened copy given to the full decoders (checksum + check digit verified). Reads bars
        // no straight scan line crosses whole (waves, folds, bends).
        // A fallback (owner, Dec 16): only while no reader has read a USPS barcode in this scan.
        if (BAR_STRAIGHTENER && decodeVotes.isEmpty()) {
            val seen = ArrayList<IntRect>()
            for ((rect, vertical) in chosenRegions) {
                check()
                if (late() || seen.size >= 2) break
                if (vertical || zones.inUps(rect)) continue
                val b = BarcodeBounds.find(frame, rect) ?: continue
                if (zones.inUps(b.rect) || seen.any { o -> val i = o.intersect(b.rect); !i.isEmpty && i.width.toLong() * i.height > 0.8 * b.rect.width.toLong() * b.rect.height }) continue
                seen += b.rect
                val st = BarStraightener.straighten(BarcodeBounds.cleanCrop(frame, b)) ?: continue
                log?.line("f$fi bar straightener on ${b.rect}: ${st.slants} slants")
                STRIP_DUMP?.let { d -> runCatching { java.io.File(d).mkdirs(); val im = st.image; java.io.File(d, "strip-f$fi-${im.width}x${im.height}.pgm").outputStream().use { o -> o.write("P5\n${im.width} ${im.height}\n255\n".toByteArray()); o.write(im.data) } } }
                full(st.image, "frame ${fi + 1} straightened bars")
            }
        }

        if (droppedUps.get() > 0) log?.line("f$fi left out ${droppedUps.get()} barcode readings in the UPS barcode area")
        if (droppedBackwards.get() > 0) log?.line("f$fi upright bars: left out ${droppedBackwards.get()} barcode readings measured backwards on an upright label")
        if (droppedElsewhere.get() > 0) log?.line("f$fi USPS barcode area only: left out ${droppedElsewhere.get()} barcode readings taken outside $uspsOnly")
        val settled = twoD && settle != null && !twoDTried.containsKey(fi) && settle()
        if (twoDJob != null) {
            try {
                if (settled && !twoDJob.isDone) {
                    sideStop.set(true)
                    try { sideAwait(twoDJob) } catch (e: CancelledException) { } catch (e: InterruptedException) { }
                } else sideAwait(twoDJob)
            } catch (e: Throwable) { sideStop.set(true); throw sideErr.get() ?: e } finally { sidePool?.shutdownNow() }
        } else {
            sidePool?.shutdownNow()
            if (twoD && !settled) twoDOnce(fi, frame, opt, w, rank, lite, deadline, check, full, stopped)
        }
        } finally { sidePool?.shutdownNow() }
    }

    /** Waits for a side-by-side job; what it threw (a proof, a stop) is thrown here as it was. */
    private fun sideAwait(fu: java.util.concurrent.Future<*>) {
        try { fu.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    }

    /**
     * A photo's 2D pass, unless the Scan Planner's 2D Code Order already ran it: same pixels, same result, unless dead
     * print-head columns were found since (they are read as unknown in the repair): then it runs again.
     */
    private fun twoDOnce(
        fi: Int, frame: GrayImage, opt: Options, w: FrameWork, rank: Int, lite: Boolean, deadline: Long,
        check: () -> Unit, full: (GrayImage, String) -> Unit, stopped: () -> Boolean,
    ) {
        if (PLAN && twoDTried.containsKey(fi) && w.deadLines == twoDDead[fi]) {
            twoDSkipped += fi
            log?.line("f$fi 2D codes: read first in the 2D Code Order (${twoDTried[fi]} ms), not repeated")
            return
        }
        twoDPass(fi, frame, opt, w, rank, lite, deadline, check, full, stopped)
    }

    /** The 2D-code layer of [barcodeWork]: the full readers on the tile crops, then Data Matrix Repair. */
    private fun twoDPass(
        fi: Int, frame: GrayImage, opt: Options, w: FrameWork, rank: Int, lite: Boolean, deadline: Long,
        check: () -> Unit, full: (GrayImage, String) -> Unit, stopped: () -> Boolean,
    ) {
        fun late() = System.currentTimeMillis() > deadline
        // DataMatrix (and any barcode) on many crops: Reed-Solomon survives heavy damage. Only on
        // the sharpest few frames (the sharpest one alone in the lighter mode).
        // The burst's full-resolution photo (one among preview-sized frames) is the only one where
        // the 2D codes' modules are big enough to read: it always gets the 2D-code pass.
        val tileCrops = if (rank < (if (lite) 1 else TILE_FRAMES) || isLargest(frame)) tiles(frame) else emptyList()
        // One time limit for the frame's whole DataMatrix rescue, shared by its crops (a label
        // without a DataMatrix, e.g. with a UPS MaxiCode, kept a full-resolution photo busy for minutes).
        // Budget clock: wall time less any time this pass sat paused (a background Training Pass, see [pausedMs]).
        val rescueEnd = minOf(budgetNow() + minOf(opt.rescueBudgetMs, Long.MAX_VALUE / 4), deadline)
        var rescueMs = 0L
        // Fast readers first on every crop: the slow DataMatrix rescue (37% of phone stage time,
        // Dec 11) only runs once all of them failed on this frame, and stops as soon as another
        // frame confirms the number.
        // Tile Readers On Every Core: each tile's variants are made and read by every reader side by side; what the
        // reads mean (votes, a found number, UPS numbers) is then settled tile by tile in the old order, from the same reads.
        val cores = if (TILE_CORES && !NO_FULL_DECODE) minOf(Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_WORKERS), tileCrops.size) else 1
        val ahead: List<java.util.concurrent.Future<List<Pair<com.labelrescue.core.image.Variant, List<List<BarcodeRead>>>>>>? = if (cores <= 1) null else {
            val ex = Executors.newFixedThreadPool(cores)
            try {
                tileCrops.map { crop -> ex.submit<List<Pair<com.labelrescue.core.image.Variant, List<List<BarcodeRead>>>>> {
                    if (stopped() || late()) return@submit emptyList()
                    Variants.make(frame, crop, Variants.Options(maxSide = 1600, rotations = emptyList()), TWO_D_VARIANTS).map { v ->
                        v to (if (stopped()) emptyList() else decoders.map { d -> timed("barcode decoders") { try { d.decode(v.image) } catch (e: Exception) { emptyList() } } })
                    }
                } }.also { log?.line("f$fi tile readers on every core: ${tileCrops.size} tiles on $cores threads") }
            } finally { ex.shutdown() }
        }
        try {
            for ((ci, crop) in tileCrops.withIndex()) {
                check()
                if (late()) { log?.line("f$fi 2D codes: scan time limit reached, remaining crops skipped"); break }
                val read = ahead?.get(ci)?.let { fu -> try { fu.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e } }?.takeIf { it.isNotEmpty() }
                val vs = read?.map { it.first } ?: Variants.make(frame, crop, Variants.Options(maxSide = 1600, rotations = emptyList()), TWO_D_VARIANTS)
                for ((k, v) in vs.withIndex()) {
                    synchronized(w) { w.variants++ }; emitStep2(fi, ci + 1, tileCrops.size, k + 1, vs.size, v.name, v.image, twoD = true)
                    read?.get(k)?.second?.takeIf { it.size == decoders.size }?.let { readAhead.set(it) }
                    try { full(v.image, "frame ${fi + 1} crop ${v.name}") } finally { readAhead.remove() }
                }
            }
        } finally { ahead?.forEach { it.cancel(true) } }
        val tried = DataMatrixRescue.Tried()
        // A1 (DM_ONE_BUDGET): tiles that hold an ink square seen on the whole frame first.
        val rescueTiles = if (!DM_ONE_BUDGET || !DATAMATRIX_RESCUE || tileCrops.size < 2) tileCrops else {
            val sq = try { DataMatrixRescue.inkSquares(frame).filterNot { DataMatrixRescue.hasBullseye(frame, it) } } catch (e: Exception) { emptyList() }
            fun holds(t: IntRect) = sq.count { b -> b.left >= t.left && b.top >= t.top && b.right <= t.right && b.bottom <= t.bottom }
            tileCrops.withIndex().sortedWith(compareByDescending<IndexedValue<IntRect>> { holds(it.value) }.thenBy { it.index }).map { it.value }
                .also { o -> if (o != tileCrops) log?.line("f$fi DataMatrix rescue: ${sq.size} ink squares on the whole frame, tile order ${o.joinToString { "${tileCrops.indexOf(it) + 1}" }}") }
        }
        if (DATAMATRIX_RESCUE) for (crop in rescueTiles) {
            check()
            if (late()) break
            // ZXing found no valid code here: read the DataMatrix again with damaged codewords
            // marked (dead print-head columns, uncertain modules) so Reed-Solomon can fix more.
            val scanLeft = if (DM_ONE_BUDGET) minOf(opt.rescueBudgetMs, Long.MAX_VALUE / 4) - rescueSpent.get() else Long.MAX_VALUE
            val left = minOf(rescueEnd - budgetNow(), scanLeft)
            if (left <= 0) { if (DM_ONE_BUDGET && scanLeft <= 0) log?.line("f$fi DataMatrix rescue: the scan's repair time is used up"); break }
            val t = System.currentTimeMillis(); val tb = budgetNow()
            tried.x = crop.left; tried.y = crop.top
            try {
                rescueDataMatrix(frame.crop(crop), crop, w, left, stopped, tried)?.let { throw FoundException(Found(it, "DataMatrix, damaged codewords corrected (frame ${fi + 1})"), w.labelText, fi) }
            } finally { rescueSpent.addAndGet(budgetNow() - tb) }
            rescueMs += System.currentTimeMillis() - t
        }
        if (tileCrops.isNotEmpty() && DATAMATRIX_RESCUE) log?.line("f$fi DataMatrix rescue: nothing valid (${rescueMs} ms${if (budgetNow() > rescueEnd) ", time limit reached" else ""})")
        if (tileCrops.isNotEmpty()) log?.line("f$fi 2D codes: full decoders found no valid tracking number in ${tileCrops.size} crops")
    }

    /**
     * Scan Planner first look, Barcode Peek: the barcode readers alone (no measuring) on the located bars of [frame],
     * cleaned crop, gray and CLAHE. Returns a number read on two photos (or a 2D code); a single read waits in pendingFound.
     */
    private fun peekBarcodes(fi: Int, frame: GrayImage, stopped: () -> Boolean): Found? {
        val seen = ArrayList<IntRect>()
        for (r in timed("barcode peek") { runCatching { BarcodeLocator.locate(frame) }.getOrDefault(emptyList()) }) {
            if (stopped() || seen.size >= 2) break
            if (r.vertical) continue
            val b = timed("barcode peek") { runCatching { BarcodeBounds.find(frame, r.rect) }.getOrNull() } ?: continue
            if (seen.any { o -> val i = o.intersect(b.rect); !i.isEmpty && i.width.toLong() * i.height > 0.8 * b.rect.width.toLong() * b.rect.height }) continue
            seen += b.rect
            val vs = timed("barcode peek") { Variants.make(BarcodeBounds.cleanCrop(frame, b), null, Variants.Options(maxSide = 2400, upscaleBelow = 900, rotations = emptyList()), PEEK_VARIANTS) }
            for ((k, v) in vs.withIndex()) {
                if (stopped()) return null
                emitStep2(fi, seen.size, 2, k + 1, vs.size, v.name, v.image)
                fullDecode(v.image, "peek frame ${fi + 1} bars ${v.name}")?.let { return it }
            }
        }
        return null
    }

    /** [DataMatrixRescue] on [img] (frame area [at]), with the frame's dead print-head columns as erasures. */
    private fun rescueDataMatrix(img: GrayImage, at: IntRect, w: FrameWork, budgetMs: Long = RESCUE_BUDGET_MS, stop: () -> Boolean = { false }, tried: DataMatrixRescue.Tried? = null): ParsedNumber? {
        val dead = w.deadLines
        val mask: ((Int, Int) -> Boolean)? = if (dead.isEmpty()) null else { x, y -> DeadLines.covers(dead, x + at.left, y + at.top) }
        val r = timed("DataMatrix rescue") { try { DataMatrixRescue.decode(img, mask, budgetMs, stop, tried, clock = { budgetNow() }, cores = if (DM_CORES) Runtime.getRuntime().availableProcessors().coerceIn(1, MAX_WORKERS) else 1) } catch (e: Exception) { null } } ?: return null
        val p = ImpbParser.extractFromPayload(r.text).firstOrNull { it.checkValid } ?: return null
        log?.line("DataMatrix rescue: \"${r.text.replace("\u001D", "<GS>")}\" (${r.erasures} codewords erased, ${r.errors} corrected)")
        return p
    }

    /** Reads of the next [fullDecode] image, one list per reader, made ahead on other cores ([TILE_CORES]); used once. */
    private val readAhead = ThreadLocal<List<List<BarcodeRead>>?>()
    /** Phase 1 reads made ahead already counted their own reader times (A7). */
    private val p1Timed = ThreadLocal<Boolean?>()

    private fun fullDecode(img: GrayImage, where: String): Found? {
        if (NO_FULL_DECODE) return null
        val ahead = readAhead.get(); readAhead.remove()
        for ((di, d) in decoders.withIndex()) {
            val td = System.nanoTime()
            val reads: List<BarcodeRead> = ahead?.get(di) ?: timed("barcode decoders") { try { d.decode(img) } catch (e: Exception) { emptyList() } }
            // Audit A7(a): Phase 1 time per reader (where the clean path's seconds go).
            if (where.startsWith("frame") && p1Timed.get() != true) phase1Ms.getOrPut("${di + 1}:${d.javaClass.simpleName.ifEmpty { "decoder" }}") { java.util.concurrent.atomic.AtomicLong() }.addAndGet((System.nanoTime() - td) / 1_000_000)
            log?.let { l -> if (reads.isNotEmpty()) l.line("decode $where: " + reads.joinToString { "${it.decoder}/${it.kind}: \"${it.text.replace("\u001D", "<GS>")}\"" }) }
            // USPS first: every read's USPS number before any UPS number is counted.
            for (r in reads) {
                val found = ImpbParser.extractFromPayload(r.text).firstOrNull { it.checkValid } ?: continue
                val f = Found(found, "${r.decoder} ${r.kind.name.lowercase().replace('_', ' ')} ($where)")
                // Confirmed by a second reader or a second frame (one damaged barcode once decoded
                // to a wrong number whose check digit happened to pass). DataMatrix reads carry
                // Reed-Solomon error correction: one is enough.
                if (r.kind == com.labelrescue.core.barcode.BarcodeKind.DATA_MATRIX) return f
                val frameNo = Regex("frame (\\d+)").find(where)?.groupValues?.get(1) ?: where
                val sources = decodeVotes.getOrPut(found.tracking) { java.util.Collections.synchronizedSet(HashSet()) }
                sources += "${r.decoder}|$frameNo"
                if (sources.size >= 2) return f
                if (pendingFound.putIfAbsent(found.tracking, f) == null) log?.line("barcode read ${found.tracking} by ${r.decoder} once so far: waiting for a second read or the printed number to agree")
            }
            for (r in reads) ZIP_ONLY.matchEntire(r.text.replace("\u001D", ""))?.let { m ->
                if (zipReads.add(m.groupValues[1])) log?.line("ZIP barcode read ($where): 420 + ${m.groupValues[1].length} digits, handed to the Damaged Barcode Solver")
            }
            if (UPS_SYMBOLS_HIDDEN) for (r in reads) for (u in UpsNumber.find(r.text, "barcode")) if (!u.corrected) hiddenShippers += u.shipper
            for (r in reads) {
                for (u in if (UPS_SYMBOLS_HIDDEN) emptyList() else UpsNumber.find(r.text, "${r.decoder} barcode") + UpsNumber.fromMaxiCode(r.text)) {
                    upsFound.putIfAbsent(u.tracking, u)
                    if (!u.corrected) noteUps(null, u.tracking)
                    if (!u.corrected) upsReads.getOrPut(u.tracking) { java.util.Collections.synchronizedSet(HashSet()) } += (Regex("frame (\\d+)").find(where)?.groupValues?.get(1) ?: where)
                }
            }
        }
        return null
    }

    /**
     * User mode: end the scan on a UPS number read cleanly [UPS_STOP_READS]+ times, but only while no
     * USPS barcode has been read at all (USPS first; see [UPS_STOP_MIN_FRAMES]).
     */
    private fun upsStopCheck() {
        if (!stopOnUps || decodeVotes.isNotEmpty()) return
        val best = upsReads.entries.maxByOrNull { it.value.size } ?: return
        if (best.value.size < UPS_STOP_READS) return
        throw UpsStopException(upsFound[best.key] ?: return)
    }

    /** Phase 1 milliseconds per barcode reader (audit A7: logged once Phase 1 ends). */
    private val phase1Ms = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()
    private fun phase1Times(): String = phase1Ms.entries.sortedBy { it.key }.joinToString { "${it.key} ${it.value.get()} ms" }

    /** Full decodes seen, by tracking number: which reader on which frame. */
    private val decodeVotes = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    /** Full decodes read only once so far. */
    private val pendingFound = java.util.concurrent.ConcurrentHashMap<String, Found>()

    /**
     * A full decode read only once, accepted at the end if the printed number agrees with it (at
     * least 3 of 4 digits where the text was read), or if there's no printed number to compare.
     */
    private fun unconfirmed(out: RecoveryOutput): Pair<Found, Boolean>? {
        // Owner (Dec 12): a wrong number taken is never acceptable. The fused slots (text plus the
        // barcode solver) must agree; a loosened version (printed text only) was tried and reverted.
        // Second: whether it is backed (at least half the digits read, 3 of 4 agreeing); else the app
        // checks it on USPS.com before taking it.
        for (f in pendingFound.values) {
            val t = f.parsed.tracking
            if (out.format == null || out.slots.isEmpty()) return f to false
            if (out.format != f.parsed.format.trackingFormat || out.slots.size != t.length) continue
            val read = out.slots.indices.filter { out.slots[it].bestP >= 0.5 }
            if (read.isEmpty()) return f to false
            val agree = read.count { out.slots[it].best == t[it] }
            log?.line("barcode read $t (once): the printed number agrees at $agree of ${read.size} read digits")
            if (agree >= 0.75 * read.size) return f to (read.size * 2 >= t.length)
        }
        return null
    }

    /**
     * A barcode read once that the printed number already confirms: the text (read before any
     * barcode work, so independent of it) covers at least half the digits and 6 of the last 8,
     * agrees at 90% of them, and no clearly read digit (80%+) disagrees. Until now such a read
     * waited for the end of the scan, minutes on a hard label. (Edge Case Pass, Dec 12: was 3 of 4.)
     */
    private fun confirmedByText(text: RecoveryOutput?): Found? {
        if (text?.format == null) return null
        for (f in pendingFound.values) {
            val t = f.parsed.tracking
            if (text.format != f.parsed.format.trackingFormat) continue
            if (textConfirms(t, text.slots)) {
                log?.line("barcode read $t (once) confirmed by the printed number")
                return f
            }
        }
        return null
    }

    private fun regionImage(frame: GrayImage, rect: IntRect, vertical: Boolean): Pair<GrayImage, Affine> {
        val crop = frame.crop(rect)
        val toFrame = Affine.translate(rect.left.toDouble(), rect.top.toDouble())
        if (!vertical) return crop to toFrame
        val (rot, back) = crop.rotated90(1)
        return rot to back.then(toFrame)
    }

    private fun dedupe(regions: List<Pair<IntRect, Boolean>>, frame: GrayImage): List<Pair<IntRect, Boolean>> {
        val bounds = IntRect(0, 0, frame.width, frame.height)
        val out = ArrayList<Pair<IntRect, Boolean>>()
        for ((r0, v) in regions) {
            val r = r0.intersect(bounds)
            if (r.width < 24 || r.height < 8) continue
            val dup = out.any { (o, ov) ->
                val i = o.intersect(r)
                ov == v && !i.isEmpty && i.width.toLong() * i.height > 0.7 * maxOf(o.width.toLong() * o.height, r.width.toLong() * r.height)
            }
            if (!dup) out += r to v
        }
        return out.take(5)
    }

    /** Overlapping crops for 2D codes: quadrants and center, so small codes get more pixels. */
    @Volatile private var largestPixels = 0L
    private fun isLargest(frame: GrayImage) = frame.width.toLong() * frame.height >= largestPixels && largestPixels > 0

    private fun tiles(frame: GrayImage): List<IntRect> {
        val w = frame.width; val h = frame.height
        val tw = (w * 0.6).toInt(); val th = (h * 0.6).toInt()
        return listOf(
            IntRect(0, 0, tw, th), IntRect(w - tw, 0, w, th), IntRect(0, h - th, tw, h), IntRect(w - tw, h - th, w, h),
            IntRect((w - tw) / 2, (h - th) / 2, (w + tw) / 2, (h + th) / 2),
        )
    }

    /** Every position's location from the digit grid of the frame with the most located digits. */
    private fun gridLocations(format: TrackingFormat, obs: List<Observation>, work: List<GrayImage>, results: List<FrameWork>, anchor: (Int) -> Boolean): Map<Int, Location>? {
        if (!DIGIT_GRID || format == TrackingFormat.S10) return null
        for (o in obs.sortedByDescending { o -> o.weight * o.boxes.count { it != null } }.take(4)) {
            val frame = work.getOrNull(o.frame) ?: continue
            DigitLocator.TAP?.invoke(o.frame, frame, o.boxes)
            val located = DigitLocator.located(frame, o.boxes, format.length, TrackingFormat.groups(format.length)) { log?.line("digit locator crops f${o.frame}: $it") }
            val g0 = located?.boxes ?: DigitGrid.fit(frame, format.length, o.boxes, { log?.line("digit crops f${o.frame}: no digit grid ($it)") }, anchor) ?: continue
            val g = if (located != null) g0 else if (!SHIFT_GRID) g0 else DigitGrid.shiftByGaps(frame, g0, results.firstOrNull { it.frame == o.frame }?.deadLines.orEmpty()) { log?.line("digit crops f${o.frame}: $it") } ?: g0
            val inside = IntRect(0, 0, frame.width, frame.height)
            log?.line("digit crops f${o.frame}: ink contrast per cell " + g.joinToString(" ") { DigitGrid.inkContrast(frame, it.intersect(inside)).toString() })
            val blank = if (DigitGrid.BLANK_CELLS) DigitGrid.blankCells(frame, g.map { it.intersect(inside) }) else emptySet()
            if (blank.isNotEmpty()) log?.line("digit crops f${o.frame}: no digit left at positions ${blank.sorted().joinToString { "${it + 1}" }} (blank)")
            return g.withIndex().filter { (_, b) -> !b.intersect(inside).isEmpty }.associate { (i, b) -> i to Location(o.frame, b.intersect(inside), Source.OCR, blank = i in blank) }
        }
        return null
    }

    private fun barcodeLocation(p: PartialResult, t: Int, evidence: List<LocatedEvidence>): Location? {
        val le = evidence.firstOrNull { it.ev === p.evidence } ?: return null
        val slot = Fusion.slotForTrackingDigit(p.structure, t)
        if (slot < 0) return null
        val ev = le.ev
        val x = ev.slotX.getOrNull(slot + 1) ?: return null
        val r = IntRect((x - ev.moduleWidth).toInt(), ev.yTop - 4, (x + 12 * ev.moduleWidth).toInt(), ev.yBottom + 4)
        return Location(le.frame, le.toFrame.mapRect(r), Source.BARCODE_PARTIAL)
    }
}

/** A cleanup's plain name for the live view ("clahe" -> "contrast boost", "rot-3" -> "turned -3°"). */
internal fun cleanupWords(name: String): String = name.split(' ', '_').filter { it.isNotBlank() }.joinToString(", ") { w ->
    when {
        w == "gray" -> "as photographed"
        w == "clahe" -> "contrast boost"
        w == "threshold" -> "black and white"
        w == "sharpen" -> "sharpened"
        w == "restored" -> "smudges cleaned"
        w == "deskew" -> "straightened"
        w.startsWith("upscale") -> "enlarged ${w.removePrefix("upscale")}"
        w.startsWith("rot") -> "turned ${w.removePrefix("rot")}°"
        else -> w
    }
}
