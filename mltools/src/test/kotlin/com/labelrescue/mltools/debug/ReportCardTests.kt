package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.usps.LearnedLayout
import com.labelrescue.core.usps.PostageCues
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.random.Random

/**
 * Report Card (checks if tools and models pass the class): on/off runs, one job per tool (owner, Dec 6).
 *
 * Every tool is judged by the keep-or-drop rule (CLAUDE.md) on the held-out exam photos, User Mode,
 * burst seeds 1 and 2. [ReportCardAllOnTest] is the "everything as shipped" run; each other class
 * changes ONE tool and runs the same photos and seeds, so a job batch of the same commit compares
 * like with like (tools/report_card.py does the comparison: fixed / broke / new confident-wrong /
 * time). Photos are scanned side by side (CaseParallel), the same way for every class, so times
 * compare between classes of one batch, not with phone seconds.
 *
 * Output: $LR_OUT/report-card-<tool>.txt and files/report-card-<tool>.csv
 * (photo,truth,seed,how,rank,top,top_conf,seconds).
 */
internal object ReportCard {
    val SEEDS = listOf(1, 2)
    /** Every photo half-turned before the scan (fair-test audit finding 2: the card holds no photo taken upside down). */
    @Volatile var HALF_TURNED = false

    fun run(tool: String, change: String, models: (Models) -> Models = { it }, layout: LearnedLayout? = null, setup: () -> Unit = {}) {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val photos = PhotoKit.photos()
        assumeTrue("no photos", photos.isNotEmpty())
        // The Digit Reader is loaded BEFORE the test's switch: loading it also turns the Digit Locator on (PhotoKit.locator),
        // which until Dec 19 ran after setup() and silently undid "Digit Locator off" / "ink marks" (both ran as All On).
        val digits = PhotoKit.digits()
        setup()
        val page = PhotoKit.page(); val m = models(Models(digits = digits))
        val rows = ArrayList<String>(); val lines = StringBuilder()
        val start = System.nanoTime()
        var right = 0; var done = 0; val times = ArrayList<Double>(); val sure = ArrayList<String>()
        val total = photos.size * SEEDS.size
        // This job's own live view (owner, Dec 6): its tool's close-up, the per-tool digit grid, its own count.
        val view = LiveViews.forTool(tool); var toolHits = 0; var inList = 0; var ups = 0; var wrong = 0
        var behindDone = 0; var behindRight = 0
        val work = SEEDS.asSequence().flatMap { sd -> photos.asSequence().map { sd to it } }
        // Owner, Dec 15: a scan past its limit is cut off and counts as HUNG (a failure, rank 0), so one hung scan can't
        // stall the whole job; a scan that ignores the cut is abandoned after both limits + 60 s (CaseParallel giveUp).
        val limit = ScanWatch.limit(180)
        ScanWatch.begin("Report Card $tool", total)
        var hungN = 0
        fun card() {
            val h = synchronized(ScanWatch.hung) { ScanWatch.hung.toList() }
            val head = "Report Card on/off: $tool ($change)\n" +
                "$done of $total scans (${photos.size} photos x seeds ${SEEDS.joinToString()}); right $right; " +
                "confident-wrong (>= 90%): ${if (sure.isEmpty()) "none" else sure.joinToString()}\n" +
                "USPS number behind a UPS stop (same frames, UPS stop off): right $behindRight of $behindDone\n" +
                "hung (cut off after $limit s, counted as failures): ${if (hungN == 0) "none" else "$hungN (${h.joinToString()})"}\n" +
                "time: ${"%.0f".format((System.nanoTime() - start) / 1e9)} s in all, per scan without a clean barcode read: median ${"%.1f".format(PhotoKit.median(times))} s, " +
                "mean ${"%.1f".format(times.average())} s (${com.labelrescue.mltools.CaseParallel.workers} at a time)\n\n"
            PhotoKit.write("report-card-$tool", head + lines, "photo,truth,seed,how,rank,top,top_conf,seconds,behind_how,behind_rank,behind_top,behind_conf,behind_seconds\n" + rows.joinToString("\n") + "\n")
        }
        com.labelrescue.mltools.CaseParallel.forEachOrdered(work, { (sd, ph) ->
            val burst = PhotoKit.burst(PhotoKit.load(ph.file).let { if (HALF_TURNED) it.rotated90(2).first else it }, Random(ph.truth.hashCode() xor sd))
            val t = System.nanoTime()
            val log = DiagnosticLog()
            val frames = PhotoKit.upright(burst, page, log)
            val out = ScanWatch.scan("${ph.name}-s$sd", log, limit, frames, ph.truth) { stop ->
                RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = log).also(stop::attach).run(frames, PhotoKit.userMode().copy(layout = layout), progress = stop.progress, cancelled = stop)
            }
            val secs = (System.nanoTime() - t) / 1e9
            // Owner, Dec 15: a dual label that stops on its UPS number never has its USPS number judged. The same frames
            // again with the UPS stop off (test only; the app keeps the stop) judge the USPS number behind it.
            val behind = if (out == null || PhotoKit.how(out) != "ups-stop") null else {
                val tb = System.nanoTime()
                val lb = DiagnosticLog()
                ScanWatch.scan("${ph.name}-s$sd-b", lb, limit, frames, ph.truth) { stop ->
                    RecoveryPipeline(listOf(ZxingDecoder()), page, models = m, log = lb).also(stop::attach)
                        .run(frames, PhotoKit.userMode().copy(layout = layout, stopOnUps = false), progress = stop.progress, cancelled = stop)
                } to (System.nanoTime() - tb) / 1e9
            }
            CardCase(out, secs, behind, frames[0], out?.let { LiveViews.Snap.of(it, frames, view.focus) })
        }, giveUp = { CardCase(null, limit * 2.0 + 60, null, null, null) }, giveUpSec = limit * 2 + 60) { (sd, ph), c ->
            val out = c.out; val s = c.secs; val behind = c.behind
            done++; ScanWatch.done = done
            if (out == null) {
                hungN++; wrong++
                rows += (listOf(ph.name, ph.truth, sd, "hung", 0, "-", 0, "%.1f".format(s)) + listOf("", "", "", "", "")).joinToString(",")
                lines.append("${ph.name} seed $sd: HUNG (cut off after $limit s; files/hung-${ph.name}-s$sd.txt), ${"%.1f".format(s)} s\n")
                com.labelrescue.mltools.LiveFeed.strip("labels.ppm", 0, total)
                card(); return@forEachOrdered
            }
            val (rank, top, conf) = PhotoKit.judge(out, ph.truth)
            val how = PhotoKit.how(out)
            if (!how.startsWith("decode") && how != "ups-stop") times += s   // clean barcode reads take ~0.1 s
            if (how == "ups-stop") ups++ else if (rank > 1) inList++ else if (rank != 1) wrong++
            if (rank == 1) right++
            if (how != "ups-stop" && rank != 1 && conf >= 90) sure += "${ph.name}/seed $sd"
            val bj = behind?.let { (bo, bs) -> if (bo == null) Triple(Triple(0, "-", 0), "hung", bs) else Triple(PhotoKit.judge(bo, ph.truth), PhotoKit.how(bo), bs) }
            if (bj != null) {
                behindDone++; if (bj.first.first == 1) behindRight++
                if (bj.second == "hung") hungN++
                if (bj.first.first != 1 && bj.first.third >= 90) sure += "${ph.name}/seed $sd (behind UPS stop)"
            }
            com.labelrescue.mltools.LiveFeed.strip("labels.ppm", rank, total)
            if (view.stat?.invoke(out) == true) toolHits++
            if (com.labelrescue.mltools.LiveFeed.on && c.first != null && c.snap != null) {
                val extra = try { LiveViews.panels(view, c.snap, out, ph.truth, top) } catch (e: Exception) { emptyList() }
                live(done, total, right, times, c.first, "${ph.name}, seed $sd: ${if (rank == 1) "right" else if (rank > 1) "in the list (rank $rank)" else "wrong / missed"}",
                    title = "Report Card: ${LiveViews.title(tool)} ($change)",
                    extraStats = view.statLabel?.let { listOf(Triple(it, "$toolHits of $done", "#facc15")) } ?: emptyList(), extraPanels = extra,
                    split = Triple(inList, ups, wrong), timeLabel = "Median time (no clean barcode)")
            }
            rows += (listOf(ph.name, ph.truth, sd, how.replace(',', ';'), rank, top, conf, "%.1f".format(s)) +
                (bj?.let { (j, h, bs) -> listOf(h.replace(',', ';'), j.first, j.second, j.third, "%.1f".format(bs)) } ?: listOf("", "", "", "", ""))).joinToString(",")
            lines.append("${ph.name} seed $sd: $how, ${if (rank == 1) "RIGHT" else if (rank > 1) "rank $rank" else "WRONG/none"}, top $conf%, ${"%.1f".format(s)} s" +
                (bj?.let { (j, h, bs) -> "; USPS number behind the UPS stop: $h, ${if (h == "hung") "HUNG (cut off)" else if (j.first == 1) "RIGHT" else if (j.first > 1) "rank ${j.first}" else "WRONG/none"}, top ${j.third}%, ${"%.1f".format(bs)} s" } ?: "") + "\n")
            card()
        }
        ScanWatch.end()
    }

    /** One Report Card case: out null = HUNG (cut off); behind = the USPS scan behind a UPS stop (its out null = HUNG). */
    class CardCase(val out: com.labelrescue.core.fusion.RecoveryOutput?, val secs: Double,
                   val behind: Pair<com.labelrescue.core.fusion.RecoveryOutput?, Double>?,
                   val first: com.labelrescue.core.image.GrayImage?, val snap: LiveViews.Snap?)

    /**
     * Learned Barcode Positions as the phone would have them: scan the TRAIN photos once in
     * developer mode's learning setting and keep what intact labels taught (never the exam photos).
     */
    fun learnFromTrainPhotos(): LearnedLayout {
        val list = File(System.getenv("PHOTOS") ?: return LearnedLayout(emptyList()))
        val train = list.readLines().mapNotNull { row ->
            val p = row.split("|").map { it.trim() }
            if (p.size < 2 || p[1].isEmpty() || com.labelrescue.mltools.ExamSplit.isExam(p[1])) return@mapNotNull null
            File(p[0]).let { if (it.isAbsolute) it else File(list.parentFile, p[0]) }.takeIf { it.exists() }
        }
        val page = PhotoKit.page(); val m = Models(digits = PhotoKit.digits())
        val samples = java.util.Collections.synchronizedList(ArrayList<com.labelrescue.core.usps.LayoutSample>())
        var n = 0
        com.labelrescue.mltools.CaseParallel.forEachOrdered(train.asSequence(), { f ->
            val frames = PhotoKit.burst(PhotoKit.load(f), Random(f.name.hashCode()))
            RecoveryPipeline(listOf(ZxingDecoder()), page, models = m).run(frames, PhotoKit.userMode().copy(learnFromIntact = true)).layoutSamples to frames[0]
        }, giveUp = { f -> emptyList<com.labelrescue.core.usps.LayoutSample>() to PhotoKit.load(f) }) { f, (s, first) ->
            samples += s; n++
            // A picture too (owner, Dec 6: this first phase showed only a count, no live preview).
            if (com.labelrescue.mltools.LiveFeed.on) com.labelrescue.mltools.LiveFeed.gray("photo.ppm", first, 420)
            com.labelrescue.mltools.LiveFeed.update("Report Card: learning barcode positions from your train photos", "Photo $n of ${train.size} (${f.name})",
                n.toDouble() / train.size, listOf(Triple("Positions learned", "${samples.size}", "#e6edf3")),
                listOf("photo.ppm" to "learning where the barcode sits (train photo)"))
        }
        println("Learned Barcode Positions: ${samples.size} samples from ${train.size} train photos")
        return LearnedLayout(samples.toList())
    }
}

