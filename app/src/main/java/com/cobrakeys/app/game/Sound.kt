package com.cobrakeys.app.game

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import android.media.PlaybackParams
import com.cobrakeys.app.level.AudioAnalyzer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** The song's sound during a play, and the one clock the tiles follow. Positions are in the level's ms. */
interface Sound {
    val durationMs: Int
    /** Silence played ahead of the song (song ms), so the clock is locked on before the first note; 0 if none. */
    val preRollMs: Int
    /** True when the last [position] came from the phone's precise sound clock. */
    val exact: Boolean
    /** True when the sound broke down and another way of playing it should be tried. */
    val failed: Boolean
    /** For the timing report: how far the sound output says it runs behind, through the song; "" when unknown. */
    fun delays(): String = ""
    /** For the timing report. */
    fun info(): String
    /** Plays the song from the top, after [preRollMs] of silence. */
    fun begin(speed: Float)
    fun pause()
    /** Carries on after [pause]. */
    fun resume()
    /** Where in the song the sound coming out of the phone is at [nowNs]; NaN while that isn't known. */
    fun position(nowNs: Long): Double
    /** The last position that was known. */
    fun last(): Double
    /** True once the whole song has been heard. */
    fun ended(nowNs: Long): Boolean
    fun volume(v: Float)
    fun release()
}

/**
 * The game's own player. It decodes the song exactly as the level maker did when it listened to it, and
 * counts every sample it hands to the phone's sound output; the phone reports, sample for sample, how many
 * have come out of the speaker. The level's times are sample counts too, so "sample 4,410,000 is coming out
 * now" is the same statement as "the level is 100 seconds in": the two cannot slide apart, whatever the
 * file's own timestamps say and however long the song is. Silence is played before the song (the clock is
 * already locked when the first note comes) and after it (the clock keeps going past the end).
 *
 * [hopMs] is the step of the song's saved analysis; it tells whether the level was laid out on a stretched
 * clock (as two earlier versions of the app did), in which case positions are stretched the same way.
 */
class TrackSound(private val path: String, private val hopMs: Float) : Sound {
    override val durationMs: Int
    override val preRollMs = 800
    override var exact = false
        private set
    @Volatile override var failed = false
        private set

    private class Run(val speed: Float) {
        val lock = Object()
        @Volatile var track: AudioTrack? = null
        @Volatile var quit = false
        @Volatile var paused = false
        @Volatile var playNs = 0L
        @Volatile var rate = 0
        @Volatile var leadFrames = 0L
        @Volatile var written = 0L           // frames handed over so far: silence, song, silence
        @Volatile var songFrames = -1L       // the song's length in frames, once its end has been read
        @Volatile var msPerFrame = 0.0
        @Volatile var latencyFrames = 0L
        var thread: Thread? = null
    }

    private var run: Run? = null
    private var volume = 1f
    private var lastPos = Double.NaN
    private var lastFrames = 0L
    private val stamp = AudioTimestamp()
    private val delayAt = ArrayList<Float>()
    private val delayMs = ArrayList<Float>()

    override fun delays(): String {
        if (delayAt.size < 30 || durationMs <= 0) return ""
        val parts = (0 until 6).map { k ->
            val v = delayMs.filterIndexed { i, _ -> delayAt[i] >= durationMs * k / 6f && delayAt[i] < durationMs * (k + 1) / 6f }.sorted()
            if (v.isEmpty()) "-" else Math.round(v[v.size / 2]).toString()
        }
        return parts.joinToString(" ")
    }
    private var infoRate = 0
    private var infoScale = 1.0

