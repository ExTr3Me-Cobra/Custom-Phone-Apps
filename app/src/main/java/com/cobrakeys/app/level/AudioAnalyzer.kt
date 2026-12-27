package com.cobrakeys.app.level

import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Which part of the music a level follows. */
enum class Part(val label: String) {
    ALL("Everything"), BEAT("Drums & bass"), MELODY("Melody & vocals")
}

/** The choices under "Tiles follow", as short keys that are stored and passed between screens. */
object Parts {
    /** The choices for a song: real instruments when the PC split it, otherwise the two the phone can tell apart. */
    fun keysFor(stems: List<String>): List<String> =
        if (stems.isEmpty()) Part.entries.map { it.name }
        else listOf("ALL") + listOf("drums", "bass", "vocals", "guitar", "piano", "other").filter { it in stems }.map { "stem:$it" }

    fun stem(key: String): String? = if (key.startsWith("stem:")) key.substring(5) else null

    fun label(key: String): String = when (val s = stem(key)) {
        null -> (Part.entries.firstOrNull { it.name == key } ?: Part.ALL).label
        "other" -> "Other instruments"
        else -> s.replaceFirstChar { it.uppercase() }
    }

    fun scoreKey(key: String, difficulty: Difficulty) =
        if (key == "ALL") difficulty.name else key.replace(':', '_') + "_" + difficulty.name
}

/**
 * What the analyzer heard, one value per step of about 12 ms, for each [Part] (indexed by its ordinal):
 * [flux] how much new sound started, [bright] whether that new sound was low (0) or high (1).
 * [energy] is how loud the whole song was.
 */
class Analysis(val hopMs: Float, val flux: Array<FloatArray>, val bright: Array<FloatArray>, val energy: FloatArray) {
    val size get() = energy.size
}

/**
 * Listens to a song (mono samples, fed in pieces) and measures where new sounds start.
 * No song audio is kept, only the three curves in [Analysis].
 */
class AudioAnalyzer(private val sampleRate: Int) {
    companion object {
        const val FRAME = 1024
        const val HOP = 256
        const val BANDS = 36
        private const val LAG = 3
    }

    private val window = FloatArray(FRAME) { (0.5 - 0.5 * cos(2.0 * Math.PI * it / FRAME)).toFloat() }
    private val ring = FloatArray(FRAME)
    private var filled = 0
    private var sinceHop = 0
    private val re = FloatArray(FRAME)
    private val im = FloatArray(FRAME)
    private val bandOfBin = IntArray(FRAME / 2)
    private val history = Array(LAG + 1) { FloatArray(BANDS) }
    private var frames = 0

    private var flux = Array(3) { FloatArray(4096) }
    private var bright = Array(3) { FloatArray(4096) }
    private var energy = FloatArray(4096)
    private val diff = FloatArray(BANDS)
    private val sorted = FloatArray(BANDS)
    /** Bands below about 160 Hz (bass and kick drum). */
    private var lowBands = 0
    /** The stretch of the spectrum where tunes and voices sit (about 200 Hz to 4.5 kHz). */
    private val tuneFrom = max(10, (200.0 * FRAME / sampleRate).toInt())
    private val tuneTo = min(FRAME / 2 - 12, (4500.0 * FRAME / sampleRate).toInt())
    private val mag = FloatArray(FRAME / 2)
    private val magSum = FloatArray(FRAME / 2 + 1)
    private val logHistory = Array(LAG + 1) { FloatArray(FRAME / 2) }
    private val lnFrom = ln(tuneFrom.toFloat())
    private val lnSpan = max(0.1f, ln(tuneTo.toFloat()) - ln(tuneFrom.toFloat()))

    init {
        // Bands are spaced like piano keys (evenly in pitch) from 60 Hz to 10 kHz.
        val lo = 60.0
        val hi = min(10000.0, sampleRate / 2.0 * 0.95)
        for (bin in 0 until FRAME / 2) {
            val hz = bin * sampleRate.toDouble() / FRAME
            bandOfBin[bin] = if (hz < lo || hz > hi) -1
            else min(BANDS - 1, (ln(hz / lo) / ln(hi / lo) * BANDS).toInt())
        }
        fun bandAt(hz: Double) = (ln(hz / lo) / ln(hi / lo) * BANDS).toInt().coerceIn(0, BANDS - 1)
        lowBands = bandAt(160.0)
    }