/** Everything as shipped (the baseline the other Report Card classes compare with). */
class ReportCardAllOnTest {
    @Test fun allOn() = ReportCard.run("all-on", "every tool as shipped")
}

class ReportCardOnSameLabelDigitMatcherTest {
    @Test fun on() = ReportCard.run("same-label-digit-matcher", "Same-Label Digit Matcher on") { RecoveryPipeline.SELF_TEMPLATES = true }
}

class ReportCardOffDamagedBarcodeSolverTest {
    @Test fun off() = ReportCard.run("damaged-barcode-solver", "Damaged Barcode Solver off (no bar measuring, no partial Code 128 decode)") { RecoveryPipeline.BARCODE_SOLVER = false }
}

class ReportCardOffDataMatrixRepairTest {
    @Test fun off() = ReportCard.run("data-matrix-repair", "Data Matrix Repair off (ZXing's own square-code reads stay)") { RecoveryPipeline.DATAMATRIX_RESCUE = false }
}

class ReportCardOnFlattenedNumberLineTest {
    @Test fun on() = ReportCard.run("flattened-number-line", "Flattened Number Line on (the barcode as a ruler: bent/tilted number lines read as one)") {
        RecoveryPipeline.FLATTEN = true }
}

class ReportCardOffCurvedDigitBandsTest {
    @Test fun off() = ReportCard.run("curved-digit-bands", "Curved digit bands off (Digit Cropper follows straight number lines)") {
        com.labelrescue.core.ocr.PaddleLineRecognizer.CURVED_BAND = false }
}

