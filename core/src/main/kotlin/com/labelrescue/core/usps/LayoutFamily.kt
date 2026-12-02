package com.labelrescue.core.usps

/**
 * Which label design a number came from, for the "a few labels per layout" limits (learn mode's
 * digit crops, learned barcode positions). Usually the Mailer ID, but some designs are shared by
 * many Mailer IDs: UPS Ground Saver (Mail Innovations) gives nearly every UPS customer their own
 * ID (owner's exports: 21 labels, 16 IDs), and PC Postage vendors use runs of IDs for one design
 * (as the parser splits 94 numbers: EasyPost/Vinted 208000 and 208122, Endicia 899561-899563,
 * Pitney Bowes 106244-106245).
 */
object LayoutFamily {
    const val UPS_MAIL_INNOVATIONS = "upsmi"
    const val EASYPOST = "easypost"
    const val ENDICIA = "endicia"
    const val PITNEY_BOWES = "pitneybowes"
    /** Mailer ID starts shared by one vendor's design (from the owner's exports, checked by eye). */
    private val SAME_DESIGN = listOf("2080" to EASYPOST, "2081" to EASYPOST, "89956" to ENDICIA, "10624" to PITNEY_BOWES)

    /** The design key of [tracking], or null if it isn't a parseable number. */
    fun of(tracking: String): String? {
        val p = ImpbParser.parse(tracking) ?: return null
        if (p.tracking.length == 26 && p.tracking.startsWith("926129")) return UPS_MAIL_INNOVATIONS
        return p.mailerId?.let(::ofMailer)
    }

    /** The design key of a stored Mailer ID (older learned positions keep the raw ID). */
    fun ofMailer(mailerId: String): String =
        if (mailerId.length != 6) mailerId else SAME_DESIGN.firstOrNull { mailerId.startsWith(it.first) }?.second ?: mailerId
}
