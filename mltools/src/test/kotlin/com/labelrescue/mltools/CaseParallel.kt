package com.labelrescue.mltools

import com.labelrescue.core.fusion.RecoveryPipeline
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * Runs independent test cases (whole label scans) side by side and hands the results back in the
 * original order, so reports are identical to a one-at-a-time run. Each scan already uses up to
 * [RecoveryPipeline.MAX_WORKERS] threads, so the number of cases at once is cores / that (env
 * LR_CASE_THREADS overrides): 1 on a 4-core machine (unchanged), about 7 on the owner's 30-thread
 * PC. At most twice that many cases are unfinished at any time (8 x handed out), to keep memory bounded.
 */
object CaseParallel {
    val workers: Int = System.getenv("LR_CASE_THREADS")?.toIntOrNull()?.coerceIn(1, 64)
        ?: minOf(Runtime.getRuntime().availableProcessors() / RecoveryPipeline.MAX_WORKERS,
            // Memory too (Dec 15): about 1 GB of heap per case plus 1 GB spare (mltools/build.gradle.kts). Cases by
            // cores alone could outgrow a heap that the machine's memory had capped: GC thrash, frozen jobs.
            ((Runtime.getRuntime().maxMemory() + (1L shl 29)) / (1L shl 30)).toInt() - 1).coerceAtLeast(1)

    /** Minutes one case may take before the watchdog writes which case and what its threads are doing. */
    val slowMinutes: Long = System.getenv("LR_SLOW_CASE_MIN")?.toLongOrNull()?.coerceAtLeast(1) ?: 10

    /**
     * [giveUp]: when set, a case still running after 3 x [slowMinutes] is abandoned and gets that result
     * (only for optional work like the learning phase; scored scans never pass it, so scores can't change).
     * Dec 6: the Learned Barcode Positions learning phase sat for 20 min at one thread; nothing said which photo.
     */
    /**
     * [giveUpSec] (with [giveUp]): a case still running that many seconds after it STARTED is abandoned with
     * [giveUp]'s result instead of 3 x [slowMinutes] (Report Cards: a scan that ignored its own cut-off, ScanWatch).
     */
    fun <T, R> forEachOrdered(items: Sequence<T>, work: (T) -> R, giveUp: ((T) -> R)? = null, giveUpSec: Long? = null, atOnce: Int = CaseParallel.workers, consume: (T, R) -> Unit) {
        val workers = atOnce   // [atOnce]: tests only
        if (workers == 1 && giveUpSec == null) { for (t in items) consume(t, work(t)); return }
        var made = 0
        val pool = Executors.newFixedThreadPool(workers) { r -> Thread(r, "case-${++made}").apply { isDaemon = true } }
        val inFlight = ArrayDeque<Triple<T, Future<R>, AtomicLong>>()
        fun drainOne() {
            val (t, f, started) = inFlight.removeFirst()
            var waited = 0L
            val r: R = run {
                while (true) {
                    val slowMs = slowMinutes * 60_000
                    var waitMs = slowMs
                    if (giveUp != null && giveUpSec != null) {
                        val s0 = started.get()
                        val left = if (s0 == 0L) giveUpSec * 1000 else giveUpSec * 1000 - (System.nanoTime() - s0) / 1_000_000
                        if (left <= 0) {
                            println("SLOW CASE: $t abandoned after $giveUpSec s; case threads:\n" + threads()); System.out.flush()
                            f.cancel(true); return@run giveUp(t)
                        }
                        waitMs = minOf(slowMs, left)
                    }
                    try { return@run f.get(waitMs, TimeUnit.MILLISECONDS) }
                    catch (e: ExecutionException) { throw (e.cause ?: e) }
                    catch (e: TimeoutException) {
                        if (waitMs < slowMs) continue
                        waited += slowMinutes
                        println("SLOW CASE: $t still running after $waited min; case threads:\n" + threads())
                        System.out.flush()
                        if (giveUp != null && giveUpSec == null && waited >= 3 * slowMinutes) { f.cancel(true); println("SLOW CASE: $t skipped"); return@run giveUp(t) }
                    }
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
            consume(t, r)
        }
        try {
            // Efficiency audit Dec 18: the next case used to wait for the OLDEST one whenever 2 x workers were out, so one
            // slow scan at the head left the other workers idle for up to its whole run. Now it waits only while 2 x
            // workers are unfinished (or 8 x workers handed out, to bound what is kept); finished ones behind a slow head
            // are kept and still consumed in the original order, so reports are unchanged.
            for (t in items) {
                while (true) {
                    while (inFlight.isNotEmpty() && inFlight.first().second.isDone) drainOne()
                    if (inFlight.size < workers * 8 && inFlight.count { !it.second.isDone } < workers * 2) break
                    val (_, hf, hs) = inFlight.first()
                    val overdue = giveUp != null && giveUpSec != null && hs.get() != 0L && (System.nanoTime() - hs.get()) / 1_000_000_000 >= giveUpSec
                    if (inFlight.size >= workers * 8 || overdue) drainOne()   // waits for the head, with the slow-case watchdog
                    else try { hf.get(50, TimeUnit.MILLISECONDS) } catch (e: TimeoutException) { } catch (e: ExecutionException) { }   // drainOne rethrows it
                }
                val st = AtomicLong(0)
                inFlight.addLast(Triple(t, pool.submit<R> { st.set(System.nanoTime()); work(t) }, st))
            }
            while (inFlight.isNotEmpty()) drainOne()
        } finally { pool.shutdownNow() }
    }

    /** Stacks of the scan threads (case-, lr-, ForkJoin), one line each. */
    fun threads(): String = Thread.getAllStackTraces().entries
        .filter { (th, _) -> th.name.startsWith("case-") || th.name.startsWith("ForkJoin") || th.name.startsWith("lr-") }
        .joinToString("\n") { (th, st) -> "  ${th.name} ${th.state}: " + st.take(12).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" } }
}