class ReportCardOffCloserDigitCropTest {
    @Test fun off() = ReportCard.run("closer-digit-crop", "Closer Digit Crop off (Digit Reader reads the normal cut, not 1 px closer)") {
        com.labelrescue.core.ml.DigitModel.CLOSER = false }
}

class ReportCardOffAdaptiveBurstTest {
    @Test fun off() = ReportCard.run("adaptive-burst", "Adaptive Burst off (the Text Reader reads every frame before the barcodes)") {
        RecoveryPipeline.ADAPTIVE_TEXT = false }
}

class ReportCardPpocrV6SmallTest {
    @Test fun v6() = ReportCard.run("ppocr-v6-small", "Text Reader PP-OCRv6 small instead of PP-OCRv6 tiny") { com.labelrescue.mltools.PpocrModels.useV6("small") }
}

class ReportCardPpocrV5Test {
    @Test fun v5() = ReportCard.run("ppocr-v5", "Text Reader PP-OCRv5 mobile (shipped until Dec 13) instead of PP-OCRv6 tiny") { com.labelrescue.mltools.PpocrModels.useV5() }
}

class ReportCardOffNumberLineEarlyStopTest {
    @Test fun off() = ReportCard.run("number-line-early-stop", "Number Line Early Stop off (every Text Reader variant on every number line)") {
        RecoveryPipeline.LINE_STOP = false }
}

class ReportCardOffFirstTwoDigitFinderTest {
    @Test fun off() = ReportCard.run("first-2-digit-finder", "First 2-Digit Finder (from context clues) off") { PostageCues.CUES_ON = false }
}

class ReportCardOffShipperDigitPatternsTest {
    @Test fun off() = ReportCard.run("shipper-digit-patterns", "Shipper Digit Patterns off") { PostageCues.PREFIXES_ON = false }
}

class ReportCardOffDigitCropperSlipFixTest {
    @Test fun off() = ReportCard.run("digit-cropper-slip-fix", "Digit Cropper slip fix off (slipped Number Line parts not slid onto the digit gaps)") {
        RecoveryPipeline.SHIFT_GRID = false }
}

class ReportCardOffBlankCellsTest {
    @Test fun off() = ReportCard.run("blank-cells", "Blank cells red X off (cells with no digit left still get a Digit Reader vote)") {
        com.labelrescue.core.fusion.DigitGrid.BLANK_CELLS = false }
}

/** Off in the app; this switches ON the shared text boxes (audit A3: one text-finder pass per frame). */
class ReportCardOnSharedTextBoxesTest {
    @Test fun on() = ReportCard.run("shared-text-boxes", "Shared text boxes on (the CLAHE page read reuses the gray page's line boxes)") {
        RecoveryPipeline.SHARED_BOXES = true }
}

/** On in the app since Dec 16 (a vision model marks every digit along the number line; stretch-aware fit); this switches it OFF. */
class ReportCardOffDigitLocatorTest {
    @Test fun off() = ReportCard.run("digit-locator", "Digit Locator off (the digit grid places the Digit Crop boxes, as before Dec 16)") {
        com.labelrescue.core.fusion.DigitLocator.NET = null }
}

/** As above, but the marks come from the ink alone (no model): tells how much the model adds over the fit. */
class ReportCardOnDigitLocatorInkTest {
    @Test fun on() = ReportCard.run("digit-locator-ink", "Digit Locator on with ink marks (Stretch-Aware Fit over the printed ink, no model)") {
        com.labelrescue.core.fusion.DigitLocator.MARKER = { com.labelrescue.core.fusion.DigitMarks.ink(it) } }
}

