package com.labelrescue.core.usps

import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ocr.OcrLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnedLayoutTest {
    private fun line(t: String, l: Int, top: Int, r: Int, h: Int = 24) = OcrLine(t, 0.9f, null, 0f, emptyList()) to IntRect(l, top, r, top + h)

    /** Intact labels photographed at different distances: barcode 6 line heights tall, 1.5 lines above the number. */
    private fun label(scale: Double, dx: Int, dy: Int): Pair<LabelZones.Anchors, IntRect> {
        fun s(v: Int) = (v * scale).toInt()
        val number = IntRect(dx + s(200), dy + s(1180), dx + s(880), dy + s(1204))
        val bar = IntRect(dx + s(230), dy + s(1000), dx + s(850), dy + s(1144))
        return LabelZones.Anchors(null, null, number) to bar
    }

    @Test
    fun learnsWhereTheUspsBarcodeSits() {
        val samples = listOf(label(1.0, 0, 0), label(0.8, 60, 100), label(1.2, -40, -150), label(0.9, 10, 40)).flatMapIndexed { i, (a, bar) ->
            LayoutSample.fromLabel(a, bar, null, "shipper$i")
        }
        assertEquals(4, samples.size)
        val learned = LearnedLayout.decode(LearnedLayout(samples).encode())
        assertEquals(4, learned.size)
        // A damaged label: only the number line was read, at another scale and place.
        val (a, bar) = label(1.1, 30, -80)
        val area = learned.area(LayoutSample.Target.USPS, LayoutSample.Anchor.NUMBER, a.number!!)
        assertNotNull(area)
        assertTrue("$area should hold $bar", area!!.left <= bar.left && area.right >= bar.right && area.top <= bar.top && area.bottom >= bar.bottom)
        // ...and not much more than it.
        assertTrue(area.height < bar.height * 1.8)

        val z = LabelZones.find(listOf(OcrLine("9261", 0.9f, null, 0f, emptyList()) to a.number), listOf(a.number), 1600, 2000, learned)
        assertTrue(z.learned)
        assertEquals(area, z.usps)
    }

    @Test
    fun theSameLabelScannedAgainCountsOnce() {
        val (a, bar) = label(1.0, 0, 0)
        val samples = List(12) { LayoutSample.fromLabel(a, bar, null, "same").single() }
        assertEquals(1, LearnedLayout(samples).size)
    }

    private fun at(top: Double, bottom: Double, shipper: String) =
        LayoutSample(LayoutSample.Target.USPS, LayoutSample.Anchor.NUMBER, 0.0, 1.0, top, bottom, shipper)

    @Test
    fun aKnownDesignUsesItsOwnPositions() {
        // 30 labels of one design with a tall barcode high above the number; two other designs lower down.
        val common = List(30) { at(-12.0 - it * 0.01, -2.0, "896840") }
        val others = List(3) { at(-6.0 - it * 0.01, -1.0, "111111") } + List(3) { at(-6.5 - it * 0.01, -1.2, "222222") }
        val l = LearnedLayout(common + others)
        val number = IntRect(100, 1000, 700, 1020)
        val own = l.area(LayoutSample.Target.USPS, LayoutSample.Anchor.NUMBER, number, "111111")!!
        // Its own area: the barcode 6 line heights up (plus the padding), not the common design's 12.
        assertTrue(own.top > 1000 - 20 * 8)
        assertTrue(l.knows("111111"))
        // Unknown design: all designs weighted equally, so the 30 don't hide the others' spot.
        val mixed = l.area(LayoutSample.Target.USPS, LayoutSample.Anchor.NUMBER, number, "999999")!!
        assertTrue(mixed.top <= 1000 - 20 * 12)
        assertTrue(mixed.bottom >= 1000 - 20 * 1)
    }

    @Test
    fun theDesignIsGuessedFromTheStartOfADamagedNumberLine() {
        assertEquals("896840", LayoutFamily.guess("9361 2896 8407 ?? 33"))
        assertEquals(LayoutFamily.EASYPOST, LayoutFamily.guess("9400 1362 0812 2"))
        assertEquals(LayoutFamily.UPS_MAIL_INNOVATIONS, LayoutFamily.guess("9261 29"))
        assertNull(LayoutFamily.guess("9361 28"))
    }

    @Test
    fun needsTwoLabelsBeforeUsingIt() {
        val (a, bar) = label(1.0, 0, 0)
        val one = LearnedLayout(LayoutSample.fromLabel(a, bar, null, "x"))
        assertNull(one.area(LayoutSample.Target.USPS, LayoutSample.Anchor.NUMBER, a.number!!))
    }

    @Test
    fun misreadAnchorSamplesAreDropped() {
        // From a real export: the barcode 25-31 line heights below its "number line" (an account ID was taken for it).
        val bad = LayoutSample.decode("USPS|NUMBER|-1.167|1.251|25.345|31.448|301093")!!
        val good = LayoutSample.decode("USPS|NUMBER|-0.684|1.376|-6.061|0.788|896840")!!
        assertTrue(!bad.plausible && good.plausible)
        assertEquals(1, LearnedLayout(listOf(bad, good)).size)
    }

    /** A UPS label at another scale: 1Z line, its barcode below, MaxiCode up and to the left. */
    private fun upsLabel(scale: Double, dx: Int, dy: Int): Triple<IntRect, IntRect, IntRect> {
        fun s(v: Int) = (v * scale).toInt()
        val line = IntRect(dx + s(300), dy + s(900), dx + s(900), dy + s(924))
        val bar = IntRect(dx + s(260), dy + s(940), dx + s(940), dy + s(1100))
        val maxi = IntRect(dx + s(260), dy + s(560), dx + s(480), dy + s(780))
        return Triple(line, bar, maxi)
    }

    @Test
    fun learnsTheMaxiCodeAndThe1ZLine() {
        val samples = listOf(upsLabel(1.0, 0, 0), upsLabel(0.8, 50, 90), upsLabel(1.2, -30, -100), upsLabel(0.9, 5, 30)).flatMapIndexed { i, (line, bar, maxi) ->
            LayoutSample.fromLabel(LabelZones.Anchors(line, null, null), null, bar, "ups$i", maxi)
        }
        assertTrue(samples.any { it.target == LayoutSample.Target.MAXI })
        assertTrue(samples.any { it.target == LayoutSample.Target.UPS_TEXT })
        assertTrue(samples.all { it.plausible })
        val learned = LearnedLayout.decode(LearnedLayout(samples).encode())
        val (line, bar, maxi) = upsLabel(1.1, 20, -50)
        val m = learned.area(LayoutSample.Target.MAXI, LayoutSample.Anchor.UPS_LINE, line)!!
        assertTrue("$m should hold $maxi", m.left <= maxi.left && m.right >= maxi.right && m.top <= maxi.top && m.bottom >= maxi.bottom)
        val t = learned.area(LayoutSample.Target.UPS_TEXT, LayoutSample.Anchor.UPS_BAR, bar)!!
        assertTrue("$t should hold $line", t.left <= line.left && t.right >= line.right && t.top <= line.top && t.bottom >= line.bottom)
        val z = LabelZones.find(listOf(OcrLine("TRACKING #: 1Z 999 AA1 01 2345 6784", 0.9f, null, 0f, emptyList()) to line), emptyList(), 1600, 2000, learned)
        assertEquals(m.intersect(IntRect(0, 0, 1600, 2000)), z.maxi)
    }

    @Test
    fun aMaxiCodeBelowThe1ZLineIsNotLearned() {
        val line = IntRect(300, 900, 900, 924)
        val s = LayoutSample.of(LayoutSample.Target.MAXI, LayoutSample.Anchor.UPS_LINE, IntRect(300, 1000, 500, 1200), line, "x")
        assertTrue(s == null || !s.plausible)
    }

    @Test
    fun theRuleGuessesAMaxiCodeZoneWithoutLearning() {
        val line = IntRect(300, 900, 900, 924)
        val z = LabelZones.find(listOf(OcrLine("TRACKING #: 1Z 999 AA1 01 2345 6784", 0.9f, null, 0f, emptyList()) to line), emptyList(), 1600, 2000, null)
        assertNotNull(z.maxi)
        assertTrue(z.maxi!!.bottom <= line.top && z.maxi!!.left < line.left + 50)
    }
}
