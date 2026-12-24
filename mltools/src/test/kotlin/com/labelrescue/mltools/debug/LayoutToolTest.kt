package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.DigitGrid
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.fusion.Source
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.image.LabelCorners
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.core.usps.LayoutFamily
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Layout Tool: the true box of every printed digit on the owner's proven labels, damaged ones too, and the
 * Digit Cropper graded against them (a missing digit counts as a failure).
 *
 * True boxes: on an intact label, learn mode (the barcode proves the number, each printed digit is located).
 * On a damaged one, the app's own boxes whose Digit Crop the Digit Reader reads as the TRUE digit (p >= 0.6;
 * the app can't do this, it doesn't know the truth) anchor the label's grid (DigitGrid.fit, the design's digit
 * groups), which places the rest, worn or missing digits included. A label with fewer than 5 anchors in 2 groups
 * gets no true boxes ("no layout"); its anchors are shown as 'a' and not graded (they hit by construction).
 * On an intact label the app run has no barcode decoders, no Data Matrix rescue and no early stop, else the barcode or the
 * quick printed-number read ends the scan before the Digit Cropper runs.
 *
 * Grade per digit: HIT = the app's box centre within half a pitch and half a digit height of the true box;
 * OFF = a box elsewhere; MISSING = no box (estimated / blank cells count as missing: never cut for reading).
 * Also writes the label's regions (number line, barcode) for region samples, and sheets for an eye check
 * (green = true boxes, red = the Digit Cropper's).
 *   PHOTOS=<photos.list> OUT=<dir> [LOCATOR=<digit_locator.lrw>] [ROOT=<photo repo>] [MAXN=n] [ONLY=damaged|intact] ./gradlew :mltools:test --rerun --tests '*LayoutToolTest*'
 * Writes OUT/layout.txt (per label), OUT/regions.txt, OUT/sheet_NNN.png. Photos and sheets stay in private places.
 */
class LayoutToolTest {
    private class Row(val name: String, val truth: String, val kind: String, val frame: GrayImage, val truthBoxes: List<IntRect>,
                      val app: Map<Int, IntRect>, val grade: CharArray)

    @Test fun layout() {
        val list = System.getenv("PHOTOS"); val outDir = System.getenv("OUT")?.let { File(it) }
        assumeTrue(list != null && outDir != null)
        run(list!!, outDir!!, System.getenv("ONLY"))
    }

    internal fun run(list: String, outDir: File, only: String?, locator: String? = System.getenv("LOCATOR")) {
        outDir.mkdirs()
        val root = File(System.getenv("ROOT") ?: File(list).parent)
        val maxN = System.getenv("MAXN")?.toIntOrNull() ?: Int.MAX_VALUE
        val noLayout = ArrayList<String>()
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val net = RefNet.load(File(System.getenv("MODEL") ?: "../models/digit_classifier.lrw").readBytes()).runner()
        fun load(f: File): GrayImage { val bi = ImageIO.read(f); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width); return GrayImage.fromArgb(bi.width, bi.height, px) }
        fun pTrue(img: GrayImage, box: IntRect, d: Int): Double {
            val r = box.intersect(IntRect(0, 0, img.width, img.height)); if (r.isEmpty || r.width < 3 || r.height < 3) return 0.0
            return net.run(CharCrop.extract(img, r), CharCrop.SIZE, CharCrop.SIZE)[d].toDouble()
        }
        fun med(v: List<Double>) = v.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }

        // LOCATOR=<digit_locator.lrw>: the Digit Locator places the boxes (the grade then tells how it does inside the app's flow).
        // Default (Dec 18): the shipped Digit Locator as the phone runs it, so the grade is the app's cropper. Until then this
        // test graded the old digit grid unless LOCATOR was set (same slip as CropsFromPhotoTest). LR_NO_LOCATOR=1 = digit grid.
        val lf = File(locator ?: "../models/digit_locator.lrw")
        if (System.getenv("LR_NO_LOCATOR") == null && lf.exists()) com.labelrescue.core.fusion.DigitLocator.NET =
            com.labelrescue.core.fusion.DigitLocator.fixedWidth(RefNet.load(lf.readBytes()).runner(), com.labelrescue.core.fusion.DigitLocator.MAX_W)
        println("LayoutTool: boxes by the ${if (com.labelrescue.core.fusion.DigitLocator.NET != null) "Digit Locator" else "digit grid"}")
        // Fair-test audit (Dec 23): a candidate Digit Locator (LOCATOR) was graded against true boxes made with itself.
        // The true boxes of learn mode now always come from the SHIPPED locator, and TRUTH_FROM=<OUT folder of the run with
        // the shipped locator> freezes every photo's true boxes (truth_boxes.txt) so both runs are graded on the same boxes.
        val candNet = com.labelrescue.core.fusion.DigitLocator.NET
        val shippedNet = File("../models/digit_locator.lrw").takeIf { it.exists() && System.getenv("LR_NO_LOCATOR") == null && locator != null }
            ?.let { com.labelrescue.core.fusion.DigitLocator.fixedWidth(RefNet.load(it.readBytes()).runner(), com.labelrescue.core.fusion.DigitLocator.MAX_W) } ?: candNet
        class Frozen(val width: Int, val method: String, val anchors: Int, val used: Set<Int>, val boxes: List<IntRect>)
        val frozen = System.getenv("TRUTH_FROM")?.let { File(it, "truth_boxes.txt") }?.takeIf { it.exists() }?.readLines()?.filter { "|" in it }?.associate { l ->
            val p = l.split("|")
            p[0] to Frozen(p[1].toInt(), p[2], p[3].toInt(), p[4].split(",").filter { it.isNotBlank() }.map { it.toInt() }.toSet(),
                p[5].split(";").map { b -> b.split(",").map { it.toInt() }.let { IntRect(it[0], it[1], it[2], it[3]) } }) }
        if (frozen != null) println("LayoutTool: true boxes frozen from ${System.getenv("TRUTH_FROM")} (${frozen.size} photos)")
        val truthOut = StringBuilder()
        val rows = File(list).readLines().filter { "|" in it }.map { it.split("|").map(String::trim) }
            .filter { it[1].length >= 20 && it[1].all(Char::isDigit) }
        val out = StringBuilder("name|truth|family|kind method|anchors|hit|off|missing|grades (H hit, O off, M missing, a = anchor of the true layout, not graded)\n")
        val regions = StringBuilder("name|truth|kind|frame w x h|number line l,t,r,b|barcode l,t,r,b\n")
        val done = ArrayList<Row>(); val skipped = HashMap<String, Int>()
        // A stopped run carries on: photos already in the shoot-out cache are skipped.
        val cached = File(outDir, "cache/index.txt").takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() }?.map { it.split("|")[1] }?.toSet().orEmpty()
        // Photos whose computed true boxes were found wrong by eye (training/layout_bad_truth.txt): not graded, not cached.
        val badTruth = File("../training/layout_bad_truth.txt").takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() && !it.startsWith("#") }?.map { it.substringBefore("|").trim() }?.toSet().orEmpty()
        // True boxes set by hand (training/layout_hand_truth.txt: name | l,t,r,b;... in whole-photo pixels, "-" = digit not on the paper,
        // not graded): they replace the computed ones.
        val handTruth = File("../training/layout_hand_truth.txt").takeIf { it.exists() }?.readLines()?.filter { it.isNotBlank() && !it.startsWith("#") }?.associate { l ->
            l.substringBefore("|").trim() to l.substringAfter("|").trim().split(";").map { b -> b.trim().takeIf { it != "-" }?.split(",")?.map { it.trim().toInt() }?.let { IntRect(it[0], it[1], it[2], it[3]) } } }.orEmpty()
        // On the PC the photos are named by card id, so the hand truth's photo names don't match there: training/layout_hand_truth_sha.txt
        // (name | sha256 of the photo file, written by tools/hand_truth_sha.py) finds a photo's own name by its content (Dec 22).
        val shaName = File("../training/layout_hand_truth_sha.txt").takeIf { it.exists() }?.readLines()?.filter { "|" in it && !it.startsWith("#") }
            ?.associate { it.substringAfter("|").trim() to it.substringBefore("|").trim() }.orEmpty()
        fun ownName(f: File): String = if (shaName.isEmpty() || f.name in handTruth || f.name in badTruth) f.name else runCatching {
            shaName[java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }] }.getOrNull() ?: f.name
        var handUsed = 0
        for ((path, truth) in rows) {
            if (done.size >= maxN) break
            val own = ownName(File(path).let { if (it.isAbsolute) it else File(root, path) })
            if (own in badTruth) { skipped.merge("true boxes wrong by eye", 1, Int::plus); continue }
            if (File(path).name in cached) { skipped.merge("already in this OUT folder's cache (totals below leave them out: use a new OUT for a full score)", 1, Int::plus); continue }
            val f = File(path).let { if (it.isAbsolute) it else File(root, path) }
            val img = runCatching { load(f) }.getOrNull() ?: run { skipped.merge("missing/unreadable", 1, Int::plus); null } ?: continue
            val frames = listOf(img.limited(1440), img)
            // Intact? learn mode proves every digit's place.
            com.labelrescue.core.fusion.DigitLocator.NET = shippedNet
            val learn = try { runCatching { RecoveryPipeline(listOf(ZxingDecoder()), page, log = DiagnosticLog()).run(frames, RecoveryPipeline.Options(learnFromIntact = true)) }.getOrNull() }
                finally { com.labelrescue.core.fusion.DigitLocator.NET = candNet }
            val intact = learn?.fullDecode?.tracking == truth
            if (only == "damaged" && intact || only == "intact" && !intact) { skipped.merge("not $only", 1, Int::plus); continue }
            // The Digit Cropper as the app runs it (User Mode: no learn mode). On an intact label the barcode would end the scan
            // before the cropper runs, so there it runs with no barcode decoders and no early stop
            // (a clean printed number is otherwise settled by the quick read; the cropper itself is unchanged).
            val decs = if (intact) emptyList() else listOf(ZxingDecoder())
            val appLog = DiagnosticLog()
            // The Data Matrix rescue is a full decode too: off for that run (restored after).
            val dm = RecoveryPipeline.DATAMATRIX_RESCUE
            if (intact) RecoveryPipeline.DATAMATRIX_RESCUE = false
            val tapped = HashMap<Int, List<IntRect?>>()
            com.labelrescue.core.fusion.DigitLocator.TAP = { tf, _, tb -> if (tf !in tapped || tb.count { it != null } > tapped[tf]!!.count { it != null }) tapped[tf] = tb.toList() }
            val appRun = try { runCatching { RecoveryPipeline(decs, page, log = appLog).run(frames, RecoveryPipeline.Options(earlyStop = !intact)) } }
                finally { RecoveryPipeline.DATAMATRIX_RESCUE = dm; com.labelrescue.core.fusion.DigitLocator.TAP = null }
            appRun.exceptionOrNull()?.let { println("LayoutTool: ${f.name} app run failed: $it") }
            val app = appRun.getOrNull()
            if (System.getenv("LT_DEBUG") != null) println("LayoutTool: ${f.name} app fmt=${app?.format} notes=${app?.notes} locs=${app?.locations?.size} real=${app?.locations?.values?.count { !it.estimated && !it.blank }}\n" + appLog.text().lines().takeLast(System.getenv("LT_DEBUG")!!.toIntOrNull() ?: 40).joinToString("\n"))
            // The Label Corner Finder's straightened label is an extra frame (f2): its boxes are mapped back onto the photo
            // frame it was cut from (same warp the app made), else the grader would see no app boxes at all on such labels.
            val warpRe = Regex("label warp: f(\\d+) straightened to (\\d+)x(\\d+), read as extra frame f(\\d+)")
            val toSrc: Map<Int, Pair<Int, (IntRect) -> IntRect>> = appLog.text().lines().mapNotNull { warpRe.find(it) }.mapNotNull { m ->
                val (src, w, h, xf) = m.destructured
                val s = src.toInt(); if (s >= frames.size) return@mapNotNull null
                val q = LabelCorners.find(frames[s]) ?: return@mapNotNull null
                if (q.outW != w.toInt() || q.outH != h.toInt()) { println("LayoutTool: ${f.name} warp size differs, f$xf not mapped"); return@mapNotNull null }
                xf.toInt() to Pair<Int, (IntRect) -> IntRect>(s) { r -> warpBoxToSource(q, r) }
            }.toMap()
            val appLocs = app?.locations.orEmpty().mapNotNull { (k, l) ->
                if (l.frame < frames.size) k to l else toSrc[l.frame]?.let { (s, map) -> k to l.copy(frame = s, box = map(l.box)) }
            }.filter { (_, l) -> l.source != Source.BARCODE && l.source != Source.BARCODE_PARTIAL }.toMap()
            // Barcode bar positions (paired digits) are not printed-digit boxes: a label with only those has no layout.
            if (appLocs.isEmpty() && !app?.locations.isNullOrEmpty()) println("LayoutTool: ${f.name} only barcode bar positions, no printed-digit boxes")
            // The frame the app cut most digits on (else learn mode's).
            val fi = appLocs.values.filter { !it.estimated && !it.blank }.groupingBy { it.frame }.eachCount().maxByOrNull { it.value }?.key
                ?: learn?.locations?.values?.firstOrNull()?.frame ?: run { skipped.merge("no digits located", 1, Int::plus); null } ?: continue
            val frame = frames[fi]
            val n = truth.length
            val kind = if (intact) "intact" else "damaged"
            var method: String; var anchors: Int; var used: Set<Int> = emptySet()
            // Learn mode's frame (the frames are one photo at two sizes, so its boxes scale onto the app's frame).
            val lf = learn?.locations?.values?.filter { !it.estimated }?.groupingBy { it.frame }?.eachCount()?.maxByOrNull { it.value }?.key
            val ks = if (lf != null) frame.width.toDouble() / frames[lf].width else 1.0
            fun scaled(r: IntRect) = IntRect((r.left * ks).roundToInt(), (r.top * ks).roundToInt(), (r.right * ks).roundToInt(), (r.bottom * ks).roundToInt())
            val hand = handTruth[own]?.takeIf { it.size == n && it.count { b -> b != null } >= 2 }
            if (hand != null) handUsed++
            val computedBoxes: List<IntRect>? = if (hand != null) {
                method = "hand"
                val kf = frame.width.toDouble() / img.width
                val hb = hand.map { it?.let { r -> IntRect((r.left * kf).roundToInt(), (r.top * kf).roundToInt(), (r.right * kf).roundToInt(), (r.bottom * kf).roundToInt()) } }
                anchors = hb.count { it != null }; used = hb.indices.filter { hb[it] == null }.toSet()
                // A digit that is not on the paper gets a place holder one digit step from its nearest boxed neighbour (never graded).
                val have = hb.indices.filter { hb[it] != null }
                val step = med(have.zipWithNext().filter { (x, y) -> y == x + 1 }.map { (x, y) -> (hb[y]!!.left + hb[y]!!.right - hb[x]!!.left - hb[x]!!.right) / 2.0 }).takeIf { it > 0 } ?: hb[have[0]]!!.width.toDouble()
                hb.indices.map { i -> hb[i] ?: have.minByOrNull { abs(it - i) }!!.let { j -> val d = ((i - j) * step).roundToInt(); hb[j]!!.let { r -> IntRect(r.left + d, r.top, r.right + d, r.bottom) } } }
            } else if (intact && lf != null && learn!!.locations.values.count { it.frame == lf && !it.estimated } >= n * 3 / 4) {
                method = "learn"
                val boxes = (0 until n).map { i -> learn.locations[i]?.takeIf { it.frame == lf && !it.estimated }?.box?.let(::scaled) }
                anchors = boxes.count { it != null }
                if (anchors == n) boxes.map { it!! } else DigitGrid.fit(frame, n, boxes) { boxes[it] != null }
            } else {
                method = "reader"
                val boxes = (0 until n).map { i -> appLocs[i]?.takeIf { it.frame == fi && !it.estimated && !it.blank }?.box }
                val ok = (0 until n).filter { i -> boxes[i]?.let { pTrue(frame, it, truth[i] - '0') >= 0.6 } == true }.toSet()
                anchors = ok.size; used = ok
                val groups = com.labelrescue.core.usps.TrackingFormat.groups(n)
                val groupOf = IntArray(n).also { g -> var i = 0; for ((gi, len) in groups.withIndex()) repeat(len) { if (i < n) g[i++] = gi } }
                if (ok.size < 5 || ok.map { groupOf[it] }.distinct().size < 2) null else DigitGrid.fit(frame, n, boxes) { it in ok }
            }
            var tb0 = computedBoxes
            if (frozen != null) {
                val z = frozen[f.name]
                if (z == null || z.boxes.size != n) { skipped.merge("no frozen true boxes (not graded in the run they come from)", 1, Int::plus); continue }
                val kz = frame.width.toDouble() / z.width
                tb0 = z.boxes.map { b -> IntRect((b.left * kz).roundToInt(), (b.top * kz).roundToInt(), (b.right * kz).roundToInt(), (b.bottom * kz).roundToInt()) }
                method = "frozen ${z.method}"; anchors = z.anchors; used = z.used
            }
            val truthBoxes = tb0
            if (truthBoxes != null && truthBoxes.size >= n) truthOut.append("${f.name}|${frame.width}|${method.removePrefix("frozen ")}|$anchors|${used.sorted().joinToString(",")}|${truthBoxes.joinToString(";") { "${it.left},${it.top},${it.right},${it.bottom}" }}\n")
            if (truthBoxes == null || truthBoxes.size < n) { skipped.merge("no layout ($kind, $method)", 1, Int::plus); println("LayoutTool: ${f.name} no layout"); noLayout += "${f.name} ($method, ${anchors} sure)"; continue }
            val pitch = med(truthBoxes.zipWithNext().map { (a, b) -> (b.left + b.right - a.left - a.right) / 2.0 }.filter { it > 0 })
                .takeIf { it > 0 } ?: med(truthBoxes.map { it.width.toDouble() })
            val grade = CharArray(n) { i ->
                if (hand != null && i in used) return@CharArray 'a'
                val a = appLocs[i]?.takeIf { it.frame == fi && !it.estimated && !it.blank }?.box ?: return@CharArray 'M'
                val t = truthBoxes[i]
                val dx = abs((a.left + a.right - t.left - t.right) / 2.0); val dy = abs((a.top + a.bottom - t.top - t.bottom) / 2.0)
                if (System.getenv("LT_OFF") != null && i !in used && !(dx <= pitch / 2 && dy <= t.height / 2.0)) println("LayoutTool: ${f.name} off $i f$fi ${frame.width}x${frame.height} app ${a.left},${a.top},${a.right},${a.bottom} truth ${t.left},${t.top},${t.right},${t.bottom}")
                if (i in used) 'a' else if (dx <= pitch / 2 && dy <= t.height / 2.0) 'H' else 'O'
            }
            val appBoxes = (0 until n).mapNotNull { i -> appLocs[i]?.takeIf { it.frame == fi && !it.estimated && !it.blank }?.let { i to it.box } }.toMap()
            done += Row(f.name, truth, kind, frame, truthBoxes, appBoxes, grade)
            out.append("${f.name}|$truth|${LayoutFamily.of(truth) ?: "?"}|$kind $method|$anchors|${grade.count { it == 'H' }}|${grade.count { it == 'O' }}|${grade.count { it == 'M' }}|${String(grade)}\n")
            val k = img.width.toDouble() / frame.width
            fun full(r: IntRect) = "${(r.left * k).roundToInt()},${(r.top * k).roundToInt()},${(r.right * k).roundToInt()},${(r.bottom * k).roundToInt()}"
            val line = IntRect(truthBoxes.minOf { it.left }, truthBoxes.minOf { it.top }, truthBoxes.maxOf { it.right }, truthBoxes.maxOf { it.bottom })
            val bar = (learn?.barcodeArea ?: app?.barcodeArea)?.takeIf { it.frame < frames.size }?.let { b -> val kk = img.width.toDouble() / frames[b.frame].width
                "${(b.box.left * kk).roundToInt()},${(b.box.top * kk).roundToInt()},${(b.box.right * kk).roundToInt()},${(b.box.bottom * kk).roundToInt()}" } ?: "-"
            regions.append("${f.name}|$truth|$kind|${img.width}x${img.height}|${full(line)}|$bar\n")
            println("LayoutTool: ${f.name} $kind $method anchors $anchors ${String(grade)}")
            // Saved inputs for the Digit Cropper shoot-out: the number line's surroundings (no address area) and every box.
            run {
                val cacheDir = File(outDir, "cache").apply { mkdirs() }
                val th = med(truthBoxes.map { it.height.toDouble() })
                val area = IntRect((truthBoxes.minOf { it.left } - 8 * th).toInt(), (truthBoxes.minOf { it.top } - 3 * th).toInt(), (truthBoxes.maxOf { it.right } + 8 * th).toInt(), (truthBoxes.maxOf { it.bottom } + 3 * th).toInt())
                    .intersect(IntRect(0, 0, frame.width, frame.height))
                val c = frame.crop(area)
                val bi = BufferedImage(c.width, c.height, BufferedImage.TYPE_BYTE_GRAY); bi.raster.setDataElements(0, 0, c.width, c.height, c.data)
                val id = "%03d".format(cached.size + done.size)
                ImageIO.write(bi, "png", File(cacheDir, "$id.png"))
                fun bx(r: IntRect?) = r?.let { "${it.left - area.left},${it.top - area.top},${it.right - area.left},${it.bottom - area.top}" } ?: "-"
                val barBox = (learn?.barcodeArea ?: app?.barcodeArea)?.takeIf { it.frame < frames.size }?.let { b -> val kk = frame.width.toDouble() / frames[b.frame].width
                    IntRect((b.box.left * kk).roundToInt(), (b.box.top * kk).roundToInt(), (b.box.right * kk).roundToInt(), (b.box.bottom * kk).roundToInt()) }
                val reader = tapped[fi] ?: tapped.maxByOrNull { e -> e.value.count { it != null } }?.takeIf { frames[it.key].width == frame.width }?.value
                File(cacheDir, "index.txt").appendText(listOf(id, f.name, truth, kind, method, truthBoxes.joinToString(";") { bx(it) }, (reader ?: emptyList()).joinToString(";") { bx(it) }.ifEmpty { "-" },
                    bx(barBox), (0 until n).joinToString(";") { bx(appBoxes[it]) }, String(grade)).joinToString("|") + "\n")
            }
        }

        // Totals: intact vs damaged.
        val sb = StringBuilder()
        for (kind in listOf("intact", "damaged")) {
            val g = done.filter { it.kind == kind }.flatMap { it.grade.toList() }.filter { it != 'a' }
            val labels = done.filter { it.kind == kind }
            sb.append("$kind: ${labels.size} labels, ${g.size} digits: hit ${g.count { it == 'H' }} (%.1f%%), off ${g.count { it == 'O' }}, missing ${g.count { it == 'M' }}; labels with every graded digit hit: ${labels.count { r -> r.grade.all { it == 'H' || it == 'a' } }}\n"
                .format(100.0 * g.count { it == 'H' } / max(1, g.size)))
        }
        // Held-out exam packages apart from training packages (test audit, Dec 19): the Digit Locator trained on real strips of
        // training packages and the cropper was tuned with this tool, so only the exam line is an unseen score.
        // Final-exam packages are in neither line (fair-test audit, Dec 23).
        for ((nm, ex) in listOf("exam packages (unseen)" to true, "training packages (seen in tuning)" to false)) {
            val labels = done.filter { !com.labelrescue.mltools.ExamSplit.isFinal(it.truth) && com.labelrescue.mltools.ExamSplit.isExam(it.truth) == ex }
            val g = labels.flatMap { it.grade.toList() }.filter { it != 'a' }
            sb.append("$nm: ${labels.size} labels, ${g.size} digits: hit ${g.count { it == 'H' }} (%.1f%%), off ${g.count { it == 'O' }}, missing ${g.count { it == 'M' }}\n".format(100.0 * g.count { it == 'H' } / max(1, g.size)))
        }
        sb.append("NOT GRADED (count as cropper failures when it is 'no digits located' / 'no layout'): ${skipped.entries.joinToString { "${it.key} ${it.value}" }.ifEmpty { "none" }}\n")
        if (noLayout.isNotEmpty()) sb.append("no layout: ${noLayout.joinToString()}\n")
        sb.append("hand truth used on $handUsed labels (of ${handTruth.size} in training/layout_hand_truth.txt)\n")
        out.append("# ").append(sb.toString().replace("\n", "\n# "))
        File(outDir, "truth_boxes.txt").writeText(truthOut.toString())
        File(outDir, "layout.txt").writeText(out.toString()); File(outDir, "regions.txt").writeText(regions.toString())
        println(sb)

        // Sheets: the number line of 6 labels each, true boxes green, the Digit Cropper's red.
        val W = 900; val H = 150
        for ((si, chunk) in done.chunked(6).withIndex()) {
            val sheet = BufferedImage(W, H * chunk.size, BufferedImage.TYPE_INT_RGB)
            val g = sheet.createGraphics(); g.color = Color.WHITE; g.fillRect(0, 0, W, sheet.height)
            for ((ri, r) in chunk.withIndex()) {
                val tb = r.truthBoxes; val h = med(tb.map { it.height.toDouble() })
                val area = IntRect((tb.minOf { it.left } - h).toInt(), (tb.minOf { it.top } - 1.5 * h).toInt(), (tb.maxOf { it.right } + h).toInt(), (tb.maxOf { it.bottom } + 1.5 * h).toInt())
                    .intersect(IntRect(0, 0, r.frame.width, r.frame.height))
                val s = min((W - 10.0) / area.width, (H - 22.0) / area.height)
                val crop = r.frame.crop(area)
                val bi = BufferedImage(crop.width, crop.height, BufferedImage.TYPE_INT_RGB)
                for (y in 0 until crop.height) for (x in 0 until crop.width) { val v = crop[x, y]; bi.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
                val oy = ri * H + 20
                g.drawImage(bi, 5, oy, (crop.width * s).toInt(), (crop.height * s).toInt(), null)
                g.stroke = BasicStroke(1.5f)
                fun box(b: IntRect, c: Color) { g.color = c; g.drawRect(5 + ((b.left - area.left) * s).toInt(), oy + ((b.top - area.top) * s).toInt(), (b.width * s).toInt(), (b.height * s).toInt()) }
                tb.forEach { box(it, Color(0, 170, 0)) }
                r.app.values.forEach { box(it, Color.RED) }
                g.color = Color.BLACK
                g.drawString("${si + 1}.${ri + 1} ${r.name} ${r.kind} ${String(r.grade)}", 5, ri * H + 14)
            }
            g.dispose()
            ImageIO.write(sheet, "png", File(outDir, "sheet_%03d.png".format(si + 1)))
        }
    }
}

