package com.vipervision.editor

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/** What happens to the sound where the video is sped up or slowed down. */
enum class SpeedSoundMode { Mute, KeepPitch, ShiftPitch, SlowMoEffect }

/**
 * The sound of a sped-up or slowed-down part, after Media3's speed change (which lets the pitch
 * drop or rise with the speed, like a record played slower or faster). Times are the saved
 * video's, starting at 0: the changed part runs from [fromUs] to [toUs] (the whole video when
 * [toUs] is [Long.MAX_VALUE]).
 *
 * - [SpeedSoundMode.ShiftPitch]: left as it is.
 * - [SpeedSoundMode.Mute]: silent there.
 * - [SpeedSoundMode.KeepPitch]: the pitch moved back to normal (by 1 / [speed]).
 * - [SpeedSoundMode.SlowMoEffect]: replaced by a made-up slow-motion sound: a deep falling
 *   "whoom" at the start, a low pulsing drone with heartbeat thumps through it, and a rising
 *   sweep as normal speed comes back.
 */
class SpeedSound(
    private val mode: SpeedSoundMode,
    private val speed: Float,
    private val fromUs: Long,
    private val toUs: Long
) : BaseAudioProcessor() {

    private val pitch = SonicAudioProcessor().apply { setPitch(1f / speed) }
    private var framesDone = 0L
    private var inPitch = false
    private var out = ByteBuffer.allocate(0)

    // The made-up sound's state.
    private var noise = 0f
    private var seed = 0x2545F491

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        if (mode == SpeedSoundMode.KeepPitch) pitch.configure(inputAudioFormat)
        return inputAudioFormat
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        framesDone = 0
        inPitch = false
        noise = 0f
        if (mode == SpeedSoundMode.KeepPitch) pitch.flush(AudioProcessor.StreamMetadata.DEFAULT)
    }

    override fun onReset() {
        pitch.reset()
        pitch.setPitch(1f / speed)
    }

    private val rate get() = inputAudioFormat.sampleRate
    private val channels get() = inputAudioFormat.channelCount
    private fun frameAt(us: Long): Long = if (us == Long.MAX_VALUE) Long.MAX_VALUE else us * rate / 1_000_000L

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytesPerFrame = 2 * channels
        val frames = inputBuffer.remaining() / bytesPerFrame
        if (frames == 0) return
        out.clear()
        val start = frameAt(fromUs)
        val end = frameAt(toUs)
        var done = 0
        while (done < frames) {
            val at = framesDone + done
            val inside = at in start until end
            val boundary = if (inside) end else if (at < start) start else Long.MAX_VALUE
            val n = minOf((frames - done).toLong(), boundary - at).toInt()
            val slice = inputBuffer.duplicate().order(ByteOrder.nativeOrder())
            slice.position(inputBuffer.position() + done * bytesPerFrame)
            slice.limit(slice.position() + n * bytesPerFrame)
            if (!inside) {
                finishPitch()
                append(slice)
            } else when (mode) {
                SpeedSoundMode.ShiftPitch -> append(slice)
                SpeedSoundMode.Mute -> appendSilence(n * bytesPerFrame)
                SpeedSoundMode.KeepPitch -> {
                    if (!inPitch) {
                        pitch.flush(AudioProcessor.StreamMetadata.DEFAULT)
                        inPitch = true
                    }
                    pitch.queueInput(slice)
                    append(pitch.output)
                }
                SpeedSoundMode.SlowMoEffect -> appendEffect(at - start, end - start, n)
            }
            done += n
        }
        framesDone += frames
        inputBuffer.position(inputBuffer.position() + frames * bytesPerFrame)
        out.flip()
        replaceOutputBuffer(out.remaining()).put(out).flip()
    }

    override fun onQueueEndOfStream() {
        if (!inPitch) return
        out.clear()
        finishPitch()
        out.flip()
        if (out.hasRemaining()) replaceOutputBuffer(out.remaining()).put(out).flip()
    }

    /** Leaving the part whose pitch is moved: what the pitch mover still holds comes out. */
    private fun finishPitch() {
        if (!inPitch) return
        inPitch = false
        pitch.queueEndOfStream()
        while (true) {
            val b = pitch.output
            if (!b.hasRemaining()) break
            append(b)
        }
    }

    private fun room(bytes: Int) {
        if (out.remaining() >= bytes) return
        val bigger = ByteBuffer.allocate(maxOf(out.capacity() * 2, out.position() + bytes, 1 shl 14)).order(ByteOrder.nativeOrder())
        out.flip()
        bigger.put(out)
        out = bigger
    }

    private fun append(b: ByteBuffer) {
        room(b.remaining())
        out.put(b)
    }

    private fun appendSilence(bytes: Int) {
        room(bytes)
        repeat(bytes) { out.put(0) }
    }

    /** [n] frames of the made-up slow-motion sound, starting [offset] frames into a part [length] frames long. */
    private fun appendEffect(offset: Long, length: Long, n: Int) {
        room(n * 2 * channels)
        val sr = rate.toDouble()
        val total = if (length == Long.MAX_VALUE) Double.MAX_VALUE else length / sr
        for (i in 0 until n) {
            val t = (offset + i) / sr
            val s = (effectSample(t, total) * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            repeat(channels) { out.putShort(s) }
        }
    }

    private fun random(): Float {
        seed = seed xor (seed shl 13)
        seed = seed xor (seed ushr 17)
        seed = seed xor (seed shl 5)
        return (seed and 0xFFFF) / 32768f - 1f
    }

    /** The slow-motion sound at [t] seconds into a part [total] seconds long, about −1..1. */
    private fun effectSample(t: Double, total: Double): Float {
        val left = total - t
        var v = 0.0
        // The opening "whoom": a deep falling tone, and a rush of air that dies away.
        val fallTime = 1.4
        if (t < fallTime * 2) {
            val ratio = 38.0 / 220.0
            val phase = 2 * PI * 220.0 * fallTime / ln(ratio) * (ratio.pow(minOf(t, fallTime) / fallTime) - 1) +
                (if (t > fallTime) 2 * PI * 38.0 * (t - fallTime) else 0.0)
            val env = minOf(1.0, t / 0.015) * exp(-t / 0.7)
            v += 0.75 * env * sin(phase)
        }
        // Air: noise through a filter that closes as it falls.
        val cutoff = 0.25 * exp(-t / 0.5) + 0.02
        noise += ((random() - noise) * cutoff).toFloat()
        v += 0.9 * noise * minOf(1.0, t / 0.03) * exp(-t / 0.45)
        // The drone: two low tones a fifth apart, slowly swelling and fading.
        val swell = minOf(1.0, t / 0.8) * minOf(1.0, left / 0.5).coerceAtLeast(0.0)
        val tremolo = 0.75 + 0.25 * sin(2 * PI * 0.4 * t)
        v += 0.22 * swell * tremolo * (sin(2 * PI * 55.0 * t) + 0.6 * sin(2 * PI * 82.4 * t))
        // Heartbeat: lub-dub every 1.2 s.
        if (t > 0.9) {
            val beat = (t - 0.9) % 1.2
            v += 0.55 * swell * thump(beat) + 0.4 * swell * thump(beat - 0.28)
        }
        // The way back: a rising sweep over the last moment.
        val back = 0.7
        if (left < back && total != Double.MAX_VALUE) {
            val u = (back - left) / back
            val f = 45.0 * (260.0 / 45.0).pow(u)
            v += 0.4 * u * u * sin(2 * PI * f * (t - (total - back)))
        }
        return tanh(v).toFloat()
    }

    private fun thump(t: Double): Double =
        if (t < 0 || t > 0.3) 0.0 else sin(2 * PI * 48.0 * t) * exp(-t / 0.07) * minOf(1.0, t / 0.004)
}
