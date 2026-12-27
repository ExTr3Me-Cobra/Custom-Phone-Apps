package com.vipervision.editor

import android.app.ActivityManager
import android.content.Context

/**
 * The stronger ("best") AI models and when a phone may use them. Each tool keeps its lighter
 * model as the fallback, used when:
 *
 * - the phone has less memory than the stronger model needs ([hasMemory]);
 * - the stronger model failed to load or run on this phone before ([failure]); remembered, so
 *   it isn't tried again every time (Settings → AI models can clear that);
 * - the job would take very long ([estimateSeconds], from how fast the model ran on this phone).
 */
object BestModels {

    /** Longer than this and a tool falls back to its quick model, or asks first. */
    const val SLOW_SECONDS = 20

    // Keys (also what's remembered under).
    const val TEXT_FINDER = "text_finder_server"
    const val RETINEXFORMER = "retinexformer"
    const val DEPTH_BASE = "depth_base"
    const val SAM_SMALL = "sam_small"
    const val SAM_BASE_PLUS = "sam_base_plus"

    /** SAM 2.1 small needs no more memory than tiny; base+ peaks about half a GB higher. */
    const val SAM_SMALL_RAM_MB = 5_200L
    const val SAM_BASE_PLUS_RAM_MB = 7_000L

    /** Set when the editor opens, for the tools that have no Context of their own. */
    @Volatile
    var appContext: Context? = null

    /**
     * Smart select on [image] with the strongest SAM 2.1 this phone has and can run: base+,
     * else small, else tiny (always here: the callers make sure of it). A stronger one that
     * fails to load or to answer a test tap is remembered as not working and the next one down
     * is used; one that took very long last time is skipped. Decided by itself, no question.
     * [announce]: say which one is in use (only when a stronger one is downloaded).
     */
    fun openSam(image: android.graphics.Bitmap, announce: Boolean = true): com.t8rin.neural_tools.bgremover.Sam2.Session {
        val sam = com.t8rin.neural_tools.bgremover.Sam2
        val context = appContext ?: return sam.openSession(image)
        val megapixels = 1.05f // SAM always works at 1024 × 1024
        val stronger = listOf(
            Triple(com.t8rin.neural_tools.bgremover.Sam2.Variant.BasePlus, SAM_BASE_PLUS, SAM_BASE_PLUS_RAM_MB),
            Triple(com.t8rin.neural_tools.bgremover.Sam2.Variant.Small, SAM_SMALL, SAM_SMALL_RAM_MB)
        )
        var anyDownloaded = false
        var opened: com.t8rin.neural_tools.bgremover.Sam2.Session? = null
        for ((variant, key, ram) in stronger) {
            if (!variant.isDownloaded()) continue
            anyDownloaded = true
            if (!hasMemory(context, ram) || failure(context, key) != null) continue
            val seconds = estimateSeconds(context, key, megapixels)
            if (seconds != null && seconds > SLOW_SECONDS) continue
            val started = System.currentTimeMillis()
            var session: com.t8rin.neural_tools.bgremover.Sam2.Session? = null
            try {
                session = sam.openSession(image, variant = variant)
                // One test tap, so a decoder that can't run here is found now, not mid-tool.
                val probe = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
                session.segment(listOf(com.t8rin.neural_tools.bgremover.MobileSAM.Point(0.5f, 0.5f, true)), outputImage = probe).recycle()
                probe.recycle()
                noteSpeed(context, key, megapixels, System.currentTimeMillis() - started)
                opened = session
                break
            } catch (e: Throwable) {
                runCatching { session?.close() }
                if (e is kotlinx.coroutines.CancellationException) throw e
                markFailed(context, key, e)
            }
        }
        val result = opened ?: sam.openSession(image)
        if (announce && anyDownloaded) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(context, "Smart select: ${result.variant.title}", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        return result
    }

    /** Depth Anything V2 Base peaks at about 1 GB on top of the editor: phones sold as 8 GB and up. */
    const val DEPTH_BASE_RAM_MB = 7_000L

    /**
     * The depth of [image] and the name of the model that worked it out: Depth Anything V2 Base
     * when it's downloaded and this phone can run it in reasonable time, else Small (which is
     * also what runs if Base fails; decided by itself, no question asked).
     */
    fun depth(context: Context, image: android.graphics.Bitmap): Pair<com.t8rin.neural_tools.depth.DepthAnything.Depth, String> {
        // Portrait blur and Relight both need the depth of the same photo: worked out once.
        val tag = "best=${com.t8rin.neural_tools.depth.DepthAnything.isBestDownloaded()}"
        depthResult?.takeIf { it.isFor(image, tag) }?.let {
            ViperLog.i("MODELS", "depth: reusing the one already worked out for this photo")
            return it.value
        }
        return workOutDepth(context, image).also { depthResult = Kept(image, tag, it) }
    }

    /**
     * The subject's cut-out for [image] by the background remover [model], through [make] unless
     * this same photo was already done (opening Portrait blur a second time is then immediate
     * instead of another 10+ seconds).
     */
    suspend fun subject(image: android.graphics.Bitmap, model: String, make: suspend () -> android.graphics.Bitmap): android.graphics.Bitmap {
        subjectResult?.takeIf { it.isFor(image, model) && !it.value.isRecycled }?.let {
            ViperLog.i("MODELS", "subject: reusing the cut-out already made for this photo")
            return it.value
        }
        return make().also { subjectResult = Kept(image, model, it) }
    }

    /** Drops the kept depth and subject (when the editor closes). */
    fun forgetResults() {
        depthResult = null
        subjectResult = null
    }

    /** A model's result for one photo exactly as it was then (same picture, not changed since). */
    private class Kept<T>(image: android.graphics.Bitmap, private val tag: String, val value: T) {
        private val image = java.lang.ref.WeakReference(image)
        private val generation = image.generationId
        fun isFor(other: android.graphics.Bitmap, tag: String) =
            image.get() === other && generation == other.generationId && this.tag == tag
    }

    @Volatile private var depthResult: Kept<Pair<com.t8rin.neural_tools.depth.DepthAnything.Depth, String>>? = null
    @Volatile private var subjectResult: Kept<android.graphics.Bitmap>? = null

    private fun workOutDepth(context: Context, image: android.graphics.Bitmap): Pair<com.t8rin.neural_tools.depth.DepthAnything.Depth, String> {
        val depthTool = com.t8rin.neural_tools.depth.DepthAnything
        // Depth is always worked out at 518 px on the long side: about 0.2 megapixels.
        val megapixels = 0.2f
        val seconds = estimateSeconds(context, DEPTH_BASE, megapixels)
        if (depthTool.isBestDownloaded() && hasMemory(context, DEPTH_BASE_RAM_MB) && failure(context, DEPTH_BASE) == null &&
            (seconds == null || seconds <= SLOW_SECONDS)
        ) {
            val started = System.currentTimeMillis()
            runCatching { depthTool.estimate(image, best = true) }
                .onSuccess {
                    noteSpeed(context, DEPTH_BASE, megapixels, System.currentTimeMillis() - started)
                    return it to "Depth Anything V2 Base (best)"
                }
                .onFailure { markFailed(context, DEPTH_BASE, it) }
        }
        val started = System.currentTimeMillis()
        return (depthTool.estimate(image) to "Depth Anything V2 Small (quick)").also {
            ViperLog.i("MODELS", "depth with Small in ${System.currentTimeMillis() - started} ms")
        }
    }

    const val X4PLUS = "realesrgan_x4plus"
    const val X4PLUS_FILE = "RealESRGAN_x4plus.onnx"
    const val X4PLUS_RAM_MB = 5_200L

    /** "about 40 seconds", "about 3 minutes". */
    fun timeText(seconds: Float): String = when {
        seconds < 90 -> "about ${maxOf(1, seconds.toInt())} seconds"
        else -> "about ${Math.round(seconds / 60f)} minutes"
    }

    private fun prefs(context: Context) = context.getSharedPreferences("vv_best_models", Context.MODE_PRIVATE)

    /** The phone's memory in MB (what Android reports: a "12 GB" phone says about 11,000). */
    fun totalRamMb(context: Context): Long {
        val info = ActivityManager.MemoryInfo()
        context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info) ?: return 0
        return info.totalMem / (1024 * 1024)
    }

