package com.labelrescue.app.pipeline

import android.content.Context
import android.util.Log
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.NetRunner
import com.labelrescue.core.ml.RegionModel
import com.labelrescue.core.ml.RestoreModel
import com.labelrescue.core.ocr.PaddleLineRecognizer
import com.labelrescue.core.util.Json
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * One bundled .tflite model run with the LiteRT interpreter: GPU delegate when this device
 * supports it, otherwise (or if the delegate fails) the CPU with several threads.
 */
class LiteRtRunner(ctx: Context, asset: String, tryGpu: Boolean = true, cpuThreads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) : NetRunner, AutoCloseable {
    /**
     * Everything LiteRT does happens on this one thread. A GPU delegate is bound to the thread
     * that created it: the scan's frame workers used to call the model from up to four threads in
     * turn, which can corrupt memory and crashed the app (native SIGSEGV during the full reading).
     */
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "litert-${asset.substringAfterLast('/')}").apply { isDaemon = true } }
    private var gpuDelegate: GpuDelegate? = null
    private lateinit var interpreter: Interpreter
    var usesGpu: Boolean = false; private set
    /** Why the GPU isn't used (null when it is, or wasn't asked for). */
    var gpuProblem: String? = null; private set
    private lateinit var inShape: IntArray
    private var outCount = 0
    private lateinit var inBuf: ByteBuffer
    private lateinit var outBuf: ByteBuffer

    init {
        onWorker {
            val model = map(ctx, asset)
            var delegate: GpuDelegate? = null
            var it: Interpreter? = null
            var onList = true
            try {
                val compat = CompatibilityList()
                // A GPU start that crashed the app last time is not tried again (until an update).
                val prefs = ctx.getSharedPreferences("scan_speed", Context.MODE_PRIVATE)
                if (tryGpu && prefs.getBoolean("gpu_crashed", false)) gpuProblem = "GPU skipped: it crashed the app while starting before"
                if (tryGpu && !prefs.getBoolean("gpu_crashed", false)) {
                    prefs.edit().putBoolean("gpu_starting", true).commit()
                    // Google's list of tested GPUs doesn't include newer phones (the S26's GPU
                    // isn't on it), so the GPU is tried anyway and checked against the CPU below.
                    onList = compat.isDelegateSupportedOnThisDevice
                    delegate = if (onList) GpuDelegate(compat.bestOptionsForThisDevice) else GpuDelegate()
                    it = Interpreter(model, Interpreter.Options().addDelegate(delegate))
                }
            } catch (e: Throwable) {
                Log.w(TAG, "GPU delegate unavailable for $asset, using CPU: ${e.message}")
                gpuProblem = "GPU failed: ${e.javaClass.simpleName}: ${e.message?.take(160)}"
                delegate?.close(); delegate = null; it = null
            }
            // Off Google's list: the GPU must give the CPU's answer on a test input, or it isn't used.
            if (it != null && !onList) {
                val problem = runCatching { gpuMismatch(model, it) }.getOrElse { "GPU check failed: ${it.message?.take(120)}" }
                if (problem != null) { gpuProblem = problem; it.close(); delegate?.close(); delegate = null; it = null }
                else gpuProblem = null
            }
            if (tryGpu) ctx.getSharedPreferences("scan_speed", Context.MODE_PRIVATE).edit().putBoolean("gpu_starting", false).commit()
            gpuDelegate = delegate
            usesGpu = it != null
            interpreter = it ?: Interpreter(model, Interpreter.Options().setNumThreads(cpuThreads))
            inShape = interpreter.getInputTensor(0).shape()
            outCount = interpreter.getOutputTensor(0).shape().fold(1) { a, b -> a * b }
            inBuf = ByteBuffer.allocateDirect(4 * inShape.fold(1) { a, b -> a * b }).order(ByteOrder.nativeOrder())
            outBuf = ByteBuffer.allocateDirect(4 * outCount).order(ByteOrder.nativeOrder())
            Log.i(TAG, "$asset on ${if (usesGpu) "GPU" else "CPU"}")
        }
    }

    /** Null if [gpu] matches a CPU interpreter on a fixed pseudo-random input, else what differed. */
    private fun gpuMismatch(model: MappedByteBuffer, gpu: Interpreter): String? {
        val shape = gpu.getInputTensor(0).shape(); val n = shape.fold(1) { a, b -> a * b }
        val out = gpu.getOutputTensor(0).shape().fold(1) { a, b -> a * b }
        val rnd = java.util.Random(7)
        val input = ByteBuffer.allocateDirect(4 * n).order(ByteOrder.nativeOrder()).apply { repeat(n) { putFloat((rnd.nextFloat() * 2 - 1)) }; rewind() }
        fun run(i: Interpreter): FloatArray {
            val o = ByteBuffer.allocateDirect(4 * out).order(ByteOrder.nativeOrder())
            input.rewind(); i.run(input, o); o.rewind()
            return FloatArray(out).also { o.asFloatBuffer().get(it) }
        }
        val g = run(gpu)
        val c = Interpreter(model, Interpreter.Options().setNumThreads(2)).use { run(it) }
        var worst = 0.0
        for (k in 0 until out) worst = maxOf(worst, kotlin.math.abs((g[k] - c[k]).toDouble()))
        if (g.any { it.isNaN() }) return "GPU gave NaN"
        return if (worst > 0.05) "GPU results differ from CPU (max %.3f)".format(worst) else null
    }

    private fun <T> onWorker(f: () -> T): T = try { worker.submit<T> { f() }.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }

    /** Inputs must match the model's fixed shape (the core wrappers tile/resize to it). */
    /** Which copy this is, for the crash log ("rec GPU", "det CPU 2"). */
    var label: String = asset.substringAfterLast('/').substringBefore('.')

    override fun run(input: FloatArray, h: Int, w: Int): FloatArray = com.labelrescue.app.data.NativeWatch.track("LiteRT $label [${h}x$w]") { runOnWorker(input, h, w) }

    private fun runOnWorker(input: FloatArray, h: Int, w: Int): FloatArray = onWorker {
        require(h == inShape[1] && w == inShape[2]) { "model expects ${inShape[1]}x${inShape[2]}, got ${h}x$w" }
        inBuf.rewind(); inBuf.asFloatBuffer().put(input)
        outBuf.rewind()
        interpreter.run(inBuf, outBuf)
        outBuf.rewind()
        FloatArray(outCount).also { outBuf.asFloatBuffer().get(it) }
    }

    override fun close() { onWorker { interpreter.close(); gpuDelegate?.close() }; worker.shutdown() }

    companion object {
        private const val TAG = "LabelRescueModels"

        fun map(ctx: Context, asset: String): MappedByteBuffer {
            val fd = ctx.assets.openFd(asset)
            return FileInputStream(fd.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        }
    }
}

