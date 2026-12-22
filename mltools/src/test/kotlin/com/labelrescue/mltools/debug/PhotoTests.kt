package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.Filters
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Tests on the owner's full-resolution label photos (the PC runner's "photo-test" jobs; the photos
 * stay on the PC). PHOTOS = a "path|true number" list (paths relative to the list's folder or
 * absolute). Text summaries go to $LR_OUT/<test>.txt (the job's result text), tables to
 * $LR_OUT/files/<test>.csv (returned files); without LR_OUT both go to build/photo-tests/.
 * EVERY=n uses every n-th photo; LIMIT=n at most n photos.
 *
 * One photo per label, so a phone burst is imitated from it: full-resolution stills (the photo
 * itself, then a slightly moved copy) and stream frames at the camera's analysis size (2560 px),
 * each with its own small tilt, scale, shift, focus blur and noise. Times are this PC's, not the
 * phone's: compare stages and settings with each other, not with phone seconds.
 */
internal object PhotoKit {
    class Photo(val name: String, val truth: String, val file: File)

    fun photos(): List<Photo> {
        val list = System.getenv("PHOTOS")?.let { File(it) }
        assumeTrue("PHOTOS not set", list != null && list.exists())
        // The runner's job scale (LR_SCALE, 0.05..2) picks a share of the photos for photo-test jobs:
        // 0.3 = every 3rd photo (a full-size StageTimingTest over every photo ran past 8 hours).
        val scale = System.getenv("LR_SCALE")?.toDoubleOrNull()?.takeIf { System.getenv("LR_KIND") == "photo-test" && it < 1.0 }
        val every = System.getenv("EVERY")?.toIntOrNull()?.coerceAtLeast(1) ?: scale?.let { Math.round(1 / it).toInt().coerceAtLeast(1) } ?: 1
        val limit = System.getenv("LIMIT")?.toIntOrNull() ?: Int.MAX_VALUE
        return list!!.readLines().mapNotNull { row ->
            val p = row.split("|").map { it.trim() }
            if (p.size < 2 || p[1].isEmpty()) return@mapNotNull null
            val f = File(p[0]).let { if (it.isAbsolute) it else File(list.parentFile, p[0]) }
            if (f.exists() && com.labelrescue.mltools.ExamSplit.keep(p[1])) Photo(f.nameWithoutExtension, p[1], f) else null
        }.filterIndexed { i, _ -> i % every == 0 }.take(limit)
    }

    fun load(f: File): GrayImage {
        val bi = ImageIO.read(f)
        val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        return GrayImage.fromArgb(bi.width, bi.height, px)
    }

    fun page() = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()),
        PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), com.labelrescue.mltools.PpocrModels.dict.readLines()))
    /** Sideways Label Check as the app runs it (before the scan, on the first photo; its time counts as scan time). */
    fun upright(frames: List<GrayImage>, page: PaddlePage, log: DiagnosticLog? = null): List<GrayImage> {
        if (!com.labelrescue.core.ocr.SidewaysCheck.ON || frames.isEmpty()) return frames
        val v = com.labelrescue.core.ocr.SidewaysCheck.check(frames[0], page::detect, page.lineReader)
        log?.line(if (v.turns == 0) "sideways check: ${v.note} (${v.ms} ms)" else "sideways label: turned ${v.turns} quarter turn(s) clockwise (${v.note}; ${v.ms} ms)")
        return com.labelrescue.core.ocr.SidewaysCheck.turn(frames, v.turns)
    }
    // Photo set (PHOTO_SET, default the held-out exam) and its digit model: see ExamSplit.
    /**
     * The Digit Locator as the phone runs it (on since Dec 16): the model takes strips of one fixed width, shorter ones
     * padded. LR_NO_LOCATOR=1 = off (digit grid).
     */
    private val locator: Unit by lazy {
        val f = File("../models/digit_locator.lrw")
        if (System.getenv("LR_NO_LOCATOR") == null && f.exists()) com.labelrescue.core.fusion.DigitLocator.NET =
            com.labelrescue.core.fusion.DigitLocator.fixedWidth(RefNet.load(f.readBytes()).runner(), com.labelrescue.core.fusion.DigitLocator.MAX_W)
    }
    fun digits() = locator.let { _ -> DigitModel(com.labelrescue.mltools.ExamSplit.digitModelFiles(File("../models")).map { RefNet.load(it.readBytes()).runner() }) }
    fun setNote() = "photos: ${com.labelrescue.mltools.ExamSplit.set} set; digit model ${com.labelrescue.mltools.ExamSplit.digitModelFiles(File("../models")).joinToString(" + ") { it.name }}"
    fun modelsPresent() = com.labelrescue.mltools.PpocrModels.det().exists() && com.labelrescue.mltools.PpocrModels.rec().exists()

    /** The app's User Mode settings (AppViewModel), optionally without the one-minute answer. */
    fun userMode(timeBudget: Boolean = true) = RecoveryPipeline.Options(
        stopOnUps = true, timeBudgetMs = if (timeBudget) 60_000L else Long.MAX_VALUE, giveUpWhenEmpty = true,
        rescueBudgetMs = 30_000L, barcodeFrames = 3)

    /** The app's burst order: still, 6 stream frames, mid-burst still, 6 stream frames (14 in all). */
    fun burst(photo: GrayImage, rnd: Random, n: Int = 14): List<GrayImage> {
        val stream = photo.limited(2560)
        // Every frame's random draws are taken first, in the old order, so the frames are identical to the one-by-one
        // build; the pixel work then runs on all cores (audit R8; the scan clock starts after the burst).
        val draws = (0 until n).map { k -> if (k == 0) null else Draws(rnd, sharp = k == 7) }
        return (0 until n).toList().parallelStream().map { k ->
            when (k) {
                0 -> photo
                7 -> vary(photo, draws[k]!!)
                else -> vary(stream, draws[k]!!)
            }
        }.collect(java.util.stream.Collectors.toList())
    }

    /** One frame's random draws, in the order the old build took them. */
    private class Draws(rnd: Random, sharp: Boolean) {
        val a = Math.toRadians(rnd.nextDouble(-1.0, 1.0)); val s = rnd.nextDouble(0.97, 1.03)
        val dxf = rnd.nextDouble(-0.015, 0.015); val dyf = rnd.nextDouble(-0.015, 0.015)
        val sigma = if (sharp) rnd.nextDouble(0.0, 0.5) else rnd.nextDouble(0.3, 1.2)
        val seed = rnd.nextLong(); val sd = rnd.nextDouble(2.0, 5.0)
    }

    private fun vary(img: GrayImage, d: Draws): GrayImage {
        // 95th-percentile grey (paper) from a histogram: the same value as sorting every pixel, ~100x faster (audit R8).
        val paper = run {
            val hist = IntArray(256); for (b in img.data) hist[b.toInt() and 0xFF]++
            val k = (img.data.size * 0.95).toInt(); var seen = 0; var v = 0
            while (seen + hist[v] <= k) { seen += hist[v]; v++ }
            v
        }
        val a = d.a; val s = d.s
        val dx = d.dxf * img.width; val dy = d.dyf * img.height
        val cx = img.width / 2.0; val cy = img.height / 2.0
        val ca = cos(a) / s; val sa = sin(a) / s
        var o = GrayImage.filled(img.width, img.height, paper)
        for (y in 0 until o.height) for (x in 0 until o.width) {
            val u = x - cx - dx; val v = y - cy - dy
            o[x, y] = img.sample(ca * u + sa * v + cx, -sa * u + ca * v + cy, paper).roundToInt().coerceIn(0, 255)
        }
        val sigma = d.sigma
        if (sigma > 0.2) o = Filters.gaussianBlur(o, sigma)
        val jr = java.util.Random(d.seed); val sd = d.sd
        for (i in o.data.indices) o.data[i] = ((o.data[i].toInt() and 0xFF) + jr.nextGaussian() * sd).roundToInt().coerceIn(0, 255).toByte()
        return o
    }

    /** Rank of [truth] among the answers (1 = top, 0 = not listed), the top answer and its confidence. */
    fun judge(out: RecoveryOutput, truth: String): Triple<Int, String, Int> {
        out.fullDecode?.let { return Triple(if (it.tracking == truth) 1 else 0, it.tracking, 100) }
        val f = out.format ?: return Triple(0, "-", 0)
        // As the app shows it: the Sureness Double-Check Model's percentage (wired Dec 7; earlier results are the raw share).
        val r = com.labelrescue.core.fusion.Sureness.applyTo(out, CandidateEngine().rank(f, out.slots, out.prior(HistoryStats.EMPTY), out.exactEvidence()))
        val i = r.candidates.indexOfFirst { it.tracking == truth }
        val best = r.candidates.firstOrNull()
        return Triple(i + 1, best?.tracking ?: "-", ((best?.confidence ?: 0.0) * 100).roundToInt())
    }

    fun how(out: RecoveryOutput) = when {
        out.fullDecode != null -> "decode:${out.fullDecodeBy ?: "?"}"
        out.format == null && out.ups.isNotEmpty() -> "ups-stop"
        out.notes.any { "read clearly" in it } -> "quick"
        else -> "recovered"
    }

    /** Writes the summary and the table (called after every photo, so a cut-off run still reports). */
    fun write(test: String, summary: String, csv: String) {
        val base = System.getenv("LR_OUT")?.let { File(it) } ?: File("build/photo-tests")
        File(base, "files").mkdirs()
        File(base, "$test.txt").writeText("(${setNote()})\n" + summary)
        File(base, "files/$test.csv").writeText(csv)
    }

    fun median(v: List<Double>) = if (v.isEmpty()) 0.0 else v.sorted()[v.size / 2]
}

