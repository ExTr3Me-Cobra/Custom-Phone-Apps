package com.labelrescue.core.usps

import kotlin.math.ln

/**
 * Signs on the printed label of how postage was paid, with how often each went with each first two
 * digits. The counts come from looking at every one of the user's label photos by eye (217 packages,
 * Dec 2026: 75 starting 92, 41 starting 93, 35 starting 94, 6 starting 95); one count per package. The app's text
 * reader only finds the signs; whether a sign means anything is decided by these counts.
 *
 * The weight follows the counts: a sign seen many times with one start and never another is close to
 * a rule; a sign seen with two starts only rules out the others; a sign never seen on a photo yet
 * (ePostage, PayPal, eBay, Pirate Ship) has no effect.
 */
object PostageCues {
    /** First 2-Digit Finder (the signs' lean to a channel; a switch for Report Card on/off runs). */
    @JvmStatic var CUES_ON = System.getenv("LR_NO_CUES") == null
    /** Shipper Digit Patterns (number starts per shipper; a switch for Report Card on/off runs). */
    @JvmStatic var PREFIXES_ON = System.getenv("LR_NO_PREFIXES") == null
    data class Cue(val name: String, val counts: Map<String, Int>, val pattern: Regex)

    private fun cue(name: String, counts: Map<String, Int>, re: String) =
        Cue(name, counts, Regex(re, setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)))

    val BASE = mapOf("92" to 128, "93" to 56, "94" to 40, "95" to 6)

    private const val EVS_RE = "(?<![a-z])e\\s?[-–]?\\s?vs(?![a-z])|tracking\\s*(?:#|number)?\\s*[-–]?\\s*v\\s*s(?![a-z])"
    private const val SHIP_RE = "usps\\s*ship"
    private const val EP_RE = "tracking\\s*(?:#|number)?\\s*ep(?![a-z])|(?<![a-z])e\\s?[-–]?\\s?p[o0]stage(?![a-z])"

    /**
     * Amazon: "Amazon", "AFS" (Amazon Fulfillment Services) in the postage box, its "B OS5" sort box
     * (read as "BIOS5" on a damaged one). 15 of 16 started 93; the other was a UPS SurePost label
     * shipped by "AMAZON.COM.DEDC LLC" (92, with the UPS sign). (The row of four square codes at the
     * bottom is not Amazon-only: a UPS SurePost label had it too, with a "T CRB" sort box, and 92.)
     */
    val AMAZON = cue("Amazon", mapOf("93" to 37, "92" to 28), "amaz[o0]n|(?<![a-z])afs(?![a-z])|(?<![a-z0-9])[b8]\\W?[il1|]?\\s?[o0]s5(?![0-9])")

    /** "eVS" (banner or postage box) on a label with no Amazon sign: 29 of 29 started 92 (UPS, FedEx, permit mailers). */
    val EVS_NOT_AMAZON = cue("eVS, not Amazon", mapOf("92" to 58), EVS_RE)

    /** "USPS TRACKING #" with nothing after it: 27 of 27 PC Postage labels (94), one Priority Mail label starting 92. */
    val PLAIN_BANNER = cue("plain USPS TRACKING #", mapOf("94" to 40, "92" to 2), "^\\s*usps\\s*tracking\\s*(?:#|number|n[o0]\\.?)?\\s*[:.]?\\s*$")

    /** Retail counter labels: "Retail" top right of the USPS header (2 of 2 started 95). */
    val RETAIL = cue("Retail", mapOf("95" to 6), "(?<![a-z])retail(?![a-z])")

    val CUES = listOf(
        AMAZON,
        RETAIL,
        cue("ePostage", mapOf("93" to 1, "92" to 1), EP_RE),
        // Banner "USPS TRACKING # USPS Ship" or "USPS Ship" in the postage box: never on a 94 label.
        cue("USPS Ship", mapOf("92" to 49, "93" to 17), SHIP_RE),
        cue("Shippo", mapOf("93" to 6), "shippo"),
        cue("UPS", mapOf("92" to 92), "gr[o0]und\\s*saver|sure\\s*p[o0]st|mail\\s*innovations|(?<![a-z])ups(?:m[i1l])?(?![a-z])"),
        cue("FedEx", mapOf("92" to 2), "fed\\s*ex"),
        cue("DHL eCommerce", mapOf("92" to 2), "(?<![a-z])dhl(?![a-z])"),
        cue("OSM", mapOf("92" to 1), "(?<![a-z])osm(?![a-z])"),
        cue("USPS APIs", mapOf("92" to 19, "93" to 7), "usps\\s*apis"),
        cue("IMI", mapOf("94" to 26), "(?<![a-z])imi(?![a-z])"),
        cue("Commercial", mapOf("94" to 26), "commercial"),
        cue("Zone", mapOf("94" to 29), "(?<![a-z])zone\\s*\\d(?![0-9])"),
        cue("EasyPost", mapOf("94" to 16), "easy\\s*p[o0]st"),
        cue("Pitney Bowes", mapOf("94" to 5), "pitney\\s*b[o0]wes"),
        cue("Endicia", mapOf("94" to 6), "endicia"),
        cue("Stamps.com", mapOf("94" to 1), "stamps\\s*[.,]\\s*c[o0]m"),
        cue("Click-N-Ship", mapOf("94" to 2), "click\\s*[-–]?\\s*n\\s*[-–]?\\s*ship"),
        cue("Vinted", mapOf("94" to 17), "vinted"),
        cue("Poshmark", mapOf("94" to 1), "p[o0]shmark"),
        cue("PayPal", emptyMap(), "pay\\s*pal"),
        cue("eBay", emptyMap(), "(?<![a-z])ebay(?![a-z])"),
        cue("Pirate Ship", emptyMap(), "pirate\\s*ship"),
    )

    /**
     * Number starts the big shippers reuse (their postage account sits right after the first two
     * digits), counted on the owner's confirmed numbers, by the sign that identifies the shipper.
     */
    val PREFIXES: Map<String, Map<String, Int>> = mapOf(
        // Counted on TRAINING packages only (test audit, Dec 19: before, on every package, held-out test packages included;
        // recount: the block in docs/training-and-tests.md). A start seen only on test packages is not listed.
        "Amazon" to mapOf("936128968407" to 18, "933958968407" to 3, "936128976877" to 2, "933628967400" to 1, "933468969600" to 1, "934198968400" to 1),
        "EasyPost" to mapOf("940013620812" to 3, "940013620800" to 4, "943463620812" to 2, "943463620819" to 2, "943463620800" to 4, "943463620830" to 1),
        "Vinted" to mapOf("940013620812" to 3, "940013620800" to 4, "943463620812" to 2, "943463620819" to 2, "943463620800" to 4, "943463620830" to 1),
        "Pitney Bowes" to mapOf("940010810624" to 3, "943460810624" to 2, "944900810624" to 2),
        "Endicia" to mapOf("943465089956" to 3, "943465190371" to 1, "940015020621" to 1),
        "UPS" to mapOf("926129" to 63, "923959" to 1, "92419902" to 3),
        "DHL eCommerce" to mapOf("926129" to 1),
        "Shippo" to mapOf("930012084550" to 6, "933462076260" to 2),
    )

    /** Bonus for a number starting like the shippers the signs name: up to ln 20 for a start seen on most of them. */
    fun prefixBonus(number: String, cues: List<Cue>): Double {
        if (!PREFIXES_ON) return 0.0
        var best = 0.0
        for (c in cues) {
            val p = PREFIXES[c.name] ?: continue
            val total = p.values.sum().toDouble()
            for ((pre, n) in p) if (number.startsWith(pre)) best = maxOf(best, ln(1.0 + 19.0 * n / total))
        }
        return best
    }

    fun prefixSuggestions(cues: List<Cue>): List<String> = if (!PREFIXES_ON) emptyList() else cues.flatMap { PREFIXES[it.name]?.keys.orEmpty() }.distinct()

    /** Every 26-digit number on the photos (37 of 37) started 92. */
    val LONG_26 = Cue("26 digits", mapOf("92" to 73), Regex("$^"))

    private val CHANNELS = listOf("91", "92", "93", "94", "95")
    private const val SMOOTH = 0.1
    private val evs = Regex(EVS_RE, RegexOption.IGNORE_CASE)
    private val suffix = Regex("$SHIP_RE|$EVS_RE|$EP_RE", RegexOption.IGNORE_CASE)

    fun found(labelText: String): List<Cue> {
        val out = CUES.filter { it.counts.isNotEmpty() && it.pattern.containsMatchIn(labelText) }.toMutableList()
        // eVS is printed by both eVS channels: 92, and Amazon's 93 labels. Without an Amazon sign it was always 92.
        if (AMAZON !in out && evs.containsMatchIn(labelText)) out += EVS_NOT_AMAZON
        // A banner with nothing after "#" counts only if no banner word (USPS Ship, eVS, EP) was read
        // anywhere, and not on a retail label: its "USPS TRACKING® #" reads as plain once the ® is lost.
        if (RETAIL !in out && !suffix.containsMatchIn(labelText) && PLAIN_BANNER.pattern.containsMatchIn(labelText)) out += PLAIN_BANNER
        return out
    }

    private fun p(counts: Map<String, Int>, ch: String) =
        ((counts[ch] ?: 0) + SMOOTH) / (counts.values.sum() + SMOOTH * CHANNELS.size)

    /**
     * How much more (or less) likely [channel] is given the signs than without them: the sum of each
     * sign's log likelihood ratio, held to [ln 0.01, ln 50] since signs on one label go together
     * (EasyPost labels also say Commercial, IMI and Zone) and aren't independent evidence.
     */
    fun logRatio(channel: String, cues: List<Cue>): Double {
        if (cues.isEmpty() || !CUES_ON) return 0.0
        // A channel never seen on the photos (91 so far) has no base rate to compare with: signs only lower it.
        val lr = cues.sumOf { val r = ln(p(it.counts, channel) / p(BASE, channel)); if (channel in BASE) r else minOf(0.0, r) }
        return lr.coerceIn(ln(0.01), ln(50.0))
    }

    /** The channel the signs point to, if one has at least 90% of the evidence. */
    fun likelyChannel(cues: List<Cue>): String? {
        if (cues.isEmpty() || !CUES_ON) return null
        val s = CHANNELS.associateWith { logRatio(it, cues) + ln(p(BASE, it)) }
        val z = s.values.sumOf { kotlin.math.exp(it) }
        return s.entries.firstOrNull { kotlin.math.exp(it.value) / z >= 0.9 }?.key
    }

    /**
     * A sign no UPS label has ever carried (owner, Dec 17: "rule out the UPS possibility based off of features no UPS label
     * has ever had"): every UPS SurePost / Ground Saver label in the owner's photos starts 92, so a cue seen on at least
     * [NOT_UPS_MIN] labels and never on a 92 one (Vinted, EasyPost, IMI, Commercial, Zone, Pitney Bowes, Endicia, Retail,
     * Shippo as of 161 packages) says "not a UPS label". Follows the counts: a cue that ever shows up on a 92 label drops out.
     */
    fun notUps(labelText: String): Cue? = found(labelText).firstOrNull { "92" !in it.counts && it.counts.values.sum() >= NOT_UPS_MIN }
    const val NOT_UPS_MIN = 5

    fun explain(labelText: String): String = found(labelText).joinToString { c -> "${c.name} (${c.counts.entries.joinToString(", ") { "${it.key}: ${it.value}" }})" }.ifEmpty { "none" }
}
