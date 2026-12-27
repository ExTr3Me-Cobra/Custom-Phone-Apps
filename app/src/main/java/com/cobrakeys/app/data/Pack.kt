package com.cobrakeys.app.data

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Base64
import android.util.Base64OutputStream
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/**
 * A song as one file for the web player: its levels (with beats, bar and colours) and its sound, in one JSON
 * document. The sound is put into AAC, which every phone's browser can play; songs from YouTube are mostly
 * Opus, which an iPhone's browser may not open.
 */
object Pack {
    /** Makes the file (slow: call it off the main thread). Null when the song has no levels or no sound. */
    fun make(context: Context, song: Song): File? {
        val levels = Library.levelsText(song) ?: return null
        val src = Library.audio(song.id)
        if (!src.exists()) return null
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val aac = File(dir, "sound.m4a")
        val converted = try { toAac(src, aac) } catch (_: Throwable) { false }
        val sound = if (converted && aac.length() > 1000) aac else src
        val type = if (sound === aac) "audio/mp4" else "audio/webm"
        val name = song.title.replace(Regex("[^A-Za-z0-9 _-]"), "").trim().take(40).ifEmpty { "song" }
        val out = File(dir, "$name.cobrakeys")
        out.outputStream().buffered().use { o ->
            val head = "{\"format\":\"cobra-keys-song\",\"v\":1,\"id\":" + JSONObject.quote(song.id) +
                ",\"title\":" + JSONObject.quote(song.title) + ",\"artist\":" + JSONObject.quote(song.artist) +
                ",\"durationMs\":" + song.durationMs + ",\"audioType\":\"" + type + "\",\"levels\":" + levels + ",\"audio\":\""
            o.write(head.toByteArray(Charsets.UTF_8))
            Base64OutputStream(o, Base64.NO_WRAP or Base64.NO_CLOSE).use { b -> sound.inputStream().use { it.copyTo(b) } }
            o.write("\"}".toByteArray(Charsets.UTF_8))
        }
        aac.delete()
        return out
    }

    /** Writes [src]'s sound to [out] as AAC in an MP4 file. False when it can't be done. */
    private fun toAac(src: File, out: File): Boolean {
        val ex = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var started = false
        try {
            ex.setDataSource(src.path)
            var track = -1
            for (i in 0 until ex.trackCount) if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; break }
            if (track < 0) return false
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return false
            muxer = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val info = MediaCodec.BufferInfo()

            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                // Already AAC: only moved into an MP4 file, untouched.
                val at = muxer.addTrack(format)
                muxer.start(); started = true
                val buf = ByteBuffer.allocate(1 shl 20)
                while (true) {
                    val size = ex.readSampleData(buf, 0)
                    if (size < 0) break
                    info.set(0, size, ex.sampleTime, if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(at, buf, info)
                    ex.advance()
                }
                return true
            }

            decoder = MediaCodec.createDecoderByType(mime).also { it.configure(format, null, null, 0); it.start() }
            var rate = 0
            var channels = 0
            var pending: ByteArray? = null
            var pos = 0
            var fed = 0L                 // sample frames handed to the encoder
            var inputDone = false
            var decoderDone = false
            var endSent = false
            var at = -1
            val deadline = System.nanoTime() + 180_000_000_000L
            fun startEncoder(f: MediaFormat): Boolean {
                rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val pcm = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else android.media.AudioFormat.ENCODING_PCM_16BIT
                if (pcm != android.media.AudioFormat.ENCODING_PCM_16BIT || channels !in 1..2) return false
                val want = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
                want.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                want.setInteger(MediaFormat.KEY_BIT_RATE, if (channels == 1) 96000 else 128000)
                want.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 16)
                encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).also { it.configure(want, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); it.start() }
                return true
            }
            while (true) {
                if (System.nanoTime() > deadline) return false
                if (!inputDone) {
                    val i = decoder.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val size = ex.readSampleData(decoder.getInputBuffer(i)!!, 0)
                        if (size < 0) { decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { decoder.queueInputBuffer(i, 0, size, ex.sampleTime, 0); ex.advance() }
                    }
                }
                if (!decoderDone && pending == null) {
                    val o = decoder.dequeueOutputBuffer(info, 5000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        if (encoder == null && !startEncoder(decoder.outputFormat)) return false
                    } else if (o >= 0) {
                        if (info.size > 0) {
                            if (encoder == null && !startEncoder(decoder.outputFormat)) return false
                            val b = decoder.getOutputBuffer(o)!!
                            b.position(info.offset); b.limit(info.offset + info.size)
                            pending = ByteArray(info.size).also { b.get(it) }
                            pos = 0
                        }
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) decoderDone = true
                        decoder.releaseOutputBuffer(o, false)
                    }
                }
                val enc = encoder
                if (enc == null) { if (decoderDone) return false else continue }
                val data = pending
                if (data != null) {
                    val i = enc.dequeueInputBuffer(5000)
                    if (i >= 0) {
                        val b = enc.getInputBuffer(i)!!
                        b.clear()
                        val frame = 2 * channels
                        val n = (minOf(b.capacity(), data.size - pos) / frame) * frame
                        b.put(data, pos, n)
                        enc.queueInputBuffer(i, 0, n, fed * 1_000_000L / rate, 0)
                        fed += n / frame
                        pos += n
                        if (n == 0 || pos >= data.size) pending = null
                    }
                } else if (decoderDone && !endSent) {
                    val i = enc.dequeueInputBuffer(5000)
                    if (i >= 0) { enc.queueInputBuffer(i, 0, 0, fed * 1_000_000L / rate, MediaCodec.BUFFER_FLAG_END_OF_STREAM); endSent = true }
                }
                while (true) {
                    val o = enc.dequeueOutputBuffer(info, 0)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { at = muxer.addTrack(enc.outputFormat); muxer.start(); started = true }
                    else if (o >= 0) {
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && started) muxer.writeSampleData(at, enc.getOutputBuffer(o)!!, info)
                        val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        enc.releaseOutputBuffer(o, false)
                        if (end) return started
                    } else break
                }
            }
        } finally {
            try { decoder?.stop() } catch (_: Throwable) {}
            try { decoder?.release() } catch (_: Throwable) {}
            try { encoder?.stop() } catch (_: Throwable) {}
            try { encoder?.release() } catch (_: Throwable) {}
            try { if (started) muxer?.stop() } catch (_: Throwable) {}
            try { muxer?.release() } catch (_: Throwable) {}
            try { ex.release() } catch (_: Throwable) {}
        }
    }
}