/**
 * Where a scan's time goes, per stage, on full-resolution photos in User Mode (the Friday timing
 * job): total time, the pipeline's own "time by stage" sums, frames used, and the outcome.
 */
/** PC runner dashboard: the label being scanned, the strip of labels done, running score and time. */
internal fun live(n: Int, total: Int, right: Int, times: List<Double>, photo: com.labelrescue.core.image.GrayImage, step: String,
                  title: String? = null, extraStats: List<Triple<String, String, String>> = emptyList(), extraPanels: List<Pair<String, String>> = emptyList(),
                  split: Triple<Int, Int, Int>? = null, timeLabel: String = "Median time") {
    val f = com.labelrescue.mltools.LiveFeed
    if (!f.on) return
    f.gray("photo.ppm", photo, 420)
    f.update(title ?: "Scan test on your photos (User Mode, ${com.labelrescue.mltools.ExamSplit.set} set)", step, n.toDouble() / total,
        listOf(Triple("Labels done", "$n of $total", "#e6edf3"), Triple("Right", "$right", "#22c55e")) +
            // Owner, Dec 7: "wrong / missed" mixed in-the-list answers and UPS stops (correct) with real misses.
            (if (split == null) listOf(Triple("Wrong / missed", "${n - right}", "#ef4444"))
             else listOf(Triple("In the list", "${split.first}", "#f59e0b"), Triple("UPS stop (correct)", "${split.second}", "#94a3b8"), Triple("Wrong", "${split.third}", "#ef4444"))) +
            listOf(Triple(timeLabel, if (times.isEmpty()) "-" else "%.1f s".format(java.util.Locale.US, PhotoKit.median(times)), "#3b82f6")) + extraStats,
        listOf("photo.ppm" to "now scanning") + extraPanels + listOf("labels.ppm" to "labels done (green right, orange in list, red wrong)"))
}

