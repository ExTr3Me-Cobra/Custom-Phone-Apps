package com.labelrescue.core.ups

/**
 * Sticker Collect mode (Developer Mode): the text files kept with each UPS sticker sample, so the sticker
 * reader, UPS Live Confirm and a future sticker layout can be judged and taught on real stickers.
 */
object StickerSampleReport {
    /** Every variant's whole read: lines with boxes, per-character confidences and alternatives, numbers found. */
    fun reads(d: UpsSticker.Detail, turn: Int): String = buildString {
        append("# quarter turn $turn (0 = as taken), reader image ${d.image.width}x${d.image.height}\n")
        append("# result: ${d.result?.let { "${it.number.tracking} ${it.agreeing}/${it.reads} agree, ${(it.number.confidence * 100).toInt()}%, corrected=${it.number.corrected}" } ?: "none"}\n")
        for (v in d.variants) {
            append("variant ${v.name} (${v.ms} ms): ")
            append(if (v.numbers.isEmpty()) "no 1Z" else v.numbers.joinToString(", ") { "${it.tracking}${if (it.corrected) " (corrected)" else ""}" })
            append('\n')
            for (l in v.page.lines) {
                val b = l.box?.let { v.toFrame.mapRect(it) }
                append("  line \"${l.text.replace('"', '\'')}\" conf=${"%.2f".format(l.confidence)} angle=${"%.1f".format(l.angle)}")
                if (b != null) append(" box=${b.left},${b.top},${b.right},${b.bottom}")
                append('\n')
                val syms = l.elements.flatMap { it.symbols }
                if (syms.isNotEmpty()) append("    chars ").append(syms.joinToString(" ") { s ->
                    val alt = s.alternatives?.entries?.sortedByDescending { it.value }?.take(2)?.joinToString("") { "|${it.key}${"%.2f".format(it.value)}" } ?: ""
                    val sb = s.box?.let { v.toFrame.mapRect(it) }
                    "${s.text}:${"%.2f".format(s.confidence)}$alt" + (sb?.let { "@${it.left},${it.top},${it.right},${it.bottom}" } ?: "")
                }).append('\n')
            }
        }
    }
}
