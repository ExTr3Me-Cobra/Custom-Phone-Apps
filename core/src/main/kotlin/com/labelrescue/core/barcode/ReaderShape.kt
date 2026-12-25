package com.labelrescue.core.barcode

import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Reader Shape Guard (Dec 25; the owner's crashes and freezes of Dec 18-24). ML Kit's barcode library ended its process
 * (abort inside libbarhopper) on every very long, very thin image it was given: the Bar Straightener's clean copy of a
 * damaged barcode, 60 px high and 3,750 / 3,970 / 4,786 / 4,954 px wide (8 reads on record, 8 deaths; one more inside the
 * app = the freeze of Dec 24). The same copies up to 2,436 px wide (dozens of reads) never did, and no other image given
 * to that reader was ever longer than 3,060 px or thinner than about 40 to 1. Whether length or thinness is the cause
 * cannot be told from the phone's records, so both are taken away before an image goes to that reader:
 * a strip more than [THIN] times longer than high is squeezed along its length to at most [LONG] px (its bars stay several
 * px wide) and given clear paper above and below until it is no more than [ROOMY] times longer than high; any other image
 * longer than [LONGEST] px is made smaller as a whole. Images inside those limits (every shape that has always read
 * without trouble) go through untouched. Boxes of what the reader finds are put back into the given image's own pixels.
 */
object ReaderShape {
    const val THIN = 24
    const val LONG = 2400
    const val ROOMY = 8
    const val LONGEST = 3072

    class Fitted(val image: GrayImage, private val fx: Double, private val fy: Double, private val dx: Int, private val dy: Int, private val w: Int, private val h: Int) {
        /** A box found in [image], in the pixels of the image that was fitted. */
        fun back(b: IntRect): IntRect {
            val l = ((b.left - dx) / fx).roundToInt().coerceIn(0, w); val r = ((b.right - dx) / fx).roundToInt().coerceIn(0, w)
            val t = ((b.top - dy) / fy).roundToInt().coerceIn(0, h); val bt = ((b.bottom - dy) / fy).roundToInt().coerceIn(0, h)
            return IntRect(l, t, r, bt)
        }
    }

    fun thin(w: Int, h: Int): Boolean = max(w, h) > THIN.toLong() * min(w, h)
    private fun even(n: Int) = n + (n and 1)

    /** Null = the image is fine as it is. */
    fun fit(img: GrayImage): Fitted? {
        val w = img.width; val h = img.height
        if (w < 1 || h < 1) return null
        if (!thin(w, h)) {
            if (max(w, h) <= LONGEST) return null
            val f = LONGEST.toDouble() / max(w, h)
            val nw = max(2, even((w * f).toInt())); val nh = max(2, even((h * f).toInt()))
            return Fitted(img.scaled(nw, nh), nw.toDouble() / w, nh.toDouble() / h, 0, 0, w, h)
        }
        val wide = w >= h
        val long = max(w, h); val short = min(w, h)
        val nl = min(even(long), LONG)
        val sq = if (nl == long) img else if (wide) img.scaled(nl, h) else img.scaled(w, nl)
        val ns = even(max(short, ceil(nl / ROOMY.toDouble()).toInt()))
        // Paper: the image's own light level, so the added rows read as more of the same paper.
        val hist = IntArray(256)
        for (v in sq.data) hist[v.toInt() and 0xFF]++
        var acc = 0L; var paper = 255
        val need = sq.data.size * 0.95
        for (i in 0..255) { acc += hist[i]; if (acc >= need) { paper = i; break } }
        val pad = (ns - short) / 2
        val out = if (wide) GrayImage.filled(nl, ns, paper) else GrayImage.filled(ns, nl, paper)
        if (wide) for (y in 0 until h) System.arraycopy(sq.data, y * nl, out.data, (y + pad) * nl, nl)
        else for (y in 0 until nl) System.arraycopy(sq.data, y * w, out.data, y * ns + pad, w)
        val f = nl.toDouble() / long
        return if (wide) Fitted(out, f, 1.0, 0, pad, w, h) else Fitted(out, 1.0, f, pad, 0, w, h)
    }
}
