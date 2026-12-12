package com.labelrescue.core.usps

import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead

/**
 * Live preview (before any photo is taken): a clean USPS barcode read on preview frames ends the
 * scan without a burst (owner, Dec 12: the readable USPS barcode first, for speed). The same
 * confirmation rule as the scan's full decode: a DataMatrix read once (Reed-Solomon checked), or
 * the same Code 128 number on two different frames within [windowMs]; check digit valid either way.
 * The frames are then handed to the normal scan, which reads them again before answering.
 */
class LiveConfirm(private val windowMs: Long = 3_000) {
    private class Seen(val atMs: Long, val frame: Int)
    private val seen = HashMap<String, Seen>()

    /** The confirmed tracking number, or null. [frame] numbers the preview frame the reads came from. */
    @Synchronized
    fun feed(reads: List<BarcodeRead>, frame: Int, nowMs: Long): String? {
        seen.entries.removeIf { nowMs - it.value.atMs > windowMs }
        for (r in reads) {
            val p = ImpbParser.extractFromPayload(r.text).firstOrNull { it.checkValid } ?: continue
            if (r.kind == BarcodeKind.DATA_MATRIX) return p.tracking
            val before = seen[p.tracking]
            if (before != null && before.frame != frame) return p.tracking
            if (before == null) seen[p.tracking] = Seen(nowMs, frame)
        }
        return null
    }

    @Synchronized fun reset() = seen.clear()
}
