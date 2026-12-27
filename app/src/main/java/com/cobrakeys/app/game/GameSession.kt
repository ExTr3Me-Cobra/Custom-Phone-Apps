package com.cobrakeys.app.game

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import com.cobrakeys.app.data.Library
import com.cobrakeys.app.data.Settings
import com.cobrakeys.app.data.Song
import com.cobrakeys.app.level.Note
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What the game screen needs to know to draw a play and pass taps on. */
interface Play {
    /** When the song's beats fall (ms), for the lines of the run-up; may be empty. */
    val beats: FloatArray get() = FloatArray(0)
    /** Beats in a bar, and the number of the beat that starts one. */
    val bar: IntArray get() = intArrayOf(4, 0)
    val songRate: Float get() = 1f
    val diag: Diag
    val engine: GameEngine
    val state: Int
    val approachMs: Int
    val noFail: Boolean
    val buzz: Boolean
    val rounds: Int
    val round: Int
    val totalMs: Long
    fun frame(): Int
    fun countInLeft(): Int
    fun duck()
}

/** One play of one song: the music, the clock that keeps tiles in step with it, and the rules. */
class GameSession(
    private val context: Context, val song: Song, private val notes: List<Note>,
    override val beats: FloatArray = FloatArray(0),
    override val bar: IntArray = intArrayOf(4, 0),
) : Play {
    companion object {
        const val LEAD_IN = 0
        const val PLAYING = 1
        const val PAUSED = 2
        const val COUNT_IN = 3
        const val OVER = 4
        const val COUNT_MS = 1500
        const val HEARTS = 5
        const val MAX_LEAD = 1500
        const val FIRST_TILE_MS = 2000
    }

    /** How long a tile takes from the top of the screen to the tap line, in song time. */
    override val approachMs = intArrayOf(1700, 1400, 1150, 950, 780)[Settings.speed(context).coerceIn(1, 5) - 1]
    private var offsetMs = Settings.offset(context)
    /** A song can't be failed: there are no hearts. Mistakes cost points instead (see [GameEngine]). */
    override val noFail = true
    override val buzz = Settings.buzz(context)

    /** Timing notes for this play; see [Diag]. */
    override var diag: Diag = Diag()
        private set
    val offset: Int get() = offsetMs

    private var player: MediaPlayer = newPlayer()
    val roundMs: Int = player.duration.takeIf { it > 0 } ?: song.durationMs
    /** Short clips (Spotify previews) are played three times over, a little faster each time. */
    override val rounds = if (roundMs < 60000 && Settings.loopClips(context)) 3 else 1
    // No tiles in the song's first two seconds: the music needs a moment to get going and the game's clock
    // to settle on it, and the run-up (beat lines, then 3, 2, 1) has to end before the first tile lands.
    private val levelNotes = notes.filter { it.t >= FIRST_TILE_MS && it.t + it.hold < roundMs - 100 }

    /** How fast the song itself plays: 1 or 1.5. */
    override val songRate = Settings.songSpeed(context) / 100f
    override var engine = GameEngine(levelNotes, rounds, roundMs, HEARTS, noFail, songRate)
        private set
    override var state = LEAD_IN
        private set
    override var round = 0
        private set
    private var speed = songRate
    /** Sound timing is a real-time delay; the game counts in song time, which runs faster when the song does. */
    private val shift get() = (offsetMs * speed).toInt()
    private val leadMs = approachMs + 1800

    /**
     * How long this phone takes between "play" and sound actually moving, in ms. Play is pressed this
     * much early so the music lands on time. Measured on every start and remembered.
     */
    private var startLead = 80
    /** Bluetooth earbuds and speakers take far longer to start than the phone's own speaker, so each is remembered apart. */
    private var leadKey = "startLead"

    private fun readLead() {
        val bluetooth = Settings.bluetooth(context)
        leadKey = if (bluetooth) "startLeadBluetooth" else "startLead"
        startLead = Settings.prefs(context).getInt(leadKey, if (bluetooth) 600 else 80).coerceIn(0, MAX_LEAD)
    }
    private var payUntilNs = 0L

    init {
        readLead()          // after the lines above, which would otherwise overwrite what it read
    }
    private var lineMedia = 0.0
    private var lineRealNs = 0L
    private var measuring = false
    private var askedNs = 0L
    private var lastExact = false
    private var owed = 0.0

    private var leadStartNs = System.nanoTime()
    private var baseMedia = 0.0
    private var baseRealNs = 0L
    private var frozen = -leadMs
    private var pausedInLead = false
    private var countStartNs = 0L
    private var duckUntilNs = 0L
    private var ducked = false
    private var lastEnd = lastTileEnd()

    /** Called once when the play ends; true if the song was finished, false if the hearts ran out. */
    var onOver: ((Boolean) -> Unit)? = null

    override val totalMs: Long get() = roundMs.toLong() * rounds
    override fun countInLeft() = if (state == COUNT_IN) COUNT_MS - ((System.nanoTime() - countStartNs) / 1_000_000).toInt() else 0

    private fun lastTileEnd() = engine.tiles.maxOfOrNull { it.t + it.hold } ?: 0

    private fun newPlayer() = MediaPlayer().apply {
        setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        )
        setDataSource(Library.audio(song.id).path)
        prepare()
        // Starting a player for the first time is slow (the phone opens its sound output). Doing that
        // once now, silently, makes the real start during the game quick and smooth.
        try {
            setVolume(0f, 0f)
            start()
            pause()
            seekTo(0)
            setVolume(1f, 1f)
        } catch (_: Exception) {
        }
        setOnCompletionListener { songEnded() }
    }

    fun restart() {
        try { player.release() } catch (_: Exception) {}
        player = newPlayer()
        engine = GameEngine(levelNotes, rounds, roundMs, HEARTS, noFail, songRate)
        diag = Diag()
        readLead()
        offsetMs = Settings.offset(context)
        lastEnd = lastTileEnd()
        round = 0
        speed = songRate
        ducked = false
        frozen = -leadMs
        leadStartNs = System.nanoTime()
        state = LEAD_IN
    }

    /**
     * Presses play. [from] is where the game's clock stands in the song right now, in ms; the clock keeps
     * running from there in real time and is then eased onto the player's own position, never snapped.
     */
    private fun startAudio(nowNs: Long, from: Double) {
        try {
            player.start()
            if (speed != 1f) player.playbackParams = PlaybackParams().setSpeed(speed)
        } catch (_: Exception) {
        }
        // For the first moments the clock may close on the music faster, before the first tiles arrive.
        payUntilNs = nowNs + 1_500_000_000L
        baseMedia = from
        baseRealNs = nowNs
        lineMedia = from
        lineRealNs = nowNs
        measuring = true
        diag.started(startLead)
        askedNs = 0L
        owed = 0.0
        state = PLAYING
    }

    private fun position(): Double = try { player.currentPosition.toDouble() } catch (_: Exception) { 0.0 }

    private fun songEnded() {
        if (state != PLAYING) return
        if (round < rounds - 1) {
            round++
            speed = songRate * (1f + 0.12f * round)
            try { player.seekTo(0) } catch (_: Exception) {}
            startAudio(System.nanoTime(), -startLead * speed.toDouble())
        }
    }

    /**
     * Where the music is right now, in ms. The game's clock runs on real time, which is smooth, and is
     * eased toward what the player reports, which is accurate but coarse. It is only ever nudged a little
     * per frame, so tiles never jump.
     */
    private fun mediaNow(nowNs: Long): Double {
        val dt = (nowNs - baseRealNs) / 1e6
        var est = baseMedia + dt * speed
        // Asking the player where it is costs a little each time, so it is asked ten times a second, not every frame.
        if (nowNs - askedNs >= 100_000_000L) {
            askedNs = nowNs
            val heard = heardPosition(nowNs)
            if (heard > 0) {
                val gap = heard - est
                if (measuring && heard >= 150) {
                    // How far off the early press of "play" was this time; next time it is pressed that much better.
                    measuring = false
                    val line = lineMedia + (nowNs - lineRealNs) / 1e6 * speed
                    val late = (line - heard) / speed      // in real ms, whatever the song's speed
                    diag.startMeasured(late)
                    if (late > -2000 && late < 2000) {
                        startLead = (startLead + late * 0.8).toInt().coerceIn(0, MAX_LEAD)
                        Settings.prefs(context).edit().putInt(leadKey, startLead).apply()
                    }
                }
                owed = gap
                val snap = owed > 250 || owed < -250
                if (snap) {
                    est = heard
                    owed = 0.0
                }
                diag.poll(gap, lastExact, snap)
            }
        }
        // Whatever the clock is off by is paid back gently: at most 8% faster or slower.
        val pay = if (nowNs < payUntilNs) 0.3 else 0.08
        val step = owed.coerceIn(-dt * pay, dt * pay)
        est += step
        owed -= step
        baseMedia = est
        baseRealNs = nowNs
        return est
    }

    /** The player's own idea of where it is, or -1 while it isn't moving yet. */
    private fun heardPosition(nowNs: Long): Double {
        try {
            if (!player.isPlaying) return -1.0
            val pos = player.currentPosition.toDouble()
            if (pos <= 0) return -1.0
            // The precise clock, when the phone offers one and it agrees with the plain position.
            val ts = player.timestamp
            if (ts != null && ts.mediaClockRate > 0f) {
                val exact = ts.anchorMediaTimeUs / 1000.0 + (nowNs - ts.anchorSystemNanoTime) / 1e6 * ts.mediaClockRate
                if (exact > 0 && exact - pos < 150 && pos - exact < 150) {
                    lastExact = true
                    return exact
                }
            }
            lastExact = false
            return pos
        } catch (_: Exception) {
            return -1.0
        }
    }

    override fun frame(): Int {
        val nowNs = System.nanoTime()
        when (state) {
            LEAD_IN -> {
                // The count-in runs in song time too, so tiles fall at one speed before and after the music starts.
                val t = -leadMs + ((nowNs - leadStartNs) / 1e6 * songRate).toInt()
                frozen = t
                // "Play" is pressed a moment before the song is due, because sound takes a moment to start.
                if (t >= -startLead * songRate) startAudio(nowNs, t.toDouble())
                engine.update(frozen - shift)
                return frozen - shift
            }
            COUNT_IN -> {
                if (nowNs - countStartNs >= COUNT_MS * 1_000_000L) {
                    if (pausedInLead) {
                        leadStartNs = nowNs - ((frozen + leadMs) / songRate * 1e6).toLong()
                        state = LEAD_IN
                    } else startAudio(nowNs, position() - startLead * speed.toDouble())
                }
                return frozen - shift
            }
            PLAYING -> {
                var media = mediaNow(nowNs)
                if (round < rounds - 1) media = min(media, roundMs.toDouble())
                // Never backwards: while the music catches up after a start, tiles wait rather than hop back.
                frozen = max(frozen, (round.toLong() * roundMs + media).toInt())
                val now = frozen - shift
                diag.frame(nowNs, frozen, speed)
                engine.update(now)
                if (ducked && nowNs > duckUntilNs) {
                    ducked = false
                    try { player.setVolume(1f, 1f) } catch (_: Exception) {}
                }
                if (engine.dead) end(false)
                else if (engine.finished && now > lastEnd + 900) end(true)
                else if (now > totalMs + 1500) end(true)
                return now
            }
            else -> return frozen - shift
        }
    }

    private fun end(completed: Boolean) {
        state = OVER
        try { player.pause() } catch (_: Exception) {}
        onOver?.invoke(completed)
    }

    override fun duck() {
        ducked = true
        duckUntilNs = System.nanoTime() + 320_000_000L
        try { player.setVolume(0.25f, 0.25f) } catch (_: Exception) {}
    }

    fun pause() {
        if (state == PLAYING) {
            pausedInLead = false
            try { player.pause() } catch (_: Exception) {}
            diag.gap()
            state = PAUSED
        } else if (state == LEAD_IN) {
            pausedInLead = true
            state = PAUSED
        } else if (state == COUNT_IN) {
            state = PAUSED
        }
    }

    fun resume() {
        if (state != PAUSED) return
        countStartNs = System.nanoTime()
        state = COUNT_IN
    }

    fun release() {
        try { player.release() } catch (_: Exception) {}
    }
}
