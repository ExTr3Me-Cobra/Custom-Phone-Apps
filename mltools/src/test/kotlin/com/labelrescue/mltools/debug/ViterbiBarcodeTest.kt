package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.BarStraightener
import com.labelrescue.core.barcode.BarcodeBounds
import com.labelrescue.core.barcode.BarcodeLocator
import com.labelrescue.core.barcode.Code128
import com.labelrescue.core.barcode.Code128Partial
import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.usps.ImpbParser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.math.max
import kotlin.math.min

/**
 * PROTOTYPE (Dec 18): Viterbi Code 128 decoder ([ViterbiCode128]) vs ZXing vs the Damaged Barcode Solver (Code128Partial),
 * all on the same cleaned Barcode Crop.
 *  - synthetic: rendered IMpb barcodes with ink spread / closed spaces / jittered pitch (always runs).
 *  - VB_PHOTOS (private photos repo root): set A = the misprinted Vinted label (082620 / 101302 / 104938: Barcode Crops +
 *    barcode areas located on every frame), set B = every archived Damaged Barcode Crop (exports/{star}/barcode_examples, deduped).
 *  Output: build/viterbi-barcode.txt.  VB_LIMIT = max set B crops.
 */
class ViterbiBarcodeTest {
    private fun load(f: File): GrayImage? {
        val bi = ImageIO.read(f) ?: return null
        val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        return GrayImage.fromArgb(bi.width, bi.height, px)
    }

    class Outcome(val v: String, val tier: String, val zx: String, val sol: String, val solConf: Double, val ms: Long, val note: String)

    /** Viterbi tiers: "clean" = no symbol changed by the checks, "fixed1" = one changed, else not taken. */
    private fun viterbi(clean: GrayImage): Pair<ViterbiCode128.Result?, String> {
        val tries = ArrayList<ViterbiCode128.Result>()
        tries += ViterbiCode128.decode(ViterbiCode128.profiles(clean))
        if (tries.firstOrNull()?.corrections != 0) BarStraightener.straighten(clean)?.let { s ->
            tries += ViterbiCode128.decode(ViterbiCode128.profiles(s.image)).map { it }
        }
        val best = tries.sortedWith(compareBy<ViterbiCode128.Result>({ it.corrections }, { -it.margin }, { it.meanSse })).firstOrNull() ?: return null to "none"
        // Two different clean answers = not taken.
        val cleanSet = tries.filter { it.corrections == 0 }.map { it.tracking }.toSet()
        val tier = when {
            best.corrections == 0 && cleanSet.size == 1 -> "clean"
            best.corrections == 0 -> "conflict"
            best.corrections == 1 && best.margin >= -6.0 -> "fixed1"
            else -> "many"
        }
        return best to tier
    }

    private fun run(img0: GrayImage, truth: String): Outcome {
        val img = if (img0.height > img0.width) img0.rotated90(1).first else img0
        val b = BarcodeBounds.find(img, IntRect(0, 0, img.width, img.height))
        val clean = b?.let { BarcodeBounds.cleanCrop(img, it) } ?: img
        val zxR = ZxingDecoder().decode(clean).flatMap { r -> ImpbParser.extractFromPayload(r.text).map { it.tracking } }
        val zx = when { zxR.isEmpty() -> "none"; truth in zxR -> "right"; else -> "WRONG" }
        val pr = runCatching { Code128Partial().let { c -> c.decodeAll(c.measure(clean)).firstOrNull() } }.getOrNull()
        val sol = when { pr == null -> "none"; pr.bestTracking == truth -> "right"; else -> "wrong" }
        val t0 = System.nanoTime()
        val (r, tier) = viterbi(clean)
        val ms = (System.nanoTime() - t0) / 1_000_000
        val v = when { r == null -> "none"; r.tracking == truth -> "right"; else -> "WRONG" }
        return Outcome(v, tier, zx, sol, pr?.confidence ?: 0.0, ms, r?.toString() ?: "-")
    }

