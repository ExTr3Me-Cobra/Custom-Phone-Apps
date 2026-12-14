package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.io.File
import javax.imageio.ImageIO

/** Draws PaddleOCR's character boxes on IMG (CTC boxes red, ink-refined green), to OUT. Local debugging. */
class BoxDrawTest {
    @Test fun draw() {
        val path = System.getenv("IMG"); val out = System.getenv("OUT"); assumeTrue(path != null && out != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val bi = ImageIO.read(File(path!!)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
        val img = GrayImage.fromArgb(bi.width, bi.height, px)
        val canvas = java.awt.image.BufferedImage(bi.width, bi.height * 2, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = canvas.createGraphics(); g.drawImage(bi, 0, 0, null); g.drawImage(bi, 0, bi.height, null); g.stroke = BasicStroke(3f)
        for ((k, refine) in listOf(false, true).withIndex()) {
            PaddleLineRecognizer.REFINE_BOXES = refine
            val p = page.recognize(img)
            g.color = if (refine) Color.GREEN else Color.RED
            for (l in p.lines) for (e in l.elements) for (s in e.symbols) s.box?.let { b -> if (s.text[0].isDigit()) g.drawRect(b.left, b.top + k * bi.height, b.width, b.height) }
            println((if (refine) "ink: " else "ctc: ") + p.text.replace('\n', '|'))
        }
        ImageIO.write(canvas, "png", File(out!!))
    }
}
