package com.labelrescue.core.fusion

import com.labelrescue.core.candidates.SlotDist
import com.labelrescue.core.usps.CheckDigits
import com.labelrescue.core.usps.TrackingFormat
import org.junit.Test
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

class LineStopTest {
    private val payload = "940011189922434567812"
    private val good = payload + CheckDigits.mod10(payload)
    private val bad = payload + (CheckDigits.mod10(payload) + 1) % 10

    private fun obs(num: String, variant: String, unsureAt: Int = -1, src: Source = Source.OCR) = Observation(
        src, TrackingFormat.IMPB_22,
        num.mapIndexed { i, c -> if (i == unsureAt) SlotDist.oneOf(listOf(c, '8')) else SlotDist.known(c) }, 1.0, 0, variant)

    @Test fun threeAgreeingCleanReadsFromTwoVariantsSettle() =
        assertTrue(RecoveryPipeline.lineSettled(listOf(obs(good, "gray"), obs(good, "paddle-gray"), obs(good, "clahe"))))

    @Test fun oneVariantOnlyDoesNotSettle() =
        assertFalse(RecoveryPipeline.lineSettled(listOf(obs(good, "gray"), obs(good, "paddle-gray"), obs(good, "gray"))))

    @Test fun wrongCheckDigitDoesNotCount() =
        assertFalse(RecoveryPipeline.lineSettled(listOf(obs(bad, "gray"), obs(bad, "paddle-gray"), obs(bad, "clahe"))))

    @Test fun unsureDigitsDoNotCount() =
        assertFalse(RecoveryPipeline.lineSettled(listOf(obs(good, "gray"), obs(good, "paddle-gray", unsureAt = 5), obs(good, "clahe", unsureAt = 7))))

    @Test fun aDisagreeingSureDigitKeepsEveryVariant() {
        val other = good.substring(0, 6) + ((good[6] - '0' + 1) % 10) + good.substring(7)
        assertFalse(RecoveryPipeline.lineSettled(listOf(obs(good, "gray"), obs(good, "paddle-gray"), obs(good, "clahe"), obs(other, "upscale2x", unsureAt = 21))))
    }

    /** Real Text Reader slots top out at 0.95 (DigitConfusion): a confident read must still count (Dec 7 bug). */
    private fun ocr(num: String, variant: String, conf: Float) = Observation(Source.OCR, TrackingFormat.IMPB_22,
        num.map { com.labelrescue.core.ocr.DigitConfusion.distribution(it, conf) }, conf.toDouble(), 0, variant)

    @Test fun confidentTextReaderReadsSettle() =
        assertTrue(RecoveryPipeline.lineSettled(listOf(ocr(good, "gray", 0.98f), ocr(good, "paddle-gray", 0.97f), ocr(good, "clahe", 0.99f))))

    @Test fun middlingTextReaderReadsDoNotSettle() =
        assertFalse(RecoveryPipeline.lineSettled(listOf(ocr(good, "gray", 0.8f), ocr(good, "paddle-gray", 0.8f), ocr(good, "clahe", 0.8f))))
}
