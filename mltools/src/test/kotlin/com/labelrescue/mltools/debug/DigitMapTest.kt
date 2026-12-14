package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import com.labelrescue.core.usps.LayoutFamily
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Digit Position Map measurement (no app change): on intact labels (barcode proves the number,
 * learn mode finds each printed digit), where does every digit sit relative to the USPS barcode?
 * Leave-one-package-out: each label's digit boxes are predicted from the OTHER packages of the
 * same design (LayoutFamily) and, as a baseline, from all other packages. Scores: slot hit (centre
 * within half a digit pitch and half a digit height) and whether the Digit Reader reads the true
 * digit from the predicted box vs from the true box.
 *   PHOTOS=<photos.list> ROOT=<photo repo> ./gradlew :mltools:test --rerun --tests '*DigitMapTest*'
 * Writes build/digit-map.txt (+ digit-map-labels.csv).
 */
class DigitMapTest {
    private class Slot(val pos: Int, val box: IntRect)
    private class Label(val name: String, val truth: String, val family: String, val frame: GrayImage, val bar: IntRect, val slots: List<Slot>)
    private class Rel(val u: Double, val v: Double, val w: Double, val h: Double)

    @Test fun measure() {
        val list = System.getenv("PHOTOS"); assumeTrue(list != null)
        val root = File(System.getenv("ROOT") ?: File(list!!).parent)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val net = RefNet.load(File(System.getenv("MODEL") ?: "../models/digit_classifier.lrw").readBytes()).runner()
        fun load(f: File): GrayImage { val bi = ImageIO.read(f); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width); return GrayImage.fromArgb(bi.width, bi.height, px) }

        val labels = ArrayList<Label>(); val skipped = HashMap<String, Int>()
        val rows = File(list!!).readLines().filter { "|" in it }.map { it.split("|").map(String::trim) }.filter { it[1].length >= 20 && it[1].all(Char::isDigit) }
        for ((path, truth) in rows) {
            val f = File(path).let { if (it.isAbsolute) it else File(root, path) }
            if (!f.isFile) { skipped.merge("missing/folder", 1, Int::plus); continue }
            val img = runCatching { load(f) }.getOrNull() ?: run { skipped.merge("unreadable", 1, Int::plus); null } ?: continue
            val frames = listOf(img.limited(1440), img)
            val out = runCatching { RecoveryPipeline(listOf(ZxingDecoder()), page, log = DiagnosticLog()).run(frames, RecoveryPipeline.Options(learnFromIntact = true)) }.getOrNull()
            if (out?.fullDecode?.tracking != truth) { skipped.merge("no decode of the truth", 1, Int::plus); continue }
            val bar = out.barcodeArea; val locs = out.locations.filter { !it.value.estimated }
            if (bar == null || locs.isEmpty()) { skipped.merge("no barcode box / digits", 1, Int::plus); continue }
            val same = locs.filter { it.value.frame == bar.frame }
            if (same.size < truth.length / 2) { skipped.merge("digits on another frame", 1, Int::plus); continue }
            if (bar.box.height > bar.box.width) { skipped.merge("vertical barcode", 1, Int::plus); continue }
            labels += Label(f.name, truth, LayoutFamily.of(truth) ?: "?", frames[bar.frame], bar.box, same.map { Slot(it.key, it.value.box) }.sortedBy { it.pos })
            println("DigitMap: ${f.name} ${labels.last().family} ${same.size} digits")
        }

