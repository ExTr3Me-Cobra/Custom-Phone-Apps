package com.cobrakeys.app.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Draws the falling tiles and takes the taps. */
class GameView(context: Context, private val session: Play) : View(context) {
    private val lanes = 4
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()
    private val vibrator = context.getSystemService(Vibrator::class.java)
    private var topInset = 0f
    private val dp = resources.displayMetrics.density

    // The song's own colours: its keys in one hue, its background in another (see Theme).
    private fun hsv(h: Int, s: Float, v: Float) = android.graphics.Color.HSVToColor(floatArrayOf(((h % 360) + 360) % 360f, s, v))
    private val keyHue = session.theme[0]
    private val bgHue = session.theme[1]
    private val green = hsv(keyHue, 0.78f, 0.92f)
    private val greenDeep = hsv(keyHue, 0.82f, 0.68f)
    private val bgTop = hsv(bgHue, 0.6f, 0.2f)
    private val bgBottom = hsv(bgHue, 0.65f, 0.05f)
    private val bgPaint = Paint()
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** A hit's flash on the line: which lane, when (real ms), and how good the hit was. */
    private class Burst(val lane: Int, val at: Long, val judge: Int)
    private val bursts = ArrayList<Burst>()
    private var seenSparks = 0
    private val gold = 0xFFF5D547.toInt()
    private val red = 0xFFE5484D.toInt()

    init {
        setOnApplyWindowInsetsListener { _, insets ->
            topInset = (insets.displayCutout?.safeInsetTop ?: 0).toFloat()
            insets
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Keep the phone's "swipe from the edge to go back" from stealing taps on the outer lanes.
        val band = (200 * dp).toInt()
        val edge = (40 * dp).toInt()
        val top = max(0, (h * lineAt).toInt() - band / 2)
        systemGestureExclusionRects = listOf(Rect(0, top, edge, top + band), Rect(w - edge, top, w, top + band))
    }

    private fun withAlpha(color: Int, alpha: Float) =
        (color and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255).toInt() shl 24)

