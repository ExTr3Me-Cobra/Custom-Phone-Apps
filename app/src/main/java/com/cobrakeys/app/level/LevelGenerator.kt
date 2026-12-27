package com.cobrakeys.app.level

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** One tile: when it should be tapped (ms into the song), which lane, and how long to hold (0 = tap). */
class Note(val t: Int, val lane: Int, val hold: Int)

enum class Difficulty(val label: String) { EASY("Easy"), NORMAL("Normal"), HARD("Hard") }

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
        var best = 0f
        var bestScore = 0.0
        var bpm = 60f
        while (bpm <= 200f) {
            val lag = 60000f / bpm / a.hopMs
            var sum = 0.0
            var i = 0
            val step = 2
            while (i + lag * 2 < n) {
                sum += env[i] * (env[(i + lag).toInt()] + 0.5f * env[(i + lag * 2).toInt()])
                i += step
            }
            // Most songs sit near 120 beats a minute, so a tie goes to the speed nearer that.
            val octaves = ln(bpm / 120.0) / ln(2.0)
            val score = sum * exp(-0.5 * (octaves / 0.7) * (octaves / 0.7))
            if (score > bestScore) {
                bestScore = score
                best = bpm
            }
            bpm += 0.5f
        }
        return best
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
        val brightness = if (stem == null || stem == "drums") a.bright[part.ordinal]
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

        val hits = ArrayList<Hit>()
        for (i in 3 until n - 3) {
            val v = env[i]
            if (v <= 0f) continue
            if (v < env[i - 1] || v < env[i - 2] || v < env[i - 3]) continue
            if (v <= env[i + 1] || v < env[i + 2] || v < env[i + 3]) continue
            val lo = max(0, i - half)
            val hi = min(n, i + half + 1)
            val local = ((prefix[hi] - prefix[lo]) / (hi - lo)).toFloat()
            if (v > local * 1.15f + globalMean * 0.2f) hits += Hit(i, v - local, brightness[i])
        }
        if (hits.isEmpty()) return emptyList()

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
            Difficulty.HARD -> (beat * 0.23f).coerceIn(125f, 190f)
        }
        val gapFrames = minGap / hop

        // Strongest sounds first; a weaker one only gets a tile if it is far enough from the rest.
        val taken = BooleanArray(n)
        val chosen = ArrayList<Hit>()
        for (h in hits.sortedByDescending { it.strength }) {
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

        // Each step looks at a short stretch of sound; its time is the middle of that stretch.
        // (Checked against a click track in the tests: tiles land within a few ms of the real note.)
        val halfFrameMs = hop * AudioAnalyzer.FRAME / AudioAnalyzer.HOP / 2f
        fun timeOf(frame: Int) = (frame * hop + halfFrameMs).toInt()

        val times = IntArray(chosen.size) { max(0, timeOf(chosen[it].frame)) }
        val strengths = chosen.map { it.strength }.sorted()
        val strong = strengths[(strengths.size * 0.88f).toInt().coerceAtMost(strengths.size - 1)]

        val notes = ArrayList<Note>(chosen.size + 16)
        var prevLane = -1
        var prevBright = 0.5f
        var prevTime = -100000
        for (i in chosen.indices) {
            val h = chosen[i]
            val t = times[i]
            if (t > durationMs - 150) break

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

            // A long note that keeps ringing becomes a hold tile.
            val next = if (i + 1 < chosen.size) times[i + 1] else durationMs
            val gap = next - t
            var hold = 0
            if (gap >= max(700f, minGap * 1.6f)) {
                val from = h.frame + (120f / hop).toInt()
                val to = min(n - 1, h.frame + ((gap - 200) / hop).toInt())
                if (to > from) {
                    var sum = 0f
                    for (k in from..to) sum += a.energy[k]
                    val sustain = sum / (to - from + 1) / max(0.001f, a.energy[min(n - 1, h.frame + 2)])
                    if (sustain > 0.72f) hold = min(gap - 300, 2400)
                }
            }
            notes += Note(t, lane, hold)

            // On Hard, the biggest hits get two tiles at once.
            if (difficulty == Difficulty.HARD && hold == 0 && h.strength >= strong &&
                gap >= 260 && t - prevTime >= 260
            ) notes += Note(t, (lane + 2) % LANES, 0)

            prevLane = lane
            prevBright = h.bright
            prevTime = t
        }
        return notes
    }
}