/**
 * Several copies of one model run side by side: the GPU copy and [cpuCopies] CPU copies, each read
 * going to whichever copy is free (so the faster one takes more). Each copy keeps to its own thread.
 */
class RunnerPool(ctx: Context, asset: String, cpuCopies: Int, cpuThreads: Int) : NetRunner, AutoCloseable {
    private val copies: List<LiteRtRunner> = buildList {
        add(LiteRtRunner(ctx, asset))
        repeat(cpuCopies) { runCatching { LiteRtRunner(ctx, asset, tryGpu = false, cpuThreads = cpuThreads) }.onSuccess { add(it) } }
    }.also { list ->
        val name = asset.substringAfterLast('/').substringBefore('.')
        var cpu = 0
        for (r in list) r.label = if (r.usesGpu) "$name GPU" else "$name CPU ${++cpu}"
    }
    private val idle = java.util.concurrent.LinkedBlockingQueue(copies)
    val usesGpu get() = copies.any { it.usesGpu }
    val description get() = (if (usesGpu) "GPU + " else "") + "${copies.count { !it.usesGpu }} CPU" + (copies.first().gpuProblem?.let { " ($it)" } ?: "")

    private val calls = java.util.concurrent.atomic.AtomicLong()
    private val waitNs = java.util.concurrent.atomic.AtomicLong()
    private val runNs = java.util.concurrent.atomic.AtomicLong()