class StageTimingTest {
    /**
     * Keep-or-drop runs for a candidate model (CLAUDE.md rule): when models/candidates/region_detector.lrw
     * is in the commit, the job runs the exam with the region finder off and on, burst seeds 1 and 2
     * (reports stage-timing-off1/on1/off2/on2); else one run as before (REGIONS = a region_detector.lrw
     * to switch it on, SEED = burst seed).
     */
    @Test fun stageTiming() {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val cand = File("../models/candidates/region_detector.lrw")
        if (cand.exists() && System.getenv("REGIONS") == null) {
            for (sd in 1..2) for (on in listOf(false, true)) timing(if (on) cand else null, sd, "stage-timing-${if (on) "on" else "off"}$sd")
        } else timing(System.getenv("REGIONS")?.let { File(it) }, System.getenv("SEED")?.toIntOrNull() ?: 0, "stage-timing")
    }

    private fun timing(regionsFile: File?, seed: Int, name: String) {
        val photos = PhotoKit.photos()
        val regions = regionsFile?.let { com.labelrescue.core.ml.RegionModel(RefNet.load(it.readBytes()).runner()) }
        val page = PhotoKit.page(); val models = Models(digits = PhotoKit.digits(), regions = regions)
        val rows = ArrayList<String>(); val lines = StringBuilder(); val totals = ArrayList<Double>()
        val stageSum = HashMap<String, Double>()
        var rank1 = 0
        // Label Theatre in the runner window (display only: no cut-off, the scan runs as before).
        ScanWatch.begin("Stage timing", photos.size)
        try { for ((n, ph) in photos.withIndex()) {
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode() xor seed))
            val log = DiagnosticLog()
            live(n, photos.size, rank1, totals, frames[0], "Scanning label ${n + 1} of ${photos.size}")
            val t = System.nanoTime()
            val out = ScanWatch.scan(ph.name, log, Long.MAX_VALUE, frames, ph.truth) { w ->
                RecoveryPipeline(listOf(ZxingDecoder()), page, models = models, log = log).also(w::attach).run(frames, PhotoKit.userMode(), progress = w.progress)
            }!!
            val s = (System.nanoTime() - t) / 1e9
            File("build/photo-tests").mkdirs(); File("build/photo-tests/${ph.name}.log").writeText(log.text())   // stays in the box
            val (rank, top, conf) = PhotoKit.judge(out, ph.truth)
            if (rank == 1) rank1++
            totals += s
            com.labelrescue.mltools.LiveFeed.strip("labels.ppm", rank, photos.size)
            // "time by stage (...): text 41.2 s, barcode 12.0 s, ..."
            val stages = log.text().lines().lastOrNull { "time by stage" in it }?.substringAfter("): ", "")?.split(", ")
                ?.mapNotNull { e -> Regex("(.+) ([0-9.]+) s").matchEntire(e.trim())?.destructured?.let { (k, v) -> k to v.toDouble() } }.orEmpty()
            for ((k, v) in stages) stageSum[k] = (stageSum[k] ?: 0.0) + v
            val stage1 = log.text().lines().firstOrNull { "stage 1 (printed number" in it }?.let { Regex("frames, (\\d+) s").find(it)?.groupValues?.get(1) } ?: ""
            rows += listOf(ph.name, ph.truth, "%.1f".format(s), out.framesUsed, PhotoKit.how(out), rank, top, conf, stage1,
                stages.joinToString(";") { "${it.first}=${it.second}" }).joinToString(",")
            lines.append("${ph.name} ${ph.truth}: ${"%.1f".format(s)} s, ${out.framesUsed} frames, ${PhotoKit.how(out)}, " +
                "${if (rank == 1) "RIGHT" else if (rank > 1) "rank $rank" else "WRONG/none"} (top $top $conf%); ${stages.take(4).joinToString { "${it.first} ${it.second} s" }}\n")
            val k = n + 1
            val head = "Stage timing, User Mode, $k of ${photos.size} photos (this PC's times; region finder ${if (regions != null) "on" else "off"}, seed $seed)\n" +
                "right $rank1/$k; total time median ${"%.1f".format(PhotoKit.median(totals))} s, mean ${"%.1f".format(totals.average())} s, " +
                "over 60 s: ${totals.count { it > 60 }}, over 120 s: ${totals.count { it > 120 }}\n" +
                "time by stage, summed over all photos (worker-seconds): " +
                stageSum.entries.sortedByDescending { it.value }.joinToString { "${it.key} ${"%.0f".format(it.value)}" } + "\n\n"
            PhotoKit.write(name, head + lines,
                "photo,truth,seconds,frames_used,how,rank,top,top_conf,stage1_s,stages\n" + rows.joinToString("\n") + "\n")
            ScanWatch.done = k
        } } finally { ScanWatch.end() }
    }
}

