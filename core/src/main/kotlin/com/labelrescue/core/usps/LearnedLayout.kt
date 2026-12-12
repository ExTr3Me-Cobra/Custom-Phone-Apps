package com.labelrescue.core.usps

import com.labelrescue.core.image.IntRect
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Where barcodes sat on intact labels, relative to printed text the app can still find on a
 * damaged one ("anchors"): the USPS number line, the "USPS TRACKING #" line, the UPS 1Z line.
 * Horizontal offsets are in anchor widths, vertical ones in anchor heights, so they carry over
 * to any photo size, distance and position.
 */
data class LayoutSample(
    val target: Target,
    val anchor: Anchor,
    val left: Double, val right: Double, val top: Double, val bottom: Double,
    /** Mailer ID or layout family (see [LayoutFamily]; "ups" for UPS 1Z barcodes): positions are looked up and weighted per design. */
    val shipper: String,
) {
    /** USPS / UPS barcode; MAXI = the UPS MaxiCode square; UPS_TEXT = the 1Z number line itself (found from its barcode). */
    enum class Target { USPS, UPS, MAXI, UPS_TEXT }
    enum class Anchor { NUMBER, USPS_LINE, UPS_LINE, UPS_BAR }

    /**
     * Where a barcode can be relative to its anchor: the USPS barcode sits above the number line
     * and below "USPS TRACKING #", the UPS one below its 1Z line. Anything else came from a
     * misread anchor (another line taken for it) and is not used.
     */
    val plausible: Boolean get() = when {
        // MaxiCode: a square above (and usually left of) the 1Z line.
        target == Target.MAXI && anchor == Anchor.UPS_LINE ->
            right - left in 0.1..1.5 && bottom - top in 2.0..40.0 && top in -40.0..0.0 && bottom in -20.0..2.0
        // The 1Z line: a thin line just above (or just below) its barcode, about as wide.
        target == Target.UPS_TEXT && anchor == Anchor.UPS_BAR ->
            right - left in 0.4..1.5 && bottom - top in 0.03..0.6 && bottom in -1.0..0.3 && top > -1.5
        target == Target.MAXI || target == Target.UPS_TEXT || anchor == Anchor.UPS_BAR -> false
        else -> right - left in 0.3..4.0 && bottom - top in 1.0..40.0 && when (anchor) {
            Anchor.NUMBER -> bottom in -25.0..2.0 && top < 0
            else -> top in -2.0..6.0 && bottom > 1.0
        }
    }

    fun encode(): String = listOf(target, anchor, f(left), f(right), f(top), f(bottom), shipper.filter { it.isLetterOrDigit() }).joinToString("|")

    /** Where this sample puts the barcode, for an anchor at [a]. */
    fun place(a: IntRect): IntRect = IntRect(
        (a.left + left * a.width).roundToInt(), (a.top + top * a.height).roundToInt(),
        (a.left + right * a.width).roundToInt(), (a.top + bottom * a.height).roundToInt(),
    )

    companion object {
        private fun f(d: Double) = "%.3f".format(java.util.Locale.US, d)

        fun decode(s: String): LayoutSample? = runCatching {
            val p = s.trim().split('|')
            LayoutSample(Target.valueOf(p[0]), Anchor.valueOf(p[1]), p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toDouble(), p.getOrElse(6) { "" })
        }.getOrNull()

        /** Offsets of [bar] relative to anchor [a]. */
        fun of(target: Target, anchor: Anchor, bar: IntRect, a: IntRect, shipper: String): LayoutSample? {
            if (a.width < 8 || a.height < 4) return null
            val w = a.width.toDouble(); val h = a.height.toDouble()
            val s = LayoutSample(target, anchor, (bar.left - a.left) / w, (bar.right - a.left) / w, (bar.top - a.top) / h, (bar.bottom - a.top) / h, shipper)
            // Implausible pairings (an anchor read on the wrong line) are not learned.
            return s.takeIf { it.plausible }
        }

        /** The samples one intact label teaches: each barcode found, against each anchor found. */
        fun fromLabel(anchors: LabelZones.Anchors, uspsBar: IntRect?, upsBar: IntRect?, shipper: String, maxi: IntRect? = null): List<LayoutSample> {
            val out = ArrayList<LayoutSample>()
            if (uspsBar != null) {
                anchors.number?.let { of(Target.USPS, Anchor.NUMBER, uspsBar, it, shipper)?.let(out::add) }
                anchors.uspsLine?.let { of(Target.USPS, Anchor.USPS_LINE, uspsBar, it, shipper)?.let(out::add) }
            }
            if (upsBar != null) anchors.upsLine?.let {
                of(Target.UPS, Anchor.UPS_LINE, upsBar, it, "ups")?.let(out::add)
                of(Target.UPS_TEXT, Anchor.UPS_BAR, it, upsBar, "ups")?.let(out::add)
            }
            if (maxi != null) anchors.upsLine?.let { of(Target.MAXI, Anchor.UPS_LINE, maxi, it, "ups")?.let(out::add) }
            return out
        }
    }
}

