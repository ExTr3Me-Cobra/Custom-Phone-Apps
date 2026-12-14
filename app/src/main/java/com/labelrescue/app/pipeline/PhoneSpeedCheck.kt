package com.labelrescue.app.pipeline

import android.content.Context
import android.os.Build
import com.labelrescue.core.ml.NetRunner
import org.tensorflow.lite.Interpreter
import java.io.File
import java.util.Date
import java.util.concurrent.Executors

/**
 * Phone Speed Check (audit A8, Developer Mode button): times the bundled models on this phone on a
 * fixed input, in each way they can run (GPU, NNAPI, CPU with 1/2/4 threads, 1-3 copies at once), so
 * speed work can be chosen from the phone's real numbers. Numbers only, kept in [FILE] and sent
 * with the next export (then removed). Never reads a photo or a scan.
 */
object PhoneSpeedCheck {
    const val FILE = "speed_check.txt"
    private val MODELS = listOf(
        "Text Finder (det)" to "models/ppocr/det.tflite",
        "Text Reader (rec)" to "models/ppocr/rec.tflite",
        "Digit Reader" to "models/digit_classifier.tflite",
    )
    private const val WARM = 2
    private const val TIMED = 5

    fun file(ctx: Context) = File(ctx.filesDir, FILE)

    fun run(ctx: Context, progress: (String) -> Unit): String {
        val sb = StringBuilder()
        sb.append("Phone Speed Check, ${Date()}\n")
        sb.append("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, ${Runtime.getRuntime().availableProcessors()} cores, app ${com.labelrescue.app.BuildConfig.VERSION_NAME}\n")
        sb.append("Scan setting now: ${ScanSpeed.level.cpuCopies} CPU copies x ${RunnerPool.CPU_THREADS} threads (+ GPU if it works)\n")
        sb.append("ms = median of $TIMED runs after $WARM warm-up runs on a fixed input; copies = runs per second with N copies at once\n")
        for ((name, asset) in MODELS) {
            if (runCatching { ctx.assets.open(asset).close() }.isFailure) { sb.append("\n$name: not bundled\n"); continue }
            sb.append("\n$name ($asset)\n")
            val shape = Interpreter(LiteRtRunner.map(ctx, asset)).use { it.getInputTensor(0).shape() }
            val h = shape[1]; val w = shape[2]
            val rnd = java.util.Random(7)
            val input = FloatArray(shape.fold(1) { a, b -> a * b }) { rnd.nextFloat() * 2 - 1 }
            sb.append("  input ${shape.joinToString("x")}\n")
            fun line(label: String, f: () -> String) {
                progress("$name: $label")
                sb.append("  $label: ").append(runCatching(f).getOrElse { "failed (${it.javaClass.simpleName}: ${it.message?.take(100)})" }).append('\n')
            }
            line("GPU") {
                LiteRtRunner(ctx, asset, tryGpu = true).use { r ->
                    if (!r.usesGpu) "not used (${r.gpuProblem ?: "no GPU"})" else "%.1f ms".format(median(r, input, h, w))
                }
            }
            for (t in listOf(1, 2, 4)) line("CPU $t thread${if (t > 1) "s" else ""}") {
                LiteRtRunner(ctx, asset, tryGpu = false, cpuThreads = t).use { "%.1f ms".format(median(it, input, h, w)) }
            }
            line("NNAPI") { nnapi(ctx, asset, input, shape) }
            for (k in listOf(1, 2, 3)) line("$k cop${if (k > 1) "ies" else "y"} x ${RunnerPool.CPU_THREADS} threads") {
                "%.1f runs/s".format(parallel(ctx, asset, k, input, h, w))
            }
        }
        val text = sb.toString()
        runCatching { file(ctx).writeText(text) }
        return text
    }

    /**
     * NNAPI row (deprecated on new Android, uneven across phones): timed only, never used by scans. A start that
     * killed the app before is not tried again (same guard as the GPU's).
     */
    private fun nnapi(ctx: Context, asset: String, input: FloatArray, shape: IntArray): String {
        val prefs = ctx.getSharedPreferences("scan_speed", Context.MODE_PRIVATE)
        if (prefs.getBoolean("nnapi_starting", false)) return "skipped (it closed the app before)"
        prefs.edit().putBoolean("nnapi_starting", true).commit()
        try {
            val buf = java.nio.ByteBuffer.allocateDirect(4 * input.size).order(java.nio.ByteOrder.nativeOrder())
            buf.asFloatBuffer().put(input)
            val outN = Interpreter(LiteRtRunner.map(ctx, asset)).use { it.getOutputTensor(0).shape().fold(1) { a, b -> a * b } }
            val out = java.nio.ByteBuffer.allocateDirect(4 * outN).order(java.nio.ByteOrder.nativeOrder())
            return Interpreter(LiteRtRunner.map(ctx, asset), Interpreter.Options().setUseNNAPI(true)).use { i ->
                val r = NetRunner { _, _, _ -> buf.rewind(); out.rewind(); i.run(buf, out); FloatArray(0) }
                "%.1f ms".format(median(r, input, shape[1], shape[2]))
            }
        } finally {
            prefs.edit().putBoolean("nnapi_starting", false).commit()
        }
    }

    private fun median(r: NetRunner, input: FloatArray, h: Int, w: Int): Double {
        repeat(WARM) { r.run(input, h, w) }
        val t = DoubleArray(TIMED) { val s = System.nanoTime(); r.run(input, h, w); (System.nanoTime() - s) / 1e6 }
        t.sort()
        return t[TIMED / 2]
    }

    private fun parallel(ctx: Context, asset: String, k: Int, input: FloatArray, h: Int, w: Int): Double {
        val runners = ArrayList<LiteRtRunner>()
        val pool = Executors.newFixedThreadPool(k)
        try {
            repeat(k) { runners += LiteRtRunner(ctx, asset, tryGpu = false, cpuThreads = RunnerPool.CPU_THREADS) }
            runners.forEach { r -> repeat(WARM) { r.run(input, h, w) } }
            val s = System.nanoTime()
            runners.map { r -> pool.submit { repeat(TIMED) { r.run(input, h, w) } } }.forEach { it.get() }
            return k * TIMED / ((System.nanoTime() - s) / 1e9)
        } finally {
            pool.shutdown()
            runners.forEach { runCatching { it.close() } }
        }
    }
}