/**
 * How much each extra burst frame is worth (the Friday frame-value test): every photo's burst is
 * replayed with only its first 2, 4, 8 and 14 frames (FRAME_SETS), User Mode without the one-minute
 * cut (so the frames, not the clock, decide). Accuracy and time per setting decide whether a
 * shorter or adaptive burst loses anything.
 */
class FrameValueTest {
    @Test fun frameValue() {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val sets = (System.getenv("FRAME_SETS") ?: "2,4,8,14").split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..14 }
        val photos = PhotoKit.photos()
        val page = PhotoKit.page(); val models = Models(digits = PhotoKit.digits())
        val rows = ArrayList<String>()
        val right = IntArray(sets.size); val decoded = IntArray(sets.size); val times = List(sets.size) { ArrayList<Double>() }
        // Labels the full burst didn't decode outright (the damaged ones): where frames matter.
        val hardRight = IntArray(sets.size); var hard = 0
        // Label Theatre in the runner window (display only: no cut-off, the scans run as before).
        ScanWatch.begin("Burst Test", photos.size * sets.size)
        try { for ((n, ph) in photos.withIndex()) {
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode()))
            val res = sets.map { k ->
                val t = System.nanoTime()
                val fs = frames.take(k)
                val out = ScanWatch.scan("${ph.name}-f$k", DiagnosticLog(), Long.MAX_VALUE, fs, ph.truth) { w ->
                    RecoveryPipeline(listOf(ZxingDecoder()), page, models = models).also(w::attach).run(fs, PhotoKit.userMode(timeBudget = false), progress = w.progress)
                }!!
                Triple(out, PhotoKit.judge(out, ph.truth), (System.nanoTime() - t) / 1e9)
            }
            val isHard = res.last().first.fullDecode == null
            if (isHard) hard++
            // Live view: the photo, and right so far for each burst length.
            com.labelrescue.mltools.LiveFeed.gray("photo.ppm", frames[0], 420)
            com.labelrescue.mltools.LiveFeed.update("Burst Test (determining how many frames is necessary)", "Photo ${n + 1} of ${photos.size} (${ph.name})", (n + 1.0) / photos.size,
                sets.indices.map { i -> Triple("First ${sets[i]} frames right", "${right[i] + if (res[i].second.first == 1) 1 else 0} of ${n + 1}", listOf("#3b82f6", "#22c55e", "#a78bfa", "#f59e0b")[i % 4]) },
                listOf("photo.ppm" to "now scanning"))
            for ((i, r) in res.withIndex()) {
                if (r.second.first == 1) { right[i]++; if (isHard) hardRight[i]++ }
                if (r.first.fullDecode != null) decoded[i]++
                times[i] += r.third
                rows += listOf(ph.name, ph.truth, sets[i], "%.1f".format(r.third), PhotoKit.how(r.first), r.second.first, r.second.second, r.second.third).joinToString(",")
            }
            val k = n + 1
            val sb = StringBuilder("Frame value, $k of ${photos.size} photos (User Mode, no time cut; this PC's times)\n")
            for (i in sets.indices) sb.append("first ${sets[i]} frames: right ${right[i]}/$k, decoded ${decoded[i]}, " +
                "not-decoded labels right ${hardRight[i]}/$hard, time median ${"%.1f".format(PhotoKit.median(times[i]))} s, mean ${"%.1f".format(times[i].average())} s\n")
            PhotoKit.write("frame-value", sb.toString(), "photo,truth,frames,seconds,how,rank,top,top_conf\n" + rows.joinToString("\n") + "\n")
            ScanWatch.done = k * sets.size
        } } finally { ScanWatch.end() }
    }
}

