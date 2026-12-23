package com.labelrescue.core.ups

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.Variants
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.CharCrop
import com.labelrescue.core.ocr.OcrPage
import com.labelrescue.core.ocr.TextRecognizer

/**
 * Reads the UPS 1Z number from a photo of the small UPS routing sticker (the one with
 * "P: … S: …", "ULD + D001" and the 1Z number printed as text). It has no barcode, so the text
 * is read in several image variants and the reads vote: the more of them agree on the same valid
 * number, the surer it is.
 */
object UpsSticker {
    data class Result(val number: UpsNumber, val agreeing: Int, val reads: Int)

    /** One image variant's read: its whole page (lines, boxes, per-character confidences) and the 1Z numbers in it. */
    class VariantRead(val name: String, val image: GrayImage, val toFrame: com.labelrescue.core.image.Affine, val page: OcrPage, val numbers: List<UpsNumber>, val ms: Long)

    /** Everything the reader saw (Sticker Collect mode keeps it): [image] is the photo the variants were made from. */
    class Detail(val result: Result?, val image: GrayImage, val variants: List<VariantRead>)

    fun read(text: TextRecognizer, photo: GrayImage): Result? = readDetailed(text, photo).result

    fun readDetailed(text: TextRecognizer, photo: GrayImage): Detail {
        val base = photo.limited(2400)
        val variants = Variants.make(base, null, Variants.Options(maxSide = 2400, rotations = listOf(-3.0, 3.0)),
            setOf("gray", "clahe", "threshold", "sharpen", "rot-3", "rot+3"))
        val votes = LinkedHashMap<String, Int>()
        val exact = HashSet<String>()
        val seen = ArrayList<VariantRead>()
        var reads = 0
        for (v in variants) {
            val t0 = System.currentTimeMillis()
            val page = text.recognize(v.image)
            val found = UpsNumber.find(page, "UPS sticker", allowCorrection = true)
            seen += VariantRead(v.name, v.image, v.toFrame, page, found, System.currentTimeMillis() - t0)
            reads++
            // One vote per variant for each number it read.
            for (u in found.distinctBy { it.tracking }) {
                votes.merge(u.tracking, 1, Int::plus)
                if (!u.corrected) exact += u.tracking
            }
        }
        val (best, n) = votes.entries.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }.thenBy { it.key in exact })?.toPair()
            ?: return Detail(checkDigitFill(seen, reads) ?: droppedCharacterFill(seen, reads) ?: rankedFallback(seen, reads), base, seen)
        val corrected = best !in exact
        val confidence = when {
            n >= 3 && !corrected -> 0.99
            n >= 2 && !corrected -> 0.97
            n >= 2 -> 0.90
            !corrected -> 0.93
            else -> 0.80
        }
        return Detail(Result(UpsNumber(best, "UPS sticker ($n of $reads reads agree)", corrected, confidence), n, reads), base, seen)
    }

    /** Every 18-character 1Z read of the sticker photo as read, plus the whole numbers its variants found (Sticker And Label Merge). */
    fun rawReads(d: Detail): List<String> = d.variants.flatMap { v -> UpsBurstFusion.rawReads(v.page.text) + v.numbers.map { it.tracking } }

    /** Check Digit Fill on (LR_NO_CHECK_FILL=1 = off). */
    val CHECK_FILL = System.getenv("LR_NO_CHECK_FILL") != "1"

    /**
     * No variant read a whole valid number: Check Digit Fill ([UpsNumber.findShort]) on every variant, one vote per variant.
     * Never sure (the 17 characters have no check of their own): at least two variants must agree, then 60%; ups.com decides.
     */
    private fun checkDigitFill(seen: List<VariantRead>, reads: Int): Result? {
        if (!CHECK_FILL) return null
        val votes = LinkedHashMap<String, Int>()
        for (v in seen) {
            val placed = v.page.lines.mapNotNull { l -> l.box?.let { UpsNumber.Companion.Placed(l.text, it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) } }
            for (t in UpsNumber.findShort(placed)) votes.merge(t, 1, Int::plus)
        }
        val (best, n) = votes.entries.maxByOrNull { it.value }?.toPair() ?: return null
        if (n < 2) return null          // one read alone is not enough: nothing else checks these 17 characters
        return Result(UpsNumber(best, "UPS sticker, last character hidden: check digit filled in ($n of $reads reads agree)", true, 0.60), n, reads)
    }

    /** Dropped Character Fill: OFF (LR_DROP_FILL=1 = on). Dec 19 sticker test, 45 photos: on = off (36 right, 3 wrong, 6 none), it never fired. */
    @JvmStatic var DROP_FILL = System.getenv("LR_DROP_FILL") != null

    /**
     * No variant read a whole valid number, but some read 17 characters ("1Z" + 15) on one line or over the sticker's two
     * groups: the reader lost one character. [UpsNumber.dropFill] puts it back when exactly one way gives a known shipper
     * number and a holding check digit. One vote per variant, two variants must agree, 55%; ups.com decides.
     */
    private fun droppedCharacterFill(seen: List<VariantRead>, reads: Int): Result? {
        if (!DROP_FILL) return null
        val shippers = UpsPatterns.KNOWN_SHIPPERS + com.labelrescue.core.usps.GroundSaver.SHIPPERS.keys
        val votes = LinkedHashMap<String, Int>()
        for (v in seen) {
            val lines = v.page.lines.map { l -> l.text.uppercase().filter { !it.isWhitespace() } }.filter { it.isNotEmpty() }
            val raws = (lines + lines.zipWithNext { a, b -> a + b }).filter { it.length == 17 && it.startsWith("1Z") }.distinct()
            val fills = raws.map { UpsNumber.dropFill(it, shippers) }.filter { it.size == 1 }.map { it[0] }.distinct()
            for (t in fills) votes.merge(t, 1, Int::plus)
        }
        val top = votes.entries.sortedByDescending { it.value }
        val best = top.firstOrNull() ?: return null
        if (best.value < 2 || (top.size > 1 && top[1].value == best.value)) return null
        return Result(UpsNumber(best.key, "UPS sticker, one character lost by the reader: filled in from the shipper list and the check digit (${best.value} of $reads reads agree)", true, 0.55), best.value, reads)
    }

    /** No variant read a valid number: UPS Ranked Reading over every variant's raw 1Z reads (never sure). */
    private fun rankedFallback(seen: List<VariantRead>, reads: Int): Result? {
        if (!UpsRanker.ON) return null
        val raw = seen.flatMap { UpsBurstFusion.rawReads(it.page.text) }
        val r = UpsRanker.rank(raw).firstOrNull() ?: return null
        return Result(UpsNumber(r.number, "UPS Ranked Reading (${raw.size} raw reads)", true, r.confidence), 0, reads)
    }

    /**
     * UPS Character Crops of the proven [truth] from what the reader saw: the 18 characters on one line, or the
     * sticker's split print (14 characters, then the bold group of 4 on its own line). Upright variants first.
     * Returns (position, crop) pairs in [Detail.image] coordinates, and how they were cut; null when no line matches.
     */
    fun characterCrops(d: Detail, truth: String): Pair<List<Pair<Int, FloatArray>>, String>? = characterCuts(d, truth)?.let { it.first to it.second }

    /** [characterCrops] plus where each was cut (position -> box in [Detail.image] pixels), for the review page and the cutter's checks. */
    fun characterCuts(d: Detail, truth: String): Triple<List<Pair<Int, FloatArray>>, String, List<Pair<Int, IntRect>>>? {
        if (!UpsNumber.isValid(truth)) return null
        val order = d.variants.sortedBy { if (it.name.startsWith("rot")) 1 else 0 }
        fun chars(v: VariantRead, l: com.labelrescue.core.ocr.OcrLine) = l.elements.flatMap { it.symbols }
            .filter { it.text.length == 1 && it.text[0].isLetterOrDigit() && it.box != null }
            .map { it.text[0].uppercaseChar() to v.toFrame.mapRect(it.box!!) }
        /** Best window of [want] in a line's characters: (boxes, misses), at most [maxMiss] read differently. */
        fun match(cs: List<Pair<Char, IntRect>>, want: String, maxMiss: Int): Pair<List<IntRect>, Int>? {
            var best: Pair<List<IntRect>, Int>? = null
            for (s in 0..cs.size - want.length) {
                val miss = want.indices.count { cs[s + it].first != want[it] }
                if (miss <= maxMiss && (best == null || miss < best.second)) best = cs.subList(s, s + want.length).map { it.second } to miss
            }
            return best
        }
        for (v in order) {
            val lines = v.page.lines.map { chars(v, it) }
            lines.mapNotNull { match(it, truth, 4) }.minByOrNull { it.second }?.let { (boxes, miss) ->
                UpsCharacterCropper.cut(d.image, boxes, truth)?.let { r ->
                    return Triple(r.crops.mapIndexed { i, c -> i to c }, "one line, ${v.name}, $miss read differently, ${r.how}", r.where.mapIndexed { i, b -> i to b })
                }
            }
            val head = lines.mapNotNull { match(it, truth.substring(0, 14), 2) }.minByOrNull { it.second } ?: continue
            val tail = lines.mapNotNull { match(it, truth.substring(14), 1) }
                // The bold group sits to the right of the 14, on about the same row.
                .filter { (b, _) -> b.first().left >= head.first.last().left && kotlin.math.abs(b.first().top - head.first.last().top) <= 2 * head.first.last().height + b.first().height }
                .minByOrNull { it.second }
            val r = UpsCharacterCropper.cut(d.image, head.first, truth.substring(0, 14)) ?: continue
            val out = r.crops.mapIndexed { i, c -> i to c }.toMutableList()
            val where = r.where.mapIndexed { i, b -> i to b }.toMutableList()
            tail?.first?.forEachIndexed { i, box -> out += (14 + i) to CharCrop.extract(d.image, box); where += (14 + i) to box }
            return Triple(out, "split, ${v.name}, 14 (${head.second} read differently, ${r.how})" + (tail?.let { " + 4 (${it.second} read differently)" } ?: ", bold 4 not found"), where)
        }
        return null
    }
}
