package com.cobrakeys.app.game

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Notes taken during one play about timing: how steadily the screen was drawn, how well the game's clock
 * agreed with the music, how evenly the tiles fell, and how early or late each tap was. [report] turns
 * them into text the player can send, so timing can be tuned from real numbers.
 */
class Diag {
    // Drawing
    private var lastFrameNs = 0L
    private var frames = 0
    private var frameSum = 0.0
    private var frameMax = 0.0
    private var slow25 = 0
    private var slow50 = 0

    // Tile speed: game time gained per real second, in two-second stretches (1.000 = exactly right).
    private var winRealNs = 0L
    private var winGame = 0
    private var winSpeed = 1f
    private var rateMin = Double.MAX_VALUE
    private var rateMax = 0.0
    private var rateSum = 0.0
    private var rateN = 0
    private var backwards = 0
    private var lastGame = Int.MIN_VALUE

    // Clock against the music
    private var polls = 0
    private var exactPolls = 0
    private var gapSum = 0.0
    private var gapAbsSum = 0.0
    private var gapMax = 0.0
    private var snaps = 0
    private val starts = ArrayList<String>()
    private var afterStart: StringBuilder? = null
    private var afterStartLeft = 0

    // Touch
    private var touches = 0
    private var touchLagSum = 0.0
    private var touchLagMax = 0

    /** One drawn frame while the song plays. [game] is the game clock in ms, [speed] the music's speed. */
    fun frame(nowNs: Long, game: Int, speed: Float) {
        if (lastFrameNs != 0L) {
            val dt = (nowNs - lastFrameNs) / 1e6
            if (dt < 1000) {
                frames++
                frameSum += dt
                if (dt > frameMax) frameMax = dt
                if (dt > 25) slow25++
                if (dt > 50) slow50++
            }
        }
        lastFrameNs = nowNs
        if (lastGame != Int.MIN_VALUE && game < lastGame) backwards++
        lastGame = game
        if (winRealNs == 0L || speed != winSpeed) {
            winRealNs = nowNs; winGame = game; winSpeed = speed
        } else if (nowNs - winRealNs >= 2_000_000_000L) {
            val rate = (game - winGame) / ((nowNs - winRealNs) / 1e6) / speed
            if (rate < rateMin) rateMin = rate
            if (rate > rateMax) rateMax = rate
            rateSum += rate; rateN++
            winRealNs = nowNs; winGame = game
        }
    }

    /** The game stopped or the music restarted: the next frame starts fresh. */
    fun gap() {
        lastFrameNs = 0L
        winRealNs = 0L
        lastGame = Int.MIN_VALUE
    }

    /** "Play" was pressed, [lead] ms before the music was due. */
    fun started(lead: Int) {
        gap()
        afterStart = StringBuilder("  start ${starts.size + 1}: play pressed $lead ms early")
        afterStartLeft = 12
        starts += ""
    }

    /** How late the music turned out to be at a start (minus: early). */
    fun startMeasured(late: Double) {
        afterStart?.append(", music came ${late.roundToInt()} ms ${if (late >= 0) "late" else "early"}; clock gap then:")
    }

    /** The music player was asked where it is. [gap] = music minus game clock, in ms. */
    fun poll(gap: Double, exact: Boolean, snapped: Boolean) {
        polls++
        if (exact) exactPolls++
        if (snapped) snaps++ else {
            gapSum += gap
            gapAbsSum += abs(gap)
            if (abs(gap) > gapMax) gapMax = abs(gap)
        }
        val s = afterStart
        if (s != null && afterStartLeft > 0) {
            s.append(' ').append(gap.roundToInt())
            afterStartLeft--
            starts[starts.size - 1] = s.toString()
        }
    }

    /** A finger came down; the phone handed the touch over [lag] ms after it happened. */
    fun touch(lag: Int) {
        touches++
        touchLagSum += lag
        if (lag > touchLagMax) touchLagMax = lag
    }

