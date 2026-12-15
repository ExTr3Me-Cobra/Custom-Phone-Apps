package com.labelrescue.mltools.debug

import com.labelrescue.core.image.Filters
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ml.NetRunner
import com.labelrescue.core.ocr.OcrPage
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.core.ocr.SequenceNet
import com.labelrescue.core.ocr.TextRecognizer
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Where text-reading time goes outside the models (audit A5/A9/A10 follow-up): for each photo
 * (IMGS = image paths, one per line) a gray and a contrast-boost page read at the app's 2400 px,
 * split into detector model / detector pre+post / line model / line pre+post. Kotlin parts only
 * are comparable with the phone (scaled by its CPU); the model parts are ONNX on this machine.
 */
class TextReadProfileTest {
    private var detNs = 0L; private var recNs = 0L; private var recCalls = 0
    private var detTotalNs = 0L; private var recTotalNs = 0L; private var pages = 0

    @Test fun profile() {
        val list = System.getenv("IMGS"); assumeTrue(list != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val det = OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes())
        val seq = OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes())
        val timedDet = NetRunner { i, h, w -> val t = System.nanoTime(); det.run(i, h, w).also { detNs += System.nanoTime() - t } }
        val timedSeq = object : SequenceNet {
            override fun run(nhwc: FloatArray) = seq.run(nhwc)
            override fun runFlat(nhwc: FloatArray) = System.nanoTime().let { t -> seq.runFlat(nhwc).also { recNs += System.nanoTime() - t; recCalls++ } }
        }
        val line = PaddleLineRecognizer(timedSeq, dict)
        val timedLine = TextRecognizer { img -> val t = System.nanoTime(); line.recognize(img).also { recTotalNs += System.nanoTime() - t } }
        val page = PaddlePage(timedDet, timedLine)
        var scaleNs = 0L; var claheNs = 0L
        val paths = File(list!!).readLines().filter { it.isNotBlank() }
        for ((pi, path) in paths.withIndex()) {
            val bi = ImageIO.read(File(path)) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val gray = GrayImage.fromArgb(bi.width, bi.height, px).limited(2400)
            val t0 = System.nanoTime(); val clahe = Filters.clahe(gray); claheNs += System.nanoTime() - t0
            for (img in listOf(gray, clahe)) {
                val t1 = System.nanoTime(); val boxes = page.detect(img); val t2 = System.nanoTime()
                page.readBoxes(img, boxes)
                if (pi > 0) { detTotalNs += t2 - t1; pages++ } else { detNs = 0; recNs = 0; recCalls = 0; recTotalNs = 0 }
                val s = minOf(960.0 / img.width, 960.0 / img.height)
                val t3 = System.nanoTime(); img.scaled((img.width * s).toInt(), (img.height * s).toInt()); if (pi > 0) scaleNs += System.nanoTime() - t3
            }
            if (pi == 0) claheNs = 0
        }
        fun ms(ns: Long) = "%.1f".format(ns / 1e6 / maxOf(1, pages))
        println("TEXTREAD pages=$pages (first photo = warm-up, not counted) lines/page=${"%.1f".format(recCalls.toDouble() / maxOf(1, pages))}")
        println("TEXTREAD per page ms: detect total ${ms(detTotalNs)} = model ${ms(detNs)} + pre/post ${ms(detTotalNs - detNs)} (of which 2400->960 resize ${ms(scaleNs)})")
        println("TEXTREAD per page ms: lines total ${ms(recTotalNs)} = model ${ms(recNs)} + pre/post ${ms(recTotalNs - recNs)}")
        println("TEXTREAD per photo ms: contrast boost ${"%.1f".format(claheNs / 1e6 / maxOf(1, pages / 2))}")
    }
    /** Same-output check for speed changes: one digest of every page read (text, confidences, boxes, alternatives). */
    @Test fun digest() {
        val list = System.getenv("IMGS"); assumeTrue(list != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()),
            PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val md = java.security.MessageDigest.getInstance("SHA-256"); var lines = 0
        for (path in File(list!!).readLines().filter { it.isNotBlank() }) {
            val bi = ImageIO.read(File(path)) ?: continue
            val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val gray = GrayImage.fromArgb(bi.width, bi.height, px).limited(2400)
            for (img in listOf(gray, Filters.clahe(gray))) {
                val p = page.readBoxes(img, page.detect(img)); lines += p.lines.size
                md.update(p.toString().toByteArray())
            }
        }
        println("TEXTREAD digest lines=$lines " + md.digest().joinToString("") { "%02x".format(it) }.take(16))
    }

}