    override fun run(input: FloatArray, h: Int, w: Int): FloatArray {
        val t0 = System.nanoTime()
        val r = idle.take()
        val t1 = System.nanoTime()
        try { return r.run(input, h, w) } finally {
            waitNs.addAndGet(t1 - t0); runNs.addAndGet(System.nanoTime() - t1); calls.incrementAndGet()
            idle.put(r)
        }
    }

    /** Calls so far, nanoseconds waiting for a free copy, nanoseconds running (for the scan log). */
    fun counters() = longArrayOf(calls.get(), waitNs.get(), runNs.get())

    override fun close() { copies.forEach { runCatching { it.close() } } }

    companion object {
        /** Threads per CPU copy (how many copies: [ScanSpeed]). */
        const val CPU_THREADS = 2
    }
}

/**
 * Loads the bundled models that the accuracy benchmark kept (assets/models/manifest.json says
 * which). A model that's missing or failed to load is simply not used.
 */
object OnDeviceModels {
    @Volatile private var cached: Models? = null
    @Volatile private var paddle: PaddleLineRecognizer? = null
    @Volatile private var paddleTried = false
    /** Where PaddleOCR runs: "GPU", "CPU", or null before it's loaded. */
    @Volatile var paddleOn: String? = null; private set

    /**
     * PaddleOCR PP-OCRv5 mobile recognizer (converted to LiteRT) as the second OCR engine, or null if
     * it isn't bundled or can't load.
     */
    @Volatile private var recPool: RunnerPool? = null
    @Volatile private var detPool: RunnerPool? = null

    /** Text model counters now, to pass to [textModelTimes] after a scan. */
    fun textModelCounters(): List<LongArray?> = listOf(recPool?.counters(), detPool?.counters())

    /**
     * "line reader 812 calls: waited 3.1 s, ran 4.2 s (5.2 ms/call); detector ..." since [before]: how much of
     * text reading is queueing for a model copy vs the model itself (the rest of the stage is Kotlin).
     */
    fun textModelTimes(before: List<LongArray?>): String =
        listOf("line reader" to recPool, "detector" to detPool).mapIndexedNotNull { i, (name, pool) ->
            val now = pool?.counters() ?: return@mapIndexedNotNull null
            val b = before.getOrNull(i) ?: LongArray(3)
            val n = now[0] - b[0]; val wait = (now[1] - b[1]) / 1e9; val run = (now[2] - b[2]) / 1e9
            "$name $n calls: waited ${"%.1f".format(wait)} s, ran ${"%.1f".format(run)} s" +
                (if (n > 0) " (${"%.1f".format(run * 1000 / n)} ms/call)" else "")
        }.joinToString("; ").ifEmpty { "(not loaded)" }

    fun paddle(ctx: Context): PaddleLineRecognizer? = synchronized(this) {
        if (!paddleTried) {
            paddleTried = true
            paddle = try {
                val runner = RunnerPool(ctx, "models/ppocr/rec.tflite", ScanSpeed.level.cpuCopies, RunnerPool.CPU_THREADS)
                recPool = runner
                paddleOn = runner.description
                val dict = ctx.assets.open("models/ppocr/dict.txt").bufferedReader().use { r -> r.readLines() }
                val classes = dict.size + 2 // CTC blank + characters + space
                PaddleLineRecognizer(
                    object : com.labelrescue.core.ocr.SequenceNet {
                        override fun runFlat(nhwc: FloatArray) = com.labelrescue.core.ocr.FlatProbs(
                            runner.run(nhwc, PaddleLineRecognizer.HEIGHT, PaddleLineRecognizer.WIDTH), classes)
                        override fun run(nhwc: FloatArray): Array<FloatArray> {
                            val flat = runFlat(nhwc).data
                            return Array(flat.size / classes) { t -> flat.copyOfRange(t * classes, (t + 1) * classes) }
                        }
                    },
                    dict,
                )
            } catch (e: Throwable) {
                Log.w("LabelRescueModels", "PaddleOCR unavailable: ${e.message}")
                null
            }
        }
        paddle
    }

    @Volatile private var page: com.labelrescue.core.ocr.PaddlePage? = null
    @Volatile private var pageTried = false