/** Off in the app; this switches ON the audit-frame time limit (audit A13: batch 1 also stops at the scan's time limit). */
class ReportCardOnAuditDeadlineTest {
    @Test fun on() = ReportCard.run("audit-deadline", "Audit frame time limit on (the first barcode frame also stops at the scan's time limit)") {
        RecoveryPipeline.AUDIT_DEADLINE = true }
}

/** Off in the app; this switches ON one Data Matrix Repair time limit per scan, tiles holding an ink square first (audit A1). */
class ReportCardOnDataMatrixOneBudgetTest {
    @Test fun on() = ReportCard.run("datamatrix-one-budget", "Data Matrix Repair one time limit per scan, tiles with an ink square first") {
        RecoveryPipeline.DM_ONE_BUDGET = true }
}

/** Off in the app; this switches ON the Label Corner Finder extra frame (unsure scans also read the straightened label). */
class ReportCardOnLabelCornerFrameTest {
    @Test fun on() = ReportCard.run("label-corner-frame", "Label Corner Finder extra frame on (unsure scans)") { RecoveryPipeline.WARP_FRAME = true }
}

/** The desktop tests never had learned positions (the phone learns them); this switches them ON. */
class ReportCardOnLearnedBarcodePositionsTest {
    @Test fun on() = ReportCard.run("learned-barcode-positions", "Learned Barcode Positions on, learned from the train photos", layout = ReportCard.learnFromTrainPhotos())
}

/** Switched off in the app; this switches it ON (frozen model, models/restore.lrw). */
class ReportCardOnSmudgeCleanerModelTest {
    @Test fun on() = ReportCard.run("smudge-cleaner-model", "Smudge Cleaner Model on",
        models = { it.copy(restore = com.labelrescue.core.ml.RestoreModel(RefNet.load(File("../models/restore.lrw").readBytes()).runner())) })
}

/** Switched off in the app; for its relevance test (run last, owner Dec 6). */
class ReportCardOnLayoutGuessModelTest {
    @Test fun on() = ReportCard.run("layout-guess-model", "Layout Guess Model on",
        models = { it.copy(regions = com.labelrescue.core.ml.RegionModel(RefNet.load(File("../models/region_detector.lrw").readBytes()).runner())) })
}

/**
 * Report Card speed section (StageTimingTest folded in, owner Dec 6): the fixed quick-scan photo set
 * (resources/quickscan.txt, one per scan path), ONE photo at a time, each scanned 3 times (median),
 * with the pipeline's own time per stage. Compare two commits' speed-*.txt (same PC, same day).
 */
class ReportCardSpeedTest {
    @Test fun speed() {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val want = File(javaClass.getResource("/quickscan.txt")!!.toURI()).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        val photos = PhotoKit.photos().filter { it.truth in want }
        assumeTrue("no quick-scan photos in PHOTOS", photos.isNotEmpty())
        val page = PhotoKit.page(); val models = Models(digits = PhotoKit.digits())
        val rows = ArrayList<String>(); val lines = StringBuilder(); val med = ArrayList<Double>()
        val stageSum = HashMap<String, Double>()
        var right = 0
        // Label Theatre in the runner window (display only: no cut-off; the same hooks the Report Card scans carry).
        ScanWatch.begin("Report Card speed section", photos.size * 3)
        try { for ((n, ph) in photos.withIndex()) {
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor 1))
            val runs = (1..3).map {
                live(n, photos.size, right, med, frames[0], "Speed: ${ph.name}, run $it of 3")
                val log = DiagnosticLog(); val t = System.nanoTime()
                // Like the app: the Sideways Label Check runs inside the timed scan.
                val up = PhotoKit.upright(frames, page, log)
                val out = ScanWatch.scan("${ph.name}-r$it", log, Long.MAX_VALUE, up, ph.truth) { w ->
                    RecoveryPipeline(listOf(ZxingDecoder()), page, models = models, log = log).also(w::attach).run(up, PhotoKit.userMode(), progress = w.progress)
                }!!
                Triple(out, (System.nanoTime() - t) / 1e9, log.text())
            }.sortedBy { it.second }
            val (out, s, log) = runs[1]
            val (rank, top, conf) = PhotoKit.judge(out, ph.truth)
            if (rank == 1) right++
            med += s
            val stages = log.lines().lastOrNull { "time by stage" in it }?.substringAfter("): ", "")?.split(", ")
                ?.mapNotNull { e -> Regex("(.+) ([0-9.]+) s").matchEntire(e.trim())?.destructured?.let { (k, v) -> k to v.toDouble() } }.orEmpty()
            for ((k, v) in stages) stageSum[k] = (stageSum[k] ?: 0.0) + v
            rows += listOf(ph.name, ph.truth, PhotoKit.how(out).replace(',', ';'), rank, top, conf, "%.1f".format(s),
                runs.joinToString(";") { "%.1f".format(it.second) }, stages.joinToString(";") { "${it.first}=${it.second}" }).joinToString(",")
            lines.append("${ph.name}: median ${"%.1f".format(s)} s (runs ${runs.joinToString { "%.1f".format(it.second) }}), ${PhotoKit.how(out)}, " +
                "${if (rank == 1) "RIGHT" else "rank $rank"}; ${stages.take(4).joinToString { "${it.first} ${it.second} s" }}\n")
            val head = "Report Card speed section: ${n + 1} of ${photos.size} quick-scan photos, one at a time, median of 3 runs (this PC's times)\n" +
                "right ${right}; median ${"%.1f".format(PhotoKit.median(med))} s, mean ${"%.1f".format(med.average())} s, sum ${"%.0f".format(med.sum())} s\n" +
                "time by stage (worker-seconds, median runs): " + stageSum.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${"%.0f".format(it.value)}" } + "\n\n"
            PhotoKit.write("speed", head + lines, "photo,truth,how,rank,top,top_conf,seconds,runs,stages\n" + rows.joinToString("\n") + "\n")
            ScanWatch.done = (n + 1) * 3
        } } finally { ScanWatch.end() }
    }
}