/**
 * Report Card: the Digit Cropper's real-photo score (RealCropsTest merged in, owner Dec 6). Does the
 * app cut the printed digits right on its own (learn mode on intact labels, as the app does)? For
 * every photo whose barcode decodes to the true number, each Digit Crop is read by the Digit Reader
 * Model: a crop it reads as another digit, or with no clear glyph, or a box far off the label's usual
 * digit height, is flagged (barcode slices, neighbours, cut-off digits), and a digit the cropper
 * found no box for at all counts as a failure too ("missing"). Flagged Digit Crops go on a sheet
 * (files/digit-cropper-flagged.png: true digit, position and why under each) for a quick eye check.
 * Later (needs the layout tool): damaged proven labels, scored against true digit boxes.
 */
/** The same score with curved digit bands on (keep-or-drop for that Digit Cropper change, Dec 6). */
class ReportCardDigitCropperCurvedTest {
    @Test fun digitCropper() {
        com.labelrescue.core.ocr.PaddleLineRecognizer.CURVED_BAND = true
        try { ReportCardDigitCropperTest().score("digit-cropper-curved") } finally { com.labelrescue.core.ocr.PaddleLineRecognizer.CURVED_BAND = false }
    }
}

class ReportCardDigitCropperTest {
    @Test fun digitCropper() = score("digit-cropper")

