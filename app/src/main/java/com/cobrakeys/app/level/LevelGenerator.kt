package com.cobrakeys.app.level

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One tile: when it should be tapped (ms into the song), which lane, and how long to hold (0 = tap).
 * A slide starts in [lane] and is dragged to lane [to] over its [hold]; for every other tile [to] is [lane].
 */
class Note(val t: Int, val lane: Int, val hold: Int, val to: Int = lane)

enum class Difficulty(val label: String) { EASY("Easy"), NORMAL("Normal"), HARD("Hard"), EXPERT("Expert") }

/** Turns what the analyzer heard into tiles. */
object LevelGenerator {
    const val LANES = 4

    /** A new sound the analyzer found. */
    private class Hit(val frame: Int, val strength: Float, val bright: Float)

    /** Beats per minute, or 0 when the song has no steady beat to find. */
    fun tempo(a: Analysis): Float {
        val n = a.size
        if (n < 400) return 0f
        val env = a.flux[0]
        val speeds = FloatArray(281) { 60f + it * 0.5f }
        val fit = DoubleArray(speeds.size) { c ->
            val lag = 60000f / speeds[c] / a.hopMs
            var sum = 0.0
            var i = 0
            val step = 2
            while (i + lag * 2 < n) {
                sum += env[i] * (env[(i + lag).toInt()] + 0.5f * env[(i + lag * 2).toInt()])
                i += step
            }
            sum
        }
        val threes = inThrees(a, env, 0, n, 2, speeds, fit)
        var best = 0f
        var bestScore = 0.0
        for (c in speeds.indices) {
            if (threes[c]) continue
            // Most songs sit near 120 beats a minute, so a tie goes to the speed nearer that.
            val octaves = ln(speeds[c] / 120.0) / ln(2.0)
            val score = fit[c] * exp(-0.5 * (octaves / 0.7) * (octaves / 0.7))
            if (score > bestScore) {
                bestScore = score
                best = speeds[c]
            }
        }
        return best
    }

    /**
     * Which of [speeds] are no beat at all, but two thirds of the real one. Fast music with off-beat
     * drums (drum and bass, say) repeats well every beat and a half too, and since that speed lies nearer
     * 120 it used to win; every line then fell across the music and most tiles sat on thirds of a beat.
     * Such a speed gives itself away twice over. The music echoes more strongly a third and two thirds of
     * the way to its next beat than halfway (real beats split in two and four far more than in three), and
     * the speed one and a half times as fast, or half of that, fits about as well ([fit], at least four
     * fifths). A true shuffle or six-eight passes: nothing at one and a half times its speed fits it nearly
     * as well. [from], [to] and [step] say which part of [env] was measured, and how coarsely.
     */
    private fun inThrees(a: Analysis, env: FloatArray, from: Int, to: Int, step: Int, speeds: FloatArray, fit: DoubleArray): BooleanArray {
        /** How strongly the music comes back after a wait of [lag] steps. */
        fun echo(lag: Float): Double {
            var sum = 0.0
            var i = from
            while (i + lag < to) { sum += env[i] * env[(i + lag).toInt()]; i += step }
            return sum
        }
        return BooleanArray(speeds.size) { c ->
            // The best fit among the speeds one and a half times as fast, and half of that.
            var other = 0.0
            for (k in speeds.indices) {
                val ratio = speeds[k] / speeds[c]
                if (abs(ratio - 1.5f) <= 0.04f || abs(ratio - 0.75f) <= 0.02f) other = max(other, fit[k])
            }
            if (other < fit[c] * 0.8) false else {
                val lag = 60000f / speeds[c] / a.hopMs
                val half = echo(lag / 2)
                half < echo(lag / 3) && half < echo(lag * 2 / 3)
            }
        }
    }

