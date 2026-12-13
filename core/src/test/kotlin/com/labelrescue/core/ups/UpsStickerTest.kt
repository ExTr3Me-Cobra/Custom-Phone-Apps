package com.labelrescue.core.ups

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ocr.OcrLine
import com.labelrescue.core.ocr.OcrPage
import com.labelrescue.core.ocr.TextRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpsStickerTest {
    private fun ocr(vararg texts: String): TextRecognizer {
        var i = 0
        return TextRecognizer { _ -> OcrPage(texts[i++ % texts.size].lines().map { OcrLine(it, 0.9f, null, 0f, emptyList()) }) }
    }
    private val photo = GrayImage.filled(800, 600, 200)

    @Test fun agreeingReadsMakeItSure() {
        // As on a real sticker: the 1Z number with its last 4 digits set apart, and a "12" misread once.
        val r = UpsSticker.read(ocr("P: SMALLS S: DDU I: IRR\nULD + D001\n1Z201266YW2698   1154\n7229437 ZT411 NOV 20", "12201266YW2698 1154"), photo)!!
        assertEquals("1Z201266YW26981154", r.number.tracking)
        assertTrue(r.agreeing >= 3)
        assertEquals(0.99, r.number.confidence, 1e-9)
    }

    @Test fun nothingReadableIsNull() {
        assertNull(UpsSticker.read(ocr("P: SMALLS S: DDU\nULD + D001"), photo))
    }

    /** A line with per-character boxes, 20 px apart, starting at [x0], row [y]. */
    private fun boxed(text: String, x0: Int, y: Int) = OcrLine(text, 0.9f, com.labelrescue.core.image.IntRect(x0, y, x0 + 20 * text.length, y + 28), 0f, listOf(com.labelrescue.core.ocr.OcrElement(text, 0.9f, null,
        text.mapIndexed { i, ch -> com.labelrescue.core.ocr.OcrSymbol(ch.toString(), 0.9f, com.labelrescue.core.image.IntRect(x0 + 20 * i, y, x0 + 20 * i + 16, y + 28)) })))

    @Test fun detailKeepsEveryVariantAndCutsSplitCharacters() {
        // Sticker Collect mode: the split print (14, then the bold 4 to the right) gives 18 Character Crops.
        val t = TextRecognizer { _ -> OcrPage(listOf(boxed("1Z201266YW2698", 40, 300), boxed("1154", 400, 296))) }
        val d = UpsSticker.readDetailed(t, photo)
        assertEquals("1Z201266YW26981154", d.result!!.number.tracking)
        assertTrue(d.variants.size >= 2)
        assertTrue(StickerSampleReport.reads(d, 0).contains("1Z201266YW2698"))
        val (crops, how) = UpsSticker.characterCrops(d, "1Z201266YW26981154")!!
        assertEquals((0 until 18).toList(), crops.map { it.first })
        assertTrue(how, how.startsWith("split"))
        assertNull(UpsSticker.characterCrops(d, "1Z201266YW26981155"))
    }
}
