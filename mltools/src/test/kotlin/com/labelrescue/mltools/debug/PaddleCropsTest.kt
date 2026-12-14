package com.labelrescue.mltools.debug

import com.labelrescue.core.image.Filters
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.mltools.OrtSequenceNet
import com.labelrescue.mltools.PaddlePageRecognizer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** PaddleOCR on exported phone number crops (CROPS = "file|truth" list). Prints each read's digits. Local debugging. */
class PaddleCropsTest {
    @Test fun crops() {
        val list = System.getenv("CROPS"); assumeTrue(list != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val rec = com.labelrescue.mltools.PpocrModels.rec().readBytes()
        val line = PaddleLineRecognizer(OrtSequenceNet(rec), dict)
        val page = PaddlePageRecognizer(com.labelrescue.mltools.PpocrModels.detDynamic().readBytes(), PaddleLineRecognizer(OrtSequenceNet(rec), dict))
        val out = StringBuilder()
        for (row in File(list!!).readLines().filter { "|" in it }) {
            val (path, truth) = row.split("|")
            val bi = ImageIO.read(File(path)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val g = GrayImage.fromArgb(bi.width, bi.height, px)
            for ((name, v) in listOf("gray" to g, "clahe" to Filters.clahe(g), "sharpen" to Filters.sharpen(g))) {
                val viaPage = page.recognize(v).lines.joinToString(" ") { it.text }
                out.append("${File(path).name}|$truth|$name|${viaPage.filter { it.isDigit() }}\n")
            }
        }
        File("build/paddle-crops.txt").writeText(out.toString()); println(out)
    }
}