    fun score(name: String) {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val photos = PhotoKit.photos()
        val page = PhotoKit.page(); val digits = PhotoKit.digits()
        val rows = ArrayList<String>(); val lines = StringBuilder()
        var used = 0; var clean = 0; var crops = 0; var flagged = 0; var notDecoded = 0; var missing = 0
        val sheet = ArrayList<Pair<GrayImage, String>>()
        for ((n, ph) in photos.withIndex()) {
            val img = PhotoKit.load(ph.file)
            val frames = listOf(img.limited(1440), img)
            val out = RecoveryPipeline(listOf(ZxingDecoder()), page).run(frames, RecoveryPipeline.Options(learnFromIntact = true))
            com.labelrescue.mltools.LiveFeed.gray("photo.ppm", img, 420)
            com.labelrescue.mltools.LiveFeed.update("Report Card: Digit Cropper On Your Photos", "Photo ${n + 1} of ${photos.size} (${ph.name})", (n + 1.0) / photos.size,
                listOf(Triple("Labels with every digit clean", "$clean of $used", "#22c55e"), Triple("Digits failed", "${flagged + missing} of $crops", "#ef4444"),
                    Triple("Barcode didn't prove the number", "$notDecoded", "#f59e0b")),
                listOf("photo.ppm" to "now cutting digits", "cut.ppm" to "Last label's Digit Crops (red = failed)"))
            if (out.fullDecode?.tracking != ph.truth) {
                notDecoded++
                lines.append("${ph.name} ${ph.truth}: no decode of the true number (${out.fullDecode?.tracking ?: "none"})\n")
            } else {
                used++
                val hMed = PhotoKit.median(out.locations.values.map { it.box.height.toDouble() })
                val bad = ArrayList<String>()
                for ((pos, loc) in out.locations.toSortedMap()) {
                    val f = frames[loc.frame]
                    val glyph = CharCrop.glyphAt(f, loc.box)
                    val p = digits.classify(f, loc.box, glyph)
                    val read = p.indices.maxByOrNull { p[it] }!!
                    val want = ph.truth.getOrNull(pos)?.digitToIntOrNull() ?: continue
                    val why = when {
                        glyph == null -> "no glyph"
                        read != want -> "reads $read"
                        hMed > 0 && (loc.box.height > 1.6 * hMed || loc.box.height < 0.6 * hMed) -> "height ${loc.box.height}/${hMed.toInt()}"
                        else -> null
                    }
                    crops++
                    if (why != null) {
                        flagged++; bad += "$pos:$want $why"
                        if (sheet.size < 600) runCatching {
                            // The model's own 32x32 input beside the Digit Crop (Dec 7: clean 3s read as 8, 5s as 6).
                            val inp = com.labelrescue.core.ml.CharCrop.extract(f, loc.box, glyph)
                            val m = GrayImage(com.labelrescue.core.ml.CharCrop.SIZE, com.labelrescue.core.ml.CharCrop.SIZE)
                            for (i in inp.indices) m[i % m.width, i / m.width] = 255 - (inp[i] * 255f).toInt().coerceIn(0, 255)  // ink is 1
                            sheet += f.crop(loc.box) to "$want@$pos ${why.take(9)}"
                            sheet += m to "model input"
                        }
                    }
                    rows += listOf(ph.name, ph.truth, pos, want, read, "%.2f".format(p[want]), loc.box.width, loc.box.height, loc.frame, why ?: "").joinToString(",")
                }
                val lost = ph.truth.indices.filter { ph.truth[it].isDigit() && it !in out.locations }
                missing += lost.size; crops += lost.size
                if (lost.isNotEmpty()) bad += "missing ${lost.joinToString(" ")}"
                for (pos in lost) rows += listOf(ph.name, ph.truth, pos, ph.truth[pos], "", "", "", "", "", "missing").joinToString(",")
                if (bad.isEmpty()) clean++
                lines.append("${ph.name} ${ph.truth}: ${out.locations.size} crops${if (bad.isEmpty()) ", all clean" else "; flagged ${bad.joinToString("; ")}"}\n")
                // Runner window: the number line with every box and Digit Crop, failed ones in red (display only, after the score).
                if (com.labelrescue.mltools.LiveFeed.on) {
                    val badPos = bad.mapNotNull { it.substringBefore(':').toIntOrNull() }.toSet()
                    val f0 = out.locations.values.groupingBy { it.frame }.eachCount().maxByOrNull { it.value }?.key
                    if (f0 != null) LiveViews.cutter(frames[f0], out.locations.toSortedMap().filter { it.value.frame == f0 && it.key < ph.truth.length }.map { (pos, l) ->
                        LiveViews.Cut(l.box, CharCrop.extract(frames[f0], l.box), ph.truth[pos], if (pos in badPos) 0xef4444 else 0x22c55e) })
                }
            }
            val k = n + 1
            val head = "Report Card, Digit Cropper on real photos, $k of ${photos.size} photos: $used decoded to the true number ($notDecoded not); " +
                "labels with every digit cut clean $clean/$used; digits failed ${flagged + missing}/$crops (flagged $flagged, missing $missing)\n\n"
            if (sheet.isNotEmpty()) flaggedSheet(sheet)
            PhotoKit.write(name, head + lines, "photo,truth,pos,digit,model_read,p_true,box_w,box_h,frame,flag\n" + rows.joinToString("\n") + "\n")
        }
    }

