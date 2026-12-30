package com.labelrescue.core.usps

import com.google.zxing.common.BitMatrix
import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.image.GrayImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BarcodeImagesTest {
    /** The barcode as an image (each module [scale] pixels, a white border). */
    private fun image(m: BitMatrix, scale: Int, height: Int? = null): GrayImage {
        val h = height ?: (m.height * scale)
        val img = GrayImage.filled(m.width * scale + 40, h + 40, 255)
        for (y in 0 until h) for (x in 0 until m.width * scale) {
            val my = if (height != null) 0 else y / scale
            if (m.get(x / scale, my)) img[x + 20, y + 20] = 0
        }
        return img
    }

    private fun read(img: GrayImage) = ZxingDecoder().decode(img).flatMap { ImpbParser.extractFromPayload(it.text) }

    @Test fun impbReadsBackAsTheNumber() {
        for ((t, zip) in listOf("9434650106151175671291" to null, "9234690275075500211709" to "05641", "92612909888642571048257340" to "054489684")) {
            val found = read(image(BarcodeImages.impb(t, zip), 3, height = 120))
            assertTrue("$t: $found", found.any { it.tracking == t && it.zip == zip })
        }
    }

    @Test fun immbReadsBackAsTheNumber() {
        val t = "9434650106151175671291"
        val found = read(image(BarcodeImages.immb(t, "05448"), 6))
        assertEquals(t, found.first { it.checkValid }.tracking)
    }

    /** The UPS print screen's codes hold the 1Z number itself (plain Code 128, plain Data Matrix). */
    @Test fun upsCodesReadBackAsTheNumber() {
        val t = "1Z999AA10123456784"
        assertTrue(ZxingDecoder().decode(image(BarcodeImages.ups(t), 3, height = 120)).any { it.text == t })
        assertTrue(ZxingDecoder().decode(image(BarcodeImages.upsMatrix(t), 6)).any { it.text == t })
        assertEquals("1Z 999 AA1 01 2345 6784", BarcodeImages.upsGrouped(t))
    }

    /** International numbers: the plain Code 128 of the real labels, on screen and at the printer's dots on the owner's label. */
    @Test fun internationalReadsBackAsTheNumber() {
        // ZXing in GS1 mode shows a check symbol of value 102 (LX125692693NL) as a trailing separator: not in the barcode.
        fun reads(img: GrayImage, t: String) = ZxingDecoder().decode(img).any { it.kind == com.labelrescue.core.barcode.BarcodeKind.CODE_128 && it.text.trimEnd('\u001d') == t }
        for (t in listOf("LT654797933GB", "LX337420976JP", "LK291617095AU", "LZ504558990CN", "LX125692693NL")) {
            assertTrue(BarcodeImages.isInternational(t))
            org.junit.Assert.assertNull(BarcodeImages.square(t, "05448"))
            val m = BarcodeImages.linear(t, "05448")
            assertTrue(t, reads(image(m, 3, height = 120), t))
            val p = com.labelrescue.core.print.PrintProfile.DEFAULT
            val plan = com.labelrescue.core.print.LabelPlanner.plan(p.label, p.options.dpi, m.width, m.width, p.tweaks.longBarcode())!!
            assertEquals(0, plan.dmCount)
            assertEquals("bars in whole dots", m.width * plan.module, plan.barW)
            assertTrue("bar width ${plan.module}", plan.module >= 3)
            assertTrue("fits", plan.barX >= 0 && plan.barX + plan.barW <= plan.readW && plan.numberY + plan.numberH <= plan.readH)
            assertTrue("$t printed", reads(image(m, plan.module, height = plan.barH), t))
        }
        for (t in listOf("9434650106151175671291", "1Z999AA10123456784")) assertTrue(!BarcodeImages.isInternational(t) && BarcodeImages.square(t) != null)
    }
}
