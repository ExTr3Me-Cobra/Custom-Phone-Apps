package com.labelrescue.mltools

import com.labelrescue.core.fusion.RecoveryPipeline
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Runs independent test cases (whole label scans) side by side and hands the results back in the
 * original order, so reports are identical to a one-at-a-time run. Each scan already uses up to
 * [RecoveryPipeline.MAX_WORKERS] threads, so the number of cases at once is cores / that (env
 * LR_CASE_THREADS overrides): 1 on a 4-core machine (unchanged), about 7 on the owner's 30-thread
 * PC. At most twice that many cases are made ahead of time, to keep memory bounded.
 */
object CaseParallel {
    val workers: Int = System.getenv("LR_CASE_THREADS")?.toIntOrNull()?.coerceIn(1, 64)
        ?: (Runtime.getRuntime().availableProcessors() / RecoveryPipeline.MAX_WORKERS).coerceAtLeast(1)

    /** Minutes one case may take before the watchdog writes which case and what its threads are doing. */
    val slowMinutes: Long = System.getenv("LR_SLOW_CASE_MIN")?.toLongOrNull()?.coerceAtLeast(1) ?: 10

    /**
     * [giveUp]: when set, a case still running after 3 x [slowMinutes] is abandoned and gets that result
     * (only for optional work like the learning phase; scored scans never pass it, so scores can't change).
     * Dec 6: the Learned Barcode Positions learning phase sat for 20 min at one thread; nothing said which photo.
     */
    fun <T, R> forEachOrdered(items: Sequence<T>, work: (T) -> R, giveUp: ((T) -> R)? = null, consume: (T, R) -> Unit) {
        if (workers == 1) { for (t in items) consume(t, work(t)); return }
        var made = 0
        val pool = Executors.newFixedThreadPool(workers) { r -> Thread(r, "case-${++made}").apply { isDaemon = true } }
        val inFlight = ArrayDeque<Pair<T, Future<R>>>()
        fun drainOne() {
            val (t, f) = inFlight.removeFirst()
            var waited = 0L
            val r: R = run {
                while (true) {
                    try { return@run f.get(slowMinutes, TimeUnit.MINUTES) }
                    catch (e: ExecutionException) { throw (e.cause ?: e) }
                    catch (e: TimeoutException) {
                        waited += slowMinutes
                        println("SLOW CASE: $t still running after $waited min; case threads:")
                        for ((th, st) in Thread.getAllStackTraces()) if (th.name.startsWith("case-") || th.name.startsWith("ForkJoin") || th.name.startsWith("lr-"))
                            println("  ${th.name} ${th.state}: " + st.take(12).joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" })
                        System.out.flush()
                        if (giveUp != null && waited >= 3 * slowMinutes) { f.cancel(true); println("SLOW CASE: $t skipped"); return@run giveUp(t) }
                    }
                }
                @Suppress("UNREACHABLE_CODE") error("unreachable")
            }
            consume(t, r)
        }
        try {
            for (t in items) {
                inFlight.addLast(t to pool.submit<R> { work(t) })
                if (inFlight.size >= workers * 2) drainOne()
            }
            while (inFlight.isNotEmpty()) drainOne()
        } finally { pool.shutdownNow() }
    }
}
