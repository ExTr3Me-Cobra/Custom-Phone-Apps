package com.labelrescue.mltools.debug

import com.labelrescue.core.barcode.BarcodeLocator
import com.labelrescue.core.image.BarcodeFlatten
import com.labelrescue.core.image.GrayImage
import com.labelrescue.mltools.OrtSequenceNet
import com.labelrescue.core.ocr.PaddleLineRecognizer
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import javax.imageio.ImageIO

/** PHOTOS="a.jpg,b.jpg": flattens the strip under each photo's barcode, saves it, reads it (Dec 7 corner labels). */
class FlattenTest {
    @Test fun run() {
        val list = System.getenv("FLAT_PHOTOS"); assumeTrue(list != null && PhotoKit.modelsPresent())
        val dict = com.labelrescue.mltools.PpocrModels.dict.readLines()
        val page = com.labelrescue.core.ocr.PaddlePage(com.labelrescue.mltools.OrtDetNet(com.labelrescue.mltools.PpocrModels.det().readBytes()),
            PaddleLineRecognizer(OrtSequenceNet(com.labelrescue.mltools.PpocrModels.rec().readBytes()), dict))
        val out = File(System.getenv("LR_OUT") ?: "build/flatten").apply { mkdirs() }
        for (p in list!!.split(",")) {
            val img = PhotoKit.load(File(p))
            for ((k, r) in BarcodeLocator.locate(img).withIndex()) {
                if (r.vertical) continue
                val s = BarcodeFlatten.numberStrip(img, r.rect)
                println("${File(p).name} region $k ${r.rect} vertical=${r.vertical}: ${if (s == null) "no strip" else "strip ${s.image.width}x${s.image.height}, bar height ${"%.0f".format(s.barHeight)}"}")
                if (s == null) continue
                val bi = java.awt.image.BufferedImage(s.image.width, s.image.height, java.awt.image.BufferedImage.TYPE_BYTE_GRAY)
                for (y in 0 until s.image.height) for (x in 0 until s.image.width) { val v = s.image[x, y]; bi.setRGB(x, y, (v shl 16) or (v shl 8) or v) }
                ImageIO.write(bi, "png", File(out, "${File(p).nameWithoutExtension}-$k.png"))
                val big = if (s.image.height < 64) s.image.scaledBy(64.0 / s.image.height) else s.image
                println("   text: " + page.recognize(big).text.replace("\n", " | "))
            }
        }
    }
}
