package com.labelrescue.core.ocr

import com.labelrescue.core.image.Affine
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.usps.TrackingFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrInterpreterTest {
    private val truth = "9234690275075500211709"

    /** Builds an OCR line like ML Kit would: 4-4-4-4-4-2 elements, 20 px pitch, 20 px group gap. */
    private fun line(text: String, drop: Set<Int> = emptySet(), replace: Map<Int, Pair<Char, Float>> = emptyMap(), prefix: Boolean = true): OcrLine {
        val elements = ArrayList<OcrElement>()
        if (prefix) elements += OcrElement("TRACKING", 0.9f, IntRect(0, 100, 150, 130), emptyList())
        var x = 200
        var i = 0
        for (g in TrackingFormat.groups(text.length)) {
            val syms = ArrayList<OcrSymbol>()
            for (k in 0 until g) {
                if (i !in drop) {
                    val (c, conf) = replace[i] ?: (text[i] to 0.95f)
                    syms += OcrSymbol(c.toString(), conf, IntRect(x, 100, x + 16, 130))
                }
                x += 20; i++
            }
            x += 20
            if (syms.isNotEmpty()) elements += OcrElement(syms.joinToString("") { it.text }, 0.9f, IntRect(syms.first().box!!.left, 100, syms.last().box!!.right, 130), syms)
        }
        return OcrLine(elements.joinToString(" ") { it.text }, 0.9f, IntRect(0, 100, x, 130), 0f, elements)
    }

    private fun interpret(l: OcrLine) = OcrInterpreter.interpret(OcrPage(listOf(l)), Affine.IDENTITY, 0, "test")

    @Test fun numberLineScoreKnowsATrackingNumberFromAnOrderId() {
        assertEquals(2, OcrInterpreter.numberLineScore("9434 6362 0800 0362 0693 22"))
        assertEquals(1, OcrInterpreter.numberLineScore("9434 6362 0800 0362 0693 27"))   // check digit fails: still a digit line
        assertEquals(0, OcrInterpreter.numberLineScore("ID 1222e835 3b72 4c10 0063 181921"))
        assertEquals(0, OcrInterpreter.numberLineScore("0901000029882"))
    }

    @Test fun cleanLine() {
        val o = interpret(line(truth)).single()
        assertEquals(TrackingFormat.IMPB_22, o.format)
        assertEquals(truth, o.slots.joinToString("") { it!!.best.toString() })
    }

    @Test fun missingCharactersBecomeUnknownsInTheRightPlace() {
        val o = interpret(line(truth, drop = setOf(4, 12))).single()
        assertNull(o.slots[4]); assertNull(o.slots[12])
        for (i in truth.indices) if (i != 4 && i != 12) assertEquals("pos $i", truth[i], o.slots[i]!!.best)
        // The box for the missing digit sits where it should be (pitch 20, group gap 20).
        val b = o.boxes[4]!!
        assertTrue(b.centerX in 300.0..318.0) // slot 4 starts at 200 + 4·20 + 20
    }

    @Test fun missingFirstCharacter() {
        val o = interpret(line(truth, drop = setOf(0))).single()
        assertNull(o.slots[0])
        assertEquals(truth.substring(1), o.slots.drop(1).joinToString("") { it!!.best.toString() })
    }

    @Test fun lowConfidenceGivesRankedAlternatives() {
        val o = interpret(line(truth, replace = mapOf(4 to ('8' to 0.3f), 9 to ('O' to 0.8f)))).single()
        val alt = o.slots[4]!!.ranked().map { it.first }.take(4)
        assertEquals('8', alt[0])
        assertTrue('6' in alt) // the truth is among the usual 8 confusions
        assertEquals('0', o.slots[9]!!.best)
    }

    @Test fun lookalikeTable() {
        assertEquals(0, DigitConfusion.digitFor('O')!!.first)
        assertEquals(5, DigitConfusion.digitFor('S')!!.first)
        assertNull(DigitConfusion.digitFor('#'))
    }

    @Test fun ignoresShortNumbers() {
        val l = OcrLine("ZIP 12345", 0.9f, null, 0f, listOf(OcrElement("12345", 0.9f, null, emptyList())))
        assertTrue(interpret(l).isEmpty())
    }

    @Test fun alignmentHandlesMergedGroups() {
        // OCR merged groups into one element and lost one char: x positions still place it.
        val us = (0 until 22).filter { it != 7 }.map { 20.0 * it + 20.0 * (it / 4) }
        val a = OcrInterpreter.alignForTest(us, List(us.size) { 0 }, TrackingFormat.IMPB_22)!!
        assertEquals(-1, a.assigned[7])
        assertEquals(21, a.matched)
    }

    /** A chunk line: [text] starting at tracking position [start] (20 px pitch, no group gaps). */
    private fun chunk(text: String, start: Int, y: Int = 100): OcrLine {
        val syms = text.mapIndexed { k, c -> OcrSymbol(c.toString(), 0.9f, IntRect(200 + (start + k) * 20, y, 216 + (start + k) * 20, y + 30)) }
        val el = OcrElement(text, 0.9f, IntRect(syms.first().box!!.left, y, syms.last().box!!.right, y + 30), syms)
        return OcrLine(text, 0.9f, el.box, 0f, listOf(el))
    }

    @Test fun partialReadsPlaceChunksOfTheNumberLine() {
        // Label 0139: the number line came back as two chunks, no whole read.
        val page = OcrPage(listOf(chunk(truth.substring(0, 9), 0), chunk(truth.substring(12), 12)))
        assertTrue(OcrInterpreter.interpret(page, Affine.IDENTITY, 0, "test").none { it.format == TrackingFormat.IMPB_22 })
        val obs = OcrInterpreter.partialReads(page, Affine.IDENTITY, 0, "test", TrackingFormat.IMPB_22, truth)
        assertEquals(2, obs.size)
        val placed = (0 until 22).filter { i -> obs.any { it.boxes[i] != null } }
        assertEquals((0 until 9).toList() + (12 until 22).toList(), placed)
        for (o in obs) for (i in 0 until 22) o.boxes[i]?.let { assertEquals(200 + i * 20, it.left); assertEquals(truth[i], o.slots[i]!!.best) }
    }

    @Test fun partialReadsSkipMisreadAndUnrelatedNumbers() {
        // A misread digit in the chunk is not placed; a ZIP line or short run places nothing.
        val bad = truth.substring(0, 12).toCharArray().also { it[3] = if (it[3] == '7') '1' else '7' }.concatToString()
        val obs = OcrInterpreter.partialReads(OcrPage(listOf(chunk(bad, 0), chunk("05401", 0, 300), chunk("12345678", 0, 400))),
            Affine.IDENTITY, 0, "test", TrackingFormat.IMPB_22, truth)
        val o = obs.single()
        assertNull(o.boxes[3])
        assertEquals((4 until 12).toList(), (0 until 22).filter { o.boxes[it] != null })
    }

    /** Scan 20261216-120303 frame 2: a clean "93612896 84071754 2368 12" line with uneven ML Kit x-positions. */
    private fun unevenLine(squeeze: Boolean = false): OcrLine {
        val xs = if (squeeze) intArrayOf(339, 349, 368, 387, 406, 425, 444, 463, 482, 500, 517, 534, 590, 596, 598, 600, 680, 695, 710, 725, 790, 805) else intArrayOf(339, 349, 368, 387, 406, 425, 444, 463, 482, 500, 517, 534, 564, 579, 594, 603, 634, 649, 665, 680, 708, 723)
        val text = "9361289684071754236812"
        val elements = listOf(0 until 8, 8 until 16, 16 until 20, 20 until 22).map { r ->
            val syms = r.map { OcrSymbol(text[it].toString(), 0.99f, IntRect(xs[it] - 7, 100, xs[it] + 7, 130)) }
            OcrElement(r.joinToString("") { text[it].toString() }, 0.99f, IntRect(xs[r.first] - 7, 100, xs[r.last] + 7, 130), syms)
        }
        return OcrLine("93612896 84071754 2368 12", 1f, IntRect(330, 100, 730, 130), 0f, elements)
    }

    private fun digits(o: com.labelrescue.core.fusion.Observation) = o.slots.joinToString("") { it?.let { d -> d.best.toString() } ?: "?" }

    @Test fun orderedLineReadsUnevenCleanLine() {
        val was = OcrInterpreter.ORDERED_LINE
        try {
            OcrInterpreter.ORDERED_LINE = true
            val on = interpret(unevenLine()).single()
            assertEquals(TrackingFormat.IMPB_22, on.format)
            assertEquals("9361289684071754236812", digits(on))
            assertEquals("9361289684071754236812", digits(interpret(unevenLine(squeeze = true)).single()))
            // A wrong check digit: no ordered read (the x-fit result stands, here mangled by the squeeze).
            val bad = interpret(unevenLine(squeeze = true).let { l -> l.copy(elements = l.elements.dropLast(1) + l.elements.last().let { e ->
                e.copy(text = "13", symbols = listOf(e.symbols[0], e.symbols[1].copy(text = "3"))) }) }).singleOrNull()
            assertTrue(bad == null || digits(bad) != "9361289684071754236813")
        } finally { OcrInterpreter.ORDERED_LINE = was }
    }
}
