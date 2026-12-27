package com.cobrakeys.app.game

import com.cobrakeys.app.level.Note
import kotlin.math.abs
import kotlin.math.min

class Tile(val t: Int, val lane: Int, val hold: Int, val to: Int = lane) {
    /** A slide: pressed in [lane] and dragged to lane [to] while it lasts. */
    val slide get() = to != lane
    /** For a slide: the finger got to the lane it ends in, having crossed every lane on the way in time. */
    var reached = false
    /** For a slide: how many lanes along the finger has been counted so far, and the lane it is over now. */
    var crossed = 0
    var fingerLane = -1
    var state = PENDING
    /** Game time of the tap (HIT/HOLDING/HELD) or of the miss. */
    var at = 0
    /** Finger holding this tile, or -1. */
    var pointer = -1
    /** How long the hold lasted in the end. */
    var held = 0
    /**
     * Wiggling a held key: where the finger last turned round (sideways, in dp), which way it is going
     * (-1, 0, 1), when it last turned, and how fast it is turning (turns a second, smoothed).
     */
    var wiggleX = Float.NaN
    var wiggleWay = 0
    var wiggleAt = -100000
    var wiggleRate = 0f

    companion object {
        const val PENDING = 0
        const val HIT = 1
        const val HOLDING = 2
        const val HELD = 3
        const val MISSED = 4
    }
}

