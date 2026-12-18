package com.labelrescue.mltools

import com.labelrescue.core.barcode.ZxingDecoder
import com.labelrescue.core.candidates.CandidateEngine
import com.labelrescue.core.candidates.HistoryStats
import com.labelrescue.core.fusion.RecoveryPipeline
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import com.labelrescue.core.ml.DigitModel
import com.labelrescue.core.ml.Models
import com.labelrescue.core.ml.RefNet
import com.labelrescue.core.ml.RegionModel
import com.labelrescue.core.ml.RestoreModel
import com.labelrescue.core.ocr.OcrElement
import com.labelrescue.core.ocr.OcrLine
import com.labelrescue.core.ocr.OcrPage
import com.labelrescue.core.ocr.OcrSymbol
import com.labelrescue.core.ocr.TextRecognizer
import com.labelrescue.core.synth.Synth
import com.labelrescue.core.usps.TrackingFormat
import com.labelrescue.core.util.Json
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** A benchmark case: a damaged label photographed a few times. */
class BenchCase(val truth: String, val frames: List<GrayImage>, val ocr: TextRecognizer)

/**
 * OCR stand-in for the JVM: reads the printed number at its true glyph boxes and makes mistakes
 * where the ink is actually damaged (dropped or confused characters, low confidence), so a model
 * that looks at the pixels can be measured fairly. Only answers for the full frame (identity
 * coordinates); other variants get nothing.
 */
class SimulatedOcr(
    private val frames: List<GrayImage>,
    private val label: RenderedLabel,
    private val damaged: GrayImage,
    private val seed: Int,
) : TextRecognizer {
    private val damage = label.digitBoxes.map { b -> damageScore(label.image, damaged, b) }

    override fun recognize(img: GrayImage): OcrPage {
        val fi = frames.indexOfFirst { it === img }
        if (fi < 0) return OcrPage(emptyList())
        // Same answer every time for the same frame, so runs with and without a model are paired.
        val rnd = Random(seed * 1000 + fi)
        val confusions = mapOf('0' to "689", '1' to "74", '2' to "73", '3' to "85", '4' to "19", '5' to "63", '6' to "508", '7' to "12", '8' to "3609", '9' to "084")
        val elements = ArrayList<OcrElement>()
        var syms = ArrayList<OcrSymbol>()
        var i = 0
        for (g in TrackingFormat.groups(22)) {
            for (k in 0 until g) {
                val d = damage[i]
                val c = label.tracking[i]
                when {
                    rnd.nextDouble() < min(0.9, 0.02 + 1.3 * d) -> {} // dropped
                    rnd.nextDouble() < min(0.85, 0.02 + 1.1 * d) -> syms += OcrSymbol(confusions.getValue(c).random(rnd).toString(), (0.25 + 0.35 * rnd.nextDouble()).toFloat(), label.digitBoxes[i])
                    else -> syms += OcrSymbol(c.toString(), (0.97 - 0.6 * d).toFloat(), label.digitBoxes[i])
                }
                i++
            }
            if (syms.isNotEmpty()) elements += OcrElement(syms.joinToString("") { it.text }, 0.9f, syms.map { it.box!! }.reduce { a, b -> a.union(b) }, syms)
            syms = ArrayList()
        }
        val number = OcrLine(elements.joinToString(" ") { it.text }, 0.9f, label.numberLine, 0f, elements)
        return OcrPage(label.textLines.map { OcrLine(it, 0.9f, null, 0f, emptyList()) } + number)
    }

    companion object {
        /** Fraction of the glyph box whose ink changed (lost or smeared). */
        fun damageScore(clean: GrayImage, damaged: GrayImage, b: IntRect): Double {
            var changed = 0; var n = 0
            for (y in max(0, b.top) until min(clean.height, b.bottom)) for (x in max(0, b.left) until min(clean.width, b.right)) {
                n++
                if (abs(clean[x, y] - damaged[x, y]) > 70) changed++
            }
            return if (n == 0) 0.0 else (changed.toDouble() / n * 2.5).coerceIn(0.0, 1.0)
        }
    }
}

