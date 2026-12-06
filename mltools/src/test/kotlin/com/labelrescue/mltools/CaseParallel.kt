package com.labelrescue.mltools

import com.labelrescue.core.fusion.RecoveryPipeline
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future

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

    fun <T, R> forEachOrdered(items: Sequence<T>, work: (T) -> R, consume: (T, R) -> Unit) {
        if (workers == 1) { for (t in items) consume(t, work(t)); return }
        val pool = Executors.newFixedThreadPool(workers)
        val inFlight = ArrayDeque<Pair<T, Future<R>>>()
        fun drainOne() {
            val (t, f) = inFlight.removeFirst()
            val r = try { f.get() } catch (e: ExecutionException) { throw (e.cause ?: e) }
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