    /**
     * The length of a beat at every step of the song, in analysis steps. Songs change speed (some a great
     * deal), so the speed is measured in overlapping eight-second stretches, and the run of speeds is chosen
     * that fits every stretch well without leaping about from one stretch to the next.
     */
    private fun beatLengths(a: Analysis, env: FloatArray, overall: Float): FloatArray {
        val n = a.size
        val whole = 60000f / overall / a.hopMs
        val win = (8000f / a.hopMs).toInt()
        val hopW = (2000f / a.hopMs).toInt()
        if (n < win * 2) return FloatArray(n) { whole }
        val starts = ArrayList<Int>()
        var s0 = 0
        while (s0 + win <= n) { starts += s0; s0 += hopW }
        val speeds = FloatArray(141) { 60f + it }
        val fit = DoubleArray(speeds.size)
        val score = Array(starts.size) { w ->
            val from = starts[w]
            val row = FloatArray(speeds.size)
            var top = 1e-9f
            for (c in speeds.indices) {
                val lag = 60000f / speeds[c] / a.hopMs
                var sum = 0.0
                var i = from
                while (i + lag * 2 < from + win) {
                    sum += env[i] * (env[(i + lag).toInt()] + 0.5f * env[(i + lag * 2).toInt()])
                    i++
                }
                fit[c] = sum
            }
            // A speed that is two thirds of the real one is struck out, in each stretch as for the whole song.
            val threes = inThrees(a, env, from, from + win, 1, speeds, fit)
            for (c in speeds.indices) {
                // The same leaning as for the whole song: a tie goes to the speed nearer 120.
                val octaves = ln(speeds[c] / 120.0) / ln(2.0)
                row[c] = if (threes[c]) 0f else (fit[c] * exp(-0.5 * (octaves / 0.7) * (octaves / 0.7))).toFloat()
                if (row[c] > top) top = row[c]
            }
            for (c in row.indices) row[c] /= top
            row
        }
        // The best run of speeds: each stretch's own fit, less a charge for changing speed between stretches.
        val best = Array(starts.size) { FloatArray(speeds.size) }
        val back = Array(starts.size) { IntArray(speeds.size) }
        val logs = FloatArray(speeds.size) { (ln(speeds[it].toDouble()) / ln(2.0)).toFloat() }
        for (c in speeds.indices) best[0][c] = score[0][c]
        for (w in 1 until starts.size) {
            for (c in speeds.indices) {
                var top = Float.NEGATIVE_INFINITY
                var at = 0
                for (p in speeds.indices) {
                    val jump = logs[c] - logs[p]
                    val v = best[w - 1][p] - 6f * jump * jump
                    if (v > top) { top = v; at = p }
                }
                best[w][c] = score[w][c] + top
                back[w][c] = at
            }
        }
        val pick = IntArray(starts.size)
        var c = 0
        for (k in speeds.indices) if (best[starts.size - 1][k] > best[starts.size - 1][c]) c = k
        for (w in starts.size - 1 downTo 0) { pick[w] = c; c = back[w][c] }
        // Between the middles of two stretches the beat length slides evenly from one to the other.
        val length = FloatArray(starts.size) { 60000f / speeds[pick[it]] / a.hopMs }
        return FloatArray(n) { i ->
            val x = (i - win / 2f) / hopW
            val w0 = x.toInt().coerceIn(0, starts.size - 1)
            val w1 = (w0 + 1).coerceAtMost(starts.size - 1)
            val f = (x - w0).coerceIn(0f, 1f)
            length[w0] * (1 - f) + length[w1] * f
        }
    }

    /**
     * When each beat of the song falls, in ms. The beats follow the music itself, so a song that speeds
     * up or slows down a little is still followed. Empty when the song has no steady beat to hold on to.
     */
    fun beats(a: Analysis): FloatArray {
        val bpm = tempo(a)
        val n = a.size
        if (bpm <= 0f) return FloatArray(0)
        val hop = a.hopMs
        val period = 60000f / bpm / hop          // one beat, in analysis steps
        val raw = a.flux[0]
        val e = FloatArray(n)
        var mean = 0.0
        for (i in 0 until n) {
            e[i] = 0.25f * raw[max(0, i - 1)] + 0.5f * raw[i] + 0.25f * raw[min(n - 1, i + 1)]
            mean += e[i]
        }
        mean /= n
        var spread = 0.0
        for (v in e) spread += (v - mean) * (v - mean)
        spread = sqrt(spread / n)
        if (spread <= 0.0) return FloatArray(0)
        for (i in 0 until n) e[i] = (e[i] / spread).toFloat()

        // Walk through the song finding the chain of beats that lands on the most new sounds while
        // staying evenly spaced (each beat may come a little sooner or later than the last, at a cost).
        val lengths = beatLengths(a, raw, bpm)
        val longest = lengths.max()
        val hi = (longest * 2).roundToInt()
        val logOf = FloatArray(hi + 2) { if (it == 0) 0f else ln(it.toFloat()) }
        val total = FloatArray(n)
        val from = IntArray(n)
        for (i in 0 until n) {
            var best = Float.NEGATIVE_INFINITY
            var at = -1
            val here = lengths[i]
            val logHere = ln(here)
            var d = max(1, (here / 2).roundToInt())
            val far = min(hi, (here * 2).roundToInt())
            while (d <= far && i - d >= 0) {
                val x = logOf[d] - logHere
                val v = total[i - d] - 100f * x * x
                if (v > best) { best = v; at = i - d }
                d++
            }
            total[i] = e[i] + if (at >= 0) best else 0f
            from[i] = at
        }
        var end = n - 1
        for (i in max(0, n - (lengths[n - 1] * 2).roundToInt()) until n) if (total[i] > total[end]) end = i
        val chain = ArrayList<Int>()
        var i = end
        while (i >= 0) { chain += i; i = from[i] }
        chain.reverse()
        val m = chain.size
        if (m < 8) return FloatArray(0)

        // Is there really a beat? The music should do far more on the beats than in between.
        var onBeat = 0.0
        for (b in chain) onBeat += max(e[b], max(e[max(0, b - 1)], e[min(n - 1, b + 1)]))
        if (onBeat / m < 1.6 * (mean / spread)) return FloatArray(0)

        // Each beat was found to the nearest step (about a hundredth of a second). Drawing a straight
        // line through the few beats around it gives its time more finely, and steadier.
        val halfFrameMs = hop * AudioAnalyzer.FRAME / AudioAnalyzer.HOP / 2f
        return FloatArray(m) { k ->
            val a0 = max(0, k - 4)
            val b0 = min(m - 1, k + 4)
            val c = b0 - a0 + 1
            var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
            for (j in a0..b0) { sx += j; sy += chain[j]; sxx += j.toDouble() * j; sxy += j.toDouble() * chain[j] }
            val slope = (c * sxy - sx * sy) / (c * sxx - sx * sx)
            val frame = (sy - slope * sx) / c + slope * k
            (frame * hop + halfFrameMs).toFloat()
        }
    }

