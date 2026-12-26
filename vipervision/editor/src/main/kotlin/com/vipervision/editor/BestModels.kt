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
class BestAsk(val best: String, val quick: String, val seconds: Int, val useQuick: kotlinx.coroutines.CompletableDeferred<Boolean>)