/**
 * One Report Card scan with its full diagnostic log (to explain a wrong or confident-wrong row):
 * PHOTO=<file> TRUTH=<number> SEED=<1|2> [BEHIND=1 = UPS stop off, as the card judges dual labels] [LR_NO_LOCATOR=1 = Digit Locator off], same burst, models and User Mode as [ReportCard];
 * the log goes to build/report-card-one.log (stays local: it can show label text).
 */
class ReportCardOnePhotoTest {
    @Test fun one() {
        val path = System.getenv("PHOTO"); assumeTrue(path != null && PhotoKit.modelsPresent())
        val truth = System.getenv("TRUTH") ?: ""; val sd = System.getenv("SEED")?.toIntOrNull() ?: 1
        // LEARN=1 copies the learning phase exactly (same frames: seeded by the file name).
        val burst = PhotoKit.burst(PhotoKit.load(File(path!!)), if (System.getenv("LEARN") != null) Random(File(path).name.hashCode()) else Random(truth.hashCode() xor sd))
        val log = DiagnosticLog()
        val frames = PhotoKit.upright(burst, PhotoKit.page(), log)
        val out = RecoveryPipeline(listOf(ZxingDecoder()), PhotoKit.page(), models = Models(digits = PhotoKit.digits()), log = log)
            .run(frames, PhotoKit.userMode(timeBudget = System.getenv("NO_BUDGET") == null).copy(learnFromIntact = System.getenv("LEARN") != null, stopOnUps = System.getenv("BEHIND") == null))  // BEHIND=1: the USPS scan behind a UPS stop, like the card; NO_BUDGET=1: slow machines
        val (rank, top, conf) = PhotoKit.judge(out, truth)
        log.line("REPORT CARD ONE: seed $sd, ${PhotoKit.how(out)}, rank $rank, top $top $conf%")
        File("build/report-card-one.log").writeText(log.text())
        println("rank $rank top $top $conf%")
    }
}

class ReportCardOffFocusedReReadTest {
    @Test fun off() = ReportCard.run("focused-re-read", "Data Matrix Repair Focused Re-Read off (old wide re-read, overlapping tiles' patches tried again)") {
        com.labelrescue.core.barcode.DataMatrixRescue.FOCUSED_RECROP = false }
}

/** Off in the app; this switches ON the Stretched Line Read (long text lines pulled sideways to fill the Text Reader's input). */
class ReportCardOnStretchedLineReadTest {
    @Test fun on() = ReportCard.run("stretched-line-read", "Stretched Line Read on (long lines fill the Text Reader's input width)") {
        com.labelrescue.core.ocr.PaddleLineRecognizer.STRETCH = true }
}

class ReportCardOffCombineOnceTest {
    @Test fun off() = ReportCard.run("combine-once-off", "Combine Once off (the combining step runs again even with nothing new)") { RecoveryPipeline.COMBINE_ONCE = false }
}

class ReportCardOffGroundSaverKeeps26Test {
    @Test fun off() = ReportCard.run("ground-saver-keeps-26-off", "Ground Saver Keeps 26 off (Combined Evidence Search may turn a Ground Saver label's 26 digits into 22)") { RecoveryPipeline.GS_KEEP_26 = false }
}

class ReportCardOffGroundSaverDigitsTest {
    @Test fun off() = ReportCard.run("ground-saver-digits-off", "Ground Saver Fixed Digits off (digits 15-17 of a 9261 29 number are free)") { com.labelrescue.core.usps.GroundSaver.FIXED_DIGITS = false }
}

class ReportCardOffGroundSaverStartsTest {
    @Test fun off() = ReportCard.run("ground-saver-starts-off", "Ground Saver Known Starts off (no list of 17-digit starts seen before)") { com.labelrescue.core.usps.GroundSaver.KNOWN_STARTS = false }
}

class ReportCardOffShipperMatchTest {
    @Test fun off() = ReportCard.run("shipper-match-off", "Shipper Match off (the UPS shipper number does not name the USPS number's start)") { com.labelrescue.core.usps.GroundSaver.SHIPPER_MATCH = false }
}

class ReportCardOffZipHintTest {
    @Test fun off() = ReportCard.run("zip-hint-off", "ZIP Hint off (a ZIP read elsewhere on the label does not steer the damaged USPS barcode)") { RecoveryPipeline.ZIP_HINT = false }
}
class ReportCardOffUprightBarsTest {
    @Test fun off() = ReportCard.run("upright-bars-off", "Upright Bars off (barcode readings measured backwards on an upright label are kept)") { RecoveryPipeline.UPRIGHT_BARS = false }
}
class ReportCardOffStickerFirstTest { @Test fun off() = ReportCard.run("sticker-first-off", "Sticker First off (a photo that shows only a UPS sticker gets the UPS Sticker reader after the whole label scan, not at its start)") { RecoveryPipeline.STICKER_FIRST = false } }
class ReportCardOffStickerHandOverTest {
    @Test fun off() = ReportCard.run("sticker-hand-over-off", "Sticker Hand-Over off (a UPS sticker's print seen by the label scan is not passed to the UPS Sticker reader)") { RecoveryPipeline.STICKER_HANDOVER = false }
}

class ReportCardOffTwoAgainstOneTest {
    @Test fun off() = ReportCard.run("two-against-one-off", "Two Against One off (bars + Digit Reader agreeing on a digit do not outvote the Text Reader)") { com.labelrescue.core.fusion.Fusion.TWO_AGAINST_ONE = false }
}