    /**
     * The song's time signature, as far as tiles and lines need it: how many beats make a bar (3 or 4) and
     * which beat (its number in [beats], below the bar length) starts one. Found from where the song leans:
     * the first beat of a bar is, on average, hit harder than the rest. Four when the song gives no clear answer.
     */
    fun bar(a: Analysis, beats: FloatArray): IntArray {
        if (beats.size < 24) return intArrayOf(4, 0)
        val all = a.flux[Part.ALL.ordinal]
        val low = a.flux[Part.BEAT.ordinal]
        val accent = FloatArray(beats.size) { k ->
            val frame = (beats[k] / a.hopMs).toInt()
            var v = 0f
            for (i in max(0, frame - 3)..min(a.size - 1, frame + 3)) v = max(v, all[i] + low[i])
            v
        }
        val mean = max(1e-9f, accent.average().toFloat())
        fun lean(n: Int): Pair<Float, Int> {
            var best = 0f
            var at = 0
            for (p in 0 until n) {
                var sum = 0f
                var c = 0
                var k = p
                while (k < accent.size) { sum += accent[k]; c++; k += n }
                val v = sum / c / mean
                if (v > best) { best = v; at = p }
            }
            return best to at
        }
        val three = lean(3)
        val four = lean(4)
        return if (three.first > four.first * 1.1f && three.first > 1.15f) intArrayOf(3, three.second) else intArrayOf(4, four.second)
    }

    /** The even step (a beat, or one of the three steps between two beats) nearest to [t], and the step's length; null without beats. */
    private fun tickNear(t: Float, beats: FloatArray): FloatArray? {
        val m = beats.size
        if (m < 2) return null
        var k = beats.binarySearch(t)
        if (k < 0) k = -k - 2
        val start: Float
        val step: Float
        if (k < 0) { step = (beats[1] - beats[0]) / 4f; start = beats[0] }
        else if (k >= m - 1) { step = (beats[m - 1] - beats[m - 2]) / 4f; start = beats[m - 1] }
        else { step = (beats[k + 1] - beats[k]) / 4f; start = beats[k] }
        if (step <= 0f) return null
        return floatArrayOf(start + ((t - start) / step).roundToInt() * step, step)
    }

    /**
     * Moves a tile onto the song's beat when it is already close to it: onto the beat itself or one of the
     * three even steps between two beats. A sound that sits clearly off those steps (a triplet, a swung
     * note, a singer coming in late) is left exactly where it was heard.
     */
    fun onBeat(t: Int, beats: FloatArray): Int {
        val m = beats.size
        if (m < 2) return t
        var k = beats.binarySearch(t.toFloat())
        if (k < 0) k = -k - 2                     // the beat at or before t
        val start: Float
        val step: Float
        if (k < 0) { step = (beats[1] - beats[0]) / 4f; start = beats[0] }
        else if (k >= m - 1) { step = (beats[m - 1] - beats[m - 2]) / 4f; start = beats[m - 1] }
        else { step = (beats[k + 1] - beats[k]) / 4f; start = beats[k] }
        if (step <= 0f) return t
        val tick = start + ((t - start) / step).roundToInt() * step
        return if (abs(tick - t) <= min(35f, step * 0.3f)) max(0, tick.roundToInt()) else t
    }