/**
 * The Digit Locator training's check of its three seeds, side by side (Dec 24; the passes work one photo at a time and share
 * global state, so each seed gets its own test class = its own JVM with `-PtestForks=3`):
 *   LT_SEEDS="1 2 3" LT_SEED_OUT=<dir>/after LT_SEED_MODEL=<dir>/model TRUTH_FROM=... PHOTOS=... ./gradlew :mltools:test -PtestForks=3 --rerun --tests '*.LayoutToolSeed*Test'
 * Seed k reads <LT_SEED_MODEL>k/digit_locator.lrw and writes <LT_SEED_OUT>k.
 */
abstract class LayoutToolSeedBase(private val k: Int) {
    @Test fun layout() {
        val list = System.getenv("PHOTOS"); val out = System.getenv("LT_SEED_OUT"); val model = System.getenv("LT_SEED_MODEL")
        assumeTrue(list != null && out != null && model != null && System.getenv("LT_SEEDS").orEmpty().split(" ").contains(k.toString()))
        LayoutToolTest().run(list!!, File("$out$k"), System.getenv("ONLY"), "$model$k/digit_locator.lrw")
    }
}
class LayoutToolSeed1Test : LayoutToolSeedBase(1)
class LayoutToolSeed2Test : LayoutToolSeedBase(2)
class LayoutToolSeed3Test : LayoutToolSeedBase(3)