    /**
     * PaddleOCR whole-page reading (text detector + the recognizer above), or null if the detector
     * isn't bundled or can't load. See [TextReader].
     */
    fun paddlePage(ctx: Context): com.labelrescue.core.ocr.PaddlePage? = synchronized(this) {
        if (!pageTried) {
            pageTried = true
            page = try {
                val rec = paddle(ctx) ?: throw IllegalStateException("recognizer not loaded")
                com.labelrescue.core.ocr.PaddlePage(RunnerPool(ctx, "models/ppocr/det.tflite", 0, RunnerPool.CPU_THREADS).also { detPool = it }, rec)
            } catch (e: Throwable) {
                Log.w("LabelRescueModels", "PaddleOCR detector unavailable: ${e.message}")
                null
            }
        }
        page
    }

    fun load(ctx: Context): Models = cached ?: synchronized(this) {
        cached ?: build(ctx.applicationContext).also { cached = it }
    }

    /** Names and whether each runs on the GPU, for the settings screen. */
    @Volatile var status: String = "not loaded"
        private set

    /** Tools the Report Card switched off although the old benchmark manifest still says "enabled" (Layout Guess Model,
     *  off since Dec 6: the desktop Report Card runs without it, so the phone must too; audit A17). */
    private val SWITCHED_OFF = setOf(Models.REGIONS)

    private fun enabled(ctx: Context): Set<String> = try {
        val text = ctx.assets.open("models/manifest.json").bufferedReader().use { it.readText() }
        val m = (Json.parse(text) as Map<*, *>)["models"] as? Map<*, *> ?: emptyMap<Any, Any>()
        m.filter { (_, v) -> (v as? Map<*, *>)?.get("enabled") == true }.keys.map { it.toString() }.toSet() - SWITCHED_OFF
    } catch (e: Exception) {
        emptySet()
    }

    /** For the on-device benchmark: load the named models whatever the manifest says. */
    fun loadExactly(ctx: Context, names: Set<String>): Models = build(ctx.applicationContext, names)

    private fun build(ctx: Context, only: Set<String>? = null): Models {
        val on = only ?: enabled(ctx)
        val parts = ArrayList<String>()
        fun runner(name: String, asset: String = name): LiteRtRunner? = if (name !in on) null else try {
            LiteRtRunner(ctx, "models/$asset.tflite").also { parts += "$asset (${if (it.usesGpu) "GPU" else "CPU"})" }
        } catch (e: Throwable) {
            Log.w("LabelRescueModels", "Couldn't load $asset: ${e.message}")
            null
        }
        val models = Models(
            // Digit Reader Team: the same recipe's other seeds, when packed (models/digit_classifier_b / _c.tflite)
            digits = runner(Models.DIGITS)?.let { first ->
                DigitModel(listOf<com.labelrescue.core.ml.NetRunner>(first) + Models.DIGIT_TEAM.filter { t -> runCatching { ctx.assets.open("models/$t.tflite").close() }.isSuccess }.mapNotNull { t -> runner(Models.DIGITS, t) })
            },
            restore = runner(Models.RESTORE)?.let { RestoreModel(it) },
            regions = runner(Models.REGIONS)?.let { RegionModel(it) },
        )
        // Digit Locator Model: packed only once the Report Card kept it (models/digit_locator.tflite present = on).
        if (only == null) com.labelrescue.core.fusion.DigitLocator.NET = try {
            if (runCatching { ctx.assets.open("models/digit_locator.tflite").close() }.isSuccess)
                com.labelrescue.core.fusion.DigitLocator.fixedWidth(LiteRtRunner(ctx, "models/digit_locator.tflite").also { parts += "digit locator (${if (it.usesGpu) "GPU" else "CPU"})" }, com.labelrescue.core.fusion.DigitLocator.MAX_W)
            else null
        } catch (e: Throwable) { Log.w("LabelRescueModels", "Couldn't load the digit locator: ${e.message}"); null }
        status = (if (parts.isEmpty()) "no LiteRT model passed the benchmark" else parts.joinToString()) +
            (if (runCatching { ctx.assets.open("models/ppocr/rec.tflite").close() }.isSuccess) "; PaddleOCR (${if (TextReader.USE_ML_KIT) "2nd OCR" else "text reader"}, LiteRT${paddleOn?.let { " on $it" } ?: ""})" else "")
        return models
    }
}
