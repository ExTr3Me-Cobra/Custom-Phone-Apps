package com.cobrakeys.app.data

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.cobrakeys.app.level.Analysis
import com.cobrakeys.app.level.AudioAnalyzer
import java.nio.ByteOrder

/** Plays a music file through the analyzer as fast as the phone can decode it (nothing is heard). */
object Decoder {
    /**
     * [stretch] is how the file's own clock ran against a plain count of its samples (1 = the same). The
     * music player keeps time by the file's clock, so the analysis is put on that clock too; otherwise a
     * level made from a file whose two clocks disagree slowly slides out of step with the music.
     */
    class Result(val analysis: Analysis, val durationMs: Int, val stretch: Double = 1.0)

    fun analyze(path: String, progress: (Float) -> Unit = {}): Result {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(path)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    track = i
                    format = f
                    break
                }
            }
            if (track < 0 || format == null) throw IllegalStateException("This file has no audio in it.")
            extractor.selectTrack(track)
            val totalUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L

            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(format, null, null, 0)
            codec.start()

            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            var analyzer: AudioAnalyzer? = null
            var step = 1.0
            var phase = 0.0
            var sum = 0f
            var count = 0
            val out = FloatArray(8192)
            var lastUs = 0L
            var firstUs = Long.MIN_VALUE
            var endUs = 0L
            var framesIn = 0L

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var stalls = 0
            while (!outputDone) {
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
                        if (analyzer == null) {
                            // The analyzer works at 22 kHz; faster files are thinned out to that.
                            val target = if (rate >= 22050) 22050 else rate
                            step = target.toDouble() / rate
                            analyzer = AudioAnalyzer(target)
                        }
                        val buf = codec.getOutputBuffer(outIndex)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        var n = 0
                        if (isFloat) {
                            val fb = buf.asFloatBuffer()
                            val frames = fb.remaining() / channels
                            for (i in 0 until frames) {
                                var mono = 0f
                                for (c in 0 until channels) mono += fb.get()
                                sum += mono / channels
                                count++
                                phase += step
                                if (phase >= 1.0) {
                                    phase -= 1.0
                                    out[n++] = sum / count
                                    sum = 0f; count = 0
                                    if (n == out.size) { analyzer.feed(out, n); n = 0 }
                                }
                            }
                        } else {
                            val sb = buf.asShortBuffer()
                            val frames = sb.remaining() / channels
                            for (i in 0 until frames) {
                                var mono = 0
                                for (c in 0 until channels) mono += sb.get()
                                sum += mono / (32768f * channels)
                                count++
                                phase += step
                                if (phase >= 1.0) {
                                    phase -= 1.0
                                    out[n++] = sum / count
                                    sum = 0f; count = 0
                                    if (n == out.size) { analyzer.feed(out, n); n = 0 }
                                }
                            }
                        }
                        if (n > 0) analyzer.feed(out, n)
                        lastUs = info.presentationTimeUs
                        val bufferFrames = info.size / (if (isFloat) 4 else 2) / channels
                        if (firstUs == Long.MIN_VALUE) firstUs = lastUs
                        framesIn += bufferFrames
                        endUs = lastUs + bufferFrames * 1_000_000L / rate
                        if (totalUs > 0) progress((lastUs.toFloat() / totalUs).coerceIn(0f, 1f))
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (inputDone && ++stalls > 300) {
                    outputDone = true
                }
            }
            val heard = analyzer?.finish() ?: throw IllegalStateException("Could not read the sound in this file.")
            // By the file's clock the sound ran from firstUs to endUs; by counting samples it ran framesIn / rate.
            val counted = framesIn * 1_000_000.0 / rate
            val stretch = if (counted > 5_000_000 && firstUs != Long.MIN_VALUE) (endUs - firstUs) / counted else 1.0
            val a = if (stretch > 0.98 && stretch < 1.02 && Math.abs(stretch - 1.0) > 0.00003)
                Analysis((heard.hopMs * stretch).toFloat(), heard.flux, heard.bright, heard.energy) else heard
            val heardMs = (a.size * a.hopMs).toInt()
            val ms = if (totalUs > 0) (totalUs / 1000).toInt() else heardMs
            return Result(a, ms, stretch)
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }
}