    /** Flagged Digit Crops, 10 per row, sharp pixels (nearest neighbour), the reason under each. */
    private fun flaggedSheet(items: List<Pair<GrayImage, String>>) {
        val cw = 96; val ch = 112; val cols = 10; val rowsN = (items.size + cols - 1) / cols
        val img = java.awt.image.BufferedImage(cols * cw, rowsN * ch, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.color = java.awt.Color.WHITE; g.fillRect(0, 0, img.width, img.height)
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_NEAREST_NEIGHBOR)
        g.font = java.awt.Font(java.awt.Font.SANS_SERIF, java.awt.Font.PLAIN, 11)
        for ((i, it) in items.withIndex()) {
            val (crop, label) = it
            val bi = java.awt.image.BufferedImage(crop.width, crop.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            for (y in 0 until crop.height) for (x in 0 until crop.width) { val v = crop[x, y]; bi.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
            val sc = minOf(88.0 / crop.width, 88.0 / crop.height)
            val x0 = (i % cols) * cw + 4; val y0 = (i / cols) * ch + 4
            g.drawImage(bi, x0, y0, (crop.width * sc).toInt().coerceAtLeast(1), (crop.height * sc).toInt().coerceAtLeast(1), null)
            g.color = java.awt.Color.BLACK; g.drawString(label, x0, y0 + 102)
        }
        g.dispose()
        // Returned only by runners that take pictures back (LR_FILES_PNG, runner update after v10); else it stays in the box.
        val base = System.getenv("LR_OUT")?.takeIf { System.getenv("LR_FILES_PNG") != null }?.let { File(it) } ?: File("build/photo-tests")
        File(base, "files").mkdirs()
        ImageIO.write(img, "png", File(base, "files/digit-cropper-flagged.png"))
    }
}

/**
 * Quick scan test: a fast early warning for code changes (owner, Dec 6), replacing the 20-crop
 * phone-like test for that job. A fixed handful of held-out exam photos (resources/quickscan.txt,
 * chosen to cover every scan path), the full photo, the phone's 14-frame burst order, User Mode
 * settings, scanned side by side (CaseParallel, ~7 at a time on the owner's PC): a few minutes.
 * Reports right / in the list / wrong, confident-wrong reads (>= 90%), time per photo and in all.
 */
class QuickScanTest {
    @Test fun quickScan() {
        assumeTrue("text-reader models missing", PhotoKit.modelsPresent())
        val want = File(javaClass.getResource("/quickscan.txt")!!.toURI()).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toSet()
        val photos = PhotoKit.photos().filter { it.truth in want }
        assumeTrue("no quick-scan photos in PHOTOS", photos.isNotEmpty())
        val page = PhotoKit.page(); val models = Models(digits = PhotoKit.digits())
        val start = System.nanoTime()
        val lines = StringBuilder(); val rows = ArrayList<String>(); val times = ArrayList<Double>()
        var right = 0; var listed = 0; var ups = 0; var done = 0; val sure = ArrayList<String>()
        // Label Theatre in the runner window (display only: no cut-off, the scans run as before).
        ScanWatch.begin("Quick scan test", photos.size)
        try { com.labelrescue.mltools.CaseParallel.forEachOrdered(photos.asSequence(), { ph ->
            val frames = PhotoKit.burst(PhotoKit.load(ph.file), Random(ph.truth.hashCode()))
            val t = System.nanoTime()
            val log = DiagnosticLog()
            val out = ScanWatch.scan(ph.name, log, Long.MAX_VALUE, frames, ph.truth) { w ->
                RecoveryPipeline(listOf(ZxingDecoder()), page, models = models, log = log).also(w::attach).run(frames, PhotoKit.userMode(), progress = w.progress)
            }!!
            Triple(out, (System.nanoTime() - t) / 1e9, frames[0])
        }) { ph, (out, s, first) ->
            val (rank, top, conf) = PhotoKit.judge(out, ph.truth)
            done++; times += s
            val upsOnly = PhotoKit.how(out) == "ups-stop"   // the phone looks these up on ups.com by design
            if (upsOnly) ups++ else if (rank == 1) right++ else if (rank > 1) listed++
            if (!upsOnly && rank != 1 && conf >= 90) sure += ph.name
            com.labelrescue.mltools.LiveFeed.strip("labels.ppm", rank, photos.size)
            live(done, photos.size, right, times, first, "Scanned ${ph.name}")
            lines.append("${ph.name}: ${PhotoKit.how(out)}, ${if (rank == 1) "RIGHT" else if (rank > 1) "in the list (rank $rank)" else "WRONG/none"}, top $conf%, ${"%.1f".format(s)} s\n")
            rows += listOf(ph.name, ph.truth, PhotoKit.how(out).replace(',', ';'), rank, top, conf, "%.1f".format(s)).joinToString(",")
            ScanWatch.done = done
        } } finally { ScanWatch.end() }
        val wall = (System.nanoTime() - start) / 1e9
        val head = "Quick scan test (User Mode, ${photos.size} exam photos, ${com.labelrescue.mltools.CaseParallel.workers} at a time)\n" +
            "right $right/${photos.size - ups}, in the list ${listed}, wrong ${photos.size - ups - right - listed}, UPS-only (looked up on ups.com) $ups; confident-wrong (>= 90%): ${if (sure.isEmpty()) "none" else sure.joinToString()}\n" +
            "time: ${"%.0f".format(wall)} s in all; per photo median ${"%.1f".format(PhotoKit.median(times))} s, slowest ${"%.1f".format(times.maxOrNull() ?: 0.0)} s\n\n"
        PhotoKit.write("quick-scan", head + lines, "photo,truth,how,rank,top,top_conf,seconds\n" + rows.joinToString("\n") + "\n")
        println(head)
    }
}