/**
 * The Layout Tool on damaged labels as a PC photo job (`pcjob.py submit --kind photo-test --test LayoutToolDamagedTest`):
 * ONLY=damaged, output in $LR_OUT/files (layout.txt, sheets: private results repo only). On the PC the photos are named by
 * card id, so hand truth (keyed by photo name) is not used there: this run lists which damaged labels get no layout; the score
 * itself stays the container run with hand truth.
 */
class LayoutToolDamagedTest {
    @Test fun layout() {
        val list = System.getenv("PHOTOS"); val out = System.getenv("LR_OUT")
        assumeTrue(list != null && out != null)
        LayoutToolTest().run(list!!, File(out!!, "files"), "damaged")
    }
}

/** A box on the straightened label (warp of quad q, LabelCorners.warp) as the bounding box of its corners on the photo. */
private fun warpBoxToSource(q: LabelCorners.Quad, r: IntRect): IntRect {
    val w = q.outW; val h = q.outH; val m = LabelCorners.homography(q, w, h)
    fun hp(X: Double, Y: Double): LabelCorners.Pt { val d = m[6] * X + m[7] * Y + m[8]; return LabelCorners.Pt((m[0] * X + m[1] * Y + m[2]) / d, (m[3] * X + m[4] * Y + m[5]) / d) }
    val cv = q.curves
    fun off(c: LabelCorners.Curve?, p: LabelCorners.Pt) = c?.offset(p) ?: LabelCorners.Pt(0.0, 0.0)
    fun map(X: Double, Y: Double): LabelCorners.Pt {
        val b = hp(X, Y); if (cv == null) return b
        val a = X / w; val c = Y / h
        val t = off(cv[0], hp(X, 0.0)); val bo = off(cv[2], hp(X, h.toDouble())); val le = off(cv[3], hp(0.0, Y)); val ri = off(cv[1], hp(w.toDouble(), Y))
        return LabelCorners.Pt(b.x + (1 - c) * t.x + c * bo.x + (1 - a) * le.x + a * ri.x, b.y + (1 - c) * t.y + c * bo.y + (1 - a) * le.y + a * ri.y)
    }
    val p = listOf(map(r.left.toDouble(), r.top.toDouble()), map(r.right.toDouble(), r.top.toDouble()), map(r.right.toDouble(), r.bottom.toDouble()), map(r.left.toDouble(), r.bottom.toDouble()))
    return IntRect(p.minOf { it.x }.roundToInt(), p.minOf { it.y }.roundToInt(), p.maxOf { it.x }.roundToInt(), p.maxOf { it.y }.roundToInt())
}
