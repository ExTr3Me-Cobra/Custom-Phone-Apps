package com.labelrescue.core.fusion

import java.util.Locale

/**
 * The export's speed_summary.txt: how long the phone's scans took and where the time went, built
 * from the training report's entries (scan time, scan path, time per stage). Owner's request
 * (Dec 6): the phone's own stage times are the real speed measure; the PC only compares versions.
 */
object SpeedSummary {
    const val STAGES_PREFIX = "stage times (summed over workers): "

    /** Which way the scan reached its answer (speed depends mostly on this). */
    fun path(out: RecoveryOutput): String = when {
        out.fullDecode != null -> "full decode"
        out.format == null && out.ups.isNotEmpty() -> "UPS only"
        out.format == null -> "no number"
        out.partial != null -> "barcode rescue + text"
        else -> "text only"
    }

    private class Scan(val version: String, val path: String, val seconds: Double, val stages: Map<String, Double>)

    private fun parse(report: String): List<Scan> = report.split("=== Scan ").drop(1).mapNotNull { e ->
        val lines = e.lines()
        val version = lines.firstOrNull { it.startsWith("app ") }?.substringAfter("app ")?.substringBefore(" ")?.trim() ?: "?"
        val seconds = lines.firstOrNull { it.startsWith("frames ") }?.substringAfterLast("· ")?.removeSuffix("s")?.trim()?.toDoubleOrNull()
            ?: return@mapNotNull null
        val path = lines.firstOrNull { it.startsWith("scan path: ") }?.removePrefix("scan path: ")?.trim() ?: "(not recorded)"
        val stages = lines.firstOrNull { it.startsWith(STAGES_PREFIX) }?.removePrefix(STAGES_PREFIX)?.split(", ")
            ?.mapNotNull { p -> p.removeSuffix(" s").let { t -> t.substringAfterLast(' ').toDoubleOrNull()?.let { t.substringBeforeLast(' ') to it } } }
            ?.toMap().orEmpty()
        Scan(version, path, seconds, stages)
    }

    private fun median(v: List<Double>): Double = v.sorted().let { s -> if (s.isEmpty()) 0.0 else if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2 }
    private fun f(x: Double) = String.format(Locale.US, "%.1f", x)

    /** Text of speed_summary.txt, or null when the report has no timed scans. */
    fun summarize(report: String): String? {
        val scans = parse(report)
        if (scans.isEmpty()) return null
        val sb = StringBuilder("Scan speed summary (developer-mode scans in this export; user mode keeps nothing)\n")
        sb.append("Times in seconds. Stage times are summed over the frame workers, so they can add up to more than the scan time.\n")
        for ((version, vs) in scans.groupBy { it.version }) {
            sb.append("\napp $version: ${vs.size} scans, median ${f(median(vs.map { it.seconds }))} s, slowest ${f(vs.maxOf { it.seconds })} s\n")
            sb.append("  by scan path (scans, median, slowest):\n")
            for ((path, ps) in vs.groupBy { it.path }.entries.sortedByDescending { it.value.size })
                sb.append("    $path: ${ps.size}, ${f(median(ps.map { it.seconds }))}, ${f(ps.maxOf { it.seconds })}\n")
            val timed = vs.filter { it.stages.isNotEmpty() }
            if (timed.isNotEmpty()) {
                val total = timed.sumOf { it.stages.values.sum() }.coerceAtLeast(1e-9)
                sb.append("  by stage over ${timed.size} timed scans (share of all stage time, median per scan that used it, slowest):\n")
                val names = timed.flatMap { it.stages.keys }.toSet()
                for (n in names.sortedByDescending { n -> timed.sumOf { it.stages[n] ?: 0.0 } }) {
                    val v = timed.mapNotNull { it.stages[n] }
                    sb.append("    $n: ${Math.round(100 * v.sum() / total)}%, ${f(median(v))}, ${f(v.max())}\n")
                }
            }
            val slow = vs.filter { it.seconds > 60 }
            if (slow.isNotEmpty()) sb.append("  over 60 s: ${slow.size} (${slow.groupBy { it.path }.entries.joinToString { "${it.key} ${it.value.size}" }})\n")
        }
        return sb.toString()
    }
}
