package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.NormRect
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/**
 * Regression on real damaged labels (src/test/resources/real, cropped to barcode and number, with
 * the true number from the user or a reprint). Needs the PaddleOCR ONNX model in build/ppocr
 * (training/convert_ppocr.py); skipped without it. Writes build/real-cases.txt.
 */
class RealCasesTest {
    @Test fun realCases() {
        val onnx = com.labelrescue.mltools.PpocrModels.rec()
        assumeTrue("PaddleOCR ONNX model not converted", onnx.exists())
        val paddle = PaddleLineRecognizer(OrtSequenceNet(onnx.readBytes()), com.labelrescue.mltools.PpocrModels.dict.readLines())
        val digits = DigitModel(RefNet.load(File("../models/digit_classifier.lrw").readBytes()).runner())
        val dir = File(javaClass.getResource("/real/cases.txt")!!.toURI()).parentFile
        val report = StringBuilder()
        var failures = 0
        for (line in File(dir, "cases.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }) {
            val parts = line.split("|").map { it.trim() }
            val (file, truth, box) = parts
            // A 4th column "hard": a label not solved yet, reported but not counted as a failure.
            val hard = parts.getOrNull(3) == "hard"
            val img = load(File(dir, file))
            val (l, t, r, b) = box.split(",").map { it.trim().toFloat() }
            val log = DiagnosticLog()
            val out = RecoveryPipeline(listOf(ZxingDecoder()), null, models = Models(digits = digits), text2 = paddle, log = log)
                .run(listOf(img), RecoveryPipeline.Options(numberCrop = NormRect(l / img.width, t / img.height, r / img.width, b / img.height), maxFrames = 1, forceLite = System.getenv("LITE") == "1"))
            if (truth.startsWith("1Z")) {
                val found = out.ups.map { it.tracking }
                report.append("$file: UPS ${if (truth in found) "found" else "MISSED"}: $found\n")
                File("build/real-$file.log").writeText(log.text())
                if (truth !in found) failures++
                continue
            }
            val f = out.format
            val ranked = if (f != null) CandidateEngine().rank(f, out.slots, out.prior(HistoryStats.EMPTY), out.exactEvidence()) else null
            val rank = ranked?.candidates?.indexOfFirst { it.tracking == truth }?.takeIf { it >= 0 }?.plus(1)
            val top = ranked?.candidates?.take(3)?.joinToString { "${it.tracking} ${"%.0f".format(it.confidence * 100)}%" }
            report.append("$file: truth rank ${rank ?: "not listed"} of ${ranked?.candidates?.size ?: 0}; top: $top${if (hard) " (known hard, not counted)" else ""}\n")
            File("build/real-$file.log").writeText(log.text())
            if (!hard && (rank == null || rank > 10)) failures++
        }
        File("build/real-cases.txt").writeText(report.toString())
        println(report)
        assertTrue("true number not in the top 10:\n$report", failures == 0)
    }

    private fun load(f: File): GrayImage {
        val bi = ImageIO.read(f)
        val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        return GrayImage.fromArgb(bi.width, bi.height, px)
    }
}