class ReportCardOffUspsBarcodeAreaOnlyTest {
    @Test fun off() = ReportCard.run("usps-barcode-area-only-off", "USPS Barcode Area Only off (bars measured anywhere on the photo count for the USPS number)") { RecoveryPipeline.USPS_AREA_ONLY = false }
}

class ReportCardOffFnc1AnchorTest {
    @Test fun off() = ReportCard.run("fnc1-anchor-off", "FNC1 Anchor off (a barcode cut at both ends is not placed from the FNC1 inside it)") { com.labelrescue.core.barcode.Code128Partial.FNC1_ANCHOR = false }
}

class ReportCardOffBarGainAnchorsTest {
    @Test fun off() = ReportCard.run("bar-gain-anchors-off", "Bar Gain Anchors off (start / stop patterns matched without allowing for fattened bars)") { com.labelrescue.core.barcode.Code128Partial.GAIN_ANCHORS = false }
}

class ReportCardOffCombinedEvidenceTest {
    @Test fun off() = ReportCard.run("combined-evidence", "Combined Evidence Search off (format chosen by the read vote alone)") { RecoveryPipeline.COMBINED_EVIDENCE = false }
}

class ReportCardOnPrintedLineMeshTest {
    @Test fun on() = ReportCard.run("printed-line-mesh", "Label Corner Finder extra frame + Printed Line Mesh on (unsure scans)") {
        RecoveryPipeline.WARP_FRAME = true; RecoveryPipeline.LINE_MESH = true
    }
}

/** Off in the app; this switches ON the Bar Straightener (each bar read along its own slant, an upright barcode redrawn for the decoders). */
class ReportCardOnBarStraightenerTest {
    @Test fun on() = ReportCard.run("bar-straightener", "Bar Straightener on (slanted/bent bars redrawn upright before decoding)") { RecoveryPipeline.BAR_STRAIGHTENER = true }
}

/** Off in the app; this switches ON the Curved Edge Fit inside the Label Corner Finder's extra frame (curved label sides, not straight ones). */
class ReportCardOnCurvedEdgeFitTest {
    @Test fun on() = ReportCard.run("curved-edge-fit", "Label Corner Finder extra frame with Curved Edge Fit on (unsure scans)") {
        RecoveryPipeline.WARP_FRAME = true; com.labelrescue.core.image.LabelCorners.CURVES = true
    }
}

/** Off in the app; this switches ON the Ordered Line Read (a clean whole line with a valid check digit is read in order). */
class ReportCardOnOrderedLineReadTest {
    @Test fun on() = ReportCard.run("ordered-line-read", "Ordered Line Read on (clean 22/26-digit line with a valid check digit taken in order, not by x-fit)") {
        com.labelrescue.core.ocr.OcrInterpreter.ORDERED_LINE = true }
}

/** On since Dec 17 (owner's pass rule: same answers, own job better or faster); these switch each one OFF. */
class ReportCardOffSharedTextBoxesTest { @Test fun off() = ReportCard.run("shared-text-boxes-off", "Shared Text Boxes off") { RecoveryPipeline.SHARED_BOXES = false } }
class ReportCardOffBarStraightenerTest { @Test fun off() = ReportCard.run("bar-straightener-off", "Bar Straightener off") { RecoveryPipeline.BAR_STRAIGHTENER = false } }
class ReportCardOffLabelCornerFrameTest { @Test fun off() = ReportCard.run("label-corner-frame-off", "Label Corner Finder extra frame off") { RecoveryPipeline.WARP_FRAME = false } }
class ReportCardOffOrderedLineReadTest { @Test fun off() = ReportCard.run("ordered-line-read-off", "Ordered Line Read off") { com.labelrescue.core.ocr.OcrInterpreter.ORDERED_LINE = false } }

/** Scan Planner (Dec 17, ON): the order of the tools picked per label, proofs taken at once (RecoveryPipeline.PLAN). Parts apart: the three below. */
class ReportCardOffScanPlannerTest { @Test fun off() = ReportCard.run("scan-planner-off", "Scan Planner off (one fixed tool order)") { RecoveryPipeline.PLAN = false } }
class ReportCardOffBarcodePeekTest { @Test fun off() = ReportCard.run("barcode-peek-off", "Scan Planner without Barcode Peek") { RecoveryPipeline.PLAN_PEEK = false } }
class ReportCardOff2dCodeOrderTest { @Test fun off() = ReportCard.run("2d-code-order-off", "Scan Planner without the 2D Code Order") { RecoveryPipeline.PLAN_2D_FIRST = false } }
class ReportCardOnSettleBeforeRepairTest { @Test fun on() = ReportCard.run("settle-before-repair", "Settle Before Repair (second version, 95% sure) with the All-Core Barcode Step: Data Matrix Repair left out or stopped once the audit photo's barcode readings settle the answer") { RecoveryPipeline.PLAN_SETTLE_FIRST = true } }
/** All-Core Barcode Step (Dec 17, ON): the first photo's barcode areas and its 2D pass side by side (RecoveryPipeline.ALL_CORES). */
class ReportCardOffDataMatrixEveryCoreTest { @Test fun off() = ReportCard.run("data-matrix-every-core-off", "Data Matrix Repair's tries one after another on one core") { RecoveryPipeline.DM_CORES = false } }
class ReportCardOffSurenessRefitTest { @Test fun off() = ReportCard.run("sureness-refit-off", "Sureness Double-Check Model with the first (Dec 7) weights") { com.labelrescue.core.fusion.Sureness.useRefit(false) } }
class ReportCardOffTileReadersEveryCoreTest { @Test fun off() = ReportCard.run("tile-readers-every-core-off", "the 2D pass's tiles read one after another") { RecoveryPipeline.TILE_CORES = false } }
/** Number Line Picker (Dec 17, ON): the close re-read goes to the lines that look like a tracking number (RecoveryPipeline.LINE_PICK). */
class ReportCardOffSettleBeforeRepairTest { @Test fun off() = ReportCard.run("settle-before-repair-off", "Data Matrix Repair always runs on the audit photo, however sure the printed number is") { RecoveryPipeline.PLAN_SETTLE_FIRST = false } }
class ReportCardOffNumberLinePickerTest { @Test fun off() = ReportCard.run("number-line-picker-off", "the close re-read takes the first two lines with 12+ digits") { RecoveryPipeline.LINE_PICK = false } }
/** Re-Alignment On Every Core (Dec 17, ON): the combining step's re-alignment passes side by side (RecoveryPipeline.REALIGN_CORES). */
class ReportCardOffReAlignmentEveryCoreTest { @Test fun off() = ReportCard.run("re-alignment-every-core-off", "the re-alignment passes on one core") { RecoveryPipeline.REALIGN_CORES = false } }
/** Digit Reader On Every Core (Dec 18, ON): the combining step reads each photo's digits side by side (RecoveryPipeline.DIGIT_CORES). */
class ReportCardOffFiveLooksPerDigitTest {
    @Test fun off() = ReportCard.run("five-looks-per-digit-off", "Five Looks Per Digit off (Digit Reader reads each digit once, as cut)") {
        com.labelrescue.core.ml.DigitModel.LOOKS = false }
}