    /**
     * Where [t] sits in its beat: 0 on the beat, 2 halfway between two beats, 1 or 3 on the quarter steps;
     * -1 when it is not close to any of them, or the song has no steady beat.
     */
    fun stepOf(t: Int, beats: FloatArray): Int {
        val m = beats.size
        if (m < 2) return -1
        var k = beats.binarySearch(t.toFloat())
        if (k < 0) k = -k - 2
        val start: Float
        val step: Float
        if (k < 0) { step = (beats[1] - beats[0]) / 4f; start = beats[0] }
        else if (k >= m - 1) { step = (beats[m - 1] - beats[m - 2]) / 4f; start = beats[m - 1] }
        else { step = (beats[k + 1] - beats[k]) / 4f; start = beats[k] }
        if (step <= 0f) return -1
        val index = ((t - start) / step).roundToInt()
        if (abs(start + index * step - t) > min(35f, step * 0.3f)) return -1
        return ((index % 4) + 4) % 4
    }

    /**
     * Which quarter-of-a-beat step [t] sits on, counted from the song's first beat (step 0, 4, 8... are beats);
     * -1 when it is not close to a step, comes before the first beat, or the song has no steady beat.
     */
    fun gridPos(t: Int, beats: FloatArray): Int {
        val m = beats.size
        if (m < 2) return -1
        var k = beats.binarySearch(t.toFloat())
        if (k < 0) k = -k - 2
        if (k < 0) k = 0
        if (k > m - 2) k = m - 2
        val step = (beats[k + 1] - beats[k]) / 4f
        if (step <= 0f) return -1
        val index = ((t - beats[k]) / step).roundToInt()
        if (abs(beats[k] + index * step - t) > min(35f, step * 0.3f)) return -1
        val pos = k * 4 + index
        return if (pos < 0) -1 else pos
    }

