package com.labelrescue.core.usps

import kotlin.math.ln

/**
 * What the printed label says about how postage was paid, and how often each sign went with each
 * first two digits on the user's own label photos (one count per package; training/postage_cues.py
 * recounts them, and its regexes must match these).
 *
 * The weight comes from the counts alone: a sign seen many times with one channel and never another
 * becomes close to a rule; a sign seen with two channels only favours those two; a sign never seen
 * on a photo (ePostage, Stamps.com, PayPal, eBay, Pirate Ship so far) has no effect yet.
 */
object PostageCues {
    data class Cue(val name: String, val counts: Map<String, Int>, val pattern: Regex)

    private fun cue(name: String, counts: Map<String, Int>, re: String) = Cue(name, counts, Regex(re, RegexOption.IGNORE_CASE))

    /** Counted on 74 packages (25 starting 92, 26 starting 93, 23 starting 94), Dec 2026. */
    val BASE = mapOf("92" to 25, "93" to 26, "94" to 23)

    val CUES = listOf(
        // Both eVS channels print it: 92, and 93 (ePostage is a kind of eVS; Amazon's 9361… labels say "eVS").
        cue("eVS", mapOf("92" to 10, "93" to 10), "(?<![a-z])e\\s?[-–]?\\s?vs(?![a-z])|tracking\\s*(?:#|number)?\\s*[-–]?\\s*v\\s*s(?![a-z])"),
        cue("ePostage", emptyMap(), "(?<![a-z])e\\s?[-–]?\\s?p[o0]stage(?![a-z])"),
        cue("Click-N-Ship", mapOf("94" to 2), "click\\s*[-–]?\\s*n\\s*[-–]?\\s*ship"),
        cue("Stamps.com", emptyMap(), "stamps\\s*[.,]\\s*c[o0]m"),
        cue("EasyPost", mapOf("94" to 6), "easy\\s*p[o0]st"),
        cue("Pitney Bowes", mapOf("94" to 4), "pitney\\s*b[o0]wes"),
        cue("Endicia", mapOf("94" to 2), "endicia"),
        cue("PayPal", emptyMap(), "pay\\s*pal"),
        cue("eBay", emptyMap(), "(?<![a-z])ebay(?![a-z])"),
        cue("Pirate Ship", emptyMap(), "pirate\\s*ship"),
        cue("Shippo", mapOf("93" to 4), "shippo"),
        cue("Amazon", mapOf("93" to 7), "amaz[o0]n"),
        cue("Ground Saver", mapOf("92" to 9), "gr[o0]und\\s*saver"),
        cue("IMI", mapOf("93" to 2, "94" to 9), "(?<![a-z])imi(?![a-z])"),
        cue("Commercial", mapOf("94" to 12), "commercial"),
        cue("Vinted", mapOf("94" to 5), "vinted"),
    )

    /** Every 26-digit number on the photos (11 of 11) started 92. */
    val LONG_26 = Cue("26 digits", mapOf("92" to 11), Regex("$^"))

    private val CHANNELS = listOf("91", "92", "93", "94", "95")
    private const val SMOOTH = 0.1

    fun found(labelText: String): List<Cue> = CUES.filter { it.counts.isNotEmpty() && it.pattern.containsMatchIn(labelText) }

    private fun p(counts: Map<String, Int>, ch: String) =
        ((counts[ch] ?: 0) + SMOOTH) / (counts.values.sum() + SMOOTH * CHANNELS.size)

    /**
     * How much more (or less) likely [channel] is given the signs on the label than without them:
     * the sum of each sign's log likelihood ratio, held to [ln 0.01, ln 5] since signs on one label
     * go together (EasyPost labels also say Commercial and IMI) and aren't independent evidence.
     */
    fun logRatio(channel: String, cues: List<Cue>): Double {
        if (cues.isEmpty()) return 0.0
        // A channel never seen on the photos (91, 95 so far) has no base rate to compare with: signs only lower it.
        val lr = cues.sumOf { val r = ln(p(it.counts, channel) / p(BASE, channel)); if (channel in BASE) r else minOf(0.0, r) }
        return lr.coerceIn(ln(0.01), ln(5.0))
    }

    /** The channel the signs point to, if one has at least 90% of the evidence. */
    fun likelyChannel(cues: List<Cue>): String? {
        if (cues.isEmpty()) return null
        val s = CHANNELS.associateWith { logRatio(it, cues) + ln(p(BASE, it)) }
        val z = s.values.sumOf { kotlin.math.exp(it) }
        return s.entries.firstOrNull { kotlin.math.exp(it.value) / z >= 0.9 }?.key
    }

    fun explain(labelText: String): String = found(labelText).joinToString { c -> "${c.name} (${c.counts.entries.joinToString(", ") { "${it.key}: ${it.value}" }})" }.ifEmpty { "none" }
}
