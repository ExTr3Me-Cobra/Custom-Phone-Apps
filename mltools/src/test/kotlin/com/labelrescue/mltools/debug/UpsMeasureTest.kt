package com.labelrescue.mltools.debug

import com.google.zxing.BarcodeFormat
import com.labelrescue.core.barcode.Code128Partial
import com.labelrescue.core.barcode.SymbolEvidence
import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ups.UpsBarcodeRepair
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * UPS bar measuring on clean UPS barcodes with a known 1Z (Dec 18). Only photos whose ZXing read equals the listed 1Z
 * are used; ZXing's read only places the barcode area (the truth never reaches the measuring). Per photo: symbols
 * spelled right / total for the best measuring of the right length, and whether UPS Barcode Repair spells the whole 1Z.
 * Two areas per photo: "tight" (the bars + quiet zone) and "loose" (a located area: wider, taller, like the scan's regions).
 * Symbols counted: start .. checksum. A third area, "frame", is the whole photo (as the scan's whole-photo area).
 * Env: UPS_LIST (path|1Z|status lines, paths relative to the list), MODES=tight,loose,frame, ONE=<photo name part> for per-slot detail.
 * Writes build/ups-measure.txt.
 */
class UpsMeasureTest {
    @Test
    fun measure() {
        val list = System.getenv("UPS_LIST")?.let(::File)
        assumeTrue("UPS_LIST not set", list != null && list.exists())
        val one = System.getenv("ONE")
        val modesWanted = System.getenv("MODES")?.split(",")?.toSet()
        val zx = ZxingDecoder(listOf(BarcodeFormat.CODE_128))
        val out = StringBuilder()
        fun say(s: String) { println(s); out.appendLine(s) }
        val totals = HashMap<String, IntArray>() // mode -> [photos, symbolsRight, symbolsTotal, wholeRight, lengthFound]
        for (row in list!!.readLines()) {
            val p = row.split("|").map { it.trim() }
            if (p.size < 2 || !p[1].startsWith("1Z")) continue
            if (one != null && !p[0].contains(one)) continue
            val f = File(list.parentFile, p[0]); if (!f.exists()) continue
            val truth = p[1]
            val full = PhotoKit.load(f)
            var img = full; var read = zx.decode(img).firstOrNull { it.text == truth }
            for (k in listOf(1, 3)) if (read == null) { img = full.rotated90(k).first; read = zx.decode(img).firstOrNull { it.text == truth } }
            // Smaller copies too (ZXing misses some big photos); the measuring then runs on that copy.
            for (k in listOf(0, 1, 3)) if (read == null) { img = full.rotated90(k).first.let { it.scaledBy(1400.0 / max(it.width, it.height)) }; read = zx.decode(img).firstOrNull { it.text == truth } }
            val box = read?.box
            if (box == null) { say("${f.nameWithoutExtension}  $truth  skipped (ZXing does not read it)"); continue }
            val bars = barsArea(img, box)
            val enc = UpsBarcodeRepair.encode(truth)
            val modes = mapOf(
                "tight" to bars.inflate(bars.width / 12 + 4, 2),
                "loose" to bars.inflate(bars.width / 8 + 8, bars.height / 4 + 4),
                // The scan's whole-photo area (Variants maxSide 2400): the bars are a small part of it.
                "frame" to IntRect(0, 0, img.width, img.height),
            ).filterKeys { m -> modesWanted == null || m in modesWanted }
            val parts = ArrayList<String>()
            for ((mode, r0) in modes) {
                val r = IntRect(max(0, r0.left), max(0, r0.top), min(img.width, r0.right), min(img.height, r0.bottom))
                val crop = img.crop(r).let { c -> if (max(c.width, c.height) > 2400) c.scaledBy(2400.0 / max(c.width, c.height)) else c }
                val t0 = System.nanoTime()
                val ev = Code128Partial().measureUps(crop)
                val ms = (System.nanoTime() - t0) / 1_000_000
                val right = ev.filter { it.symbolCount + 2 == enc.size }
                val best = right.maxByOrNull { e -> (0 until enc.size - 1).count { k -> argmax(e.probs[k]) == enc[k] } }
                val sym = best?.let { e -> (0 until enc.size - 1).count { k -> argmax(e.probs[k]) == enc[k] } } ?: 0
                val rep = UpsBarcodeRepair.repair(ev)
                val whole = rep?.number == truth
                val t = totals.getOrPut(mode) { IntArray(5) }
                t[0]++; t[1] += sym; t[2] += enc.size - 1; if (whole) t[3]++; if (best != null) t[4]++
                parts += "$mode $sym/${enc.size - 1} ${ms}ms n=${ev.map { it.symbolCount }.sorted()} ${if (whole) "1Z OK" else "1Z no (${rep?.number})"}"
                if (one != null) detail(mode, ev, enc, ::say)
            }
            say("${f.nameWithoutExtension}  $truth  bars ${bars.width}x${bars.height}  " + parts.joinToString("  |  "))
        }
        for ((mode, t) in totals.toSortedMap()) say("TOTAL $mode: photos ${t[0]}, right length ${t[4]}, symbols ${t[1]}/${t[2]}, whole 1Z ${t[3]}/${t[0]}")
        File("build/ups-measure.txt").writeText(out.toString())
    }

    private fun argmax(a: DoubleArray): Int { var b = 0; for (i in a.indices) if (a[i] > a[b]) b = i; return b }

    private fun detail(mode: String, ev: List<SymbolEvidence>, enc: IntArray, say: (String) -> Unit) {
        say("  $mode truth ${enc.joinToString(",")}")
        for (e in ev) say("  $mode n=${e.symbolCount} mod=${"%.2f".format(e.moduleWidth)} rev=${e.reversed} lines=${e.linesUsed} ext=${e.extentAnchored} y=${e.yTop}..${e.yBottom} x0=${"%.0f".format(e.slotX.first())} " +
            e.probs.indices.joinToString(",") { k -> argmax(e.probs[k]).let { v -> if (k < enc.size && v == enc[k]) "$v" else "*$v" } })
    }

    /** The bars' rows: from ZXing's scan row up and down while the row still has most of its bar edges. */
    private fun barsArea(img: GrayImage, box: IntRect): IntRect {
        val x0 = max(0, box.left); val x1 = min(img.width, box.right)
        fun edges(y: Int): Int {
            var n = 0; var prev = img.data[y * img.width + x0].toInt() and 0xFF < 128
            for (x in x0 until x1) { val d = (img.data[y * img.width + x].toInt() and 0xFF) < 128; if (d != prev) n++; prev = d }
            return n
        }
        val yc = ((box.top + box.bottom) / 2).coerceIn(0, img.height - 1)
        val ref = edges(yc)
        var top = yc; while (top > 0 && edges(top - 1) >= ref * 0.6) top--
        var bot = yc; while (bot < img.height - 1 && edges(bot + 1) >= ref * 0.6) bot++
        return IntRect(x0, top, x1, bot + 1)
    }
}