    /**
     * [a] is what was heard in the sound the tiles should follow. For one instrument split off by the PC
     * helper, that is the instrument alone: pass [stem] (its name) and the whole song as [whole], whose
     * beat sets how close together tiles may be.
     */
    fun generate(
        a: Analysis, difficulty: Difficulty, durationMs: Int, part: Part = Part.ALL,
        stem: String? = null, whole: Analysis = a,
    ): List<Note> {
        val n = a.size
        if (n < 20) return emptyList()
        val hop = a.hopMs

        // Smooth a little, then compare each moment with the half second around it.
        val raw = a.flux[part.ordinal]
        // Lanes go by pitch. For a split-off instrument that plays notes, the pitch of the note itself is
        // used where one was heard; drums go by how bright the hit was (kick left, cymbals right).
        // (The drums-and-bass part is as bright as the whole: its own slot in [Analysis.bright] holds [Analysis.ring].)
        val brightness = if (stem == null || stem == "drums") a.bright[if (part == Part.MELODY) 2 else 0]
        else FloatArray(n) { if (a.flux[2][it] > 0f) a.bright[2][it] else a.bright[0][it] }
        val env = FloatArray(n)
        for (i in 0 until n) {
            val p = raw[max(0, i - 1)]
            val q = raw[min(n - 1, i + 1)]
            env[i] = 0.25f * p + 0.5f * raw[i] + 0.25f * q
        }
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + env[i]
        val globalMean = (prefix[n] / n).toFloat()
        val half = max(4, (350f / hop).toInt())

        // Expert also takes the quieter sounds the other levels pass over.
        // Hard takes some of them too.
        val clear = when (difficulty) { Difficulty.EXPERT -> 1.03f; Difficulty.HARD -> 1.09f; else -> 1.15f }
        val loud = when (difficulty) { Difficulty.EXPERT -> 0.06f; Difficulty.HARD -> 0.13f; else -> 0.2f }
        // Near-silence (the fade at the very end, the hiss before the song starts) gets no tiles: a sound
        // only counts where the music is at least a twentieth as loud as it usually is.
        val loudness = a.energy.sorted()[n / 2]
        val hits = ArrayList<Hit>()
        for (i in 3 until n - 3) {
            val v = env[i]
            if (v <= 0f) continue
            if (a.energy[min(n - 1, i + 2)] < loudness * 0.05f) continue
            if (v < env[i - 1] || v < env[i - 2] || v < env[i - 3]) continue
            if (v <= env[i + 1] || v < env[i + 2] || v < env[i + 3]) continue
            val lo = max(0, i - half)
            val hi = min(n, i + half + 1)
            val local = ((prefix[hi] - prefix[lo]) / (hi - lo)).toFloat()
            if (v > local * clear + globalMean * loud) hits += Hit(i, v - local, brightness[i])
        }
        if (hits.isEmpty()) return emptyList()

        // A note that is struck makes the music louder for a moment. A sound that is only ringing on and dying
        // away (the last chord of a song, a long held note) wavers as it fades, and that wavering can look like
        // new notes; but the music hardly gets louder with it. So a faint "new sound" during which the
        // music does not clearly get louder is no note, and gets no tile.
        if (hits.size >= 8) {
            val typical = hits.map { it.strength }.sorted()[hits.size / 2]
            hits.removeAll { h ->
                var before = 0f
                for (i in max(0, h.frame - 6)..max(0, h.frame - 2)) before = max(before, a.energy[i])
                var after = 0f
                for (i in h.frame..min(n - 1, h.frame + 4)) after = max(after, a.energy[i])
                var recent = 0f
                for (i in max(0, h.frame - (3000f / hop).toInt())..max(0, h.frame - 2)) recent = max(recent, a.energy[i])
                // Faint (under a quarter of a usual note), and the music grew by less than half, or by little
                // next to how loud it was in the last three seconds: wavering, not a note.
                h.strength < typical * 0.25f && (after < before * 1.5f || after - before < recent * 0.2f)
            }
        }

        // When following one part of the music, faint traces of the other parts are left out:
        // only sounds at least a third as strong as that part's typical clear note count.
        if ((part != Part.ALL || stem != null) && hits.size >= 8) {
            val byStrength = hits.map { it.strength }.sorted()
            val floor = byStrength[byStrength.size * 3 / 4] * 0.33f
            hits.removeAll { it.strength < floor }
        }

        // How close together tiles may be: wider apart on Easy, tighter on Hard, in step with the beat.
        val bpm = tempo(whole)
        val beat = if (bpm > 0f) 60000f / bpm else 500f
        val minGap = when (difficulty) {
            Difficulty.EASY -> (beat * 0.9f).coerceIn(380f, 620f)
            Difficulty.NORMAL -> (beat * 0.45f).coerceIn(210f, 330f)
            Difficulty.HARD -> (beat * 0.19f).coerceIn(100f, 150f)
            Difficulty.EXPERT -> (beat * 0.11f).coerceIn(60f, 90f)
        }
        val gapFrames = minGap / hop

        // Each step looks at a short stretch of sound; its time is the middle of that stretch.
        // (Checked against a click track in the tests: tiles land within a few ms of the real note.)
        val halfFrameMs = hop * AudioAnalyzer.FRAME / AudioAnalyzer.HOP / 2f
        fun timeOf(frame: Int) = (frame * hop + halfFrameMs).toInt()
        val grid = beats(whole)
        val barLen = bar(whole, grid)[0]

        // Easy and Normal follow the backbone of the song. A sound on the beat counts for much more than
        // an equally loud one between beats, so Easy walks the main beat and Normal adds the half beats,
        // and only a clearly bigger sound off the beat pushes its way in. Hard and Expert take whatever is loudest.
        val weights = when (difficulty) {
            Difficulty.EASY -> floatArrayOf(1f, 0.22f, 0.45f, 0.22f, 0.22f)
            Difficulty.NORMAL -> floatArrayOf(1f, 0.4f, 0.85f, 0.4f, 0.4f)
            else -> null
        }
        fun weight(h: Hit): Float {
            if (weights == null || grid.size < 2) return h.strength
            val step = stepOf(timeOf(h.frame), grid)
            return h.strength * weights[if (step < 0) 4 else step]
        }

        // Most important sounds first; a lesser one only gets a tile if it is far enough from the rest.
        val taken = BooleanArray(n)
        val chosen = ArrayList<Hit>()
        for (h in hits.sortedByDescending { weight(it) }) {
            val lo = max(0, (h.frame - gapFrames).toInt())
            val hi = min(n - 1, (h.frame + gapFrames).toInt())
            var free = true
            for (i in lo..hi) if (taken[i]) { free = false; break }
            if (free) {
                taken[h.frame] = true
                chosen += h
            }
        }
        chosen.sortBy { it.frame }

        // Tiles that are close to the beat are put exactly on it, so a Perfect is in time with the music.
        // Only where the beat lines are proven, though: the sounds around a tile must themselves sit tightly on
        // the lines. Where they don't (the song wanders, or the beat was misjudged there), the tile stays
        // exactly where its sound was heard, so no tile is ever dragged away from the music.
        val heard = IntArray(hits.size) { timeOf(hits[it].frame) }
        val miss = FloatArray(hits.size) { val tick = tickNear(heard[it].toFloat(), grid); if (tick == null) Float.NaN else heard[it] - tick[0] }
        var winLo = 0
        var winHi = 0
        val near = ArrayList<Float>()
        val times = IntArray(chosen.size) { c ->
            val t = max(0, timeOf(chosen[c].frame))
            while (winLo < heard.size && heard[winLo] < t - 1200) winLo++
            while (winHi < heard.size && heard[winHi] <= t + 1200) winHi++
            near.clear()
            for (j in winLo until winHi) if (!miss[j].isNaN()) near += miss[j]
            var out = t
            if (near.size >= 4) {
                near.sort()
                val lean = near[near.size / 2]
                val spread = near.map { abs(it - lean) }.sorted()[near.size / 2]
                // (Sounds are timed to the nearest 12 ms step, so a spread up to 9 ms is what a perfect fit looks like.)
                if (spread <= 9f && abs(lean) <= 15f) {
                    val tick = tickNear(t - lean, grid)
                    if (tick != null) {
                        val on = tick[0] + lean
                        if (abs(on - t) <= min(35f, tick[1] * 0.3f)) out = max(0, on.roundToInt())
                    }
                }
            }
            out
        }
        val strengths = chosen.map { it.strength }.sorted()
        // ---- First pass: a lane and a length for every tile.
        val count = chosen.indices.firstOrNull { times[it] > durationMs - 150 } ?: chosen.size
        if (count == 0) return emptyList()
        val lanes = IntArray(count)
        val holds = IntArray(count)
        // On Expert, a big note that rings on is held even while much smaller sounds pass (they go to the
        // other hand). "Big" is at least as strong as most tiles.
        val big = strengths[(strengths.size * 0.6f).toInt().coerceAtMost(strengths.size - 1)]
        var prevLane = -1
        var prevBright = 0.5f
        var prevTime = -100000
        for (i in 0 until count) {
            val h = chosen[i]
            val t = times[i]

            // Lower sounds lean left, higher sounds lean right, compared with the notes around this one.
            val lo = max(0, i - 6)
            val hi = min(chosen.size - 1, i + 6)
            var below = 0f
            for (k in lo..hi) {
                if (chosen[k].bright < h.bright) below += 1f
                else if (chosen[k].bright == h.bright) below += 0.5f
            }
            var lane = min(LANES - 1, (below / (hi - lo + 1) * LANES).toInt())
            if (lane == prevLane && t - prevTime < 450) {
                val up = if (h.bright == prevBright) (i % 2 == 0) else h.bright > prevBright
                lane += if (up) 1 else -1
                if (lane < 0) lane = 1
                if (lane >= LANES) lane = LANES - 2
            }
            lanes[i] = lane

            // A long note that keeps ringing becomes a hold tile.
            fun rings(gap: Int): Boolean {
                val from = h.frame + (120f / hop).toInt()
                val to = min(n - 1, h.frame + ((gap - 200) / hop).toInt())
                if (to <= from) return false
                var sum = 0f
                for (k in from..to) sum += a.energy[k]
                return sum / (to - from + 1) / max(0.001f, a.energy[min(n - 1, h.frame + 2)]) > 0.72f
            }
            /**
             * How long the note that starts at this hit goes on sounding, in ms: the longest of the notes the
             * analyzer followed from the steps around the hit. -1 when the analysis is an old one that followed none.
             */
            fun lasts(): Int {
                var end = -1
                for (x in max(0, h.frame - 1)..min(n - 1, h.frame + 2)) {
                    if (a.ring[x] < 0f) end = max(end, x + (-a.ring[x]).toInt() - 1)
                }
                return if (end < 0) -1 else ((end - h.frame) * hop).toInt()
            }
            val next = if (i + 1 < chosen.size) times[i + 1] else durationMs
            val gap = next - t
            if (gap >= max(700f, minGap * 1.6f) && rings(gap)) {
                // Where a note was followed for 400 ms or more, the hold ends where that note stops, when that is
                // before the next tile. Where none was (a drum hit, say) the hold keeps the length of the gap.
                var length = min(gap - 300, 2400)
                val sounded = lasts()
                if (sounded >= 400 && sounded < length) length = sounded
                holds[i] = length
            } else if (h.strength >= big && a.flux[2][h.frame] > 0f) {
                // Every difficulty, the harder the more (an easier one wants the note to ring for longer before
                // it makes a hold of it): a sung or played note (not a drum) that rings on. It is held until the next big sound
                // (one as strong as most tiles, or one that makes the music clearly louder) or until it has
                // faded to half, whichever comes first. Small sounds on the way are left for the other hand.
                var k = i + 1
                while (k < chosen.size) {
                    val f = chosen[k].frame
                    if (chosen[k].strength >= big) break
                    if (a.energy[min(n - 1, f + 2)] > 1.3f * a.energy[max(0, f - 2)]) break
                    k++
                }
                val until = if (k < chosen.size) times[k] else durationMs
                val start = a.energy[min(n - 1, h.frame + 2)]
                var f = h.frame + (120f / hop).toInt()
                while (f < n && a.energy[f] >= 0.5f * start) f++
                val rang = ((f - h.frame) * hop).toInt()
                // Below Expert the hold also ends before the next tile, so it never pushes one out of its place.
                val room = if (difficulty == Difficulty.EXPERT) until else min(until, next)
                var length = min(min(room - t - 250, rang), 2400)
                val atLeast = when (difficulty) { Difficulty.EXPERT -> 350; Difficulty.HARD -> 500; Difficulty.NORMAL -> 700; Difficulty.EASY -> 900 }
                // Better, where a note was followed for 400 ms or more: until that note stops, if that still makes a hold.
                val sounded = lasts()
                if (sounded >= 400) {
                    val truer = min(min(room - t - 250, sounded), 2400)
                    if (truer >= atLeast) length = truer
                }
                if (length >= atLeast) holds[i] = length
            }

            prevLane = lane
            prevBright = h.bright
            prevTime = t
        }

        // ---- A part of the song that comes round again gets the same keys again.
        // Each beat looks back for the first earlier beat that sat in the same surroundings: the beat before
        // it and the two after it have tiles on the same quarter steps, sounding alike (low or high) step for
        // step. It then takes that beat's lanes. Where a part changes (the last beat before a new section)
        // the wide view finds nothing, so a narrower one is tried: this beat and one neighbour.
        if (grid.size >= 8) {
            val ranked = (0 until count).map { chosen[it].bright }.sorted()
            val level = IntArray(count) { i ->              // 0 = among the lowest quarter of sounds ... 3 = highest
                var pos = ranked.binarySearch(chosen[i].bright)
                if (pos < 0) pos = -pos - 1
                (pos * 4 / max(1, ranked.size)).coerceIn(0, 3)
            }
            var steps = 0
            for (i in 0 until count) steps = max(steps, gridPos(times[i], grid) + 1)
            val beatCount = (steps + 3) / 4
            val at = IntArray((beatCount + 4) * 4) { -1 }   // for each quarter step of the song, the tile on it or -1
            for (i in 0 until count) {
                val pos = gridPos(times[i], grid)
                if (pos >= 0 && at[pos] < 0) at[pos] = i
            }
            /** Do the [length] beats from beat [x] look like the [length] beats from beat [y]? */
            fun alike(x: Int, y: Int, length: Int): Boolean {
                if (x < 0 || y < 0) return false
                var both = 0; var either = 0; var near = 0; var same = 0
                for (st in 0 until length * 4) {
                    val p = at[x * 4 + st]; val q = at[y * 4 + st]
                    if (p >= 0 || q >= 0) either++
                    if (p >= 0 && q >= 0) {
                        both++
                        val d = abs(level[p] - level[q])
                        if (d <= 1) near++
                        if (d == 0) same++
                    }
                }
                return both >= 2 && both >= either * 0.8f && near >= both * 0.85f && same >= both * 0.6f
            }
            // (first beat of the view relative to this beat, how many beats it covers), widest first
            val views = arrayOf(intArrayOf(-1, 4), intArrayOf(0, 2), intArrayOf(-1, 2))
            for (beatNo in 1 until beatCount) {
                var from = -1
                for (view in views) {
                    // Only beats a whole number of bars back are looked at (music repeats bar on bar), which
                    // also keeps a bar's own beats free to differ from each other.
                    var old = beatNo % barLen
                    while (old < beatNo) {
                        if (alike(beatNo + view[0], old + view[0], view[1])) { from = old; break }
                        old += barLen
                    }
                    if (from >= 0) break
                }
                if (from < 0) continue
                for (st in 0 until 4) {
                    val p = at[beatNo * 4 + st]; val q = at[from * 4 + st]
                    if (p >= 0 && q >= 0) lanes[p] = lanes[q]
                }
            }
        }

        // ---- One hand per tile, and the rule that keeps holds playable: a tile that comes while a hold or a
        // slide is down is never on the same pair of lanes (left 0-1, right 2-3) as it.
        val notes = ArrayList<Note>(count + 16)
        val busyUntil = IntArray(2) { Int.MIN_VALUE }       // per hand (left lanes 0-1, right lanes 2-3)

        // ---- Slides. They are found on Expert, whose tiles are close enough together to show a run; the other
        // difficulties take some of Expert's slides (see the end of generate). A quick run of notes climbing or falling in pitch (a scale run, a sweep
        // down the keys) becomes one tile that is dragged the way the music moves: up is left to right. A short
        // run is a slide across one hand's two lanes; a long one sweeps the whole way across.
        val slideEnd = IntArray(count) { -1 }      // on a run's first tile: its last tile
        val slideUp = BooleanArray(count)
        val slideFull = BooleanArray(count)
        var lastSlideAt = -100000
        if (difficulty == Difficulty.EXPERT) {
            var s0 = 0
            while (s0 < count - 2) {
                // As far as the notes keep coming quickly and keep moving one way in pitch.
                var e = s0
                var dir = 0
                while (e + 1 < count && holds[e] == 0 && holds[e + 1] == 0 && times[e + 1] - times[e] in 1..170 && times[e + 1] - times[s0] <= 1000) {
                    val step = chosen[e + 1].bright - chosen[e].bright
                    val way = if (step > 0.004f) 1 else if (step < -0.004f) -1 else 0
                    if (way == 0 || (dir != 0 && way != dir)) break
                    dir = way
                    e++
                }
                val n = e - s0 + 1
                val length = times[e] - times[s0]
                val climb = abs(chosen[e].bright - chosen[s0].bright)
                // Slides are kept rare: at least eight seconds from the start of one to the start of the next.
                if (n >= 3 && length >= 180 && climb >= 0.04f && times[s0] - lastSlideAt >= 8000) {
                    lastSlideAt = times[s0]
                    slideEnd[s0] = e
                    slideUp[s0] = dir > 0
                    slideFull[s0] = n >= 5 && length >= 400
                    s0 = e + 1
                } else s0++
            }
        }

        var i = -1
        while (++i < count) {
            val t = times[i]
            if (slideEnd[i] >= 0) {
                val e = slideEnd[i]
                val length = times[e] - t
                if (slideFull[i]) {
                    // A sweep takes both hands' lanes: nothing else is down while it lasts.
                    if (busyUntil[0] <= t && busyUntil[1] <= t) {
                        notes += Note(t, if (slideUp[i]) 0 else LANES - 1, length, if (slideUp[i]) LANES - 1 else 0)
                        busyUntil[0] = t + length + 120
                        busyUntil[1] = t + length + 120
                        i = e
                        continue
                    }
                } else {
                    var hand = lanes[i] / 2
                    if (busyUntil[hand] > t) hand = 1 - hand
                    if (busyUntil[hand] <= t) {
                        val low = hand * 2
                        notes += Note(t, if (slideUp[i]) low else low + 1, length, if (slideUp[i]) low + 1 else low)
                        busyUntil[hand] = t + length + 120
                        // Only the run's first note is used up: the rest stay as taps, which the busy hand hands
                        // to the other one. So a short slide is one hand sliding while the other keeps tapping
                        // the run, which is more to do than tapping it, not less.
                        continue
                    }
                }
            }
            var lane = lanes[i]
            var hold = holds[i]
            if (busyUntil[lane / 2] > t) lane = (lane + 2) % LANES          // that hand is holding: use the other
            if (busyUntil[lane / 2] > t) continue                           // both hands are holding: no tile
            val otherHand = 1 - lane / 2
            if (hold > 0 && busyUntil[otherHand] > t) hold = 0              // one hold at a time
            notes += Note(t, lane, hold)
            // A tile closer than a tenth of a second to the next one counts as "at the same time" too.
            busyUntil[lane / 2] = if (hold > 0) t + hold + 120 else t + 100

            // Two single taps never come at the same moment, on any difficulty.
        }
        if (difficulty == Difficulty.EXPERT) return notes

        // ---- The other difficulties take some of Expert's slides: Hard every second one, Normal every third,
        // Easy every fourth. A slide stands in place of the tiles that were there, with a clear gap either side.
        // It is left out where a hold is already down. On Easy a sweep across all four lanes becomes a slide
        // across one hand's two.
        val oneIn = when (difficulty) { Difficulty.HARD -> 2; Difficulty.NORMAL -> 3; else -> 4 }
        val slides = generate(a, Difficulty.EXPERT, durationMs, part, stem, whole).filter { it.to != it.lane }
        val clearMs = minGap.toInt()
        for ((k, sl) in slides.withIndex()) {
            if (k % oneIn != 0) continue
            val from = sl.t - clearMs
            val until = sl.t + sl.hold + clearMs
            if (notes.any { it.hold > 0 && it.t < until && it.t + it.hold > from }) continue
            notes.removeAll { it.t in from..until }
            notes += if (difficulty == Difficulty.EASY && abs(sl.to - sl.lane) > 1) {
                if (sl.to > sl.lane) Note(sl.t, 0, sl.hold, 1) else Note(sl.t, LANES - 1, sl.hold, LANES - 2)
            } else sl
        }
        notes.sortBy { it.t }
        return notes
    }
}