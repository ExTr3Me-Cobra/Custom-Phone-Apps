package com.labelrescue.core.ups

/**
 * UPS Live Confirm: the sticker camera reads text on the live preview a few times a second. When
 * two of those frames read the same valid 1Z number exactly (no lookalike fix needed), that number
 * is the answer and no photo is needed. Failing that, three or more frames' raw 1Z reads are fused
 * position by position ([UpsBurstFusion]), which gets past a character each frame misreads.
 *
 * Only the last [WINDOW] frames count, so a number read on another sticker a while ago can't
 * agree with this one.
 */
class UpsLiveConfirm {
    data class Confirmed(val tracking: String, val frames: Int, val fused: Boolean) {
        /** Two exact reads 0.97 (same as two agreeing photo variants); a fused vote less. */
        val confidence: Double get() = if (fused) 0.90 else 0.97
    }

    private val exact = ArrayDeque<Set<String>>()
    private val raw = ArrayDeque<List<String>>()

    /** The best valid number seen so far in the window (for the screen), or null. */
    var leader: String? = null
        private set

    /**
     * One live frame: [valid] = 1Z numbers read exactly with a valid check digit, [rawReads] = the
     * frame's 18-character 1Z candidates as read (check digit not required).
     */
    fun feed(valid: Collection<String>, rawReads: Collection<String>): Confirmed? {
        exact.addLast(valid.toSet()); raw.addLast(rawReads.distinct())
        while (exact.size > WINDOW) exact.removeFirst()
        while (raw.size > WINDOW) raw.removeFirst()
        val counts = exact.flatten().groupingBy { it }.eachCount()
        leader = counts.maxByOrNull { it.value }?.key
        // Two different valid numbers in the window (two stickers or a misread): the winner needs more than twice the other's frames.
        val top = counts.entries.sortedByDescending { it.value }
        if (top.isNotEmpty() && top[0].value >= 2 && (top.size == 1 || top[1].value * 2 < top[0].value)) {
            return Confirmed(top[0].key, top[0].value, false)
        }
        // One raw read per frame (the frame's most common), so a frame can't vote twice.
        val perFrame = raw.mapNotNull { r -> r.firstOrNull() }
        if (counts.size <= 1) {
            val f = UpsBurstFusion.fuse(perFrame) ?: return null
            if (f.swapped) return null
            if (counts.isNotEmpty() && counts.keys.first() != f.number) return null
            return Confirmed(f.number, f.reads, true)
        }
        return null
    }

    fun reset() { exact.clear(); raw.clear(); leader = null }

    companion object { const val WINDOW = 8 }
}
