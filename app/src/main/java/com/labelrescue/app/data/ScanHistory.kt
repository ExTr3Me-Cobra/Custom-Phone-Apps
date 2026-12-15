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
    /** Developer Mode keeps far more of a long log. */
    const val DEV_MAX_CHARS = 12_000_000

    /** Builds the current scan's file text; set by the scan, null between scans with nothing to add. */
    @Volatile var builder: (() -> Entry?)? = null

    /** [ended] false while the scan runs (kept: a crash or hang leaves it); [problems] empty = clean. */
    class Entry(val id: String, val text: String, val ended: Boolean, val problems: List<String>, val dev: Boolean = false)

    /** Developer Mode (owner, Dec 14): every scan's full log (names kept), held until the export. */
    fun devDir(ctx: Context): File = File(dir(ctx), "dev").apply { mkdirs() }
    fun devFiles(ctx: Context): List<File> = devDir(ctx).listFiles { f -> f.name.startsWith("scan-") }?.sortedByDescending { it.name }.orEmpty()
    /** After a successful export: the phone keeps none of it. */
    fun clearDev(ctx: Context) { devFiles(ctx).forEach { it.delete() } }
    /** Safety cap on the phone's storage: past this the oldest Developer Mode logs go. */
    private const val DEV_MAX_BYTES = 400L * 1024 * 1024
    @Volatile private var dir: File? = null
    /** Set by a website check that gave no answer; cleared at each scan start. */
    @Volatile var websiteTrouble: String? = null
    private const val SEVERE = "still running|app stopped|ERROR|OUT OF MEMORY"

    fun dir(ctx: Context): File = dir ?: File(File(ctx.filesDir, "crash_logs"), "scans").apply { mkdirs() }.also { dir = it }

    fun files(ctx: Context): List<File> =
        dir(ctx).listFiles { f -> f.name.startsWith("scan-") }?.sortedByDescending { it.name }.orEmpty()

    /** Writes (or rewrites) the current scan's file; safe from any thread, never throws. */
    @Synchronized
    fun save(ctx: Context) { runCatching { builder?.invoke() }.getOrNull()?.let { saveEntry(ctx, it) } }

    /** Writes [e] (the current scan's, or an older scan's once its background Training Pass ends); never throws. */
    @Synchronized
    fun saveEntry(ctx: Context, e: Entry) {
        runCatching {
            if (e.dev) {
                val head = if (!e.ended) "PROBLEMS: still running when saved (a crash or hang if it stays like this)"
                    else "PROBLEMS: " + e.problems.ifEmpty { listOf("none") }.joinToString(" | ")
                File(devDir(ctx), "scan-${e.id}.txt").writeText(head + "\n" + e.text)
                var total = devFiles(ctx).sumOf { it.length() }
                for (old in devFiles(ctx).drop(1).reversed()) { if (total <= DEV_MAX_BYTES) break; total -= old.length(); old.delete() }
                // A problem scan is also kept with the User Mode problem logs (survives an export).
                if (!e.ended || e.problems.isEmpty()) return
            }
            val f = File(dir(ctx), "scan-${e.id}.txt")
            if (e.ended && e.problems.isEmpty()) { f.delete(); return }
            val head = if (e.ended) "PROBLEMS: " + e.problems.joinToString(" | ") else "PROBLEMS: still running when saved (a crash or hang if it stays like this)"
            f.writeText(head + "\n" + e.text)
            prune(ctx)
        }
    }

    /** Over [KEEP]: the oldest go first, but crashes, hangs and errors outlast milder problems. */
    private fun prune(ctx: Context) {
        val all = files(ctx)
        var extra = all.size - KEEP
        if (extra <= 0) return
        val severe = Regex(SEVERE)
        val mild = all.filter { f -> !severe.containsMatchIn(f.useLines { it.firstOrNull().orEmpty() }) }.reversed()
        for (f in mild + all.reversed()) { if (extra <= 0) break; if (f.exists() && f.delete()) extra-- }
    }

    fun drop(ctx: Context, id: String) { File(dir(ctx), "scan-$id.txt").delete() }

    /** A Training Pass resumed after the app was closed: its log goes under the scan's earlier Developer Mode log. */
    @Synchronized
    fun appendDev(ctx: Context, id: String, text: String) {
        runCatching { File(devDir(ctx), "scan-$id.txt").appendText("\n$text\n") }
    }

    /** This phone's scan times (last 20 answered scans), for a slow limit that fits the phone. */
    @Synchronized
    fun recordTime(ctx: Context, secs: Double) {
        runCatching {
            val f = File(dir(ctx), "times.txt")
            val t = (if (f.exists()) f.readLines() else emptyList()) + "%.1f".format(java.util.Locale.US, secs)
            f.writeText(t.takeLast(20).joinToString("\n"))
        }
    }

    /** Slow = over 60 s, or over twice this phone's usual time when it is always slower. */
    fun slowLimit(ctx: Context): Double {
        val t = runCatching { File(dir(ctx), "times.txt").readLines().mapNotNull { it.toDoubleOrNull() }.sorted() }.getOrNull().orEmpty()
        return if (t.size < 5) 60.0 else maxOf(60.0, 2 * t[t.size / 2])
    }

    /** At app start: a scan file left "still running" means the app died mid-scan; say how (Android's record). */
    fun markLeftovers(ctx: Context) {
        runCatching {
            val left = files(ctx).filter { f -> f.useLines { it.firstOrNull().orEmpty() }.startsWith("PROBLEMS: still running") }
            if (left.isEmpty()) return
            val exits = if (android.os.Build.VERSION.SDK_INT >= 30) runCatching {
                ctx.getSystemService(android.app.ActivityManager::class.java)?.getHistoricalProcessExitReasons(ctx.packageName, 0, 10).orEmpty()
            }.getOrNull().orEmpty() else emptyList()
            for (f in left) {
                val x = exits.filter { it.timestamp >= f.lastModified() - 5_000 }.minByOrNull { it.timestamp }
                val why = when (x?.reason) {
                    null -> "app stopped during the scan (Android gave no reason)"
                    android.app.ApplicationExitInfo.REASON_CRASH -> "app stopped during the scan: crash"
                    android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "app stopped during the scan: NATIVE CRASH"
                    android.app.ApplicationExitInfo.REASON_ANR -> "app stopped during the scan: froze (ANR)"
                    android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "app stopped during the scan: killed for low memory"
                    android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "app stopped during the scan: killed for too much CPU/memory"
                    android.app.ApplicationExitInfo.REASON_USER_REQUESTED, android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "app stopped during the scan: closed by the person"
                    else -> "app stopped during the scan: Android reason ${x.reason}"
                }
                val lines = f.readLines()
                f.writeText((listOf("PROBLEMS: $why") + lines.drop(1)).joinToString("\n"))
            }
        }
    }

    /** The log, cut to [MAX_CHARS] keeping its start and end. */
    fun clip(log: String, max: Int = MAX_CHARS): String =
        if (log.length <= max) log
        else log.take(max / 4) + "\n[... ${log.length - max} characters cut ...]\n" + log.takeLast(max * 3 / 4)

    /** One line per kept scan, newest first (for the bug report). */
    fun summary(ctx: Context): String = files(ctx).joinToString("\n") { f ->
        val p = f.useLines { s -> s.firstOrNull { it.startsWith("PROBLEMS: ") } } ?: "PROBLEMS: ?"
        "${f.name}: ${p.removePrefix("PROBLEMS: ")} (${f.length() / 1000} kB)"
    }

    fun clear(ctx: Context) { files(ctx).forEach { it.delete() } }
}
