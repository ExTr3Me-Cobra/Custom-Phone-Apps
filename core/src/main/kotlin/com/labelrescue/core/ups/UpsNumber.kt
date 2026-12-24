package com.labelrescue.core.ups

/**
 * UPS "1Z" tracking numbers: 1Z + shipper (6) + service (2) + package (7) + check digit = 18.
 * Check digit: over the 15 characters after "1Z", letters count as (code - 3) mod 10 (A=2 ... I=0,
 * J=1 ...), every second character counts twice, and the check digit tops the sum up to a multiple of 10.
 */
data class UpsNumber(
    val tracking: String,
    val source: String,
    val corrected: Boolean = false,
    /** Set when the confidence was measured (e.g. several sticker reads agreeing). */
    val measuredConfidence: Double? = null,
) {
    val shipper: String get() = tracking.substring(2, 8)
    val serviceCode: String get() = tracking.substring(8, 10)
    /**
     * How sure the read is, 0..1. A barcode or MaxiCode decode has the symbol's own checks: 0.99.
     * Printed text that passes the check digit as read: 0.93 (the check digit catches about 9 in
     * 10 misreads). Printed text that needed a lookalike correction: 0.80.
     */
    val confidence: Double get() = measuredConfidence ?: when {
        source.contains("barcode", ignoreCase = true) || source.contains("MaxiCode") -> 0.99
        corrected -> 0.80
        else -> 0.93
    }

    /** Services UPS hands to USPS for the last mile. */
    val isUspsHandoff: Boolean get() = serviceCode in USPS_HANDOFF_SERVICES
    /** As UPS prints it: 1Z 5R8 939 03 5756 712 7. */
    val grouped: String get() = with(tracking) { "${substring(0, 2)} ${substring(2, 5)} ${substring(5, 8)} ${substring(8, 10)} ${substring(10, 14)} ${substring(14, 17)} ${substring(17)}" }

    companion object {
        /** UPS Ground Saver / SurePost, delivered by USPS: YW (26 of the owner's 33 UPS numbers), YN (6), YP (1). Other services still get looked up. */
        val USPS_HANDOFF_SERVICES = setOf("YW", "YN", "YP")

        private val PATTERN = Regex("1\\s*Z(?:\\s*[A-Z0-9]){16}")

        fun charValue(c: Char): Int = if (c in '0'..'9') c - '0' else (c.code - 3) % 10

        fun isValid(t: String): Boolean {
            if (t.length != 18 || !t.startsWith("1Z") || t.any { it !in '0'..'9' && it !in 'A'..'Z' } || t[17] !in '0'..'9') return false
            var sum = 0
            for (i in 0 until 15) sum += charValue(t[i + 2]) * (if (i % 2 == 1) 2 else 1)
            return (10 - sum % 10) % 10 == t[17] - '0'
        }

        /**
         * Valid 1Z numbers in decoded barcode text or OCR text (spaces allowed, as printed).
         *
         * Guards against inventing one from other digits, which a check digit alone can't (1 in
         * 10 random strings pass it): the "1Z" must start a token (not sit inside a longer run of
         * characters), and lines that look like a USPS number (20+ digits, hardly any letters) are
         * skipped. With [allowCorrection], one lookalike swap after the "1Z" is tried, a printed
         * "IZ"/"LZ" counts as "1Z", and so does "12" when the rest of the number has a letter.
         */
        fun find(text: String, source: String, allowCorrection: Boolean = false): List<UpsNumber> {
            val out = LinkedHashMap<String, UpsNumber>()
            for (line in text.uppercase().lines()) {
                val digits = line.count { it in '0'..'9' }
                val letters = line.count { it in 'A'..'Z' }
                if (digits >= 20 && letters <= 2) continue
                val prefix = if (allowCorrection) "[1IL]\\s*[Z2]" else "1\\s*Z"
                for (m in Regex("(?<![A-Z0-9])$prefix(?:\\s*[A-Z0-9]){16}(?![A-Z0-9])").findAll(line)) {
                    val raw = m.value.filter { !it.isWhitespace() }
                    val t = "1Z" + raw.substring(2)
                    // OCR reads the Z of "1Z" as 2 all the time. A "12" only counts when the rest has
                    // a letter (USPS numbers never do), so digits can't turn into a UPS number.
                    if (raw[1] == '2' && t.substring(2).none { it in 'A'..'Z' }) continue
                    val fixed = raw[0] != '1'
                    if (isValid(t)) {
                        // Printed text only: a blind-spot twin (B/8, S/5, Z/2, D/0, J/Y) that fits the shipper signs better.
                        val p = if (allowCorrection) UpsPatterns.prefer(t) else t
                        out.putIfAbsent(p, UpsNumber(p, source, corrected = fixed || p != t)); continue
                    }
                    if (!allowCorrection) continue
                    // Real 1Z numbers are mostly digits (package number, check digit, service code).
                    if (t.substring(2).count { it in '0'..'9' } < 9) continue
                    corrected(t)?.let { out.putIfAbsent(it, UpsNumber(it, source, corrected = true)) }
                }
            }
            return out.values.toList()
        }

        /** A text line and its box (any units, as long as all lines share them). */
        data class Placed(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

        private val HEAD = Regex("(?<![A-Z0-9])[1IL]\\s*[Z2](?:\\s*[A-Z0-9]){12}\\s*$")
        private val TAIL = Regex("^(?:\\s*[A-Z0-9]){4}\\s*$")

        /**
         * The UPS sticker prints the 1Z number as 14 characters, a wide gap, then the last 4 in larger
         * bold type, and the text reader returns them as two separate lines. This joins a line ending in
         * a 14-character "1Z…" with the nearest 4-character line just to its right on the same row, and
         * runs the join through [find] (so every guard and the check digit still apply). Only the nearest
         * such line is tried: the sticker has other 4-character groups ("D001", "0560", "2026"), and
         * trying several would let the check digit pass a wrong one 1 time in 10.
         */
        fun findSplit(lines: List<Placed>, source: String, allowCorrection: Boolean = false): List<UpsNumber> {
            val out = LinkedHashMap<String, UpsNumber>()
            for (a in lines) {
                val head = HEAD.find(a.text.uppercase()) ?: continue
                val ah = a.bottom - a.top
                if (ah <= 0f) continue
                val acy = (a.top + a.bottom) / 2
                val tail = lines.asSequence()
                    .filter { it !== a && TAIL.matches(it.text.uppercase()) }
                    .filter { b ->
                        val bh = b.bottom - b.top
                        b.left >= a.right - 0.5f * ah && b.left - a.right <= 8f * ah &&
                            kotlin.math.abs((b.top + b.bottom) / 2 - acy) <= 0.75f * maxOf(ah, bh)
                    }
                    .minByOrNull { it.left - a.right } ?: continue
                for (u in find(head.value.trim() + " " + tail.text.uppercase().trim(), source, allowCorrection)) out.putIfAbsent(u.tracking, u)
            }
            return out.values.toList()
        }

        /** The check digit that completes the 17 characters "1Z" + 15 (no check of its own: any 17 characters get one). */
        fun withCheckDigit(t17: String): String? {
            if (t17.length != 17 || !t17.startsWith("1Z") || t17.any { it !in '0'..'9' && it !in 'A'..'Z' }) return null
            var sum = 0
            for (i in 0 until 15) sum += charValue(t17[i + 2]) * (if (i % 2 == 1) 2 else 1)
            return t17 + ('0' + (10 - sum % 10) % 10)
        }

        /**
         * Dropped Character Fill: [raw17] = "1Z" + 15 characters where the reader lost ONE character somewhere in the middle.
         * Every way to put one character back that gives a known shipper number ([shippers]), 7 package digits and a holding
         * check digit. The check digit alone leaves about 4 choices per place; the shipper list is what makes it one answer.
         */
        fun dropFill(raw17: String, shippers: Set<String>): List<String> {
            val r = raw17.uppercase().filter { !it.isWhitespace() }
            if (r.length != 17 || !r.startsWith("1Z") || r.any { it !in '0'..'9' && it !in 'A'..'Z' }) return emptyList()
            val out = LinkedHashSet<String>()
            for (at in 2..16) for (c in "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ") {
                val t0 = r.substring(0, at) + c + r.substring(at)
                val t = t0.substring(0, 10) + t0.substring(10).map { TO_DIGIT[it] ?: it }.joinToString("")
                if (t.substring(2, 8) !in shippers || t.substring(10).any { it !in '0'..'9' } || !isValid(t)) continue
                out += t
            }
            return out.toList()
        }

        private val DROPPED = Regex("(?<![A-Z0-9])1[ \\t]*Z((?:[ \\t]*[A-Z0-9]){15})(?![ \\t]*[A-Z0-9])")

        /**
         * Label Dropped Character Fill (Dec 24, UPS card photo 0039: a J touching the box line after it was read as
         * nothing on every frame): a label line with "1Z" + 15 characters and nothing more = the reader lost ONE character.
         * [dropFill] puts it back when exactly one way gives a known shipper number, 7 package digits and a holding check
         * digit. Returns filled number -> how many lines gave it. The caller treats it as unsure (ups.com decides).
         */
        fun findDropped(text: String, shippers: Set<String>): Map<String, Int> {
            val votes = LinkedHashMap<String, Int>()
            for (line in text.uppercase().lineSequence()) for (m in DROPPED.findAll(line)) {
                val raw = "1Z" + m.groupValues[1].filter { !it.isWhitespace() }
                val fills = dropFill(raw, shippers)
                if (fills.size == 1) votes.merge(fills[0], 1, Int::plus)
            }
            return votes
        }

        private val SHORT_TAIL = Regex("^(?:\\s*[A-Z0-9]){3}\\s*$")
        private val TO_DIGIT = mapOf('O' to '0', 'D' to '0', 'Q' to '0', 'I' to '1', 'L' to '1', 'S' to '5', 'B' to '8', 'Z' to '2', 'G' to '6')

        /**
         * Check Digit Fill (owner, Dec 19: a sticker whose folded flap hid the last character): the sticker's 1Z print with
         * exactly its LAST character missing = the 14-character head and, as the nearest line to its right, a group of 3
         * instead of 4. (17 characters on ONE line are not taken: on two archived stickers that was a whole number with a
         * character dropped in the middle by the reader, and the filled-in number was wrong.) The missing character is the check digit, so it follows
         * from the other 17. Returns the completed 18-character numbers. Nothing checks them (a misread among the 17 gets
         * a matching check digit too): the caller must treat them as unsure and let ups.com confirm. The 7 package
         * characters must be digits (lookalike letters are turned into their digits).
         */
        fun findShort(lines: List<Placed>): List<String> {
            val out = LinkedHashSet<String>()
            fun take(raw: String) {
                val r = raw.uppercase().filter { !it.isWhitespace() }
                if (r.length != 17) return
                val body = r.substring(2, 10) + r.substring(10).map { TO_DIGIT[it] ?: it }.joinToString("")
                if (body.substring(8).any { it !in '0'..'9' }) return
                if (r[1] == '2' && body.none { it in 'A'..'Z' }) return      // digits only: not a 1Z (see find)
                withCheckDigit("1Z$body")?.let { out += it }
            }
            for (a in lines) {
                val text = a.text.uppercase()
                if (text.count { it in '0'..'9' } >= 20 && text.count { it in 'A'..'Z' } <= 2) continue
                val head = HEAD.find(text) ?: continue
                val ah = a.bottom - a.top
                if (ah <= 0f) continue
                val acy = (a.top + a.bottom) / 2
                // The nearest line to the right on the same row, whatever its length: only a group of exactly 3 counts.
                val tail = lines.asSequence()
                    .filter { it !== a && it.text.isNotBlank() }
                    .filter { b ->
                        val bh = b.bottom - b.top
                        b.left >= a.right - 0.5f * ah && b.left - a.right <= 8f * ah &&
                            kotlin.math.abs((b.top + b.bottom) / 2 - acy) <= 0.75f * maxOf(ah, bh)
                    }
                    .minByOrNull { it.left - a.right } ?: continue
                if (SHORT_TAIL.matches(tail.text.uppercase())) take(head.value + tail.text)
            }
            return out.toList()
        }

        /** [find] on the page text plus [findSplit] on its line boxes. */
        fun find(page: com.labelrescue.core.ocr.OcrPage, source: String, allowCorrection: Boolean = false): List<UpsNumber> {
            val out = LinkedHashMap<String, UpsNumber>()
            for (u in find(page.text, source, allowCorrection)) out.putIfAbsent(u.tracking, u)
            val placed = page.lines.mapNotNull { l -> l.box?.let { Placed(l.text, it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) } }
            for (u in findSplit(placed, source, allowCorrection)) out.putIfAbsent(u.tracking, u)
            return out.values.toList()
        }

        /**
         * One OCR lookalike swap (O/0, I/1, S/5, B/8, Z/2, G/6) that makes the check digit valid,
         * if exactly one such swap does, or one clearly fits [UpsPatterns] best (otherwise it would be a guess).
         */
        private fun corrected(t: String): String? {
            val toDigit = mapOf('O' to '0', 'D' to '0', 'Q' to '0', 'I' to '1', 'L' to '1', 'S' to '5', 'B' to '8', 'Z' to '2', 'G' to '6')
            val toLetter = mapOf('0' to 'O', '1' to 'I', '5' to 'S', '8' to 'B', '2' to 'Z', '6' to 'G')
            // Most likely first: a letter OCR'd where a digit belongs (package digits are numeric).
            // Then a digit OCR'd for a letter, only in the shipper and service part.
            val phases = listOf(
                (2 until 18).mapNotNull { i -> toDigit[t[i]]?.let { i to it } },
                (2 until 10).mapNotNull { i -> toLetter[t[i]]?.let { i to it } },
            )
            for (swaps in phases) {
                val hits = swaps.map { (i, c) -> t.substring(0, i) + c + t.substring(i + 1) }.filter { isValid(it) }.toSet()
                if (hits.size == 1) return UpsPatterns.prefer(hits.first())
                // Several swaps pass: only a clear winner on the shipper signs counts.
                if (hits.size > 1) return UpsPatterns.best(hits)?.let { UpsPatterns.prefer(it) }
            }
            return null
        }

        /** UPS MaxiCode payload ("[)>RS01GS96..."): the 1Z number, when the code carries it in full. */
        fun fromMaxiCode(payload: String): List<UpsNumber> = find(payload, "MaxiCode")
    }
}
