package com.labelrescue.app.data

import android.content.Context
import java.io.File

/**
 * The last [KEEP] scans' logs, in every mode, User (Clerk) Mode included (owner, Dec 14): enough
 * to diagnose a wrong answer, a hang or a crash without a new scan. One file per scan
 * (crash_logs/scans/scan-<id>.txt): phone state, how the scan ended, the result and candidates,
 * the website checks, recent app events and the full scan log (names and addresses hidden).
 * The 11th scan overwrites the oldest. Exported with the bug report and the training export.
 */
object ScanHistory {
    const val KEEP = 10
    /** Biggest scan log kept per scan (start + end kept when longer). */
    private const val MAX_CHARS = 1_500_000

    /** Builds the current scan's file text; set by the scan, null between scans with nothing to add. */
    @Volatile var builder: (() -> Pair<String, String>?)? = null
    @Volatile private var dir: File? = null

    fun dir(ctx: Context): File = dir ?: File(File(ctx.filesDir, "crash_logs"), "scans").apply { mkdirs() }.also { dir = it }

    fun files(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.startsWith("scan-") }?.sortedByDescending { it.name }.orEmpty()

    /** Writes (or rewrites) the current scan's file; safe from any thread, never throws. */
    @Synchronized
    fun save(ctx: Context) {
        runCatching {
            val (id, text) = builder?.invoke() ?: return
            val d = dir(ctx)
            File(d, "scan-$id.txt").writeText(text)
            files(ctx).drop(KEEP).forEach { it.delete() }
        }
    }

    /** The log, cut to [MAX_CHARS] keeping its start and end. */
    fun clip(log: String): String =
        if (log.length <= MAX_CHARS) log
        else log.take(MAX_CHARS / 4) + "\n[... ${log.length - MAX_CHARS} characters cut ...]\n" + log.takeLast(MAX_CHARS * 3 / 4)

    /** One line per kept scan, newest first (for the bug report). */
    fun summary(ctx: Context): String = files(ctx).joinToString("\n") { f ->
        val ending = f.useLines { s -> s.firstOrNull { it.startsWith("ENDED: ") } } ?: "ENDED: (still running or app stopped)"
        "${f.name}: ${ending.removePrefix("ENDED: ")} (${f.length() / 1000} kB)"
    }

    fun clear(ctx: Context) { files(ctx).forEach { it.delete() } }
}