    private fun report(name: String, rows: List<Pair<String, Outcome>>, out: StringBuilder) {
        val n = rows.size
        out.append("\n=== $name: $n Barcode Crops\n")
        for (tier in listOf("clean", "fixed1", "conflict", "many", "none")) {
            val t = rows.filter { it.second.tier == tier }
            if (t.isEmpty()) continue
            out.append("  Viterbi $tier: ${t.size} (right ${t.count { it.second.v == "right" }}, WRONG ${t.count { it.second.v == "WRONG" }})\n")
        }
        val taken = rows.filter { it.second.tier == "clean" || it.second.tier == "fixed1" }
        out.append("  Viterbi taken (clean + fixed1): right ${taken.count { it.second.v == "right" }}, WRONG ${taken.count { it.second.v == "WRONG" }}, nothing ${n - taken.size}\n")
        out.append("  Viterbi clean only: right ${rows.count { it.second.tier == "clean" && it.second.v == "right" }}, WRONG ${rows.count { it.second.tier == "clean" && it.second.v == "WRONG" }}\n")
        out.append("  Viterbi top answer any tier: right ${rows.count { it.second.v == "right" }}\n")
        out.append("  ZXing: right ${rows.count { it.second.zx == "right" }}, WRONG ${rows.count { it.second.zx == "WRONG" }}, nothing ${rows.count { it.second.zx == "none" }}\n")
        out.append("  Damaged Barcode Solver best: right ${rows.count { it.second.sol == "right" }}, wrong ${rows.count { it.second.sol == "wrong" }}, nothing ${rows.count { it.second.sol == "none" }}; " +
            "at >= 0.9: right ${rows.count { it.second.sol == "right" && it.second.solConf >= 0.9 }}, wrong ${rows.count { it.second.sol == "wrong" && it.second.solConf >= 0.9 }}\n")
        out.append("  Viterbi new over ZXing (taken, right, ZXing not): ${taken.count { it.second.v == "right" && it.second.zx != "right" }}\n")
        val ms = rows.map { it.second.ms }.sorted()
        if (ms.isNotEmpty()) out.append("  Viterbi time per Barcode Crop: mean ${ms.average().toInt()} ms, median ${ms[ms.size / 2]} ms, max ${ms.last()} ms\n")
        for ((id, o) in rows) out.append("  ${if (o.v == "WRONG" && (o.tier == "clean" || o.tier == "fixed1")) "!! " else ""}$id: viterbi=${o.v}/${o.tier} zxing=${o.zx} solver=${o.sol}@${"%.2f".format(o.solConf)} ${o.ms}ms | ${o.note}\n")
    }

    private fun render(tracking: String, zip: String?, mod: Double, gain: Double, jitter: Double, closeEvery: Int, seed: Int): GrayImage {
        val mods = Code128.encodeModules(Code128.impbValues(tracking, zip), 10)
        val rnd = java.util.Random(seed.toLong())
        // Module edges with per-symbol pitch jitter.
        val edges = DoubleArray(mods.size + 1); var x = 20.0; var symPitch = mod
        for (i in mods.indices) { if ((i - 10) % 11 == 0) symPitch = mod * (1 + jitter * (rnd.nextDouble() * 2 - 1)); edges[i] = x; x += symPitch }
        edges[mods.size] = x
        val w = (x + 20).toInt(); val h = 60
        val bars = ArrayList<DoubleArray>(); var i = 0
        while (i < mods.size) { if (mods[i]) { val s = i; while (i < mods.size && mods[i]) i++; bars += doubleArrayOf(edges[s], edges[i]) } else i++ }
        // Close every [closeEvery]-th 1-module space.
        val merged = ArrayList<DoubleArray>(); var k = 0
        for (bb in bars) {
            val last = merged.lastOrNull()
            if (last != null && closeEvery > 0 && bb[0] - last[1] < mod * 1.3 && (k++ % closeEvery == 0)) last[1] = bb[1] else merged += bb.copyOf()
        }
        val img = GrayImage(w, h)
        for (xx in 0 until w) {
            var cov = 0.0
            for (bb in merged) cov += max(0.0, min(xx + 1.0, bb[1] + gain / 2) - max(xx.toDouble(), bb[0] - gain / 2))
            val g = (235 - 205 * min(1.0, cov) + rnd.nextGaussian() * 8).toInt().coerceIn(0, 255)
            for (y in 0 until h) img[xx, y] = g
        }
        return img
    }

