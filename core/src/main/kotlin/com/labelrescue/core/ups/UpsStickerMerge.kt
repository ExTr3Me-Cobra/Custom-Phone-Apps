package com.labelrescue.core.ups

/**
 * Sticker And Label Merge (owner, Dec 22): the app asked for the UPS sticker and the sticker photo did not read surely.
 * What the label scan read of the printed 1Z is then put together with what the sticker photo read, character by
 * character, as long as both clearly show the same package: the characters each side read clearly differ in at most
 * [MAX_APART] places. The merged number always passes the UPS check digit. A number the label scan read whole and
 * valid, that the sticker's clear characters agree with, is taken as it stands; otherwise every raw read of both votes
 * (UPS Ranked Reading), which never counts as sure: ups.com decides.
 * ON (LR_NO_STICKER_MERGE=1 off). Own check: mltools StickerMergeTest (Dec 23: 0 false merges on 132 other-package pairs;
 * 4 own-package pairs right; no unsure sticker sample exists yet, so its gain is not measured).
 */
object UpsStickerMerge {
    @JvmStatic var ON = System.getenv("LR_NO_STICKER_MERGE") == null
    /** A sticker read at least this sure is used as it is. */
    const val SURE = 0.9
    const val MAX_APART = 2
    /** Positions both sides must have read clearly before they count as the same package. */
    const val MIN_SHARED = 8

    data class Merged(val number: UpsNumber, val apart: Int, val shared: Int, val stickerReads: Int, val labelReads: Int)

    /** Per position the character a side read clearly: on at least two of its reads and 60% of them; else null. */
    fun clear(reads: List<String>): List<Char?> {
        val rs = reads.filter { it.length == 18 }
        return (0 until 18).map { i ->
            val top = rs.groupingBy { it[i] }.eachCount().maxByOrNull { it.value } ?: return@map null
            if (top.value >= 2 && top.value >= 0.6 * rs.size) top.key else null
        }
    }

    /**
     * [sticker] / [label]: each side's 18-character 1Z reads as read (UpsBurstFusion.rawReads, and whole numbers a reader
     * found); [labelValid]: numbers the label scan read whole, valid and uncorrected. Null = no merge (not clearly the
     * same package, or nothing to add).
     */
    fun merge(sticker: List<String>, label: List<String>, labelValid: List<String> = emptyList()): Merged? {
        if (!ON) return null
        val s = sticker.filter { it.length == 18 }; val l = label.filter { it.length == 18 }
        if (s.isEmpty() || l.isEmpty()) return null
        val a = clear(s); val b = clear(l)
        val both = (2 until 18).filter { a[it] != null && b[it] != null }
        val apart = both.count { a[it] != b[it] }
        if (both.size < MIN_SHARED || apart > MAX_APART) return null
        // A whole valid read from the label that the sticker's clear characters agree with.
        labelValid.filter { v -> v.length == 18 && UpsNumber.isValid(v) && (2 until 18).count { a[it] != null && a[it] != v[it] } <= MAX_APART }
            .maxByOrNull { v -> (2 until 18).count { a[it] == v[it] } }?.let { v ->
                val agree = (2 until 18).count { a[it] == v[it] }; val seen = (2 until 18).count { a[it] != null }
                return Merged(UpsNumber(v, "label scan's printed 1Z; the UPS sticker agrees on $agree of its $seen clear characters", corrected = false, measuredConfidence = 0.93), apart, both.size, s.size, l.size)
            }
        val r = UpsRanker.rank(s + l).firstOrNull() ?: return null
        return Merged(UpsNumber(r.number, "UPS sticker and label scan together (${s.size} + ${l.size} reads; ups.com confirms)", corrected = true, measuredConfidence = r.confidence), apart, both.size, s.size, l.size)
    }
}
