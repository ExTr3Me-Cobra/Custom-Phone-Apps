package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.Code128Partial
import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.usps.ImpbParser
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * The app's exported damaged-barcode examples (BC_DIR: barcode_examples/ with barcodes.csv): per
 * crop, whether ZXing reads it, and where the true number ranks from the barcode alone (no OCR).
 */
class BarcodeExamplesTest {
    private val STRAIGHT_OUT = System.getenv("STRAIGHT_OUT")?.let { File(it).also { d -> d.mkdirs() } }
    private fun wr(g: GrayImage, n: String) {
        val b = java.awt.image.BufferedImage(g.width, g.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
        for (y in 0 until g.height) for (x in 0 until g.width) b.raster.setSample(x, y, 0, g[x, y])
        ImageIO.write(b, "png", File(STRAIGHT_OUT, n))
    }
    private val QUICK = System.getenv("QUICK") != null
    private val nFrames = System.getenv("FRAMES")?.toIntOrNull() ?: 1
    @Test fun examples() {
        val dir = System.getenv("BC_DIR")?.let { File(it) }
        assumeTrue(dir != null && File(dir, "barcodes.csv").exists())
        val out = StringBuilder(); var n = 0; var zx = 0; var top1 = 0; var top10 = 0; var right = 0; var szx = 0; var sRight = 0; var sNew = 0; var sCw = 0
        for (row in File(dir!!, "barcodes.csv").readLines().drop(1).filter { it.isNotBlank() }) {
            val p = row.split(','); val f = File(dir, p[0]); val truth = p[1]
            if (!f.exists()) continue
            val bi = ImageIO.read(f) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val img = GrayImage.fromArgb(bi.width, bi.height, px)
            n++
            val full = ZxingDecoder().decode(img).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }
            if (full) zx++
            if (QUICK) {
                val bq = com.labelrescue.core.barcode.BarcodeBounds.find(img, com.labelrescue.core.image.IntRect(0, 0, img.width, img.height))
                val cq = bq?.let { com.labelrescue.core.barcode.BarcodeBounds.cleanCrop(img, it) }
                val sq = cq?.let { com.labelrescue.core.barcode.BarStraightener.straighten(it) }
                val okC = cq != null && ZxingDecoder().decode(cq).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }
                val okS = sq != null && ZxingDecoder().decode(sq.image).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }
                if (STRAIGHT_OUT != null && okC && !okS && sq != null) { wr(cq!!, "c_" + p[0]); wr(sq.image, "s_" + p[0]) }
                if (sq != null && ZxingDecoder().decode(sq.image).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking != truth } }) { sCw++; out.append("WRONG READ ${p[0]}\n") }
                if (okS && !full && !okC) out.append("NEW ${p[0]}\n")
                if (okC) top1++; if (okS) szx++; if (okS && !full && !okC) sNew++
                continue
            }
            val o = RecoveryPipeline(listOf(ZxingDecoder()), null).run(List(nFrames) { img }, RecoveryPipeline.Options(maxFrames = nFrames))
            val fm = o.format
            val ranked = if (fm != null && o.fullDecode == null) CandidateEngine().rank(fm, o.slots, o.prior(HistoryStats.EMPTY), o.exactEvidence()) else null
            val rank = if (o.fullDecode?.tracking == truth) 1 else ranked?.candidates?.indexOfFirst { it.tracking == truth }?.takeIf { it >= 0 }?.plus(1)
            if (rank == 1) top1++; if (rank != null && rank <= 10) top10++
            val best = o.fullDecode?.tracking ?: ranked?.best?.tracking
            val conf = if (o.fullDecode != null) 1.0 else ranked?.best?.confidence ?: 0.0
            val verdict0 = when { best == null -> "NONE"; best == truth -> "RIGHT"; conf >= 0.9 -> "CONFIDENT-WRONG"; else -> "WRONG" }
            if (verdict0 == "RIGHT") right++
            val verdict = when { best == null -> "NONE"; best == truth -> "RIGHT"; conf >= 0.9 -> "CONFIDENT-WRONG"; else -> "WRONG" }
            val bb = com.labelrescue.core.barcode.BarcodeBounds.find(img, com.labelrescue.core.image.IntRect(0, 0, img.width, img.height))
            val st = bb?.let { com.labelrescue.core.barcode.BarStraightener.straighten(com.labelrescue.core.barcode.BarcodeBounds.cleanCrop(img, it)) }
            var stTxt = "straightened: none"
            if (st != null) {
                if (STRAIGHT_OUT != null) javax.imageio.ImageIO.write(java.awt.image.BufferedImage(st.image.width, st.image.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY).also { b -> for (y in 0 until st.image.height) for (x in 0 until st.image.width) b.raster.setSample(x, y, 0, st.image[x, y]) }, "png", File(STRAIGHT_OUT, p[0]))
                val sz = ZxingDecoder().decode(st.image).any { r -> ImpbParser.extractFromPayload(r.text).any { it.tracking == truth } }
                val so = RecoveryPipeline(listOf(ZxingDecoder()), null).run(listOf(st.image), RecoveryPipeline.Options(maxFrames = 1))
                val sr = if (so.format != null && so.fullDecode == null) CandidateEngine().rank(so.format!!, so.slots, so.prior(HistoryStats.EMPTY), so.exactEvidence()) else null
                val sb = so.fullDecode?.tracking ?: sr?.best?.tracking
                val sc = if (so.fullDecode != null) 1.0 else sr?.best?.confidence ?: 0.0
                val sv = when { sb == null -> "NONE"; sb == truth -> "RIGHT"; sc >= 0.9 -> "CONFIDENT-WRONG"; else -> "WRONG" }
                if (sz) szx++; if (sv == "RIGHT") sRight++; if (sv == "RIGHT" && verdict0 != "RIGHT") sNew++; if (sv == "CONFIDENT-WRONG") sCw++
                stTxt = "straightened (${st.slants} slants): ZXing ${if (sz) "yes" else "no"}, best $sb ${"%.2f".format(sc)} $sv"
            }
            out.append("${p[0]}: ZXing ${if (full) "yes" else "no"}, barcode-only rank ${rank ?: "-"}; best $best ${"%.2f".format(conf)} by ${o.fullDecodeBy ?: "fusion"} $verdict truth $truth; $stTxt\n")
        }
        out.append("\n$n examples: ZXing reads $zx; barcode-only true number first $top1, top 10 $top10; right $right\nBar Straightener: ZXing reads $szx, right $sRight, newly right $sNew, confident-wrong $sCw\n")
        File("build/barcode-examples.txt").writeText(out.toString()); println(out)
    }
}