    fun hasMemory(context: Context, neededMb: Long) = totalRamMb(context) >= neededMb

    /** Why the model [key] didn't work on this phone, if it was tried and failed. */
    fun failure(context: Context, key: String): String? = prefs(context).getString("failed_$key", null)

    fun markFailed(context: Context, key: String, error: Throwable) {
        val why = (error.message ?: error.javaClass.simpleName).take(200)
        ViperLog.error("MODELS", "$key failed on this phone; its quick model is used from now on", error)
        prefs(context).edit().putString("failed_$key", why).apply()
    }

    /** Lets [key] be tried again. */
    fun forget(context: Context, key: String) {
        prefs(context).edit().remove("failed_$key").remove("speed_$key").apply()
    }

    /** How fast [key] ran on this phone last time, in ms per megapixel; null until it has run. */
    fun msPerMegapixel(context: Context, key: String): Float? =
        prefs(context).getFloat("speed_$key", -1f).takeIf { it > 0f }

    fun noteSpeed(context: Context, key: String, megapixels: Float, ms: Long) {
        if (megapixels <= 0f || ms <= 0) return
        prefs(context).edit().putFloat("speed_$key", ms / megapixels).apply()
        ViperLog.i("MODELS", "$key: ${"%.2f".format(megapixels)} MP in $ms ms (${(ms / megapixels).toInt()} ms per MP)")
    }

    /** How long [key] would take on [megapixels], from its measured speed; null if not measured. */
    fun estimateSeconds(context: Context, key: String, megapixels: Float): Float? =
        msPerMegapixel(context, key)?.let { it * megapixels / 1000f }
}

/** "[best] will take about [seconds] s. Use [quick] instead?": completed with true for the quick one. */
class BestAsk(val best: String, val quick: String, val seconds: Float, val useQuick: kotlinx.coroutines.CompletableDeferred<Boolean>)

/**
 * A stronger choice of an AI tool: [key] is what's remembered about it, [quick] the lighter model
 * that runs instead when it can't, [minRamMb] the least memory for it, and [alwaysAsk] whether
 * its time estimate is shown before every run (otherwise only when it's over 20 seconds).
 */
class StrongChoice(val key: String, val quick: AiChoice, val minRamMb: Long, val alwaysAsk: Boolean) {
    /** Why this phone can't use it (too little memory, or it failed here before); null if it can. */
    fun unavailable(context: Context): String? = when {
        !BestModels.hasMemory(context, minRamMb) -> "this phone has too little memory for it"
        BestModels.failure(context, key) != null -> "it didn't work on this phone before"
        else -> null
    }
}
