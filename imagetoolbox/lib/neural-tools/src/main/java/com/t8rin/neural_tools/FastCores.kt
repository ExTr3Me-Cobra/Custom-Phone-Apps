package com.t8rin.neural_tools

import java.io.File

/**
 * Viper Vision: how many threads an AI model the user is waiting for should run on.
 *
 * The models used to stop at 4 threads. That suits phones with a few fast cores and several slow
 * ones (a thread that lands on a slow core holds the others up), but leaves cores idle on phones
 * where most or all are fast, like current Galaxy flagships. This counts the fast cores (each
 * core's capacity as the system reports it, or its top speed where that isn't given) and uses up
 * to [MOST] of them. Never fewer than before, so no phone gets slower.
 *
 * Background work (search indexing) keeps its own lower count so the phone stays responsive.
 */
object FastCores {

    private const val MOST = 6

    /** Threads for a model the user is waiting for. */
    val threads: Int by lazy { threadsFor(Runtime.getRuntime().availableProcessors(), fastCores()) }

    /** For the Diagnostics log. */
    val summary: String by lazy {
        "${Runtime.getRuntime().availableProcessors()} cores, ${fastCores() ?: "unknown"} fast, AI tools use $threads threads"
    }

    internal fun threadsFor(processors: Int, fast: Int?): Int {
        val before = processors.coerceIn(1, 4)
        if (fast == null) return before
        return maxOf(before, minOf(fast, MOST, processors))
    }

    /** Cores about as strong as the strongest, or null when the system doesn't say. */
    private fun fastCores(): Int? = runCatching {
        val cores = File("/sys/devices/system/cpu").listFiles { f -> f.isDirectory && CPU.matches(f.name) }
            ?.takeIf { it.isNotEmpty() } ?: return@runCatching null
        // cpu_capacity compares the cores' real strength; top clock speed is the fallback, and
        // needs a stricter bar since slow cores can clock nearly as high as fast ones.
        strongest(cores, "cpu_capacity", 0.7) ?: strongest(cores, "cpufreq/cpuinfo_max_freq", 0.85)
    }.getOrNull()

    private fun strongest(cores: Array<File>, file: String, bar: Double): Int? {
        val values = cores.map { File(it, file).takeIf(File::canRead)?.readText()?.trim()?.toLongOrNull() ?: return null }
        val top = values.max()
        if (top <= 0) return null
        return fastOf(values, bar)
    }

    internal fun fastOf(values: List<Long>, bar: Double): Int {
        val top = values.max()
        return values.count { it >= top * bar }
    }

    private val CPU = Regex("cpu\\d+")
}