class ReportCardOnThreeCloseLinesTest {
    @Test fun on() = ReportCard.run("three-close-lines", "Three Close Lines on (the close re-read takes three lines per photo instead of two)") {
        RecoveryPipeline.CLOSE_LINES = 3 }
}

class ReportCardOffDigitReaderEveryCoreTest { @Test fun off() = ReportCard.run("digit-reader-every-core-off", "each photo's digits placed and read one photo after another") { RecoveryPipeline.DIGIT_CORES = false } }
class ReportCardOffSidewaysTest { @Test fun off() = ReportCard.run("sideways-off", "Sideways Label Check off (sideways photos scanned as they are)") { com.labelrescue.core.ocr.SidewaysCheck.ON = false } }
class ReportCardOffPhase1CoresTest { @Test fun off() = ReportCard.run("phase1-cores-off", "Phase 1 reads the photos one after another (Phase 1 On Every Core off)") { RecoveryPipeline.PHASE1_CORES = false } }
class ReportCardOffAllCoreBarcodeStepTest { @Test fun off() = ReportCard.run("all-core-barcode-step-off", "the first photo's barcode step on one core, area after area") { RecoveryPipeline.ALL_CORES = false } }

/**
 * Same Answer Check (for speed work that must not change any answer): SAME_PHOTOS=<file of "path|true number" lines, paths
 * relative to SAME_ROOT>, each scanned like a Report Card scan but without the time limit (so a slow machine gives the same
 * result); writes build/same-answer.txt: per scan the ending, every fused digit distribution to the last bit, per-source reads
 * and the UPS numbers. Run before and after a change: the two files must be identical. [BEHIND=1 = UPS stop off.]
 */
