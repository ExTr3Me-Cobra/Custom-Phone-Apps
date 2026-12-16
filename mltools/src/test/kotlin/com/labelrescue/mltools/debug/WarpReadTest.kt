package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.LabelCorners
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.usps.ImpbParser
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/**
 * Does reading get better or worse on the Label Corner Finder's straightened label? For every photo in LIST
 * ("path|truth", paths relative to the list's folder) that the finder warps: ZXing on photo vs warp (true number
 * decoded?), and the printed-number pipeline with no barcode readers (rank and sureness of the true number).
 * Writes OUT/warp_read.txt and the full-size warps OUT/warps/<n>.png.
 */
class WarpReadTest {
    @Test fun run() {
        val list = System.getenv("LIST")?.let(::File); val out = System.getenv("OUT")?.let(::File)
        assumeTrue(list != null && out != null)
        File(out, "warps").mkdirs()
        if (System.getenv("CURVES") != null) LabelCorners.CURVES = true  // Curved Edge Fit on
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val line = PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict)
        val pageRec = PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict)
        val page = com.labelrescue.core.ocr.PaddlePage(com.labelrescue.mltools.OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), pageRec)
        val digits = DigitModel(RefNet.load(File("../models/digit_classifier.lrw").readBytes()).runner())
        val zx = ZxingDecoder()
        val rep = StringBuilder("n|path|truth|zx_photo|zx_warp|rank_photo|rank_warp|sure_photo|sure_warp\n")
        var n = 0
        for (row in list!!.readLines()) {
            val (p, truth) = row.split("|").let { it[0] to it.getOrElse(1) { "" }.trim() }
            if (truth.isEmpty()) continue
            val f = File(list.parentFile, p); if (!f.exists()) continue
            val bi = ImageIO.read(f) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            // MESH=1: only photos without a found outline, straightened by the Printed Line Mesh instead. MAXN caps the count.
            val q = if (System.getenv("MESH") != null) { if (LabelCorners.find(img) != null) continue; com.labelrescue.core.image.LineMesh.find(img) ?: continue }
                else LabelCorners.find(img) ?: continue
            if (n >= (System.getenv("MAXN")?.toIntOrNull() ?: Int.MAX_VALUE)) break
            val w = LabelCorners.warp(img, q); n++
            val o = BufferedImage(w.width, w.height, BufferedImage.TYPE_BYTE_GRAY)
            for (y in 0 until w.height) for (x in 0 until w.width) { val v = w[x, y]; o.setRGB(x, y, (0xFF shl 24) or (v shl 16) or (v shl 8) or v) }
            ImageIO.write(o, "png", File(out, "warps/$n.png"))
            fun zxOk(im: GrayImage) = listOf(im, im.scaledBy(0.5)).any { s -> zx.decode(s).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } } }
            fun read(im: GrayImage): Pair<Int, Int> {
                val res = RecoveryPipeline(emptyList(), page, models = Models(digits = digits), text2 = line, log = DiagnosticLog()).run(listOf(im, im.limited(1440)))
                if (res.fullDecode != null) return (if (res.fullDecode!!.tracking == truth) 1 else 0) to 100
                val fm = res.format ?: return 0 to 0
                val c = CandidateEngine().rank(fm, res.slots, res.prior(HistoryStats.EMPTY), res.exactEvidence()).candidates
                val i = c.indexOfFirst { it.tracking == truth }
                return (i + 1) to (if (i >= 0) (c[i].confidence * 100).toInt() else 0)
            }
            val a = read(img); val b = read(w)
            rep.append("$n|$p|$truth|${zxOk(img)}|${zxOk(w)}|${a.first}|${b.first}|${a.second}|${b.second}\n")
            File(out, "warp_read.txt").writeText(rep.toString())
            println("warp-read $n: ${rep.lines().dropLast(1).last()}")
        }
    }
}
