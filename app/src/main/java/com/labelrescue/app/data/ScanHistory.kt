package com.labelrescue.app.data

import android.content.Context
import java.io.File

/**
 * The last [KEEP] problem scans' logs, in every mode, User (Clerk) Mode included (owner, Dec 14):
 * enough to diagnose a wrong answer, a hang or a crash. One file per scan
 * (crash_logs/scans/scan-<id>.txt): problems, phone state, how the scan ended, the result and
 * candidates, website checks, recent app events and the full scan log (names and addresses hidden).
 * A scan's file is written while it runs (a crash or hang leaves it behind) and deleted when the scan
 * ends with no problem; a later problem (answer corrected, website disagrees) writes it again.
 * The 11th problem scan overwrites the oldest. Exported with the bug report and the training export.
 */
object ScanHistory {
    const val KEEP = 10
    /** Biggest scan log kept per scan (start + end kept when longer). */
    private const val MAX_CHARS = 1_500_000

    /** Builds the current scan's file text; set by the scan, null between scans with nothing to add. */
    @Volatile var builder: (() -> Entry?)? = null

    /** [ended] false while the scan runs (kept: a crash or hang leaves it); [problems] empty = clean. */
    class Entry(val id: String, val text: String, val ended: Boolean, val problems: List<String>)
    @Volatile private var dir: File? = null

    fun dir(ctx: Context): File = dir ?: File(File(ctx.filesDir, "crash_logs"), "scans").apply { mkdirs() }.also { dir = it }

    fun files(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.startsWith("scan-") }?.sortedByDescending { it.name }.orEmpty()

    /** Writes (or rewrites) the current scan's file; safe from any thread, never throws. */
    @Synchronized
    fun save(ctx: Context) {
        runCatching {
            val e = builder?.invoke() ?: return
            val f = File(dir(ctx), "scan-${e.id}.txt")
            if (e.ended && e.problems.isEmpty()) { f.delete(); return }
            val head = if (e.ended) "PROBLEMS: " + e.problems.joinToString(" | ") else "PROBLEMS: still running when saved (a crash or hang if it stays like this)"
            f.writeText(head + "\n" + e.text)
            files(ctx).drop(KEEP).forEach { it.delete() }
        }
    }

    /** The log, cut to [MAX_CHARS] keeping its start and end. */
    fun clip(log: String): String =
        if (log.length <= MAX_CHARS) log
        else log.take(MAX_CHARS / 4) + "\n[... ${log.length - MAX_CHARS} characters cut ...]\n" + log.takeLast(MAX_CHARS * 3 / 4)

    /** One line per kept scan, newest first (for the bug report). */
    fun summary(ctx: Context): String = files(ctx).joinToString("\n") { f ->
        val p = f.useLines { s -> s.firstOrNull { it.startsWith("PROBLEMS: ") } } ?: "PROBLEMS: ?"
        "${f.name}: ${p.removePrefix("PROBLEMS: ")} (${f.length() / 1000} kB)"
    }

    fun clear(ctx: Context) { files(ctx).forEach { it.delete() } }
}