    init {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            val format = audioTrackOf(extractor) ?: throw IllegalStateException("no audio")
            durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) (format.getLong(MediaFormat.KEY_DURATION) / 1000).toInt() else 0
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            if (AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) <= 0)
                throw IllegalStateException("the phone can't play $rate Hz")
        } finally {
            extractor.release()
        }
    }

    private fun audioTrackOf(extractor: MediaExtractor): MediaFormat? {
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                extractor.selectTrack(i)
                return f
            }
        }
        return null
    }

    override fun info(): String =
        "the game's own player (counts samples), $infoRate Hz" + if (abs(infoScale - 1.0) > 1e-6) ", level clock x${"%.6f".format(infoScale)}" else ""

    override fun begin(speed: Float) {
        stop()
        delayAt.clear(); delayMs.clear()
        lastPos = Double.NaN
        lastFrames = 0
        val r = Run(speed)
        run = r
        r.thread = Thread({ work(r) }, "cobra-sound").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    private fun stop() {
        val r = run ?: return
        run = null
        r.quit = true
        synchronized(r.lock) {
            try { r.track?.pause() } catch (_: Exception) {}
            r.lock.notifyAll()
        }
    }

    override fun pause() {
        val r = run ?: return
        synchronized(r.lock) {
            r.paused = true
            try { r.track?.pause() } catch (_: Exception) {}
        }
    }

    override fun resume() {
        val r = run ?: return
        synchronized(r.lock) {
            r.paused = false
            r.playNs = System.nanoTime()
            try { r.track?.play() } catch (_: Exception) {}
            r.lock.notifyAll()
        }
    }

    override fun volume(v: Float) {
        volume = v
        try { run?.track?.setVolume(v) } catch (_: Exception) {}
    }

    override fun last(): Double = if (lastPos.isNaN()) -preRollMs.toDouble() else lastPos

    override fun position(nowNs: Long): Double {
        val r = run ?: return Double.NaN
        val t = r.track ?: return Double.NaN
        if (r.paused || r.rate <= 0) return Double.NaN
        var frames = Double.NaN
        try {
            // The precise way: the phone says "frame N came out of the speaker at time T". Stamps from before
            // play was (last) pressed are stale and are passed over.
            if (t.getTimestamp(stamp) && stamp.nanoTime >= r.playNs && stamp.framePosition > 0 && nowNs - stamp.nanoTime < 3_000_000_000L) {
                frames = stamp.framePosition + (nowNs - stamp.nanoTime) / 1e9 * r.rate * r.speed
                exact = true
                // For the report: frames the phone has taken in, less frames it says have come out, is the delay
                // the phone believes its output has (over Bluetooth, mostly the earbuds). If that belief shifts
                // during a song while the earbuds' real delay doesn't, tiles shift against the sound.
                val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                if (delayAt.size < 20000) {
                    delayAt += ((frames - r.leadFrames) * r.msPerFrame).toFloat()
                    delayMs += ((head - frames) * 1000.0 / r.rate / r.speed).toFloat()
                }
            } else if (nowNs - r.playNs > 500_000_000L) {
                // A phone that gives no such stamps: how many frames it has taken, less what is still on its way out.
                val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                if (head > 0) frames = (head - r.latencyFrames).toDouble()
                exact = false
            }
        } catch (_: Exception) {
        }
        if (frames.isNaN()) return Double.NaN
        frames = min(frames, r.written.toDouble())
        lastFrames = frames.toLong()
        lastPos = (frames - r.leadFrames) * r.msPerFrame
        return lastPos
    }

    override fun ended(nowNs: Long): Boolean {
        val r = run ?: return false
        return r.songFrames >= 0 && lastFrames - r.leadFrames >= r.songFrames
    }

    override fun release() = stop()

    private fun makeTrack(r: Run, rate: Int, channels: Int): AudioTrack {
        val shape = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val least = AudioTrack.getMinBufferSize(rate, shape, AudioFormat.ENCODING_PCM_16BIT)
        // Room for a quarter of a second, and several times the least the phone asks for (playing faster needs more).
        val bytes = max(least * 4, rate * channels * 2 / 4)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(shape).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(bytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) { track.release(); throw IllegalStateException("no sound output") }
        if (r.speed != 1f) track.playbackParams = PlaybackParams().setSpeed(r.speed).setPitch(1f)
        track.setVolume(volume)

        // The level's clock: a frame is 1/rate of a second. A level made by a version that stretched its clock
        // onto the file's timestamps says so through its step size, and gets the same stretch here.
        val target = if (rate >= 22050) 22050 else rate
        val plain = AudioAnalyzer.HOP * 1000f / target
        var scale = if (hopMs > 0f) (hopMs / plain).toDouble() else 1.0
        if (scale < 0.98 || scale > 1.02 || abs(scale - 1.0) < 2e-6) scale = 1.0
        r.msPerFrame = 1000.0 / rate * scale
        r.leadFrames = preRollMs.toLong() * rate / 1000
        r.rate = rate
        infoRate = rate
        infoScale = scale
        // Only for phones without precise stamps: the delay the phone admits to, beyond its own buffer.
        try {
            val ms = (AudioTrack::class.java.getMethod("getLatency").invoke(track) as Int) - track.bufferSizeInFrames * 1000 / rate
            r.latencyFrames = (ms.coerceIn(0, 2000).toLong() * rate / 1000 * r.speed).toLong()
        } catch (_: Exception) {
            r.latencyFrames = (rate * 0.06f * r.speed).toLong()
        }
        synchronized(r.lock) {
            r.track = track
            if (!r.paused) {
                r.playNs = System.nanoTime()
                track.play()
            }
        }
        return track
    }

    private fun write(r: Run, track: AudioTrack, data: ShortArray, length: Int, channels: Int) {
        var off = 0
        while (off < length && !r.quit) {
            synchronized(r.lock) { while (r.paused && !r.quit) r.lock.wait(250) }
            if (r.quit) return
            val w = track.write(data, off, length - off, AudioTrack.WRITE_BLOCKING)
            if (w < 0) throw java.io.IOException("sound output closed ($w)")
            off += w
            r.written += w / channels
            if (w == 0) Thread.sleep(4)
        }
    }

    /** One play of the song: silence, every sample of the song in order, silence until told to stop. */
    private fun work(r: Run) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var track: AudioTrack? = null
        try {
            extractor.setDataSource(path)
            val format = audioTrackOf(extractor) ?: throw IllegalStateException("no audio")
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            var outChannels = 2
            var pcm = ShortArray(16384)
            val silence = ShortArray(4096)
            var counted = 0L

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var stalls = 0
            while (!outputDone && !r.quit) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10000)
                    if (inIndex >= 0) {
                        val buf = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, 10000)
                if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val f = codec.outputFormat
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (outIndex >= 0) {
                    stalls = 0
                    if (info.size > 0) {
                        if (track == null) {
                            outChannels = min(2, channels)
                            track = makeTrack(r, rate, outChannels)
                            var left = r.leadFrames * outChannels
                            while (left > 0 && !r.quit) {
                                val n = min(left, silence.size.toLong()).toInt()
                                write(r, track, silence, n, outChannels)
                                left -= n
                            }
                        }
                        val buf = codec.getOutputBuffer(outIndex)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        val frames: Int
                        if (isFloat) {
                            val fb = buf.asFloatBuffer()
                            frames = fb.remaining() / channels
                            if (pcm.size < frames * outChannels) pcm = ShortArray(frames * outChannels)
                            var n = 0
                            for (i in 0 until frames) {
                                for (c in 0 until channels) {
                                    val v = fb.get()
                                    if (c < outChannels) pcm[n++] = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                                }
                            }
                        } else {
                            val sb = buf.asShortBuffer()
                            frames = sb.remaining() / channels
                            if (pcm.size < frames * outChannels) pcm = ShortArray(frames * outChannels)
                            if (channels == outChannels) sb.get(pcm, 0, frames * channels)
                            else {
                                var n = 0
                                for (i in 0 until frames) for (c in 0 until channels) { val v = sb.get(); if (c < outChannels) pcm[n++] = v }
                            }
                        }
                        counted += frames
                        write(r, track, pcm, frames * outChannels, outChannels)
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (inputDone && ++stalls > 300) {
                    outputDone = true
                }
            }
            if (track == null) throw IllegalStateException("no sound in the file")
            r.songFrames = counted
            while (!r.quit) write(r, track, silence, silence.size / outChannels * outChannels, outChannels)
        } catch (_: Exception) {
            if (!r.quit) failed = true
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
            synchronized(r.lock) {
                try { track?.pause(); track?.flush() } catch (_: Exception) {}
                try { track?.release() } catch (_: Exception) {}
                r.track = null
            }
        }
    }
}