    override fun onDraw(canvas: Canvas) {
        val now = session.frame()
        val engine = session.engine
        // A tile that slipped past dips the music and buzzes, like a wrong tap does.
        if (engine.misses > seenMisses) mistake()
        seenMisses = engine.misses
        val w = width.toFloat()
        val h = height.toFloat()
        val laneW = w / lanes
        val hitY = h * lineAt
        val bigH = min(h * 0.12f, laneW * 1.2f)             // a full-size key; hit effects stay this big
        val tapH = bigH * session.keySize
        val pxPerMs = hitY / session.approachMs
        val pad = 3 * dp
        val corner = 10 * dp

        // The song's background: its colour, lighter at the top and near black at the bottom, every other lane a shade darker.
        if (bgPaint.shader == null) bgPaint.shader = android.graphics.LinearGradient(0f, 0f, 0f, h, bgTop, bgBottom, android.graphics.Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        fill.color = 0x24000000
        for (l in 1 until lanes step 2) canvas.drawRect(l * laneW, 0f, (l + 1) * laneW, h, fill)
        // A thin line marks the perfect moment: a tile is perfect when its middle crosses it.
        // A tap still lights its lane for a moment, green for a hit and red for a miss.
        for (l in 0 until lanes) {
            val age = now - engine.laneFlashAt[l]
            if (age in 0..220) {
                fill.color = withAlpha(if (engine.laneFlashBad[l]) red else green, 0.16f * (1f - age / 220f))
                canvas.drawRect(l * laneW, 0f, (l + 1) * laneW, h, fill)
            }
        }
        fill.color = 0x30FFFFFF
        for (l in 1 until lanes) canvas.drawRect(l * laneW - dp / 2, 0f, l * laneW + dp / 2, h, fill)
        fill.color = withAlpha(green, 0.55f)
        canvas.drawRect(0f, hitY - dp, w, hitY + dp, fill)

        // Beat lines, all through the song: one for every beat, a brighter one where a bar starts. Tiles sit
        // on these lines (or evenly between them), so the song's pulse is there to see and to check by ear.
        val firstTile = engine.tiles.firstOrNull()?.t ?: 0
        val run = runUp(firstTile)
        val beats = session.beats
        val tracked = beats.size >= 2
        if (tracked || now < firstTile) {
            val last = beats.size - 1
            val p0 = if (tracked) beats[1] - beats[0] else run.period
            val p1 = if (tracked) beats[last] - beats[last - 1] else run.period
            // Beat number k, also before the first tracked beat and after the last one.
            fun beatAt(k: Int): Float = when {
                !tracked -> run.anchor + k * run.period
                k < 0 -> beats[0] + k * p0
                k > last -> beats[last] + (k - last) * p1
                else -> beats[k]
            }
            val from = now - (h - hitY) / pxPerMs
            var k = when {
                !tracked -> Math.floor(((from - run.anchor) / run.period).toDouble()).toInt()
                from < beats[0] -> Math.floor(((from - beats[0]) / max(1f, p0)).toDouble()).toInt()
                from > beats[last] -> last + Math.floor(((from - beats[last]) / max(1f, p1)).toDouble()).toInt()
                else -> java.util.Arrays.binarySearch(beats, from).let { if (it >= 0) it else -it - 2 }
            }
            val n = if (tracked) session.bar[0] else 4
            val phase = if (tracked) session.bar[1] else 0
            val before = now < firstTile
            var drawn = 0
            while (drawn++ < 64) {
                val at = beatAt(k)
                if (at - now > session.approachMs * 1.05f || (!tracked && at > firstTile + 1)) break
                val y = hitY - (at - now) * pxPerMs
                val bar = (((k - phase) % n) + n) % n == 0
                // Clear before the first tile, quieter once there are tiles to watch.
                val strength = if (before) 1f else 0.55f
                fill.color = withAlpha(if (bar) 0xFFB8D8C6.toInt() else 0xFF5E7A6B.toInt(), (if (bar) 0.75f else 0.5f) * strength)
                val thick = if (bar) 1.5f * dp else dp * 0.75f
                canvas.drawRect(0f, y - thick, w, y + thick, fill)
                k++
            }
        }

        // While the multiplier runs, every key's colour flows through the rainbow (skipping the gold of a hit
        // and the red of a miss), each key a little ahead of the one after it.
        val clock = SystemClock.uptimeMillis()
        val boost = engine.boosted(now)
        boostNow = boost
        boostClock = clock

        // Tiles.
        val tiles = engine.tiles
        var i = engine.first
        while (i < tiles.size) {
            val tile = tiles[i]
            if (tile.t - now > session.approachMs * 1.25f) break
            if (tile.slide) {
                drawSlide(canvas, tile, now, laneW, hitY, tapH, pxPerMs, pad, corner, h)
                i++
                continue
            }
            val left = tile.lane * laneW + pad
            val right = (tile.lane + 1) * laneW - pad
            val headY = hitY - (tile.t - now) * pxPerMs
            var bottom = headY + tapH / 2
            val top = headY - tapH / 2 - tile.hold * pxPerMs
            var alpha = 1f
            var color = if (boost) boostColor(clock, tile.t, tile.hold > 0) else if (tile.hold > 0) greenDeep else green
            var grow = 0f
            when (tile.state) {
                Tile.HIT -> {
                    val age = now - tile.at
                    if (age > 170) { i++; continue }
                    alpha = 1f - age / 170f
                    grow = age / 170f * 6 * dp
                    color = gold
                }
                Tile.HOLDING -> {
                    bottom = min(bottom, hitY + tapH / 2)
                    color = gold
                }
                Tile.HELD -> {
                    val age = now - (tile.at + tile.held)
                    if (age > 200) { i++; continue }
                    alpha = 1f - max(0, age) / 200f
                    bottom = min(bottom, hitY + tapH / 2)
                    color = gold
                }
                Tile.MISSED -> {
                    color = 0xFF5A2224.toInt()
                    alpha = 0.8f
                }
            }
            if (bottom > 0 && top < h && bottom - top > 2) {
                tilePaint.color = withAlpha(color, alpha)
                // A held key that is being wiggled wiggles too: what is left of it snakes from side to side,
                // faster and in tighter waves the faster the finger shakes.
                val shake = if (tile.state == Tile.HOLDING && tile.hold > 0) {
                    tile.wiggleRate * (1f - (now - tile.wiggleAt) / (GameEngine.WIGGLE_SLOWEST * session.songRate)).coerceIn(0f, 1f)
                } else 0f
                if (shake > 0.5f) {
                    val speed = (shake / 22f).coerceIn(0f, 1f)
                    val reach = laneW * (0.05f + 0.07f * speed)
                    val wave = (70f - 48f * speed) * dp
                    val phase = clock * shake * 0.0031416f
                    val step = 4 * dp
                    fun off(y: Float) = reach * kotlin.math.sin((bottom - y) / wave * 6.2832f + phase)
                    slidePath.rewind()
                    var y = top
                    slidePath.moveTo(left + off(y), y)
                    while (y < bottom) { y = min(bottom, y + step); slidePath.lineTo(left + off(y), y) }
                    slidePath.lineTo(right + off(bottom), bottom)
                    while (y > top) { y = max(top, y - step); slidePath.lineTo(right + off(y), y) }
                    slidePath.close()
                    canvas.drawPath(slidePath, tilePaint)
                    tilePaint.color = withAlpha(0xFFFFFFFF.toInt(), 0.35f + 0.4f * speed)
                    tilePaint.style = Paint.Style.STROKE
                    tilePaint.strokeWidth = 3 * dp
                    slidePath.rewind()
                    y = top + 6 * dp
                    val mid = (left + right) / 2
                    slidePath.moveTo(mid + off(y), y)
                    while (y < bottom - 6 * dp) { y += step; slidePath.lineTo(mid + off(y), y) }
                    canvas.drawPath(slidePath, tilePaint)
                    tilePaint.style = Paint.Style.FILL
                    i++
                    continue
                }
                rect.set(left - grow, top - grow, right + grow, bottom + grow)
                canvas.drawRoundRect(rect, corner, corner, tilePaint)
                if (tile.state == Tile.PENDING || tile.state == Tile.HOLDING) {
                    // A light strip across the top edge, and a bright head on hold tiles.
                    tilePaint.color = withAlpha(0xFFFFFFFF.toInt(), 0.22f)
                    rect.set(left + 5 * dp, top + 5 * dp, right - 5 * dp, top + 9 * dp)
                    canvas.drawRoundRect(rect, 2 * dp, 2 * dp, tilePaint)
                    if (tile.hold > 0) {
                        tilePaint.color = withAlpha(0xFFFFFFFF.toInt(), 0.16f)
                        val mid = (left + right) / 2
                        rect.set(mid - 3 * dp, top + 14 * dp, mid + 3 * dp, bottom - tapH * 0.5f)
                        if (rect.bottom > rect.top) canvas.drawRoundRect(rect, 3 * dp, 3 * dp, tilePaint)
                        if (tile.state == Tile.PENDING) {
                            tilePaint.color = if (boost) boostColor(clock, tile.t, false) else green
                            rect.set(left, bottom - tapH, right, bottom)
                            canvas.drawRoundRect(rect, corner, corner, tilePaint)
                        }
                    }
                }
                if (tile.state == Tile.PENDING && bottom - tapH / 2 > 0) {
                    // Drawn last, so it sits on top of a hold's bright head. A dot in the middle of every tile (on a hold: of its head), exactly where it meets the line.
                    // Quick tiles that overlap into one block can still be counted by their dots.
                    val cx = (left + right) / 2
                    val cy = headY
                    tilePaint.color = withAlpha(0xFF06140C.toInt(), 0.55f * alpha)
                    canvas.drawCircle(cx, cy, min(bigH * 0.17f, tapH * 0.36f), tilePaint)
                    tilePaint.color = withAlpha(0xFFFFFFFF.toInt(), 0.95f * alpha)
                    canvas.drawCircle(cx, cy, min(bigH * 0.09f, tapH * 0.19f), tilePaint)
                }
            }
            i++
        }

        // Every hit flashes on the line: a ring that opens out in the key's colour, and for a Perfect a gold
        // burst with a beam of light up the lane and sparks flying off.
        if (engine.sparks.size < seenSparks) { seenSparks = 0; bursts.clear() }
        while (seenSparks < engine.sparks.size) {
            val s = engine.sparks[seenSparks++]
            bursts += Burst(s[0], clock, s[1])
        }
        var b = 0
        while (b < bursts.size) {
            val burst = bursts[b]
            val perfect = burst.judge == 1
            val life = if (perfect) 430f else 280f
            val p = (clock - burst.at) / life
            if (p >= 1f) { bursts.removeAt(b); continue }
            val cx = (burst.lane + 0.5f) * laneW
            val out = 1f - (1f - p) * (1f - p)           // fast at first, then easing
            if (perfect) {
                for (k in 0 until 8) {
                    fill.color = withAlpha(gold, 0.26f * (1f - p) * (8 - k) / 8f)
                    canvas.drawRect(burst.lane * laneW, hitY - (k + 1) * h * 0.055f, (burst.lane + 1) * laneW, hitY - k * h * 0.055f, fill)
                }
                fill.color = withAlpha(0xFFFFFFFF.toInt(), 0.85f * (1f - p))
                canvas.drawCircle(cx, hitY, bigH * 0.34f * (1f - p * 0.6f), fill)
                ring.color = withAlpha(gold, 1f - p)
                ring.strokeWidth = 5 * dp * (1f - p) + dp
                canvas.drawCircle(cx, hitY, bigH * (0.4f + 0.95f * out), ring)
                ring.color = withAlpha(0xFFFFFFFF.toInt(), 0.8f * (1f - p))
                ring.strokeWidth = 2 * dp
                canvas.drawCircle(cx, hitY, bigH * (0.3f + 0.6f * out), ring)
                ring.strokeWidth = 3 * dp
                for (k in 0 until 10) {
                    val angle = (k * 36 + 12) * Math.PI / 180
                    val r0 = bigH * (0.5f + 1.05f * out)
                    val r1 = r0 + bigH * 0.3f * (1f - p)
                    ring.color = withAlpha(if (k % 2 == 0) gold else 0xFFFFFFFF.toInt(), 1f - p)
                    canvas.drawLine(
                        cx + (Math.cos(angle) * r0).toFloat(), hitY + (Math.sin(angle) * r0).toFloat(),
                        cx + (Math.cos(angle) * r1).toFloat(), hitY + (Math.sin(angle) * r1).toFloat(), ring,
                    )
                }
            } else {
                fill.color = withAlpha(green, 0.3f * (1f - p))
                canvas.drawCircle(cx, hitY, bigH * 0.3f, fill)
                ring.color = withAlpha(if (burst.judge == 2) green else 0xFFB8D8C6.toInt(), 0.95f * (1f - p))
                ring.strokeWidth = 4 * dp * (1f - p) + dp
                canvas.drawCircle(cx, hitY, bigH * (0.35f + 0.6f * out), ring)
            }
            b++
        }

        // A dark band keeps the score readable when tiles pass behind it.
        val y0 = topInset
        val bandEnd = y0 + 84 * dp
        fill.color = 0xD90A0F0C.toInt()
        canvas.drawRect(0f, 0f, w, bandEnd, fill)
        for (k in 0 until 6) {
            fill.color = withAlpha(0xFF0A0F0C.toInt(), 0.85f * (5 - k) / 6f)
            canvas.drawRect(0f, bandEnd + k * 4 * dp, w, bandEnd + (k + 1) * 4 * dp, fill)
        }

        // Progress along the top, then score, combo and hearts.
        fill.color = 0xFF1C2A22.toInt()
        canvas.drawRect(0f, y0, w, y0 + 3 * dp, fill)
        fill.color = green
        canvas.drawRect(0f, y0, w * (now.toFloat() / session.totalMs).coerceIn(0f, 1f), y0 + 3 * dp, fill)

        text.color = 0xFFFFFFFF.toInt()
        text.textSize = 34 * dp
        canvas.drawText(engine.score.toString(), w / 2, y0 + 46 * dp, text)
        if (engine.combo >= 3) {
            text.textSize = 16 * dp
            text.color = gold
            canvas.drawText("${engine.combo} in a row", w / 2, y0 + 68 * dp, text)
        }
        if (boost) {
            // "x2" beside the score, a bar under it running down, and a big "x2" as it begins.
            val left = ((engine.boostUntil - now).toFloat() / engine.boostMs).coerceIn(0f, 1f)
            val shade = boostColor(clock, 0, false)
            text.textSize = 26 * dp
            text.color = shade
            canvas.drawText("x2", w / 2 + 96 * dp, y0 + 46 * dp, text)
            fill.color = shade
            canvas.drawRect(w / 2 - 60 * dp * left, y0 + 76 * dp, w / 2 + 60 * dp * left, y0 + 80 * dp, fill)
            val age = now - engine.boostFrom
            if (age in 0..900) {
                val k = age / 900f
                text.textSize = (70 + 60 * k) * dp
                text.color = withAlpha(shade, (1f - k) * 0.9f)
                canvas.drawText("x2", w / 2, h * 0.34f, text)
            }
        }
        if (!session.noFail) {
            for (k in 0 until engine.maxHearts) {
                fill.color = if (k < engine.hearts) red else 0xFF2A3630.toInt()
                canvas.drawCircle(18 * dp + k * 16 * dp, y0 + 22 * dp, 5.5f * dp, fill)
            }
        }
        if (session.rounds > 1) {
            text.textSize = 13 * dp
            text.color = 0xFF9DB5A8.toInt()
            text.textAlign = Paint.Align.RIGHT
            canvas.drawText("Round ${session.round + 1}/${session.rounds}", w - 14 * dp, y0 + 27 * dp, text)
            text.textAlign = Paint.Align.CENTER
        }

        // "Perfect" and friends pop up under the tap zone, clear of the tiles.
        val judgeAge = now - engine.lastJudgeAt
        if (engine.lastJudge != 0 && judgeAge in 0..450) {
            val k = judgeAge / 450f
            text.textSize = (22 + 4 * (1 - k)) * dp
            text.color = withAlpha(
                when (engine.lastJudge) { 1 -> gold; 2 -> green; 3 -> 0xFFB8D8C6.toInt(); else -> red }, 1f - k * k
            )
            val word = when (engine.lastJudge) { 1 -> "Perfect"; 2 -> "Great"; 3 -> "Good"; else -> "Miss" }
            canvas.drawText(word, w / 2, hitY + bigH / 2 + 44 * dp - k * 8 * dp, text)
        }

        // 3, 2, 1 on the beats that lead up to the first tile (or half-second steps when resuming from a pause).
        var count = 0
        var into = 0f                                   // how far through the current number, 0 to 1
        if (session.state == GameSession.COUNT_IN) {
            val left = session.countInLeft()
            count = (left + 499) / 500
            into = 1f - (left - (count - 1) * 500) / 500f
        } else if (now < run.anchor) {
            val beatsLeft = (run.anchor - now) / run.countEvery
            count = Math.ceil(beatsLeft.toDouble()).toInt()
            into = 1f - (beatsLeft - (count - 1))
        }
        if (count in 1..3) {
            text.textSize = (96 + 22 * (1f - into)) * dp
            text.color = withAlpha(0xFFFFFFFF.toInt(), 0.92f * (1f - into * into * 0.7f))
            canvas.drawText(count.toString(), w / 2, h * 0.42f, text)
        } else if (count > 3 && session.state != GameSession.COUNT_IN) {
            text.textSize = 22 * dp
            text.color = 0xFFB8D8C6.toInt()
            canvas.drawText("Get ready", w / 2, h * 0.4f, text)
        }

        if (session.state != GameSession.OVER && session.state != GameSession.PAUSED) postInvalidateOnAnimation()
    }

    /** The beat the run-up counts down to ([anchor], ms), the beat length there, and how long each of 3, 2, 1 lasts. */
    private class RunUp(val anchor: Float, val period: Float, val countEvery: Float)
    private var runUpFor = Int.MIN_VALUE
    private var runUpNow = RunUp(0f, 500f, 500f)

    private fun runUp(firstTile: Int): RunUp {
        if (firstTile == runUpFor) return runUpNow
        val beats = session.beats
        var anchor = firstTile.toFloat()
        var period = 500f
        if (beats.size >= 2) {
            // The last beat at or just before the first tile; the count ends on it.
            var k = beats.indexOfLast { it <= firstTile + 30f }
            if (k < 0) {
                period = beats[1] - beats[0]
                anchor = beats[0] - Math.ceil(((beats[0] - firstTile) / period).toDouble()).toFloat() * period
            } else {
                if (k > beats.size - 2) k = beats.size - 2
                period = beats[k + 1] - beats[k]
                anchor = beats.indexOfLast { it <= firstTile + 30f }.let { beats[it] }
            }
            if (period < 200f || period > 2000f) period = 500f
        }
        // A fast song counts every second beat, so each number stays up long enough to read.
        runUpFor = firstTile
        runUpNow = RunUp(anchor, period, if (period < 400f) period * 2 else period)
        return runUpNow
    }

    /** Where the perfect line sits, as a share of the screen's height; set in Settings. */
    val lineAt = com.cobrakeys.app.data.Settings.line(context)
    private var boostNow = false
    private var boostClock = 0L

    /** A key's colour while the multiplier runs: sweeping back and forth from green through blue to pink. */
    private fun boostColor(clock: Long, tileT: Int, deep: Boolean): Int {
        val span = 250                                   // hues 88..338: no gold, no red
        var x = ((clock * 0.45f + tileT * 0.35f) % (span * 2) + span * 2) % (span * 2)
        if (x > span) x = span * 2 - x
        return hsv(88 + x.toInt(), 0.8f, if (deep) 0.78f else 1f)
    }

    private val slidePath = android.graphics.Path()
    // Slides get a colour of their own: well away from the keys' colour, and never near the gold of a hit or the red of a miss.
    private val slideBlue = intArrayOf(165, 120, 210, 90, 250).map { (session.theme[0] + it) % 360 }
        .first { it in 95..335 }.let { hsv(it, 0.75f, 0.95f) }

    /**
     * A slide: a slanted band from the lane it starts in to the lane it ends in. Press its bright head on the
     * line, then drag along the band; while it is held, a gold block shows where the finger should be.
     */
    private fun drawSlide(
        canvas: Canvas, tile: Tile, now: Int, laneW: Float, hitY: Float, tapH: Float, pxPerMs: Float, pad: Float, corner: Float, h: Float,
    ) {
        var alpha = 1f
        var color = if (boostNow) boostColor(boostClock, tile.t + 900, false) else slideBlue
        val headColor = color
        var from = 0f                                   // how much of the slide is already behind the line
        when (tile.state) {
            Tile.HOLDING -> { from = ((now - tile.t).toFloat() / tile.hold).coerceIn(0f, 1f); color = gold }
            Tile.HELD -> {
                val age = now - (tile.at + tile.held)
                if (age > 200) return
                alpha = 1f - max(0, age) / 200f
                from = (tile.held.toFloat() / tile.hold).coerceIn(0f, 1f)
                color = if (tile.reached) gold else 0xFF5A2224.toInt()
            }
            Tile.MISSED -> { color = 0xFF5A2224.toInt(); alpha = 0.8f }
        }
        fun xAt(p: Float) = (tile.lane + (tile.to - tile.lane) * p) * laneW
        fun yAt(p: Float) = hitY - (tile.t + tile.hold * p - now) * pxPerMs
        val x0 = xAt(from); val y0 = yAt(from)
        val x1 = xAt(1f); val y1 = yAt(1f)
        if (y1 > h + tapH || y0 < -tapH) return
        slidePath.rewind()
        slidePath.moveTo(x0 + pad, y0)
        slidePath.lineTo(x0 + laneW - pad, y0)
        slidePath.lineTo(x1 + laneW - pad, y1)
        slidePath.lineTo(x1 + pad, y1)
        slidePath.close()
        tilePaint.color = withAlpha(color, alpha * 0.55f)
        canvas.drawPath(slidePath, tilePaint)
        // The lane it ends in, as a solid cap, and a light line down the middle to follow.
        tilePaint.color = withAlpha(color, alpha)
        rect.set(x1 + pad, y1 - tapH * 0.35f, x1 + laneW - pad, y1 + tapH * 0.15f)
        canvas.drawRoundRect(rect, corner, corner, tilePaint)
        tilePaint.color = withAlpha(0xFFFFFFFF.toInt(), alpha * 0.35f)
        tilePaint.strokeWidth = 4 * dp
        canvas.drawLine(x0 + laneW / 2, y0, x1 + laneW / 2, y1, tilePaint)
        if (tile.state == Tile.PENDING || tile.state == Tile.HOLDING) {
            // The head: where the finger goes now.
            tilePaint.color = if (tile.state == Tile.HOLDING) gold else headColor
            rect.set(x0 + pad, y0 - tapH / 2, x0 + laneW - pad, y0 + tapH / 2)
            canvas.drawRoundRect(rect, corner, corner, tilePaint)
            tilePaint.color = withAlpha(0xFFFFFFFF.toInt(), 0.85f)
            // An arrow on the head, pointing the way to drag.
            val way = if (tile.to > tile.lane) 1f else -1f
            val cx = x0 + laneW / 2; val cy = y0
            val a = tapH * 0.18f
            slidePath.rewind()
            slidePath.moveTo(cx + way * a, cy)
            slidePath.lineTo(cx - way * a * 0.6f, cy - a)
            slidePath.lineTo(cx - way * a * 0.6f, cy + a)
            slidePath.close()
            canvas.drawPath(slidePath, tilePaint)
        }
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val live = session.state == GameSession.PLAYING || session.state == GameSession.LEAD_IN
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (!live) return true
                val index = e.actionIndex
                // The phone hands a touch over a few ms after the finger landed; judge it by when it landed.
                val lag = (SystemClock.uptimeMillis() - e.eventTime).toInt().coerceIn(0, 100)
                session.diag.touch(lag)
                val now = session.frame() - (lag * session.songRate).toInt()
                val laneF = (e.getX(index) / width * lanes).coerceIn(0f, lanes - 0.001f)
                val lane = laneF.toInt()
                val frac = laneF - lane
                val engine = session.engine
                val pointer = e.getPointerId(index)
                // A tap that lands just over the line into the next lane still counts.
                val hit = engine.tap(pointer, lane, now) ||
                    (frac < 0.24f && lane > 0 && engine.tap(pointer, lane - 1, now)) ||
                    (frac > 0.76f && lane < lanes - 1 && engine.tap(pointer, lane + 1, now))
                if (!hit && now > -600) {
                    engine.wrongTap(lane, now)
                    mistake()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                // A finger sliding across the lanes carries a slide tile along.
                if (live) {
                    val now = session.frame()
                    for (k in 0 until e.pointerCount) {
                        // The slide only follows a finger that stays on the perfect line: within about a key's
                        // height above or below it. Off the line, the finger counts as being in no lane.
                        val reach = max(min(height * 0.12f, width / lanes * 1.2f) * 0.9f, 56 * dp)
                        val onLine = abs(e.getY(k) - height * lineAt) <= reach
                        val lane = if (onLine) (e.getX(k) / width * lanes).toInt().coerceIn(0, lanes - 1) else -1
                        session.engine.drag(e.getPointerId(k), lane, now)
                        // Shaking a finger that holds a key earns extra points (see GameEngine.wiggle).
                        session.engine.wiggle(e.getPointerId(k), e.getX(k) / dp, now)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                if (live) session.engine.release(e.getPointerId(e.actionIndex), session.frame())
            }
            MotionEvent.ACTION_CANCEL -> {
                if (live) for (k in 0 until e.pointerCount) session.engine.release(e.getPointerId(k), session.frame())
            }
        }
        return true
    }

    private var seenMisses = 0

    private fun mistake() {
        seenMisses = session.engine.misses
        session.duck()
        if (session.buzz) try { vibrator?.vibrate(VibrationEffect.createOneShot(35, 120)) } catch (_: Exception) {}
    }

    fun wake() = postInvalidateOnAnimation()
}
