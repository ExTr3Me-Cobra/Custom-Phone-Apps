package com.labelrescue.mltools.debug

import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ups.UpsCharacterCropper
import com.labelrescue.core.ups.UpsNumber
import com.labelrescue.core.ups.UpsSticker
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.ln
import kotlin.math.max

/**
 * Experiment (Dec 14): can the current Digit Reader fix UPS 1Z misses? On archived UPS photos with a proven 1Z
 * (UPS_LIST, ups.list style "path|1Z..."), every 18-character "1Z" window the Text Reader saw is cut into UPS
 * Character Crops; digit positions get Text Reader x Digit Reader probabilities, the best string that passes the
 * 1Z check digit wins per window, windows vote. Compared with UpsSticker.read alone. Writes build/ups-digit-vote.txt.
 */
class UpsDigitVoteTest {
    @Test fun vote() {
        val list = System.getenv("UPS_LIST")?.let(::File)
        assumeTrue(list != null && list.exists() && PhotoKit.modelsPresent())
        val page = PhotoKit.page()
        val net = RefNet.load(File("../models/digit_classifier.lrw").readBytes()).runner()
        val w = System.getenv("DR_WEIGHT")?.toDouble() ?: 1.0
        val out = StringBuilder()
        var base = 0; var fused = 0; var n = 0; var fusedWrong = 0; var baseWrong = 0
        var ocrRight = 0; var drRight = 0; var digits = 0; var ocrOnly = 0; var drOnly = 0
        for (row in list!!.readLines()) {
            val p = row.split("|"); if (p.size < 2) continue
            val f = File(list.parentFile, p[0]); if (!f.exists()) continue
            val truth = p[1]; n++
            val img = PhotoKit.load(f)
            val details = listOf(0, 1, 3).map { r -> UpsSticker.readDetailed(page, if (r == 0) img else img.rotated90(r).first) }
            val b = details.firstNotNullOfOrNull { it.result }?.number?.tracking
            // Fused reads: one per 1Z window.
            val votes = HashMap<String, Double>()
            for (d in details) for (v in d.variants) for (line in v.page.lines) {
                val syms = line.elements.flatMap { it.symbols }.filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
                for (s in 0..syms.size - 18) {
                    val win = syms.subList(s, s + 18)
                    val text = win.joinToString("") { it.text.uppercase() }
                    if (text[1] != 'Z' || text[0] !in "1IL") continue
                    val boxes: List<IntRect> = win.map { v.toFrame.mapRect(it.box!!) }
                    val cut = UpsCharacterCropper.cut(d.image, boxes, "1Z" + text.substring(2)) ?: continue
                    val dist = Array(18) { DoubleArray(36) }
                    for (i in 0 until 18) {
                        val sym = win[i]; val c = sym.text[0].uppercaseChar()
                        val ocr = DoubleArray(36) { 0.002 }
                        idx(c)?.let { ocr[it] = max(0.05, sym.confidence.toDouble()) }
                        sym.alternatives?.forEach { (a, pa) -> idx(a.uppercaseChar())?.let { ocr[it] = max(ocr[it], pa.toDouble()) } }
                        val digitPos = i >= 10 || c.isDigit()
                        if (i >= 2 && digitPos) {
                            val pr = net.run(CharCrop.closer(cut.crops[i]), CharCrop.SIZE, CharCrop.SIZE)
                            for (k in 0 until 10) ocr[k] = ocr[k] * Math.pow(pr[k].toDouble() + 1e-4, w)
                            if (i >= 10 || truth[i].isDigit()) {
                                val t = truth[i]; if (t.isDigit() && text.length == 18) {
                                    digits++
                                    val o = c == t; val dr = (0 until 10).maxBy { pr[it] } == t - '0'
                                    if (o) ocrRight++; if (dr) drRight++; if (o && !dr) ocrOnly++; if (dr && !o) drOnly++
                                }
                            }
                        }
                        if (i < 2) { ocr.fill(0.0); ocr[if (i == 0) 1 else idx('Z')!!] = 1.0 }
                        val sum = ocr.sum(); dist[i] = DoubleArray(36) { ocr[it] / sum }
                    }
                    best(dist)?.let { (num, score) -> votes.merge(num, 1.0 + score / 100, Double::plus) }
                }
            }
            val fz = votes.maxByOrNull { it.value }?.key
            if (b == truth) base++ else if (b != null) baseWrong++
            if (fz == truth) fused++ else if (fz != null) fusedWrong++
            out.append("${f.name} truth $truth base $b fused $fz (${votes.size} reads) ${if (fz == truth) "RIGHT" else if (fz == null) "NONE" else "WRONG"}${if (b != fz) " CHANGED" else ""}\n")
        }
        out.append("BASE $base/$n wrong $baseWrong; FUSED $fused/$n wrong $fusedWrong (DR_WEIGHT $w)\n")
        out.append("DIGITS $digits: text reader $ocrRight, digit reader $drRight, only text $ocrOnly, only digit $drOnly\n")
        File("build/ups-digit-vote.txt").writeText(out.toString())
    }

    private fun idx(c: Char): Int? = when (c) { in '0'..'9' -> c - '0'; in 'A'..'Z' -> 10 + (c - 'A'); else -> null }
    private fun ch(i: Int) = if (i < 10) '0' + i else 'A' + (i - 10)

    /** Best string under [dist] that passes the 1Z check digit (exact, over the check sum mod 10). */
    private fun best(dist: Array<DoubleArray>): Pair<String, Double>? {
        // state: sum mod 10 over positions 2..16; value: (log prob, string)
        var st = HashMap<Int, Pair<Double, String>>().apply { put(0, 0.0 to "1Z") }
        for (i in 2 until 17) {
            val nx = HashMap<Int, Pair<Double, String>>()
            for ((sum, cur) in st) for (k in 0 until 36) {
                val pr = dist[i][k]; if (pr < 1e-3) continue
                val c = ch(k); val wv = UpsNumber.charValue(c) * (if ((i - 2) % 2 == 1) 2 else 1)
                val ns = (sum + wv) % 10; val sc = cur.first + ln(pr)
                if ((nx[ns]?.first ?: Double.NEGATIVE_INFINITY) < sc) nx[ns] = sc to cur.second + c
            }
            st = nx
        }
        var bestS: Pair<String, Double>? = null
        for ((sum, cur) in st) {
            val cd = (10 - sum % 10) % 10; val sc = cur.first + ln(dist[17][cd] + 1e-9)
            if (bestS == null || sc > bestS.second) bestS = (cur.second + ('0' + cd)) to sc
        }
        return bestS?.takeIf { UpsNumber.isValid(it.first) }
    }
}