    @Test fun viterbi() {
        val out = StringBuilder()
        // Synthetic.
        val synth = ArrayList<Pair<String, Outcome>>()
        val nums = listOf("9434636208000362069322", "9400111899223345678912", "9205590164917312345671", "9361289684070711835211")
        fun fix(t: String): String { val p = t.dropLast(1); return p + com.labelrescue.core.usps.CheckDigits.mod10(p) }
        var seed = 1
        for (t0 in nums) for (gain in listOf(0.0, 1.0, 2.0)) for (close in listOf(0, 3)) {
            val t = fix(t0); val img = render(t, "12345", 2.9, gain, 0.15, close, seed++)
            synth += "synth $t gain=$gain close=$close" to run(img, t)
        }
        report("synthetic (module 2.9 px, pitch jitter 15%)", synth, out)

        val root = System.getenv("VB_PHOTOS")?.let { File(it) }
        if (root != null && root.isDirectory) {
            val truthA = "9434636208000362069322"
            val itemsA = ArrayList<Pair<String, GrayImage>>()
            for (id in listOf("082620", "101302", "104938")) {
                val ex = File(root, "exports/20261217-last-$id")
                File(ex, "barcode_examples").listFiles { f -> f.name.endsWith(".png") }?.forEach { f -> load(f)?.let { itemsA += "$id ${f.name}" to it } }
                File(ex, "scan_crops").listFiles { f -> f.name.contains("_barcode_") }?.forEach { f -> load(f)?.let { itemsA += "$id ${f.name}" to it } }
                File(root, "photos/20261217-last-$id/frames").listFiles { f -> f.name.endsWith(".jpg") }?.sorted()?.forEach { f ->
                    val img = load(f) ?: return@forEach
                    val reg = BarcodeLocator.locate(img, 1).firstOrNull() ?: return@forEach
                    val r = reg.rect
                    val pad = min(r.right - r.left, r.bottom - r.top) / 4
                    val rr = IntRect(max(0, r.left - pad), max(0, r.top - pad), min(img.width, r.right + pad), min(img.height, r.bottom + pad))
                    var c = img.crop(rr); if (reg.vertical) c = c.rotated90(1).first
                    itemsA += "$id frame ${f.name}" to c
                }
            }
            val rowsA = itemsA.parallelStream().map { (n, img) -> n to run(img, truthA) }.toList()
            report("set A: misprinted Vinted label 9434636208000362069322", rowsA, out)

            val seen = HashSet<String>(); val itemsB = ArrayList<Triple<String, File, String>>()
            File(root, "exports").listFiles()?.sorted()?.forEach { ex ->
                val csv = File(ex, "barcode_examples/barcodes.csv"); if (!csv.exists()) return@forEach
                for (row in csv.readLines().drop(1).filter { it.isNotBlank() }) {
                    val p = row.split(','); val f = File(ex, "barcode_examples/${p[0]}"); if (!f.exists()) continue
                    val truth = p[1]; if (!Regex("\\d{20,26}").matches(truth)) continue
                    if (ex.name.startsWith("20261217-last-")) continue   // = set A
                    val sha = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
                    if (seen.add(sha)) itemsB += Triple("${ex.name}/${p[0]}", f, truth)
                }
            }
            val limit = System.getenv("VB_LIMIT")?.toIntOrNull() ?: Int.MAX_VALUE
            val rowsB = itemsB.take(limit).parallelStream().map { (n, f, t) -> n to (load(f)?.let { run(it, t) } ?: Outcome("none", "none", "none", "none", 0.0, 0, "unreadable")) }.toList()
            report("set B: archived Damaged Barcode Crops (deduped by file)", rowsB, out)
        } else out.append("\n(VB_PHOTOS not set: real sets skipped)\n")
        File("build/viterbi-barcode.txt").writeText(out.toString())
        println(out.lines().filter { !it.startsWith("  ") || it.startsWith("  Viterbi") || it.startsWith("  ZXing") || it.startsWith("  Damaged") || it.startsWith("  !!") }.joinToString("\n"))
    }
}