/** The phone's ordinary music player: the stand-by for a file [TrackSound] can't play. Its clock is the player's own. */
class PlayerSound(path: String) : Sound {
    override val preRollMs = 0
    override var exact = false
        private set
    override val failed = false
    private var begun = false
    @Volatile private var done = false
    private var speed = 1f

    private val player = MediaPlayer().apply {
        setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        )
        setDataSource(path)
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
        setOnCompletionListener { done = true }
    }
    override val durationMs: Int = player.duration

    override fun info() = "the phone's music player"

    override fun begin(speed: Float) {
        this.speed = speed
        done = false
        try {
            if (begun) player.seekTo(0)
            begun = true
            player.start()
            if (speed != 1f) player.playbackParams = PlaybackParams().setSpeed(speed)
        } catch (_: Exception) {
        }
    }

    override fun pause() { try { player.pause() } catch (_: Exception) {} }

    override fun resume() {
        try {
            player.start()
            if (speed != 1f) player.playbackParams = PlaybackParams().setSpeed(speed)
        } catch (_: Exception) {
        }
    }

    override fun last(): Double = try { player.currentPosition.toDouble() } catch (_: Exception) { 0.0 }

    override fun position(nowNs: Long): Double {
        try {
            if (!player.isPlaying) return Double.NaN
            val pos = player.currentPosition.toDouble()
            if (pos <= 0) return Double.NaN
            // The precise clock, when the phone offers one and it agrees with the plain position.
            val ts = player.timestamp
            if (ts != null && ts.mediaClockRate > 0f) {
                val precise = ts.anchorMediaTimeUs / 1000.0 + (nowNs - ts.anchorSystemNanoTime) / 1e6 * ts.mediaClockRate
                if (precise > 0 && precise - pos < 150 && pos - precise < 150) {
                    exact = true
                    return precise
                }
            }
            exact = false
            return pos
        } catch (_: Exception) {
            return Double.NaN
        }
    }

    override fun ended(nowNs: Long) = done
    override fun volume(v: Float) { try { player.setVolume(v, v) } catch (_: Exception) {} }
    override fun release() { try { player.release() } catch (_: Exception) {} }
}
