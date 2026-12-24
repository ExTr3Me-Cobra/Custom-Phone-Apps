package com.labelrescue.mltools.debug

import com.labelrescue.core.fusion.CancelledException
import com.labelrescue.core.fusion.DiagnosticLog
import com.labelrescue.core.fusion.RecoveryOutput
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.fusion.Step2View
import com.labelrescue.core.fusion.UpsLive
import com.labelrescue.core.image.GrayImage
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
 * While a job runs, live/status.txt (rewritten every 5 s; its stages: line feeds the runner window's scan stages) says what is running and for how long; the runner sends it
 * to Claude about once a minute (DESIGN.md v11). It doesn't count as progress for the box's stall watchdog
 * (run-job.sh skips it); .cases, touched whenever any scan ends, does.
 */
internal object ScanWatch {
    private val out: File? = System.getenv("LR_OUT")?.let { File(it) }
    private val override = System.getenv("LR_SCAN_LIMIT_S")?.toLongOrNull()?.coerceAtLeast(10)

    /**
     * One running scan. It is also the scan's cancel check (pass it as `cancelled`), and [progress] (pass it as
     * `progress`) keeps the pipeline's own stage and percent for the runner window (the app's live scan stages).
     */
    class Scan(val name: String, val log: DiagnosticLog, val limitS: Long,
               /** The scan's frames and true number, for the runner window's label theatre (display only). */
               val frames: List<GrayImage>? = null, val truth: String? = null) : () -> Boolean {
        private val t0 = System.nanoTime()
        @Volatile var ended = false; internal set
        private var pipe: RecoveryPipeline? = null
        private var onStep2: ((Step2View) -> Unit)? = null
        private var onUps: ((UpsLive) -> Unit)? = null
        /** Pass the scan's pipeline (`RecoveryPipeline(...).also(stop::attach)`) so the theatre can watch it if featured. */
        fun attach(p: RecoveryPipeline) = synchronized(this) { pipe = p; onStep2?.let { p.step2 = it }; onUps?.let { p.upsLive = it } }
        internal fun feature(s2: (Step2View) -> Unit, u: (UpsLive) -> Unit) = synchronized(this) {
            onStep2 = s2; onUps = u; pipe?.let { it.step2 = s2; it.upsLive = u }
        }
        internal fun unfeature() = synchronized(this) { onStep2 = null; onUps = null; pipe?.let { it.step2 = null; it.upsLive = null }; pipe = null }
        @Volatile var cut = false; private set
        @Volatile var phase = ""; private set
        @Volatile var pct = 0; private set
        val progress: (com.labelrescue.core.fusion.Progress) -> Unit = { p -> phase = p.phase; pct = p.done }
        fun secs() = (System.nanoTime() - t0) / 1e9
        fun cancelled(): Boolean {
            if (!cut && secs() > limitS) synchronized(this) { if (!cut) { cut = true; onCut(this) } }
            return cut
        }
        override fun invoke() = cancelled()
    }

    private val running: MutableSet<Scan> = ConcurrentHashMap.newKeySet()
    val hung: MutableList<String> = Collections.synchronizedList(ArrayList())
    @Volatile private var title = ""
    @Volatile var done = 0
    @Volatile private var total = 0
    private val ended = java.util.concurrent.atomic.AtomicInteger()
    private var ticker: Thread? = null

    fun limit(default: Long) = override ?: default

    // Runner window (owner, Dec 20): a pass whose test writes no live view of its own (UPS Report Card, the UPS twin a
    // Report Card filter also starts) showed the step "Building and starting" and the previous test's tiles all through.
    // Each begin() now writes a fresh view (title, scans written, progress); it keeps it current until the test writes
    // its own. Changes only when a scan is written, so the runner's stall watch still sees a stuck job.
    @Volatile private var liveMark = -1L
    @Synchronized private fun ownLive() {
        val f = com.labelrescue.mltools.LiveFeed
        if (!f.on || (liveMark >= 0 && f.updates != liveMark)) return
        val n = done.coerceAtLeast(0); val tot = total
        f.update(title, if (tot > 0) "Scanning: $n of $tot written" else "Scanning", if (tot > 0 && n > 0) n.toDouble() / tot else null,   // no 0 before the first scan: the bar keeps its time guess
            listOf(Triple("Scans written", if (tot > 0) "$n of $tot" else "$n", "#e6edf3"),
                Triple("Cut off (too slow)", "${synchronized(hung) { hung.size }}", "#f87171")), emptyList())
        liveMark = f.updates
    }

    /** Starts a job's status (call once per pass; a second begin keeps the HUNG list). */
    @Synchronized fun begin(title: String, total: Int, keepHung: Boolean = false) {
        this.title = title; this.total = total; done = 0; ended.set(0)
        if (!keepHung) hung.clear()
        liveMark = -1; ownLive()
        if (out == null || ticker != null) return
        startFreezeRecorder(out)
        Theatre.start { running.toList() }
        ticker = Thread {
            try { while (true) { writeStatus("running"); ownLive(); Thread.sleep(5_000) } } catch (_: InterruptedException) { }
        }.apply { isDaemon = true; name = "scan-watch"; start() }
    }

    /**
     * Freeze recorder (Dec 15: two Report Card jobs, 20261215-111250 and -203756, stopped all at once ~6 min into the
     * scans: even this object's 15 s status timer stopped, so the whole JVM froze and ScanWatch's cut-off could never
     * fire). An outside shell process watches live/status.txt; once it is 75 s stale it writes files/freeze-1.txt
     * (freeze-2.txt at 150 s): memory, which threads burn CPU (GC? JIT? one case thread?), thread states, jcmd heap info and
     * thread stacks, the JIT log's end. Stacks and counters only, no label text. It ends with the JVM.
     */
    private fun startFreezeRecorder(o: File) {
        if (!File("/proc/self").exists()) return
        runCatching {
            val jcmd = File(System.getProperty("java.home"), "bin/jcmd").path
            val crash = File("build/crash").absolutePath
            val script = """
                P=${'$'}1; O=${'$'}2; J=${'$'}3; C=${'$'}4; n=0
                cpu() { for t in /proc/${'$'}P/task/*; do printf '%s|%s|%s\n' "${'$'}{t##*/}" "${'$'}(cat ${'$'}t/comm 2>/dev/null)" "${'$'}(sed 's/.*) //' ${'$'}t/stat 2>/dev/null | awk '{print ${'$'}1, ${'$'}12+${'$'}13}')"; done; }
                while kill -0 "${'$'}P" 2>/dev/null; do
                  sleep 15
                  S="${'$'}O/live/status.txt"; [ -f "${'$'}S" ] || continue
                  age=${'$'}(( ${'$'}(date +%s) - ${'$'}(stat -c %Y "${'$'}S") ))
                  [ "${'$'}n" -lt 2 ] && [ "${'$'}age" -ge ${'$'}(( 75 + 75 * n )) ] || continue
                  n=${'$'}((n+1)); f="${'$'}O/files/freeze-${'$'}n.txt"; mkdir -p "${'$'}O/files"
                  {
                    echo "live/status.txt not rewritten for ${'$'}age s (the JVM's own 5 s timer): the whole JVM is stuck"; date -u
                    echo "=== memory"; grep -E 'VmRSS|VmSwap|VmHWM|Threads' /proc/${'$'}P/status; free -m
                    echo "=== CPU ticks per thread in 5 s (ticks, name, state; busy threads first)"
                    cpu > /tmp/lr-freeze-a; sleep 5; cpu > /tmp/lr-freeze-b
                    awk -F'|' 'NR==FNR {split(${'$'}3,a," "); t[${'$'}1]=a[2]; next} {split(${'$'}3,b," "); print b[2]-(${'$'}1 in t ? t[${'$'}1] : b[2]), ${'$'}2, b[1]}' /tmp/lr-freeze-a /tmp/lr-freeze-b | sort -rn | head -40
                    echo "=== thread states (name state count)"; awk -F'|' '{split(${'$'}3,a," "); print ${'$'}2, a[1]}' /tmp/lr-freeze-b | sed 's/[0-9]*${'$'}//' | sort | uniq -c | sort -rn | head -30
                    echo "=== jcmd GC.heap_info"; timeout 20 "${'$'}J" "${'$'}P" GC.heap_info 2>&1 | head -40
                    echo "=== jcmd Thread.print"; timeout 40 "${'$'}J" "${'$'}P" Thread.print 2>&1 | head -c 300000
                    echo "=== JIT log"; ls -l "${'$'}C" 2>&1; tail -n 15 "${'$'}C"/jit.log 2>&1 | cut -c1-200
                  } > "${'$'}f.tmp" 2>&1; mv "${'$'}f.tmp" "${'$'}f"
                done
            """.trimIndent()
            ProcessBuilder("bash", "-c", script, "freeze-recorder", ProcessHandle.current().pid().toString(), o.absolutePath, jcmd, crash)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        }
    }

    @Synchronized fun end() {
        ticker?.interrupt(); ticker = null
        Theatre.stop()
        writeStatus("finished")
    }

    /** Runs one scan with the cut-off; null = cut off (HUNG). */
    /**
     * Scan logs for Claude (owner, Dec 23: "a detailed scan log just like Label Rescue"): files/scan-logs.txt of the job
     * holds the whole log (label words masked) of every scan that is not right or was cut off, and for a right scan one
     * line with how it ended plus its barcode / Data Matrix lines. At most 24 MB a job.
     */
    private var logBytes = 0L
    private val KEY = Regex("decode|check digit fill|data matrix|datamatrix|barcode dispute|ups only|settled|stops? ", RegexOption.IGNORE_CASE)
    @Synchronized private fun keepLog(s: Scan, res: RecoveryOutput?, cut: Boolean) {
        val o = out ?: return; val truth = s.truth ?: return
        if (res == null && !cut) return
        val j = res?.let { PhotoKit.judge(it, truth) }
        val head = "===== ${s.name} | truth $truth | " + (if (j == null) "CUT OFF after ${"%.0f".format(s.secs())} s" else
            "${if (j.first == 1) "RIGHT" else "NOT RIGHT (true number at rank ${j.first})"} | top ${j.second} ${j.third}% | ${PhotoKit.how(res)}") + " | ${"%.1f".format(s.secs())} s\n"
        // LR_ALL_LOGS=1: the whole log of every scan (a look at a few photos; the UPS card is judged on the 1Z, the log on the USPS number).
        val body = if (j != null && j.first == 1 && System.getenv("LR_ALL_LOGS") == null) s.log.text(true).lineSequence().filter { KEY.containsMatchIn(it) }.take(30).joinToString("\n") { "  $it" }
            else s.log.text(true)
        val t = head + body + "\n"
        if (logBytes + t.length > 24L * 1024 * 1024) return
        logBytes += t.length
        File(o, "files").mkdirs(); File(o, "files/scan-logs.txt").appendText(t)
    }

    fun <R> scan(name: String, log: DiagnosticLog, limitS: Long, frames: List<GrayImage>? = null, truth: String? = null, body: (scan: Scan) -> R): R? {
        val s = Scan(name, log, limitS, frames, truth); running += s
        var res: R? = null
        try {
            res = body(s)
            return res
        } catch (e: CancelledException) {
            if (!s.cut) throw e
            return null
        } finally {
            running -= s; s.ended = true
            Theatre.ended(s, res as? RecoveryOutput)
            runCatching { keepLog(s, res as? RecoveryOutput, res == null) }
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
            sb.append("stages: ").append(now.take(8).joinToString("; ") { "${it.name.take(40)}=${it.phase.take(60).replace(';', ',').replace('=', '-')}|${it.pct}" }).append('\n')
            sb.append("hung (cut off): ${if (h.isEmpty()) "none" else h.take(20).joinToString(", ")}\n")
            val d = File(o, "live").apply { mkdirs() }
            val tmp = File(d, ".status.txt"); tmp.writeText(sb.toString().filter { it == '\n' || it.code in 32..126 })
            Files.move(tmp.toPath(), File(d, "status.txt").toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