    fun feed(samples: FloatArray, count: Int) {
        for (i in 0 until count) {
            // Slide the newest sample in.
            if (filled < FRAME) ring[filled++] = samples[i]
            else {
                System.arraycopy(ring, 1, ring, 0, FRAME - 1)
                ring[FRAME - 1] = samples[i]
            }
            sinceHop++
            if (filled == FRAME && sinceHop >= HOP) {
                sinceHop = 0
                frame()
            }
        }
    }

    private fun frame() {
        for (i in 0 until FRAME) {
            re[i] = ring[i] * window[i]
            im[i] = 0f
        }
        Fft.transform(re, im)
        val cur = history[frames % (LAG + 1)]
        java.util.Arrays.fill(cur, 0f)
        val curLog = logHistory[frames % (LAG + 1)]
        magSum[0] = 0f
        for (bin in 0 until FRAME / 2) {
            val m = sqrt(re[bin] * re[bin] + im[bin] * im[bin])
            mag[bin] = m
            magSum[bin + 1] = magSum[bin] + m
            curLog[bin] = ln(1f + 0.5f * m)
            val b = bandOfBin[bin]
            if (b >= 0 && bin > 0) cur[b] += m
        }
        var total = 0f
        for (b in 0 until BANDS) {
            cur[b] = ln(1f + 0.5f * cur[b])
            total += cur[b]
        }
        if (frames == energy.size) {
            for (p in 0 until 3) {
                flux[p] = flux[p].copyOf(frames * 2)
                bright[p] = bright[p].copyOf(frames * 2)
            }
            energy = energy.copyOf(frames * 2)
        }
        var rise = 0f
        var weighted = 0f
        var beat = 0f
        var tune = 0f
        var tuneWeighted = 0f
        if (frames >= LAG) {
            val old = history[(frames - LAG) % (LAG + 1)]
            for (b in 0 until BANDS) {
                diff[b] = cur[b] - old[b]
                sorted[b] = diff[b]
                if (diff[b] > 0f) {
                    rise += diff[b]
                    weighted += diff[b] * b
                }
            }
            // A drum hit makes every band jump at once; a sung or played note lifts only a few.
            // So the jump that most bands share is the "drum" share of this moment.
            java.util.Arrays.sort(sorted)
            val shared = max(0f, sorted[BANDS * 35 / 100])
            beat = shared * BANDS
            for (b in 0 until lowBands) beat += max(0f, diff[b] - shared)

            // A played or sung note shows up as a few sharp spikes in the spectrum (the note and its
            // overtones), standing far above their surroundings. Drum noise is spread out and has none.
            // So the "tune" share counts only spikes that have just risen.
            val oldLog = logHistory[(frames - LAG) % (LAG + 1)]
            for (k in tuneFrom..tuneTo) {
                val m = mag[k]
                if (m < mag[k - 1] || m < mag[k + 1]) continue
                // Average of the 16 bins around this one, leaving out the spike's own width.
                val around = (magSum[k + 11] - magSum[k + 3] + magSum[k - 2] - magSum[k - 10]) / 16f
                if (m < around * 3f) continue
                val before = max(oldLog[k], max(oldLog[k - 1], oldLog[k + 1]))
                val d = curLog[k] - before
                if (d > 0f) {
                    tune += d
                    tuneWeighted += d * ln(k.toFloat())
                }
            }
        }
        flux[0][frames] = rise
        bright[0][frames] = if (rise > 0f) weighted / rise / (BANDS - 1) else 0.5f
        flux[1][frames] = beat
        bright[1][frames] = bright[0][frames]
        flux[2][frames] = tune
        bright[2][frames] = if (tune > 0f) (tuneWeighted / tune - lnFrom) / lnSpan else 0.5f
        energy[frames] = total
        frames++
    }

    fun finish() = Analysis(
        HOP * 1000f / sampleRate,
        Array(3) { flux[it].copyOf(frames) }, Array(3) { bright[it].copyOf(frames) }, energy.copyOf(frames)
    )
}

object Fft {
    /** In-place FFT; the length must be a power of two. */
    fun transform(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * Math.PI / len
            val wr = cos(ang).toFloat()
            val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f
                var ci = 0f
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val nr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = nr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