/** The rules of the game, with no drawing and no sound, so they can be tested on their own. */
class GameEngine(
    notes: List<Note>,
    rounds: Int,
    roundMs: Int,
    val maxHearts: Int,
    private val noFail: Boolean,
    /** How fast the song plays (1 = normal). Tap windows are in song time, so they widen to stay the same in real time. */
    stretch: Float = 1f,
    /** How big the keys are (1 = full size). Smaller keys leave as much less time for a Perfect and a Great. */
    keySize: Float = 1f,
) {
    private val early = (EARLY * stretch).toInt()
    private val late = (LATE * stretch).toInt()
    private val perfectWithin = (PERFECT * stretch * keySize).toInt()
    private val greatWithin = (GREAT * stretch * keySize).toInt()

    companion object {
        /** A tile can be tapped this long before its moment... */
        const val EARLY = 380
        /** ...and this long after it. */
        const val LATE = 210
        /** Stars out of five for an accuracy in percent. */
        fun starsFor(accuracy: Int) = when {
            accuracy >= 95 -> 5
            accuracy >= 88 -> 4
            accuracy >= 78 -> 3
            accuracy >= 65 -> 2
            accuracy >= 50 -> 1
            else -> 0
        }

        /** Points lost for a tile that went by untapped, and for a tap that hit nothing. */
        const val WIGGLE_MOVE = 2.5f
        const val WIGGLE_SLOWEST = 400
        const val WIGGLE_PER_MS = 600
        const val WIGGLE_MOST = 8
        const val BOOST_AFTER = 25
        const val BOOST_MS = 10000
        const val MISS_COST = 60
        const val WRONG_TAP_COST = 30
        const val PERFECT = 70
        const val GREAT = 140
    }

    val tiles: Array<Tile> = Array(notes.size * rounds) {
        val n = notes[it % notes.size]
        Tile(n.t + (it / notes.size) * roundMs, n.lane, n.hold, n.to)
    }.also { arr -> arr.sortBy { it.t } }

    /** Everything before this index is finished and off screen. */
    var first = 0
        private set

    var score = 0; private set
    var combo = 0; private set

    /**
     * The multiplier: [BOOST_AFTER] Perfect hits with no miss and no wrong tap between them double every point scored for
     * the next ten seconds. It does not stack: while it runs, hits don't count towards another, and the
     * count starts again from nothing when it ends.
     */
    var boostUntil = Int.MIN_VALUE; private set
    var boostFrom = 0; private set
    val boostMs = (BOOST_MS * stretch).toInt()
    private var cleanHits = 0
    private var clock = Int.MIN_VALUE
    fun boosted(now: Int) = now < boostUntil

    private fun add(points: Int) { score += if (clock < boostUntil) points * 2 else points }

    /** A hit with no mistake since the last one. Only a Perfect counts towards the multiplier; a Great or Good neither counts nor resets. */
    private fun clean(now: Int, perfect: Boolean) {
        if (now < boostUntil || !perfect) return
        if (++cleanHits >= BOOST_AFTER) {
            cleanHits = 0
            boostFrom = now
            boostUntil = now + boostMs
        }
    }
    var maxCombo = 0; private set
    var hearts = maxHearts; private set
    var perfect = 0; private set
    var great = 0; private set
    var good = 0; private set
    var misses = 0; private set
    /** Tiles that went by untapped, and taps that hit nothing: the two kinds of [misses]. */
    var missedTiles = 0; private set
    var wrongTaps = 0; private set
    private var resolved = 0

    /** Every hit so far: the tile's time, how many ms late the tap was (minus = early), and the judgement. */
    val hitLog = ArrayList<IntArray>()
    /** Every hit so far, for the screen's effects: the lane and the judgement (1 perfect, 2 great, 3 good). */
    val sparks = ArrayList<IntArray>()

    /** 1 perfect, 2 great, 3 good, 4 miss; with the game time it happened, for the pop-up text. */
    var lastJudge = 0; private set
    var lastJudgeAt = -100000; private set
    val laneFlashAt = IntArray(4) { -100000 }
    val laneFlashBad = BooleanArray(4)

    val dead get() = hearts <= 0 && !noFail
    val finished get() = resolved >= tiles.size
    val total get() = tiles.size

    /** 0..100 */
    val accuracy: Int
        get() = if (tiles.isEmpty()) 0
        else ((perfect * 1.0 + great * 0.75 + good * 0.5) / tiles.size * 100).toInt()

    fun stars() = if (dead) 0 else starsFor(accuracy)

    fun update(now: Int) {
        clock = now
        var i = first
        while (i < tiles.size) {
            val tile = tiles[i]
            if (tile.t - early > now) break
            if (tile.state == Tile.PENDING && now > tile.t + late) {
                tile.state = Tile.MISSED
                tile.at = now
                resolved++
                missedTiles++
                miss(tile.lane, now, MISS_COST)
            } else if (tile.state == Tile.HOLDING && tile.slide) {
                follow(tile, now)
            } else if (tile.state == Tile.HOLDING && now >= tile.t + tile.hold) {
                finishHold(tile, tile.hold)
            }
            i++
        }
        while (first < tiles.size) {
            val tile = tiles[first]
            val over = tile.state != Tile.PENDING && tile.state != Tile.HOLDING
            if (over && now > tile.t + tile.hold + 1500) first++ else break
        }
    }

    /** A finger came down on [lane]. True if it hit a tile. */
    fun tap(pointer: Int, lane: Int, now: Int): Boolean {
        if (dead) return false
        clock = now
        var i = first
        while (i < tiles.size) {
            val tile = tiles[i]
            if (tile.t - early > now) break
            if (tile.lane == lane && tile.state == Tile.PENDING) {
                val off = abs(now - tile.t)
                hitLog += intArrayOf(tile.t, now - tile.t, if (off <= perfectWithin) 1 else if (off <= greatWithin) 2 else 3)
                val judge = if (off <= perfectWithin) 1 else if (off <= greatWithin) 2 else 3
                sparks += intArrayOf(lane, judge)
                when (judge) {
                    1 -> perfect++
                    2 -> great++
                    else -> good++
                }
                combo++
                if (combo > maxCombo) maxCombo = combo
                val base = if (judge == 1) 100 else if (judge == 2) 70 else 40
                add(base * (100 + min(combo, 100)) / 100)
                clean(now, judge == 1)
                tile.at = now
                if (tile.hold > 0) {
                    tile.state = Tile.HOLDING
                    tile.pointer = pointer
                    tile.fingerLane = lane
                } else {
                    tile.state = Tile.HIT
                    resolved++
                }
                lastJudge = judge
                lastJudgeAt = now
                laneFlashAt[lane] = now
                laneFlashBad[lane] = false
                return true
            }
            i++
        }
        return false
    }

    /** A tap that hit nothing. */
    fun wrongTap(lane: Int, now: Int) {
        if (dead) return
        wrongTaps++
        miss(lane, now, WRONG_TAP_COST)
    }

    fun release(pointer: Int, now: Int) {
        clock = now
        var i = first
        while (i < tiles.size) {
            val tile = tiles[i]
            if (tile.t - early > now) break
            if (tile.state == Tile.HOLDING && tile.pointer == pointer) {
                // Letting go of a slide before its last lane loses it.
                if (tile.slide) { follow(tile, now); if (tile.state == Tile.HOLDING) dropSlide(tile, now) }
                else finishHold(tile, (now - tile.t).coerceIn(0, tile.hold))
            }
            i++
        }
    }

    /**
     * The finger [pointer] is at [x] (sideways, in dp). Shaking it from side to side while it holds a key
     * earns extra points: every time it turns round counts, and the sooner after the last turn, the more
     * (from 1 point for a slow wobble to [WIGGLE_MOST] for a fast buzz). A turn only counts after the finger
     * has really moved ([WIGGLE_MOVE] dp), and not when it comes later than [WIGGLE_SLOWEST] ms after the last.
     */
    fun wiggle(pointer: Int, x: Float, now: Int) {
        clock = now
        var i = first
        while (i < tiles.size) {
            val tile = tiles[i]
            if (tile.t - early > now) break
            if (tile.state == Tile.HOLDING && tile.pointer == pointer && !tile.slide) {
                if (tile.wiggleX.isNaN()) tile.wiggleX = x
                val moved = x - tile.wiggleX
                if (tile.wiggleWay == 0) {
                    if (abs(moved) >= WIGGLE_MOVE) { tile.wiggleWay = if (moved > 0) 1 else -1; tile.wiggleX = x }
                } else if (moved * tile.wiggleWay > 0) {
                    tile.wiggleX = x                          // still going the same way: the far point moves on
                } else if (abs(moved) >= WIGGLE_MOVE) {
                    tile.wiggleWay = -tile.wiggleWay
                    tile.wiggleX = x
                    val since = now - tile.wiggleAt
                    tile.wiggleAt = now
                    if (since in 1..WIGGLE_SLOWEST) {
                        val rate = 1000f / since
                        tile.wiggleRate = if (tile.wiggleRate <= 0f) rate else tile.wiggleRate * 0.6f + rate * 0.4f
                        add((WIGGLE_PER_MS / since).coerceIn(1, WIGGLE_MOST))
                    } else tile.wiggleRate = 0f
                }
            }
            i++
        }
    }

    /** The finger [pointer] is now over [lane]; a slide it is holding is carried along. */
    fun drag(pointer: Int, lane: Int, now: Int) {
        clock = now
        var i = first
        while (i < tiles.size) {
            val tile = tiles[i]
            if (tile.t - early > now) break
            if (tile.state == Tile.HOLDING && tile.pointer == pointer && tile.slide) {
                tile.fingerLane = lane
                follow(tile, now)
            }
            i++
        }
    }

    /**
     * A slide is followed, not just finished: it crosses into each lane on its way at a set moment (evenly
     * spread over its length), and the finger has to be in that lane around that moment, as for a tile. Each
     * lane reached in time counts like a hit; racing ahead, lagging behind or letting go loses the slide.
     */
    private fun follow(tile: Tile, now: Int) {
        val steps = abs(tile.to - tile.lane)
        val way = if (tile.to > tile.lane) 1 else -1
        while (tile.state == Tile.HOLDING && tile.crossed < steps) {
            val due = tile.t + tile.hold * (tile.crossed + 1) / steps
            val lane = tile.lane + way * (tile.crossed + 1)
            if (now > due + greatWithin) { dropSlide(tile, now); return }
            if (tile.fingerLane != lane || now < due - greatWithin) return
            tile.crossed++
            sparks += intArrayOf(lane, if (abs(now - due) <= perfectWithin) 1 else 2)
            combo++
            if (combo > maxCombo) maxCombo = combo
            add(60 * (100 + min(combo, 100)) / 100)
            clean(now, abs(now - due) <= perfectWithin)
            laneFlashAt[lane] = now
            laneFlashBad[lane] = false
        }
        if (tile.state == Tile.HOLDING && tile.crossed >= steps) {
            tile.reached = true
            finishHold(tile, tile.hold)
        }
    }

    /** A slide that was started and then lost: a miss, like a tile that went by. */
    private fun dropSlide(tile: Tile, now: Int) {
        tile.state = Tile.HELD
        tile.held = (now - tile.t).coerceIn(0, tile.hold)
        tile.pointer = -1
        resolved++
        missedTiles++
        miss((tile.lane + (if (tile.to > tile.lane) 1 else -1) * tile.crossed).coerceIn(0, 3), now, MISS_COST)
    }

    private fun finishHold(tile: Tile, heldMs: Int) {
        tile.state = Tile.HELD
        tile.held = heldMs
        tile.pointer = -1
        resolved++
        if (tile.slide) {
            // A slide followed to its end pays for its length as a hold does, and the same bonus.
            add(heldMs / 8 + 50)
            return
        }
        add(heldMs / 8)
        if (heldMs >= tile.hold - 150) add(50)
    }

    /** A mistake ends the streak and takes [cost] points off (the score never goes below zero). */
    private fun miss(lane: Int, now: Int, cost: Int) {
        misses++
        score = (score - cost).coerceAtLeast(0)
        combo = 0
        cleanHits = 0
        if (now < boostUntil) boostUntil = now           // a mistake ends a running multiplier at once
        if (!noFail && hearts > 0) hearts--
        lastJudge = 4
        lastJudgeAt = now
        laneFlashAt[lane] = now
        laneFlashBad[lane] = true
    }
}