/**
 * What the app learned about barcode positions (see [LayoutSample]). Every intact label counts
 * (exact repeats, the same label scanned twice, are dropped). When the damaged label's design is
 * known (from the start of its number line), that design's own positions are used; otherwise all
 * designs, each weighted equally, so one common design can't decide the area for everyone.
 */
class LearnedLayout(samples: List<LayoutSample>) {
    /** Plausible, without exact repeats, at most [KEEP_PER_FAMILY] per design and kind (most recent last). */
    val samples: List<LayoutSample> = samples.filter { it.plausible }.distinctBy { it.encode() }
        .groupBy { Triple(it.target, it.anchor, family(it)) }.values.flatMap { it.takeLast(KEEP_PER_FAMILY) }

    val size: Int get() = samples.size

    /** How many different designs the positions come from. */
    val families: Int get() = samples.map { family(it) }.distinct().size

    /**
     * Where [target] should be, for an anchor of kind [anchor] at [box]: the span the learned
     * labels cover (10th to 90th percentile of each edge), padded. With [family] and at least
     * [MIN_FAMILY] of its labels, only that design's; else all, each design weighted equally.
     * Null below [MIN_SAMPLES].
     */
    fun area(target: LayoutSample.Target, anchor: LayoutSample.Anchor, box: IntRect, family: String? = null): IntRect? {
        val all = samples.filter { it.target == target && it.anchor == anchor }
        if (all.size < MIN_SAMPLES) return null
        val own = family?.let { f -> all.filter { family(it) == f } }?.takeIf { it.size >= MIN_FAMILY }
        val s = own ?: all
        val perFamily = s.groupingBy { family(it) }.eachCount()
        val weights = s.map { 1.0 / perFamily.getValue(family(it)) }
        fun pct(v: List<Double>, q: Double): Double {
            val o = v.indices.sortedBy { v[it] }
            val total = weights.sum(); var acc = 0.0
            for (i in o) { acc += weights[i]; if (acc >= q * total - 1e-9) return v[i] }
            return v[o.last()]
        }
        val l = pct(s.map { it.left }, 0.1); val r = pct(s.map { it.right }, 0.9)
        val t = pct(s.map { it.top }, 0.1); val b = pct(s.map { it.bottom }, 0.9)
        val w = box.width.toDouble(); val h = max(4, box.height).toDouble()
        val padX = 0.06 * w; val padY = 1.0 * h
        return IntRect(
            (box.left + l * w - padX).roundToInt(), (box.top + t * h - padY).roundToInt(),
            (box.left + r * w + padX).roundToInt(), (box.top + b * h + padY).roundToInt(),
        )
    }

    /** True if [family] has enough labels for its own area. */
    fun knows(family: String?): Boolean = family != null && samples.count { family(it) == family } >= MIN_FAMILY

    fun encode(): String = samples.joinToString("\n") { it.encode() }

    companion object {
        /** Labels kept per design and kind: plenty for its own area, and the file stays small. */
        const val KEEP_PER_FAMILY = 40
        const val MIN_SAMPLES = 2
        /** Labels of one design before its own positions are used. */
        const val MIN_FAMILY = 3
        /** Most samples kept in all (oldest dropped first). */
        const val MAX_SAMPLES = 2000

        private fun family(s: LayoutSample) = LayoutFamily.ofMailer(s.shipper)

        fun decode(text: String): LearnedLayout = LearnedLayout(text.lines().mapNotNull { if (it.isBlank()) null else LayoutSample.decode(it) })
    }
}
