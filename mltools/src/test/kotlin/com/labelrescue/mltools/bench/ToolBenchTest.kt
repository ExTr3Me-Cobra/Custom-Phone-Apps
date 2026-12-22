package com.labelrescue.mltools.bench

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.datamatrix.DataMatrixWriter
import com.google.zxing.datamatrix.encoder.SymbolShapeHint
import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.DataMatrixRescue
import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.Filters
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.DetectedRegion
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.core.ocr.TextRecognizer
import com.labelrescue.core.synth.Synth
import com.labelrescue.core.usps.ImpbParser
import com.labelrescue.core.usps.PostageCues
import com.labelrescue.mltools.Damage
import com.labelrescue.mltools.LabelRenderer
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import com.labelrescue.mltools.RenderedLabel
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * One test per tool, on many labels and every kind of damage:
 *
 * - [digitReading]: the digit model on crops cut at the true digit boxes of synthetic labels (per
 *   damage type) and on the real damaged digits it was never trained on.
 * - [digitCropping]: where the app places each digit (OCR boxes + the label's digit grid) against
 *   the true digit boxes of synthetic labels, and whether the digit model reads the crop.
 * - [wordReading]: PaddleOCR on whole labels: the printed number found, digits right; on real
 *   photos also the postage signs and the first two digits they point to.
 * - [dataMatrix] and [barcode]: the 2D code and the 1D barcode decoded, per damage type.
 * - [modes]: the whole scan in User Mode and in Developer (training) Mode: right answer first,
 *   chance given to the true number, time, confidently wrong answers.
 *
 * Synthetic labels are made here (reproducible from the seed). Real photos come from BENCH_PHOTOS
 * (lines "path|true number"), which stay on this computer: they show names and addresses. Each
 * real photo is tested clean and with damage added. Results: BENCH_OUT (default build/bench).
 * Pick tests with BENCH (comma list; default all), sizes with BENCH_N.
 */
class ToolBenchTest {
    private val outDir = File(System.getenv("BENCH_OUT") ?: "build/bench").also { it.mkdirs() }
    private val want = System.getenv("BENCH")?.split(",")?.map { it.trim() }?.toSet()
    // Live view (PC runner window): which tool is being scored, how far, and the picture for real photos.
    private val ticks = HashMap<String, Int>()
    private fun tick(tool: String, what: String, total: Int?, img: GrayImage? = null) {
        val lf = com.labelrescue.mltools.LiveFeed
        if (!lf.on) return
        val n = (ticks[tool + total] ?: 0) + 1; ticks[tool + total] = n
        if (img != null) lf.gray("photo.ppm", img, 420)
        lf.update("Report Card: $tool", "$what, case $n${total?.let { " of $it" } ?: ""}", total?.let { minOf(1.0, n.toDouble() / it) },
            listOf(Triple("Cases scored", "$n", "#e6edf3")), if (img != null) listOf("photo.ppm" to "now scoring") else emptyList())
    }

    private fun on(name: String) = want == null || name in want
    private val nScale = System.getenv("BENCH_N")?.toDouble() ?: 1.0
    private fun n(k: Int) = max(1, (k * nScale).roundToInt())

    // ---------------------------------------------------------------- damage

    enum class Kind { CLEAN, CREASE, DEAD_LINES, FADE, SMUDGE, INK_LOSS, TEAR, BLUR, GLARE, LOW_RES, COMBO }

    /** Physical damage of [kind] on [img]; [focus] (the number line or barcode) gets the local kinds when known. */
    private fun damage(img: GrayImage, kind: Kind, rnd: Random, focus: IntRect? = null): GrayImage {
        val u = min(img.width, img.height) / 40.0
        return when (kind) {
            Kind.CLEAN -> img
            Kind.CREASE -> Damage.crease(img, rnd)
            Kind.DEAD_LINES -> Damage.thermal(img, rnd)
            Kind.FADE -> Synth.fade(img, 0.45 + rnd.nextDouble() * 0.3)
            Kind.SMUDGE -> local(img, focus) { Synth.smudge(it, rnd, 3 + rnd.nextInt(4), max(4, (u * 1.5).roundToInt()), rnd.nextInt(60, 150)) }
            Kind.INK_LOSS -> local(img, focus) { Synth.inkDropout(it, rnd, 8 + rnd.nextInt(14), max(3, u.roundToInt())) }
            Kind.TEAR -> {
                val r = focus ?: IntRect(0, img.height / 2, img.width, img.height)
                val w = max(4, r.width / 8 + rnd.nextInt(max(1, r.width / 6)))
                val x = r.left + rnd.nextInt(max(1, r.width - w))
                Synth.tear(img, IntRect(x, r.top - r.height / 4, x + w, r.bottom + r.height / 4), rnd = rnd)
            }
            Kind.BLUR -> Synth.blur(img, (1.2 + rnd.nextDouble() * 1.3) * max(1.0, u / 20))
            Kind.GLARE -> glare(img, rnd, 0.5 + rnd.nextDouble() * 0.4)
            Kind.LOW_RES -> Damage.pixelate(img, 0.35 + rnd.nextDouble() * 0.2)
            Kind.COMBO -> {
                val pool = Kind.entries.filter { it != Kind.CLEAN && it != Kind.COMBO }
                var d = img
                for (k in pool.shuffled(rnd).take(2)) d = damage(d, k, rnd, focus)
                d
            }
        }
    }

    private fun local(img: GrayImage, r0: IntRect?, f: (GrayImage) -> GrayImage): GrayImage {
        val r = (r0 ?: IntRect(0, 0, img.width, img.height)).inflate(10, 10).intersect(IntRect(0, 0, img.width, img.height))
        val patch = f(img.crop(r))
        val out = img.copy()
        for (y in 0 until r.height) for (x in 0 until r.width) out[r.left + x, r.top + y] = patch[x, y]
        return out
    }

    private fun glare(img: GrayImage, rnd: Random, g: Double): GrayImage {
        val gx = rnd.nextDouble() * img.width; val gy = rnd.nextDouble() * img.height
        val r = rnd.nextDouble(0.12, 0.25) * img.width
        val e = img.copy()
        for (y in 0 until e.height) for (x in 0 until e.width) {
            val w = g * exp(-((x - gx) * (x - gx) + (y - gy) * (y - gy)) / (2 * r * r))
            if (w > 0.01) e[x, y] = (e[x, y] + (255 - e[x, y]) * w).roundToInt()
        }
        return e
    }

    /** A phone burst of one damaged label: small tilt, scale, shift, blur and noise per frame. */
    private fun burst(img: GrayImage, n: Int, rnd: Random): List<GrayImage> = (0 until n).map { k ->
        val a = Math.toRadians(rnd.nextDouble(-1.5, 1.5)); val s = rnd.nextDouble(0.96, 1.04)
        val cx = img.width / 2.0; val cy = img.height / 2.0
        val dx = rnd.nextDouble(-0.02, 0.02) * img.width; val dy = rnd.nextDouble(-0.02, 0.02) * img.height
        val paper = 235
        val o = GrayImage.filled(img.width, img.height, paper)
        val ca = cos(a) / s; val sa = sin(a) / s
        for (y in 0 until o.height) for (x in 0 until o.width) {
            val u = x - cx - dx; val v = y - cy - dy
            o[x, y] = img.sample(ca * u + sa * v + cx, -sa * u + ca * v + cy, paper).roundToInt().coerceIn(0, 255)
        }
        val sigma = if (k == 0) rnd.nextDouble(0.0, 0.4) else rnd.nextDouble(0.3, 1.2)
        val d = if (sigma > 0.2) Filters.gaussianBlur(o, sigma) else o
        Synth.noise(d, rnd.nextDouble(2.0, 5.0), rnd)
    }

    // ---------------------------------------------------------------- data

    /** A synthetic label with a DataMatrix code ("420" + ZIP, GS, number) beside the address. */
    class Synthetic(val label: RenderedLabel, val image: GrayImage, val dm: IntRect, val kind: Kind)

    private fun synthetic(i: Int, kind: Kind, hard: Boolean = false): Synthetic {
        val rnd = Random(77_000 + i)
        val label = LabelRenderer.render(LabelRenderer.randomTracking(rnd), "%05d".format(rnd.nextInt(100000)), rnd)
        val img = label.image.copy()
        val size = 150 + rnd.nextInt(60)
        val hints = mapOf(EncodeHintType.DATA_MATRIX_SHAPE to SymbolShapeHint.FORCE_SQUARE, EncodeHintType.MARGIN to 0)
        val m = DataMatrixWriter().encode("420${label.zip}\u001D${label.tracking}", BarcodeFormat.DATA_MATRIX, size, size, hints)
        val x0 = img.width - size - 40; val y0 = 160 + rnd.nextInt(60)
        for (y in -12 until size + 12) for (x in -12 until size + 12) {
            val xx = x0 + x; val yy = y0 + y
            if (xx in 0 until img.width && yy in 0 until img.height) img[xx, yy] = if (x in 0 until m.width && y in 0 until m.height && m[x, y]) 25 else 240
        }
        val dm = IntRect(x0, y0, x0 + m.width, y0 + m.height)
        // Damage aimed at the number half the time, at the barcode or 2D code otherwise.
        val bc = label.regions.getValue(DetectedRegion.Kind.BARCODE).first()
        val focus = when (rnd.nextInt(4)) { 0, 1 -> label.numberLine; 2 -> bc; else -> dm }
        var d = damage(img, kind, rnd, focus.inflate(focus.height / 3, focus.height / 3))
        if (hard) {
            // So the scan has to recover the number: the kind on the number, the barcode cut through
            // in places, and the 2D code mostly wiped (as on the labels people bring in).
            d = damage(d, kind, rnd, label.numberLine.inflate(label.numberLine.height / 3, label.numberLine.height / 3))
            repeat(2 + rnd.nextInt(3)) { d = Synth.verticalLoss(d, bc.left + rnd.nextInt(max(1, bc.width - 30)), 12 + rnd.nextInt(25)) }
            d = local(d, dm) { Synth.inkDropout(it, rnd, 30, max(6, dm.width / 5)) }
        }
        return Synthetic(label, d, dm, kind)
    }

    private val kinds = Kind.entries

    /** Real photos: "path|truth" lines, each tested clean and with 2 kinds of damage. */
    private fun realPhotos(): List<Pair<File, String>> {
        val f = System.getenv("BENCH_PHOTOS")?.let { File(it) } ?: return emptyList()
        return f.readLines().filter { "|" in it }.map { it.split("|").let { p -> File(p[0].trim()) to p[1].trim() } }
            .filter { it.first.exists() && com.labelrescue.mltools.ExamSplit.keep(it.second) }   // PHOTO_SET, default the held-out exam
    }

    private fun load(f: File, maxSide: Int = 2400): GrayImage {
        val bi = ImageIO.read(f)
        val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        return GrayImage.fromArgb(bi.width, bi.height, px).limited(maxSide)
    }

    /** Loaded one photo at a time (all of them at once don't fit in memory). */
    private fun realCases(): Sequence<Triple<String, GrayImage, Kind>> = realPhotos().asSequence().withIndex().flatMap { (i, ft) ->
        val (f, truth) = ft
        val img = load(f)
        val rnd = Random(5_000 + i)
        val dmg = kinds.filter { it != Kind.CLEAN }.shuffled(rnd).take(2)
        sequenceOf(Triple(truth, img, Kind.CLEAN)) + dmg.asSequence().map { Triple(truth, damage(img, it, rnd), it) }
    }

    // ---------------------------------------------------------------- tools

    private val dict by lazy { com.labelrescue.mltools.PpocrModels.dict.readLines() }
    private val page: TextRecognizer by lazy {
        PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
    }
    private val net by lazy { RefNet.load(com.labelrescue.mltools.ExamSplit.digitModelFile(File("../models")).readBytes()).runner() }
    private val digits by lazy { DigitModel(listOf(net) + com.labelrescue.mltools.ExamSplit.digitModelFiles(File("../models")).drop(1).map { RefNet.load(it.readBytes()).runner() }) }
    private fun haveOcr() = com.labelrescue.mltools.PpocrModels.det().exists() && com.labelrescue.mltools.PpocrModels.rec().exists()

    /** Per-damage-type tally: hits of n, and the sum of a score. */
    private class Tally { val n = HashMap<String, Int>(); val hit = HashMap<String, Int>(); val sum = HashMap<String, Double>(); val ms = HashMap<String, Long>()
        fun add(k: String, ok: Boolean, score: Double = if (ok) 1.0 else 0.0, millis: Long = 0) {
            for (key in listOf(k, "ALL")) { n.merge(key, 1, Int::plus); if (ok) hit.merge(key, 1, Int::plus); sum.merge(key, score, Double::plus); ms.merge(key, millis, Long::plus) }
        }
        fun table(title: String, scoreName: String? = null, time: Boolean = false): String {
            val sb = StringBuilder("$title\n")
            for (k in n.keys.sortedBy { if (it == "ALL") "~" else it }) {
                val c = n.getValue(k); val h = hit[k] ?: 0
                sb.append("  %-11s %4d/%-4d %5.1f%%".format(k, h, c, 100.0 * h / c))
                if (scoreName != null) sb.append("   $scoreName %.3f".format((sum[k] ?: 0.0) / c))
                if (time) sb.append("   %.2f s each".format((ms[k] ?: 0) / 1000.0 / c))
                sb.append("\n")
            }
            return sb.toString()
        }
    }

    private fun write(name: String, text: String) {
        val note = "(real photos: ${com.labelrescue.mltools.ExamSplit.set} set; digit model ${com.labelrescue.mltools.ExamSplit.digitModelFile(File("../models")).name})\n"
        File(outDir, "$name.txt").writeText(note + text); println(note + text)
    }

    // ---------------------------------------------------------------- tests

    @Test fun digitReading() {
        assumeTrue(on("digits"))
        val syn = Tally(); val real = Tally()
        val count = n(40)
        for (k in kinds) for (i in 0 until count) {
            tick("Digit Reader Model", "made-up label ${k.name}", kinds.size * count)
            val s = synthetic(i * 31 + k.ordinal, k)
            val rnd = Random(i)
            for (pos in s.label.tracking.indices.shuffled(rnd).take(6)) {
                val p = digits.classify(s.image, s.label.digitBoxes[pos])
                val t = s.label.tracking[pos] - '0'
                syn.add(k.name, p.indices.maxBy { p[it] } == t, p[t])
            }
        }
        // The real damaged digits (never trained on).
        val dir = File("../training/real_damaged_test")
        if (File(dir, "labels.csv").exists()) for (row in File(dir, "labels.csv").readLines().drop(1)) {
            val parts = row.split(","); val f = File(dir, parts[0]); if (!f.exists()) continue
            val bi = ImageIO.read(f)
            val x = FloatArray(CharCrop.SIZE * CharCrop.SIZE) { (255 - (bi.raster.getSample(it % CharCrop.SIZE, it / CharCrop.SIZE, 0))) / 255f }
            val p = net.run(x, CharCrop.SIZE, CharCrop.SIZE)
            val t = parts[1].toInt()
            real.add("real damaged", p.indices.maxBy { p[it] } == t, p[t].toDouble())
        }
        write("digit-reading", syn.table("Digit reading: synthetic labels, crops at the true digit boxes (right / tried, mean P(true digit))", "P(true)") +
            "\n" + real.table("Digit reading: real damaged digits, never trained on", "P(true)"))
    }

    @Test fun digitCropping() {
        assumeTrue(on("crops") && haveOcr())
        val t = Tally(); val read = Tally(); val noFormat = HashMap<String, Int>()
        val count = n(8)
        for (k in kinds) for (i in 0 until count) {
            tick("Digit Cropper", "made-up label ${k.name}", kinds.size * count)
            val s = synthetic(500 + i * 13 + k.ordinal, k)
            val out = RecoveryPipeline(emptyList(), page, models = Models(digits = digits)).run(listOf(s.image), RecoveryPipeline.Options(earlyStop = false, barcodeFrames = 0))
            val boxes = s.label.digitBoxes
            if (out.format?.length != boxes.size) { for (b in boxes) t.add(k.name, false); noFormat.merge(k.name, 1, Int::plus); continue }
            for ((pos, b) in boxes.withIndex()) {
                val loc = out.locations[pos]
                if (loc == null) { t.add(k.name, false); continue }
                val c = loc.box
                val slack = b.height * 0.2
                val ok = c.centerX >= b.left - slack && c.centerX <= b.right + slack && c.centerY >= b.top - slack && c.centerY <= b.bottom + slack
                t.add(k.name, ok)
                val p = digits.classify(s.image, c)
                val td = s.label.tracking[pos] - '0'
                read.add(k.name, p.indices.maxBy { p[it] } == td, p[td])
            }
        }
        write("digit-cropping", t.table("Digit cropping: digit placed on the true digit (of all digits on the label)") +
            "\n" + read.table("Digit cropping: the digit model reads the placed crop correctly (of placed digits)", "P(true)") +
            "\nLabels where the text alone couldn't tell the number's length (no barcode in this test): $noFormat\n")
    }

    private fun bestDigits(text: String, truth: String): Int {
        // Most digits right over any window of the printed digits the length of the number.
        val d = text.filter { it.isDigit() }
        if (d.length < truth.length) return (0..truth.length - d.length).maxOfOrNull { off -> d.indices.count { d[it] == truth[it + off] } } ?: 0
        return (0..d.length - truth.length).maxOf { off -> truth.indices.count { truth[it] == d[it + off] } }
    }

    @Test fun wordReading() {
        assumeTrue(on("words") && haveOcr())
        val exact = Tally(); val sign = Tally()
        val count = n(15)
        for (k in kinds) for (i in 0 until count) {
            tick("PaddleOCR Text Reader", "made-up label ${k.name}", kinds.size * count)
            val s = synthetic(900 + i * 17 + k.ordinal, k)
            val t0 = System.currentTimeMillis()
            val text = page.recognize(s.image).text
            val right = bestDigits(text, s.label.tracking)
            exact.add("syn " + k.name, right == s.label.tracking.length, right.toDouble() / s.label.tracking.length, System.currentTimeMillis() - t0)
        }
        for ((truth, img, k) in realCases()) {
            tick("PaddleOCR Text Reader", "your photo ($k)", null, img)
            val t0 = System.currentTimeMillis()
            val text = page.recognize(img.limited(1440)).text
            val right = bestDigits(text, truth)
            exact.add("real " + k.name, right == truth.length, right.toDouble() / truth.length, System.currentTimeMillis() - t0)
            if (truth.length >= 22) {
                val ch = PostageCues.likelyChannel(PostageCues.found(text) + if (truth.length == 26) listOf(PostageCues.LONG_26) else emptyList())
                if (ch != null) sign.add(if (k == Kind.CLEAN) "clean" else "damaged", ch == truth.take(2))
                else sign.add((if (k == Kind.CLEAN) "clean" else "damaged") + " none", false)
            }
        }
        write("word-reading", exact.table("Word reading (PaddleOCR, whole label): whole printed number read exactly; mean share of digits right", "digits", time = true) +
            "\n" + sign.table("Postage signs on real photos: first two digits named (90%+) and right; \"none\": no sign settled them"))
    }

    @Test fun dataMatrix() {
        assumeTrue(on("datamatrix"))
        val zx = ZxingDecoder(listOf(BarcodeFormat.DATA_MATRIX)); val t = Tally(); val rescue = Tally()
        val count = n(15)
        fun hit(reads: List<String>, truth: String) = reads.any { r -> ImpbParser.extractFromPayload(r).any { it.tracking == truth } }
        for (k in kinds) for (i in 0 until count) {
            tick("Data Matrix Repair", "made-up label ${k.name}", kinds.size * count)
            val s = synthetic(1300 + i * 19 + k.ordinal, k)
            val img = burst(s.image, 1, Random(i)).first()
            val t0 = System.currentTimeMillis()
            val ok = hit(zx.decode(img).map { it.text }, s.label.tracking)
            t.add("syn " + k.name, ok, millis = System.currentTimeMillis() - t0)
            val t1 = System.currentTimeMillis()
            val r = DataMatrixRescue.decode(img.crop(s.dm.inflate(40, 40).intersect(IntRect(0, 0, img.width, img.height))), budgetMs = 8_000)
            rescue.add("syn " + k.name, r != null && hit(listOf(r.text), s.label.tracking), millis = System.currentTimeMillis() - t1)
        }
        for ((truth, img, k) in realCases()) {
            tick("Data Matrix Repair", "your photo ($k)", null, img)
            val t0 = System.currentTimeMillis()
            val reads = zx.decode(img).filter { it.kind == BarcodeKind.DATA_MATRIX }.map { it.text }
            t.add("real " + k.name, hit(reads, truth), millis = System.currentTimeMillis() - t0)
            val t1 = System.currentTimeMillis()
            val r = DataMatrixRescue.decode(img.limited(2400), budgetMs = 8_000)
            rescue.add("real " + k.name, r != null && hit(listOf(r.text), truth), millis = System.currentTimeMillis() - t1)
        }
        write("datamatrix", t.table("DataMatrix (ZXing, whole frame)", time = true) + "\n" +
            rescue.table("DataMatrix rescue (the app's own reader; synthetic: on the code's area, real: whole photo; 8 s budget)", time = true) +
            "\n(The phone also has zxing-cpp and ML Kit for 2D codes, which this computer doesn't: the ZXing row understates the phone.)\n")
    }

    @Test fun barcode() {
        assumeTrue(on("barcode"))
        val zx = ZxingDecoder(listOf(BarcodeFormat.CODE_128)); val t = Tally()
        val count = n(15)
        for (k in kinds) for (i in 0 until count) {
            tick("ZXing Barcode Reader + Damaged Barcode Solver", "made-up label ${k.name}", kinds.size * count)
            val s = synthetic(1700 + i * 23 + k.ordinal, k)
            val img = burst(s.image, 1, Random(i)).first()
            val t0 = System.currentTimeMillis()
            val ok = zx.decode(img).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == s.label.tracking } }
            t.add("syn " + k.name, ok, millis = System.currentTimeMillis() - t0)
        }
        for ((truth, img, k) in realCases()) {
            tick("ZXing Barcode Reader + Damaged Barcode Solver", "your photo ($k)", null, img)
            val t0 = System.currentTimeMillis()
            val ok = zx.decode(img).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }
            t.add("real " + k.name, ok, millis = System.currentTimeMillis() - t0)
        }
        write("barcode", t.table("1D barcode (ZXing Code 128, whole frame): the number decoded", time = true))
    }

    @Test fun modes() {
        assumeTrue(on("modes") && haveOcr())
        val user = RecoveryPipeline.Options(stopOnUps = true, timeBudgetMs = 60_000L, rescueBudgetMs = 30_000L, barcodeFrames = 3)
        // Developer Mode has no limits on the phone; capped at 3 minutes here so the bench ends.
        val dev = RecoveryPipeline.Options(timeBudgetMs = 180_000L)
        // Cases made one at a time when their turn comes, so only one burst is in memory.
        val count = n(4)
        val realEvery = System.getenv("BENCH_REAL_EVERY")?.toInt() ?: 2
        fun cases(): Sequence<Triple<String, List<GrayImage>, String>> =
            kinds.asSequence().flatMap { k -> (0 until count).asSequence().map { i ->
                val s = synthetic(2100 + i * 29 + k.ordinal, k, hard = true)
                Triple(s.label.tracking, burst(s.image, 4, Random(i)) + s.image, "syn " + k.name)
            } } + realCases().withIndex().filter { it.index % realEvery == 0 }.map { (idx, c) ->
                val (truth, img, k) = c
                Triple(truth, burst(img.limited(1440), 4, Random(idx)) + img, "real " + k.name)
            }
        val sb = StringBuilder()
        val total = kinds.size * count + (realPhotos().size + realEvery - 1) / realEvery   // about: some photos give more cases
        for ((mode, opt) in listOf("user" to user, "developer" to dev)) {
            val rank1 = Tally(); val wrong = Tally(); val crops = Tally(); var upsAnswers = 0; var done = 0
            com.labelrescue.mltools.CaseParallel.forEachOrdered(cases(), { (_, frames, _) ->
                val t0 = System.currentTimeMillis()
                RecoveryPipeline(listOf(ZxingDecoder()), page, models = Models(digits = digits)).run(frames, opt) to System.currentTimeMillis() - t0
            }) { (truth, frames, key), (out, ms) ->
                // Live view (PC runner window): the label just scanned and how far this mode is.
                done++
                val lf = com.labelrescue.mltools.LiveFeed
                if (lf.on) {
                    lf.gray("photo.ppm", frames.last(), 420)
                    lf.update("Report Card: full scans, ${if (mode == "user") "User" else "Developer"} Mode", "Scan $done of about $total ($key)",
                        minOf(1.0, done.toDouble() / total), listOf(Triple("Scans done", "$done", "#e6edf3")), listOf("photo.ppm" to "just scanned"))
                }
                // User Mode ends on a solid UPS number (the label's other number): a right answer for the user.
                if (out.fullDecode == null && out.format == null && out.ups.isNotEmpty()) { upsAnswers++; rank1.add("$key (UPS number given)", true, 0.0, ms); return@forEachOrdered }
                // Where the scan placed digits, does the digit model read the true digit there?
                if (out.fullDecode == null && out.format?.length == truth.length) for ((pos, loc) in out.locations) {
                    val fr = frames.getOrNull(loc.frame) ?: continue
                    val p = digits.classify(fr, loc.box); val td = truth[pos] - '0'
                    crops.add(key.substringBefore(" "), p.indices.maxBy { p[it] } == td, p[td])
                }
                val f = out.format
                val ranked = when {
                    out.fullDecode != null -> null
                    f != null -> CandidateEngine().rank(f, out.slots, out.prior(HistoryStats.EMPTY), out.exactEvidence())
                    else -> null
                }
                val top = out.fullDecode?.tracking ?: ranked?.best?.tracking
                val conf = if (out.fullDecode != null) 1.0 else ranked?.best?.confidence ?: 0.0
                val pTrue = if (out.fullDecode?.tracking == truth) 1.0 else ranked?.candidates?.firstOrNull { it.tracking == truth }?.confidence ?: 0.0
                rank1.add(key, top == truth, ln(pTrue.coerceAtLeast(1e-4)), ms)
                // Confidently wrong: 90%+ on a number that isn't the label's.
                wrong.add(key, top != null && top != truth && conf >= 0.9)
            }
            sb.append("(cases run ${com.labelrescue.mltools.CaseParallel.workers} at a time; times are per case)\n")
            sb.append(rank1.table("$mode mode: right number ranked first (mean log P(true); 0 is certain)", "logP", time = true))
            sb.append(wrong.table("$mode mode: confidently wrong (90%+ on a wrong number)"))
            sb.append(crops.table("$mode mode: placed digit crops the digit model reads as the true digit (scans not solved by a barcode)", "P(true)"))
            sb.append("UPS number given instead (User Mode stop): $upsAnswers\n\n")
        }
        write("modes", sb.toString())
    }
}