class SameAnswerTest {
    @Test fun same() {
        val list = System.getenv("SAME_PHOTOS"); assumeTrue(list != null && PhotoKit.modelsPresent())
        val root = File(System.getenv("SAME_ROOT") ?: "."); val sb = StringBuilder(); val times = StringBuilder()
        for (ln in File(list!!).readLines().filter { it.isNotBlank() }) {
            val (path, truth) = ln.split("|")
            for (behind in listOf(false, true)) {
                val burst = PhotoKit.burst(PhotoKit.load(File(root, path)), Random(truth.hashCode() xor 1))
                val t0 = System.nanoTime(); val cpu0 = cpuAll()
                val frames = PhotoKit.upright(burst, PhotoKit.page())
                val out = RecoveryPipeline(listOf(ZxingDecoder()), PhotoKit.page(), models = Models(digits = PhotoKit.digits()))
                    .run(frames, PhotoKit.userMode(timeBudget = false).copy(stopOnUps = !behind))
                val wall = (System.nanoTime() - t0) / 1e9; val cpu = (cpuAll() - cpu0) / 1e9
                val (rank, top, conf) = PhotoKit.judge(out, truth)
                sb.append("== ${File(path).name} behind=$behind ${PhotoKit.how(out)} rank $rank top $top $conf% full=${out.fullDecode?.tracking} zip=${out.zip} format=${out.format}\n")
                out.slots.forEachIndexed { i, s -> sb.append("#$i ${s.probs.joinToString(",") { java.lang.Double.doubleToLongBits(it).toString(16) }}\n") }
                out.perSource.toSortedMap().forEach { (src, l) -> sb.append("$src ${l.joinToString("|") { d -> d?.probs?.joinToString(",") { java.lang.Double.doubleToLongBits(it).toString(16) } ?: "-" }}\n") }
                sb.append("ups ${out.ups}\n")
                times.append("%s behind=%s wall %.1f s cpu %.1f s rank %d %d%%\n".format(File(path).name, behind, wall, cpu, rank, conf))
                if (out.ups.isEmpty() && out.format != null && !behind) break   // no UPS stop: the second scan would be the same
            }
            File("build/same-answer.txt").writeText(sb.toString()); File("build/same-answer-times.txt").writeText(times.toString())
        }
    }
    /** CPU time of every thread in this JVM so far (ns), ended threads included. */
    private fun cpuAll(): Long = (java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).processCpuTime
}
class ReportCardOffSurenessRefit2Test { @Test fun off() = ReportCard.run("sureness-refit2-off", "Sureness Double-Check Model with the Dec 17 weights (Dec 19 refit off)") { com.labelrescue.core.fusion.Sureness.useDec17() } }
class ReportCardOffSplitSideCutTest { @Test fun off() = ReportCard.run("split-side-cut-off", "Split Side Cut off (where heavy print fuses two digits, a Digit Crop's side is the equal split's guess, not the least-ink column at the box's side)") { com.labelrescue.core.ml.CharCrop.SPLIT_SIDE = false } }
class ReportCardOffTornLineTest { @Test fun off() = ReportCard.run("torn-line-off", "Torn Line Read off (a number line read much shorter than the format, e.g. torn off at the front, is not placed by its 6-digit windows against the barcode's digits)") { com.labelrescue.core.ocr.OcrInterpreter.TORN_LINE = false } }
/** The same exam photos, each half-turned: what a photo taken upside down scores, with the check on and off (compare the two with each other). */
class ReportCardHalfTurnedTest { @Test fun on() { ReportCard.HALF_TURNED = true; try { ReportCard.run("half-turned", "every photo half-turned, All On") } finally { ReportCard.HALF_TURNED = false } } }
class ReportCardHalfTurnedOffUpsideDownTest { @Test fun off() { ReportCard.HALF_TURNED = true; try { ReportCard.run("half-turned-upside-down-off", "every photo half-turned, Upside-Down Label Check off") { com.labelrescue.core.ocr.SidewaysCheck.UPSIDE = false } } finally { ReportCard.HALF_TURNED = false } } }
class ReportCardOffUpsideDownTest { @Test fun off() = ReportCard.run("upside-down-off", "Upside-Down Label Check off (a photo taken upside down is scanned as it is)") { com.labelrescue.core.ocr.SidewaysCheck.UPSIDE = false } }
class ReportCardOffRuleBlankTest { @Test fun off() = ReportCard.run("rule-blank-off", "Ruled Line Blank off (a heavy ruled line right under or over the number line shows as a black bar in the Digit Crops)") { com.labelrescue.core.ml.CharCrop.RULE_BLANK = false } }
class ReportCardOffNeighbourGapSidesTest { @Test fun off() = ReportCard.run("neighbour-gap-sides-off", "Neighbour Gap Sides off (the Digit Crop's side margin may hold a sliver of the next digit)") { com.labelrescue.core.ml.CharCrop.GAP_SIDE = false } }
class ReportCardOnDamagedDigitKeepsBoxTest { @Test fun on() = ReportCard.run("damaged-digit-keeps-box-on", "Damaged Digit Keeps Its Box on (a half-gone digit keeps its true size and place, never its neighbour)") { com.labelrescue.core.ml.CharCrop.KEEP_BOX = true } }
class ReportCardOffThinRuleBlankTest { @Test fun off() = ReportCard.run("thin-rule-blank-off", "Thin Ruled Line Blank off (only a heavy ruled line in the Digit Crop's margin is blanked)") { com.labelrescue.core.ml.CharCrop.THIN_RULE = false } }
class ReportCardOffBoxTbTest { @Test fun off() = ReportCard.run("box-tb-off", "Box-Led Top And Bottom off (a Digit Crop may reach to a ruled bar beyond the Digit Locator's box, and the feet of heavy bold digits may be taken for a ruled line)") { com.labelrescue.core.ml.CharCrop.BOX_TB = false } }
class ReportCardOff1ZMeans26Test { @Test fun off() = ReportCard.run("1z-means-26-off", "1Z Means 26 off (a printed 1Z number read on the label no longer counts like the words SurePost / Ground Saver for the USPS number's length)") { com.labelrescue.core.fusion.RecoveryPipeline.ONE_Z_26 = false } }
class ReportCardOffBoxLedCutTest { @Test fun off() = ReportCard.run("box-led-cut-off", "Box-Led Cut off (a Digit Crop's sides follow the ink found, also when heavy print fuses neighbouring digits)") { com.labelrescue.core.ml.CharCrop.BOX_LED = false } }
class ReportCardOffBarcodeDisputeTest { @Test fun off() = ReportCard.run("barcode-dispute-off", "Barcode Dispute off (print and barcode standing for two valid numbers no longer holds the answer under 75%)") { com.labelrescue.core.fusion.Sureness.BC_DISPUTE = false } }
class ReportCardOffDigitReaderTeamTest { @Test fun off() = ReportCard.run("digit-reader-team-off", "Digit Reader Team off (only the first of the Digit Reader's seeds reads)") { com.labelrescue.core.ml.DigitModel.TEAM = false } }
class ReportCardOnDigitTeamFullTest { @Test fun on() = ReportCard.run("digit-team-full", "Digit Reader Team: every member takes all five looks (15 passes instead of 5)") { com.labelrescue.core.ml.DigitModel.TEAM_SPREAD = false } }
class ReportCardOffUpsOnlyLabelTest { @Test fun off() = ReportCard.run("ups-only-label-off", "UPS Only Label off (a plain UPS label with no USPS word and no dual-label 1Z is scanned to the end like any label)") { com.labelrescue.core.fusion.RecoveryPipeline.UPS_ONLY = false } }
class ReportCardOnDigitMember2Test { @Test fun on() = ReportCard.run("digit-member-2", "Only the Digit Reader Team's second seed reads (retrain verdict: do the candidate's own seeds agree on a lost scan?)") { com.labelrescue.core.ml.DigitModel.ONLY_MEMBER = 1 } }
class ReportCardOnDigitMember3Test { @Test fun on() = ReportCard.run("digit-member-3", "Only the Digit Reader Team's third seed reads (retrain verdict: do the candidate's own seeds agree on a lost scan?)") { com.labelrescue.core.ml.DigitModel.ONLY_MEMBER = 2 } }