        fun rel(l: Label, s: Slot) = Rel(
            (s.box.left + s.box.width / 2.0 - l.bar.left) / l.bar.width, (s.box.top + s.box.height / 2.0 - l.bar.bottom) / l.bar.height,
            s.box.width.toDouble() / l.bar.width, s.box.height.toDouble() / l.bar.height)
        fun med(v: List<Double>) = v.sorted().let { if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
        fun pitch(l: Label): Double {
            val d = l.slots.zipWithNext().filter { it.second.pos == it.first.pos + 1 }.map { (a, b) -> (b.box.left + b.box.width / 2.0) - (a.box.left + a.box.width / 2.0) }
            return if (d.isEmpty()) l.slots.map { it.box.width.toDouble() }.average() else med(d)
        }
        fun read(img: GrayImage, box: IntRect): Int {
            val r = box.intersect(IntRect(0, 0, img.width, img.height)); if (r.isEmpty || r.width < 3 || r.height < 3) return -1
            val p = net.run(CharCrop.extract(img, r), CharCrop.SIZE, CharCrop.SIZE); return p.indices.maxBy { p[it] }
        }

        class Score { var slots = 0; var hit = 0; var readTrue = 0; var readPred = 0; var labels = 0; val dx = ArrayList<Double>(); val dy = ArrayList<Double>() }
        val byMode = linkedMapOf("family" to Score(), "pooled" to Score())
        val byFamily = HashMap<String, Score>()
        val csv = StringBuilder("label,family,peers_family,slots,hit_family,hit_pooled,read_true,read_family,read_pooled\n")
        for (l in labels) {
            val p = pitch(l)
            val res = HashMap<String, IntArray>()
            for ((mode, sc) in byMode) {
                val peers = labels.filter { it.truth != l.truth && it.truth.length == l.truth.length && (mode == "pooled" || it.family == l.family) }
                val counts = IntArray(4); res[mode] = counts
                counts[3] = peers.map { it.truth }.distinct().size
                if (peers.isEmpty()) continue
                sc.labels++
                for (s in l.slots) {
                    val rs = peers.flatMap { pl -> pl.slots.filter { it.pos == s.pos }.map { rel(pl, it) } }
                    if (rs.isEmpty()) continue
                    val u = med(rs.map { it.u }); val v = med(rs.map { it.v }); val w = med(rs.map { it.w }); val h = med(rs.map { it.h })
                    val cx = l.bar.left + u * l.bar.width; val cy = l.bar.bottom + v * l.bar.height
                    val bw = w * l.bar.width; val bh = h * l.bar.height
                    val pred = IntRect((cx - bw / 2).roundToInt(), (cy - bh / 2).roundToInt(), (cx + bw / 2).roundToInt(), (cy + bh / 2).roundToInt())
                    val dx = (cx - (s.box.left + s.box.width / 2.0)) / p; val dy = (cy - (s.box.top + s.box.height / 2.0)) / s.box.height
                    val digit = l.truth[s.pos] - '0'
                    sc.slots++; sc.dx += abs(dx); sc.dy += abs(dy)
                    if (abs(dx) <= 0.5 && abs(dy) <= 0.5) { sc.hit++; counts[0]++ }
                    if (read(l.frame, s.box) == digit) { sc.readTrue++; counts[2]++ }
                    if (read(l.frame, pred) == digit) { sc.readPred++; counts[1]++ }
                    if (mode == "family") byFamily.getOrPut(l.family) { Score() }.also { f -> f.slots++; if (abs(dx) <= 0.5 && abs(dy) <= 0.5) f.hit++; if (read(l.frame, pred) == digit) f.readPred++; f.dx += abs(dx) }
                }
            }
            val fa = res["family"]!!; val po = res["pooled"]!!
            csv.append("${l.name},${l.family},${fa[3]},${l.slots.size},${fa[0]},${po[0]},${po[2]},${fa[1]},${po[1]}\n")
        }

        fun pc(a: Int, b: Int) = "%.1f%%".format(100.0 * a / maxOf(1, b))
        fun f2(v: List<Double>) = "%.2f".format(if (v.isEmpty()) 0.0 else med(v))
        val sb = StringBuilder("Digit Position Map measurement: ${labels.size} intact labels (${labels.map { it.truth }.distinct().size} packages, ${labels.map { it.family }.distinct().size} designs) from ${rows.size} listed\n")
        sb.append("skipped: ${skipped.entries.joinToString { "${it.key} ${it.value}" }}\n")
        for ((mode, s) in byMode) sb.append("$mode: ${s.labels} labels with peers, ${s.slots} slots, hit ${pc(s.hit, s.slots)}, median |dx| ${f2(s.dx)} pitch, median |dy| ${f2(s.dy)} height; Digit Reader on predicted box ${pc(s.readPred, s.slots)} vs true box ${pc(s.readTrue, s.slots)}\n")
        sb.append("per design (family mode): design slots hit read median|dx|\n")
        for ((fam, s) in byFamily.entries.sortedByDescending { it.value.slots }) sb.append("  $fam ${s.slots} ${pc(s.hit, s.slots)} ${pc(s.readPred, s.slots)} ${f2(s.dx)}\n")
        File("build").mkdirs(); File("build/digit-map.txt").writeText(sb.toString()); File("build/digit-map-labels.csv").writeText(csv.toString())
        // On the PC runner, reports go to LR_OUT (collected into the result).
        System.getenv("LR_OUT")?.let { o -> File(o).mkdirs(); File(o, "digit-map.txt").writeText(sb.toString()) }
        println(sb)
    }
}