object Bench {
    /** Physical damage to the label (same in every frame), then per-frame photo degradation. */
    fun makeCase(index: Int, frames: Int = 2): BenchCase {
        val rnd = Random(10_000 + index)
        val tracking = LabelRenderer.randomTracking(rnd)
        val label = LabelRenderer.render(tracking, "%05d".format(rnd.nextInt(100000)), rnd)
        var img = label.image
        // Several printed digits damaged.
        for (b in label.digitBoxes.shuffled(rnd).take(1 + rnd.nextInt(5))) {
            img = when (rnd.nextInt(3)) {
                0 -> Damage.partialStrokes(img, b, rnd, 2 + rnd.nextInt(3))
                1 -> local(img, b) { Synth.inkDropout(it, rnd, 4, max(3, b.height / 3)) }
                else -> local(img, b) { Synth.smudge(it, rnd, 2, max(4, b.height / 2), rnd.nextInt(60, 140)) }
            }
        }
        // The barcode too: lost symbols, smears, or a tear across it.
        val bc = label.regions.getValue(com.labelrescue.core.ml.DetectedRegion.Kind.BARCODE).first()
        when (rnd.nextInt(4)) {
            0 -> repeat(2 + rnd.nextInt(3)) { img = Synth.verticalLoss(img, bc.left + rnd.nextInt(bc.width - 30), 15 + rnd.nextInt(30)) }
            1 -> img = Synth.tear(img, IntRect(bc.left + bc.width / 3, bc.top - 5, bc.left + bc.width / 3 + bc.width / 4 + rnd.nextInt(bc.width / 4), bc.bottom + 5))
            2 -> img = Synth.smudge(img, rnd, 6, 40)
            else -> img = Damage.thermal(img, rnd)
        }
        if (rnd.nextInt(3) == 0) img = Damage.crease(img, rnd)
        val damaged = img
        val fs = (0 until frames).map { f -> Damage.photo(damaged, Random(index * 31 + f)) }
        return BenchCase(tracking, fs, SimulatedOcr(fs, label, damaged, index))
    }

    /** Applies [f] to the area around glyph box [b] only. */
    private fun local(img: GrayImage, b: IntRect, f: (GrayImage) -> GrayImage): GrayImage {
        val r = b.inflate(b.width / 3, b.height / 4).intersect(IntRect(0, 0, img.width, img.height))
        val patch = f(img.crop(r))
        val out = img.copy()
        for (y in 0 until r.height) for (x in 0 until r.width) out[r.left + x, r.top + y] = patch[x, y]
        return out
    }

    class Result(val top1: BooleanArray, val top3: BooleanArray, val millis: Long) {
        val top1Count get() = top1.count { it }
        val top3Count get() = top3.count { it }
    }

    fun run(cases: List<BenchCase>, models: Models, onCase: (Int) -> Unit = {}): Result = runEach(cases, models) { i, _, _, _ -> onCase(i) }

    /** As [run]; [onCase] also gets the case just scanned and whether it was right first / in the top 3 (live view). */
    /**
     * Cases scanned side by side (efficiency audit Dec 18: the Benchmark ran one case at a time on ~2 of the PC's 30
     * threads, three passes over 96 cases at the end of every training). A scan uses up to
     * [RecoveryPipeline.MAX_WORKERS] threads, so cores / that many at once; LR_BENCH_THREADS overrides (1 = one at a
     * time, as before). Every case builds its own pipeline; results are reported in case order.
     */
    val atOnce: Int = System.getenv("LR_BENCH_THREADS")?.toIntOrNull()?.coerceIn(1, 64)
        ?: minOf(Runtime.getRuntime().availableProcessors() / RecoveryPipeline.MAX_WORKERS,
            ((Runtime.getRuntime().maxMemory() + (1L shl 29)) / (1L shl 30)).toInt() - 1).coerceAtLeast(1)

    fun runEach(cases: List<BenchCase>, models: Models, onCase: (Int, BenchCase, Boolean, Boolean) -> Unit): Result {
        val t0 = System.currentTimeMillis()
        val top1 = BooleanArray(cases.size); val top3 = BooleanArray(cases.size)
        fun scan(c: BenchCase): List<String> {
            val out = RecoveryPipeline(listOf(ZxingDecoder()), c.ocr, models = models).run(c.frames, RecoveryPipeline.Options(maxFrames = c.frames.size))
            return when {
                out.fullDecode != null -> listOf(out.fullDecode!!.tracking)
                out.format != null -> CandidateEngine().rank(out.format!!, out.slots, out.prior(HistoryStats.EMPTY), out.exactEvidence()).candidates.map { it.tracking }
                else -> emptyList()
            }
        }
        fun take(i: Int, c: BenchCase, nums: List<String>) {
            top1[i] = nums.firstOrNull() == c.truth
            top3[i] = c.truth in nums.take(3)
            onCase(i + 1, c, top1[i], top3[i])
        }
        if (atOnce == 1) { for ((i, c) in cases.withIndex()) take(i, c, scan(c)); return Result(top1, top3, System.currentTimeMillis() - t0) }
        val pool = java.util.concurrent.Executors.newFixedThreadPool(atOnce) { r -> Thread(r, "bench-case").apply { isDaemon = true } }
        try {
            val jobs = cases.map { c -> pool.submit<List<String>> { scan(c) } }
            for ((i, c) in cases.withIndex()) take(i, c, try { jobs[i].get() } catch (e: java.util.concurrent.ExecutionException) { throw (e.cause ?: e) })
        } finally { pool.shutdownNow() }
        return Result(top1, top3, System.currentTimeMillis() - t0)
    }