    /**
     * [header] lines describe the phone, song and settings. [hits] are the engine's (tile time, ms late, judgement).
     * [offset] is the Sound timing setting the play used.
     */
    fun report(header: List<String>, hits: List<IntArray>, misses: Int, totalMs: Long, offset: Int): String {
        val out = StringBuilder("Cobra Keys timing report\n")
        for (h in header) out.append(h).append('\n')

        out.append("\nTAPS (minus = early, plus = late, in ms of song time; at 1.5x song speed divide by 1.5 for real ms)\n")
        val errs = hits.map { it[1] }
        if (errs.size < 5) out.append("  too few hits to say anything (${errs.size} hits, $misses missed)\n")
        else {
            val sorted = errs.sorted()
            val mean = errs.average()
            val median = sorted[sorted.size / 2]
            val spread = sqrt(errs.sumOf { (it - mean) * (it - mean) } / errs.size)
            out.append("  hits ${errs.size}, missed $misses\n")
            out.append("  average ${one(mean)}, middle $median, spread ${one(spread)}\n")
            out.append("  early ${errs.count { it < -15 }}, on time (within 15) ${errs.count { abs(it) <= 15 }}, late ${errs.count { it > 15 }}\n")
            out.append("  perfect ${hits.count { it[2] == 1 }}, great ${hits.count { it[2] == 2 }}, good ${hits.count { it[2] == 3 }}\n")
            val third = totalMs / 3
            for ((k, name) in listOf("first third", "middle third", "last third").withIndex()) {
                val part = hits.filter { it[0] >= k * third && (k == 2 || it[0] < (k + 1) * third) }.map { it[1] }
                if (part.isNotEmpty()) out.append("  $name of the song: average ${one(part.average())} over ${part.size} hits\n")
            }
            // Tiles with room around them show the sound's own timing; tiles in fast runs also show the player rushing.
            val byTime = hits.sortedBy { it[0] }
            val roomy = byTime.filterIndexed { i, h ->
                (i == 0 || h[0] - byTime[i - 1][0] >= 300) && (i == byTime.size - 1 || byTime[i + 1][0] - h[0] >= 300)
            }
            val fast = byTime.filter { it !in roomy }
            for ((label, group) in listOf("tiles with room (300 ms clear either side)" to roomy, "tiles in fast runs" to fast)) {
                out.append("  $label:")
                for (k in 0..2) {
                    val part = group.filter { it[0] >= k * third && (k == 2 || it[0] < (k + 1) * third) }.map { it[1] }
                    out.append(if (part.isEmpty()) " -" else " ${one(part.average())} (${part.size})")
                }
                out.append("  by thirds\n")
            }
            out.append("  spread of taps, 20 ms steps from -200 to +200:\n   ")
            val bins = IntArray(20)
            for (e in errs) bins[((e + 200) / 20).coerceIn(0, 19)]++
            for ((k, b) in bins.withIndex()) out.append(if (k == 10) " | " else " ").append(b)
            out.append("\n  first taps: ").append(errs.take(16).joinToString(" ")).append('\n')
            out.append("  Sound timing is $offset. If these taps felt on the beat to you, try ${offset + median}.\n")
        }

        out.append("\nTILE SPEED (game clock against a real clock, 1.000 = exactly right)\n")
        if (rateN == 0) out.append("  play was too short to measure\n")
        else out.append("  average ${three(rateSum / rateN)}, slowest ${three(rateMin)}, fastest ${three(rateMax)} over $rateN two-second stretches\n")
        out.append("  times the tiles moved backwards: $backwards\n")

        out.append("\nCLOCK AGAINST THE MUSIC (ms; plus = music ahead of the tiles)\n")
        if (polls == 0) out.append("  never measured\n")
        else {
            val n = (polls - snaps).coerceAtLeast(1)
            out.append("  checks $polls, average gap ${one(gapSum / n)}, typical size ${one(gapAbsSum / n)}, biggest ${one(gapMax)}\n")
            out.append("  hard jumps: $snaps; precise clock used in $exactPolls of $polls checks\n")
        }
        for (s in starts) if (s.isNotEmpty()) out.append(s).append('\n')

        out.append("\nDRAWING\n")
        if (frames == 0) out.append("  no frames counted\n")
        else out.append("  frames $frames, average ${one(frameSum / frames)} ms, longest ${one(frameMax)} ms, over 25 ms: $slow25, over 50 ms: $slow50\n")

        out.append("\nTOUCH\n")
        if (touches == 0) out.append("  no touches\n")
        else out.append("  touches $touches, handed over ${one(touchLagSum / touches)} ms after the finger landed on average, worst $touchLagMax ms (already allowed for)\n")
        return out.toString()
    }

    private fun one(v: Double) = ((v * 10).roundToInt() / 10.0).toString()
    private fun three(v: Double) = ((v * 1000).roundToInt() / 1000.0).toString()
}
