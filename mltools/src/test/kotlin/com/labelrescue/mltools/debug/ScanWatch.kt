package com.labelrescue.mltools.debug

import com.labelrescue.core.fusion.CancelledException
import com.labelrescue.core.fusion.DiagnosticLog
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-scan cut-off and live status for long photo jobs (owner, Dec 15: a hung scan stalled a whole Report Card job).
 *
 * A scan still running after its limit (Report Card 180 s, UPS Report Card 300 s; LR_SCAN_LIMIT_S overrides both) is
 * cancelled through the pipeline's own cancel (the app's cancel button path) and counts as HUNG: a failure (rank 0),
 * never skipped. At the cut, the case threads' stacks and the end of that scan's log (redacted) go to
 * files/hung-<photo>-s<seed>[-b].txt so the hang can be found.
 *
 * While a job runs, live/status.txt (rewritten every 15 s) says what is running and for how long; the runner sends it
 * to Claude about once a minute (DESIGN.md v11). It doesn't count as progress for the box's stall watchdog
 * (run-job.sh skips it); .cases, touched whenever any scan ends, does.
 */
internal object ScanWatch {
    private val out: File? = System.getenv("LR_OUT")?.let { File(it) }
    private val override = System.getenv("LR_SCAN_LIMIT_S")?.toLongOrNull()?.coerceAtLeast(10)

    class Scan(val name: String, val log: DiagnosticLog, val limitS: Long) {
        private val t0 = System.nanoTime()
        @Volatile var cut = false; private set
        fun secs() = (System.nanoTime() - t0) / 1e9
        fun cancelled(): Boolean {
            if (!cut && secs() > limitS) synchronized(this) { if (!cut) { cut = true; onCut(this) } }
            return cut
        }
    }

    private val running: MutableSet<Scan> = ConcurrentHashMap.newKeySet()
    val hung: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile private var title = ""
    @Volatile var done = 0
    @Volatile private var total = 0
    private val ended = java.util.concurrent.atomic.AtomicInteger()
    private var ticker: Thread? = null

    fun limit(default: Long) = override ?: default

    /** Starts a job's status (call once per pass; a second begin keeps the HUNG list). */
    @Synchronized fun begin(title: String, total: Int, keepHung: Boolean = false) {
        this.title = title; this.total = total; done = 0; ended.set(0)
        if (!keepHung) hung.clear()
        if (out == null || ticker != null) return
        ticker = Thread {
            try { while (true) { writeStatus("running"); Thread.sleep(15_000) } } catch (_: InterruptedException) { }
        }.apply { isDaemon = true; name = "scan-watch"; start() }
    }

    @Synchronized fun end() {
        ticker?.interrupt(); ticker = null
        writeStatus("finished")
    }

    /** Runs one scan with the cut-off; null = cut off (HUNG). */
    fun <R> scan(name: String, log: DiagnosticLog, limitS: Long, body: (cancelled: () -> Boolean) -> R): R? {
        val s = Scan(name, log, limitS); running += s
        try {
            return body(s::cancelled)
        } catch (e: CancelledException) {
            if (!s.cut) throw e
            return null
        } finally {
            running -= s
            val e = ended.incrementAndGet()
            out?.let { o -> runCatching { File(o, ".cases").writeText("$e\n") } }
        }
    }

    private fun onCut(s: Scan) {
        hung += s.name
        println("HUNG: ${s.name} cut off after ${s.limitS} s")
        val o = out ?: return
        runCatching {
            val f = File(o, "files").apply { mkdirs() }
            val safe = s.name.replace(Regex("[^A-Za-z0-9_-]"), "-").take(34)
            File(f, "hung-$safe.txt").writeText(
                "${s.name}: cut off after ${s.limitS} s\n\n=== case threads at the cut\n" + com.labelrescue.mltools.CaseParallel.threads() +
                "\n=== end of its scan log (redacted; text-reader lines left out: they can hold names and addresses)\n" +
                s.log.text(redact = true).lines().filterNot { '"' in it || " chars " in it }.takeLast(80).joinToString("\n") + "\n")
        }
    }

    private fun writeStatus(state: String) {
        val o = out ?: return
        runCatching {
            val now = running.sortedByDescending { it.secs() }
            val sb = StringBuilder()
            sb.append("job: ").append(title.take(150)).append('\n')
            sb.append("state: $state, updated ${Instant.now().truncatedTo(ChronoUnit.SECONDS)}\n")
            sb.append("scans written: $done of $total; scans ended (any order): $ended\n")
            sb.append("running (${now.size}): ").append(now.take(16).joinToString(", ") { "${it.name} ${it.secs().toInt()}s${if (it.cut) " CUT" else ""}" }).append('\n')
            val h = synchronized(hung) { hung.toList() }
            sb.append("hung (cut off): ${if (h.isEmpty()) "none" else h.take(20).joinToString(", ")}\n")
            val d = File(o, "live").apply { mkdirs() }
            val tmp = File(d, ".status.txt"); tmp.writeText(sb.toString().filter { it == '\n' || it.code in 32..126 })
            Files.move(tmp.toPath(), File(d, "status.txt").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
