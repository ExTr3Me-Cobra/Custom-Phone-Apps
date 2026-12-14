package com.labelrescue.mltools.debug

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.ocr.PaddlePage
import com.labelrescue.core.usps.ServiceHints
import com.labelrescue.mltools.OrtDetNet
import com.labelrescue.mltools.OrtSequenceNet
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** The whole label's text as the app reads it (IMGS = image paths, one per line) and its postage hint. */
class PageTextTest {
    @Test fun text() {
        val list = System.getenv("IMGS"); assumeTrue(list != null)
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = PaddlePage(OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()), PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        for (path in File(list!!).readLines().filter { it.isNotBlank() }) {
            val bi = ImageIO.read(File(path)); val px = IntArray(bi.width * bi.height); bi.getRGB(0, 0, bi.width, bi.height, px, 0, bi.width)
            val text = page.recognize(GrayImage.fromArgb(bi.width, bi.height, px).limited(1440)).text
            println("== $path: signs ${com.labelrescue.core.usps.PostageCues.explain(text)}\n$text")
        }
    }
}