    fun loadModels(dir: File): Map<String, Models> {
        fun net(name: String) = File(dir, "$name.lrw").takeIf { it.exists() }?.let { RefNet.load(it.readBytes()) }
        val out = LinkedHashMap<String, Models>()
        net(Models.DIGITS)?.let { out[Models.DIGITS] = Models(digits = DigitModel(it.runner())) }
        net(Models.RESTORE)?.let { out[Models.RESTORE] = Models(restore = RestoreModel(it.runner(), tile = (it.meta["meta"] as? Map<*, *>)?.get("tile")?.let { t -> (t as Number).toInt() } ?: 96)) }
        net(Models.REGIONS)?.let { out[Models.REGIONS] = Models(regions = RegionModel(it.runner())) }
        return out
    }
}

/**
 * Usage: benchmark <modelsDir> [cases]
 * Runs every case without models, with each model alone, and with all kept models; keeps a model
 * only if it fixes clearly more cases than it breaks (net gain ≥ 3% of cases, at least 2) and
 * lowers neither top-1 nor top-3. Writes manifest.json (read by the app) and BENCHMARK.md.
 */
fun main(args: Array<String>) {
    val dir = File(args.getOrElse(0) { "models" })
    val n = args.getOrElse(1) { "48" }.toInt()
    val cases = (0 until n).map { Bench.makeCase(it) }
    val available = Bench.loadModels(dir)
    println("Benchmark: $n cases, models found: ${available.keys}")
    // Dec 18: the benchmark had no live view (the PC dashboard kept the practice-data generator's last frame).
    // Per label (Dec 18): the runner's stall watch saw nothing new for 25+ min while one model ran its 96 labels.
    // Runner animations (owner, Dec 18: "the screen literally what the job is doing"): the label just scanned (its first
    // photo, damage and all), its true number, and one strip of coloured squares per model run (green first, orange in
    // the top 3, red missed). Written from the scanning loop itself, so a hang still goes quiet for the stall watch.
    val score = LinkedHashMap<String, IntArray>()
    fun live(step: String, done: Int = 0, c: BenchCase? = null, r1: Boolean = false, r3: Boolean = false) {
        if (!LiveFeed.on) return
        val row = score.getOrPut(step) { IntArray(n) { -1 } }
        if (c != null && done in 1..n) row[done - 1] = if (r1) 1 else if (r3) 2 else 0
        c?.let { LiveFeed.gray("bench_label.ppm", it.frames.first(), 900) }
        // Strips: one row per model run so far, one square per label.
        val gap = 2; val cell = (1000 / n - gap).coerceIn(1, 9); val rows = score.size   // runner window reads pictures up to 1024 px
        val w = n * (cell + gap) + gap; val h = rows * (9 + 3 * gap) + gap
        val px = IntArray(w * h) { 0x151a22 }
        score.values.forEachIndexed { ri, v ->
            for (i in 0 until n) {
                val col = when (v[i]) { 1 -> 0x22c55e; 2 -> 0xf59e0b; 0 -> 0xef4444; else -> 0x2a3240 }
                val x0 = gap + i * (cell + gap); val y0 = gap + ri * (9 + 3 * gap)
                for (y in y0 until y0 + 9) for (x in x0 until x0 + cell) px[y * w + x] = col
            }
        }
        LiveFeed.rgb("bench_strip.ppm", w, h, px)
        val stats = score.entries.map { (k, v) -> Triple(k, "${v.count { it == 1 }} right of ${v.count { it >= 0 }}", if (k == step) "#60a5fa" else "#e5e7eb") }
        val panels = buildList {
            if (c != null) add("bench_label.ppm" to "Label $done of $n: ${c.truth} (${if (r1) "right" else if (r3) "in the top 3" else "missed"})")
            add("bench_strip.ppm" to "One row per run: ${score.keys.joinToString(", ")}")
        }
        LiveFeed.update("Model Training: Benchmark ($n made-up labels)", "$step: label $done of $n", done.toDouble() / n, stats.takeLast(6), panels)
    }
    live("Without models")
    val base = Bench.runEach(cases, Models.NONE) { i, c, a, b -> live("Without models", i, c, a, b) }
    println("baseline: top1 ${base.top1Count}/$n top3 ${base.top3Count}/$n (${base.millis / 1000}s)")
    val rows = ArrayList<Map<String, Any?>>()
    val kept = LinkedHashMap<String, Boolean>()
    val minGain = max(2, kotlin.math.ceil(n * 0.03).toInt())
    // BENCH_ONLY=<model names>: benchmark only the models just retrained; the others keep their
    // row (and keep/drop) from the existing manifest.json (their files didn't change).
    val only = System.getenv("BENCH_ONLY")?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
    val oldRows = runCatching { (Json.parse(File(dir, "manifest.json").readText()) as Map<*, *>)["models"] as Map<*, *> }.getOrNull()
    for ((name, m) in available) {
        val old = oldRows?.get(name) as? Map<*, *>
        if (only != null && name !in only && old != null) {
            val keep = old["enabled"] == true
            kept[name] = keep
            println("$name: not retrained, previous result kept -> ${if (keep) "KEEP" else "drop"}")
            rows += mapOf("model" to name) + old.entries.associate { it.key as String to it.value }
            continue
        }
        live("With $name")
        val r = Bench.runEach(cases, m) { i, c, a, b -> live("With $name", i, c, a, b) }
        val gains = (0 until n).count { !base.top1[it] && r.top1[it] }
        val losses = (0 until n).count { base.top1[it] && !r.top1[it] }
        // Models judged on real data first (REAL_GATED, e.g. the digit model after its cross-validation):
        // the synthetic benchmark is only a breakage guard for them (on unless it breaks > 5 cases net).
        val realGated = name in (System.getenv("REAL_GATED") ?: "").split(",").map { it.trim() }
        val keep = if (realGated) losses - gains <= 5
            else gains - losses >= minGain && r.top1Count >= base.top1Count && r.top3Count >= base.top3Count
        kept[name] = keep
        println("$name: top1 ${r.top1Count}/$n top3 ${r.top3Count}/$n fixed $gains broke $losses -> ${if (keep) "KEEP" else "drop"} (${r.millis / 1000}s)")
        rows += mapOf("model" to name, "top1" to r.top1Count, "top3" to r.top3Count, "fixed" to gains, "broke" to losses, "enabled" to keep, "seconds" to r.millis / 1000)
    }
    val all = Models(
        digits = available[Models.DIGITS]?.digits?.takeIf { kept[Models.DIGITS] == true },
        restore = available[Models.RESTORE]?.restore?.takeIf { kept[Models.RESTORE] == true },
        regions = available[Models.REGIONS]?.regions?.takeIf { kept[Models.REGIONS] == true },
    )
    val combined = if (all.names.isNotEmpty()) Bench.runEach(cases, all) { i, c, a, b -> live("All kept models", i, c, a, b) } else base
    println("kept ${all.names}: top1 ${combined.top1Count}/$n top3 ${combined.top3Count}/$n")
    val manifest = mapOf(
        "cases" to n,
        "rule" to "keep if (cases fixed - cases broken) >= $minGain (3% of cases, at least 2) and neither top-1 nor top-3 is lower than without it",
        "baseline" to mapOf("top1" to base.top1Count, "top3" to base.top3Count),
        "combined" to mapOf("models" to all.names, "top1" to combined.top1Count, "top3" to combined.top3Count),
        "models" to rows.associate { it["model"] as String to it - "model" },
    )
    File(dir, "manifest.json").writeText(Json.write(manifest))
    val md = StringBuilder("# Model benchmark\n\nSynthetic damaged labels (rendered, physically damaged, photographed twice), ")
        .append("ZXing + partial Code 128 decoder + simulated OCR that fails where the ink is damaged. $n cases, top-1 = best candidate is the true number.\n\n")
        .append("| Configuration | Top-1 | Top-3 | Fixed | Broke | Kept |\n|---|---|---|---|---|---|\n")
        .append("| No models | ${base.top1Count}/$n | ${base.top3Count}/$n | | | |\n")
    for (r in rows) md.append("| + ${r["model"]} | ${r["top1"]}/$n | ${r["top3"]}/$n | ${r["fixed"]} | ${r["broke"]} | ${if (r["enabled"] == true) "yes" else "no"} |\n")
    md.append("| Kept models together | ${combined.top1Count}/$n | ${combined.top3Count}/$n | | | |\n\nRule: ${manifest["rule"]}.\n")
    File(dir, "BENCHMARK.md").writeText(md.toString())
    println(md)
    // A thread left running keeps this JVM (and the training job) alive after the last label (Dec 18): name each one, then end.
    val left = Thread.getAllStackTraces().keys.filter { it.isAlive && !it.isDaemon && it != Thread.currentThread() && it.name != "DestroyJavaVM" }
    if (left.isNotEmpty()) System.err.println("benchmark: ${left.size} threads still running at the end (a pool not shut down): ${left.map { it.name }.take(12)}")
    System.out.flush(); System.err.flush()
    kotlin.system.exitProcess(0)
}
