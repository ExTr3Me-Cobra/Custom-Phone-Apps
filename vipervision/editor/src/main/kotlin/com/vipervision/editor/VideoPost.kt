package com.vipervision.editor

import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import com.t8rin.neural_tools.viper.Rife
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.features.Features
import org.opencv.geometry.Geometry
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The video editor's second pass, after Media3's export: steadies shaky video (OpenCV tracks the
 * picture from frame to frame, the path is smoothed and each frame moved onto it, a little
 * zoomed so no edges show), and fills the gaps slow motion leaves between frames with frames
 * made by RIFE, so slowed parts play smoothly. Frames are decoded, changed and re-encoded
 * (H.264) here; the sound is copied as it is.
 */
object VideoPost {

    /** [stabilize]: 0 off, 1–3 low to high. [smooth]: fill slow motion's gaps up to [fps] frames a second. */
    class Plan(val stabilize: Int, val smooth: Boolean, val fps: Float)

    /** Slow motion is filled up to this many frames a second. */
    const val SMOOTH_FPS = 30f

    /** RIFE works on frames this big (long side); the made-up frames are scaled up after. */
    private const val RIFE_SIZE = 720

    suspend fun process(input: File, output: File, plan: Plan, progress: (String, Float) -> Unit) {
        OpenCVLoader.initLocal()
        val probe = MediaExtractor().apply { setDataSource(input.absolutePath) }
        val videoTrack = (0 until probe.trackCount).first { probe.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        val format = probe.getTrackFormat(videoTrack)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val rotation = if (format.containsKey("rotation-degrees")) format.getInteger("rotation-degrees") else 0
        probe.release()

        val corrections = if (plan.stabilize > 0) analyse(input, plan.stabilize, durationUs) { progress("Steadying… (1/2)", it) } else null
        val zoom = when (plan.stabilize) { 1 -> 1.05; 2 -> 1.08; 3 -> 1.12; else -> 1.0 }
        val rife = if (plan.smooth && Rife.isDownloaded()) Rife.open() else null
        // Gaps are filled up to 30 frames a second: smooth on a phone, and half the made-up
        // frames (and heat) of filling a 60 fps video's gaps to 60.
        val step = (1_000_000.0 / min(plan.fps, SMOOTH_FPS)).toLong()
        val label = when {
            corrections != null && rife != null -> "Steadying and smoothing slow motion… (2/2)"
            corrections != null -> "Steadying… (2/2)"
            else -> "Smoothing slow motion…"
        }
        var encoder: Encoder? = null
        try {
            var index = 0
            var previous: Bitmap? = null
            var previousUs = 0L
            decode(input) { frame, ptsUs ->
                currentCoroutineContext().ensureActive()
                val enc = encoder ?: Encoder(output, frame.width, frame.height, plan.fps, rotation, input).also { encoder = it }
                val steady = corrections?.let { c ->
                    warp(frame, c.getOrElse(index) { Correction(0.0, 0.0, 0.0) }, zoom)
                } ?: frame
                val before = previous
                if (rife != null && before != null) {
                    val gap = ptsUs - previousUs
                    val missing = (gap.toDouble() / step).roundToInt() - 1
                    if (gap > step * 1.5 && missing > 0) {
                        val count = min(missing, 7)
                        val (a, b) = small(before) to small(steady)
                        for (k in 1..count) {
                            val t = k / (count + 1f)
                            val mid = rife.between(a, b, t)
                            val full = Bitmap.createScaledBitmap(mid, steady.width, steady.height, true)
                            if (mid !== full) mid.recycle()
                            enc.write(full, previousUs + (gap * t).toLong())
                            full.recycle()
                        }
                        if (a !== before) a.recycle()
                        if (b !== steady) b.recycle()
                    }
                }
                enc.write(steady, ptsUs)
                before?.recycle()
                if (steady !== frame) frame.recycle()
                previous = steady
                previousUs = ptsUs
                index++
                if (durationUs > 0) progress(label, (ptsUs.toFloat() / durationUs).coerceIn(0f, 1f))
            }
            previous?.recycle()
            encoder?.finish()
        } finally {
            rife?.close()
            encoder?.release()
        }
    }

    /** A copy for RIFE: at most [RIFE_SIZE] px on the long side (it's slow and hot on bigger frames). */
    private fun small(b: Bitmap): Bitmap {
        val long = max(b.width, b.height)
        if (long <= RIFE_SIZE) return b
        val s = RIFE_SIZE.toFloat() / long
        return Bitmap.createScaledBitmap(b, (b.width * s).roundToInt() / 2 * 2, (b.height * s).roundToInt() / 2 * 2, true)
    }

    // ---- Steadying ----------------------------------------------------------------------------

    /** How much to move one frame (pixels, radians) onto the smoothed path. */
    private class Correction(val dx: Double, val dy: Double, val da: Double)

    /** Tracks the picture through every frame and works out each frame's correction. */
    private suspend fun analyse(input: File, level: Int, durationUs: Long, progress: (Float) -> Unit): List<Correction> {
        val moves = ArrayList<DoubleArray>()
        var prev: Mat? = null
        var scale = 1.0
        val fullWidth = MediaExtractor().run {
            setDataSource(input.absolutePath)
            val t = (0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            getTrackFormat(t).getInteger(MediaFormat.KEY_WIDTH).also { release() }
        }
        decode(input, grey = true) { frame, ptsUs ->
            currentCoroutineContext().ensureActive()
            // Moves are measured on the small copy, used on the full frames.
            scale = fullWidth.toDouble() / frame.width
            val rgba = Mat()
            Utils.bitmapToMat(frame, rgba)
            frame.recycle()
            val g = Mat()
            Imgproc.cvtColor(rgba, g, Imgproc.COLOR_RGBA2GRAY)
            rgba.release()
            val p = prev
            moves += if (p == null) doubleArrayOf(0.0, 0.0, 0.0) else motion(p, g)
            p?.release()
            prev = g
            if (durationUs > 0) progress((ptsUs.toFloat() / durationUs).coerceIn(0f, 1f))
        }
        prev?.release()
        // The path so far, smoothed, and the difference.
        val n = moves.size
        val path = Array(n) { DoubleArray(3) }
        for (i in 1 until n) for (k in 0..2) path[i][k] = path[i - 1][k] + moves[i][k]
        val radius = when (level) { 1 -> 12; 2 -> 24; else -> 45 }
        return List(n) { i ->
            val from = max(0, i - radius)
            val to = min(n - 1, i + radius)
            val avg = DoubleArray(3)
            for (j in from..to) for (k in 0..2) avg[k] += path[j][k]
            for (k in 0..2) avg[k] /= (to - from + 1)
            Correction((avg[0] - path[i][0]) * scale, (avg[1] - path[i][1]) * scale, avg[2] - path[i][2])
        }
    }

    /** How the picture moved from [a] to [b] (small greys): x, y, turn. */
    private fun motion(a: Mat, b: Mat): DoubleArray {
        val corners = MatOfPoint()
        val from = MatOfPoint2f()
        val to = MatOfPoint2f()
        val status = MatOfByte()
        val err = MatOfFloat()
        try {
            Features.goodFeaturesToTrack(a, corners, 200, 0.01, 15.0)
            if (corners.rows() < 8) return doubleArrayOf(0.0, 0.0, 0.0)
            from.fromArray(*corners.toArray().map { Point(it.x, it.y) }.toTypedArray())
            Video.calcOpticalFlowPyrLK(a, b, from, to, status, err)
            val s = status.toArray()
            val f = from.toArray()
            val t = to.toArray()
            val keep = s.indices.filter { s[it].toInt() == 1 }
            if (keep.size < 6) return doubleArrayOf(0.0, 0.0, 0.0)
            val m = Geometry.estimateAffinePartial2D(
                MatOfPoint2f(*keep.map { f[it] }.toTypedArray()),
                MatOfPoint2f(*keep.map { t[it] }.toTypedArray())
            )
            if (m.empty()) return doubleArrayOf(0.0, 0.0, 0.0)
            val out = doubleArrayOf(m.get(0, 2)[0], m.get(1, 2)[0], atan2(m.get(1, 0)[0], m.get(0, 0)[0]))
            m.release()
            return out
        } finally {
            corners.release(); from.release(); to.release(); status.release(); err.release()
        }
    }

    /** [frame] moved by [c] and zoomed by [zoom] about its middle. */
    private fun warp(frame: Bitmap, c: Correction, zoom: Double): Bitmap {
        val src = Mat()
        Utils.bitmapToMat(frame, src)
        val cx = frame.width / 2.0
        val cy = frame.height / 2.0
        val a = zoom * cos(c.da)
        val b = zoom * sin(c.da)
        // p' = zoom·R·(p − centre) + centre + zoom·d
        val m = Mat(2, 3, CvType.CV_64F)
        m.put(0, 0, a, -b, cx - a * cx + b * cy + zoom * c.dx)
        m.put(1, 0, b, a, cy - b * cx - a * cy + zoom * c.dy)
        val dst = Mat()
        Imgproc.warpAffine(src, dst, m, Size(frame.width.toDouble(), frame.height.toDouble()), Imgproc.INTER_LINEAR, org.opencv.core.Core.BORDER_REPLICATE)
        val out = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(dst, out)
        src.release(); dst.release(); m.release()
        return out
    }

    // ---- Decoding and encoding ----------------------------------------------------------------

    /** Every frame of [input]'s video, in order, as a bitmap (at most 480 wide when [grey]). */
    private suspend fun decode(input: File, grey: Boolean = false, onFrame: suspend (Bitmap, Long) -> Unit) {
        val extractor = MediaExtractor().apply { setDataSource(input.absolutePath) }
        val track = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
        extractor.selectTrack(track)
        val format = extractor.getTrackFormat(track)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
        decoder.configure(format, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        try {
            while (true) {
                if (!inputDone) {
                    val i = decoder.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buffer = decoder.getInputBuffer(i)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(i, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = decoder.dequeueOutputBuffer(info, 10_000)
                if (o >= 0) {
                    if (info.size > 0) {
                        val image = decoder.getOutputImage(o)
                        val bitmap = image?.let { if (grey) yToBitmap(it) else yuvToBitmap(it) }
                        image?.close()
                        decoder.releaseOutputBuffer(o, false)
                        if (bitmap != null) onFrame(bitmap, info.presentationTimeUs)
                    } else {
                        decoder.releaseOutputBuffer(o, false)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
        } finally {
            runCatching { decoder.stop() }
            decoder.release()
            extractor.release()
        }
    }

    /**
     * A decoded frame to colour pixels (BT.601). The planes are copied row by row into one
     * I420 or NV12/NV21 block and OpenCV converts it natively (much faster, and cooler, than
     * doing every pixel here).
     */
    private fun yuvToBitmap(image: android.media.Image): Bitmap {
        val crop = image.cropRect
        val w = crop.width() and 1.inv()
        val h = crop.height() and 1.inv()
        val (yp, up, vp) = image.planes
        val data = ByteArray(w * h * 3 / 2)
        val y = yp.buffer.duplicate()
        for (row in 0 until h) {
            y.position((row + crop.top) * yp.rowStride + crop.left * yp.pixelStride)
            if (yp.pixelStride == 1) y.get(data, row * w, w)
            else for (col in 0 until w) data[row * w + col] = y.get(y.position() + col * yp.pixelStride)
        }
        val cw = w / 2
        val ch = h / 2
        val u = up.buffer.duplicate()
        val v = vp.buffer.duplicate()
        val code: Int
        if (up.pixelStride == 1 && vp.pixelStride == 1) {
            // Planar: U rows, then V rows.
            for (row in 0 until ch) {
                u.position((row + crop.top / 2) * up.rowStride + crop.left / 2)
                u.get(data, w * h + row * cw, cw)
                v.position((row + crop.top / 2) * vp.rowStride + crop.left / 2)
                v.get(data, w * h + cw * ch + row * cw, cw)
            }
            code = Imgproc.COLOR_YUV2RGBA_I420
        } else {
            // Interleaved: U and V side by side (NV12).
            val urow = ByteArray(w)
            val vrow = ByteArray(w)
            for (row in 0 until ch) {
                val uAt = (row + crop.top / 2) * up.rowStride + (crop.left / 2) * up.pixelStride
                val vAt = (row + crop.top / 2) * vp.rowStride + (crop.left / 2) * vp.pixelStride
                val span = (cw - 1) * up.pixelStride + 1
                u.position(uAt); u.get(urow, 0, minOf(span, u.remaining()))
                v.position(vAt); v.get(vrow, 0, minOf((cw - 1) * vp.pixelStride + 1, v.remaining()))
                val base = w * h + row * w
                for (c in 0 until cw) {
                    data[base + 2 * c] = urow[c * up.pixelStride]
                    data[base + 2 * c + 1] = vrow[c * vp.pixelStride]
                }
            }
            code = Imgproc.COLOR_YUV2RGBA_NV12
        }
        val yuv = Mat(h * 3 / 2, w, CvType.CV_8UC1)
        yuv.put(0, 0, data)
        val rgba = Mat()
        Imgproc.cvtColor(yuv, rgba, code)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Utils.matToBitmap(rgba, out)
        yuv.release(); rgba.release()
        return out
    }

    /** Just the brightness of a decoded frame, shrunk to about 480 wide (for tracking). */
    private fun yToBitmap(image: android.media.Image): Bitmap {
        val crop = image.cropRect
        val step = max(1, crop.width() / 480)
        val w = crop.width() / step
        val h = crop.height() / step
        val yp = image.planes[0]
        val y = yp.buffer
        val px = IntArray(w * h)
        for (row in 0 until h) for (col in 0 until w) {
            val l = y.get((crop.top + row * step) * yp.rowStride + (crop.left + col * step) * yp.pixelStride).toInt() and 255
            px[row * w + col] = (0xFF shl 24) or (l shl 16) or (l shl 8) or l
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** H.264 encoder and MP4 writer; the sound of [soundFrom] is copied in at the end. */
    private class Encoder(output: File, val width: Int, val height: Int, fps: Float, rotation: Int, private val soundFrom: File) {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        private val muxer = MediaMuxer(output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        private var videoTrack = -1
        private var audioTrack = -1
        private var audioFormat: MediaFormat? = null
        private var audioSource = -1
        private var started = false
        private val info = MediaCodec.BufferInfo()

        init {
            val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, (width * height * fps * 0.2f).toInt().coerceIn(2_000_000, 40_000_000))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps.roundToInt())
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            if (rotation != 0) muxer.setOrientationHint(rotation)
            val extractor = MediaExtractor().apply { setDataSource(soundFrom.absolutePath) }
            for (t in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(t)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                    audioFormat = f
                    audioSource = t
                    break
                }
            }
            extractor.release()
        }

        private val rgba = Mat()
        private val yuv = Mat()
        private val i420 = ByteArray(width * height * 3 / 2)
        private val chromaRow = ByteArray(width)

        fun write(frame: Bitmap, ptsUs: Long) {
            val fitted = if (frame.width == width && frame.height == height) frame
            else Bitmap.createScaledBitmap(frame, width, height, true)
            Utils.bitmapToMat(fitted, rgba)
            if (fitted !== frame) fitted.recycle()
            Imgproc.cvtColor(rgba, yuv, Imgproc.COLOR_RGBA2YUV_I420)
            yuv.get(0, 0, i420)
            while (true) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    val image = codec.getInputImage(i)!!
                    fill(image)
                    codec.queueInputBuffer(i, 0, width * height * 3 / 2, ptsUs, 0)
                    break
                }
                drain(false)
            }
            drain(false)
        }

        /** The I420 pixels (made natively by OpenCV) into the encoder's planes, a row at a time. */
        private fun fill(image: android.media.Image) {
            val (yp, up, vp) = image.planes
            val y = yp.buffer
            for (row in 0 until height) {
                if (yp.pixelStride == 1) {
                    y.position(row * yp.rowStride)
                    y.put(i420, row * width, width)
                } else for (col in 0 until width) y.put(row * yp.rowStride + col * yp.pixelStride, i420[row * width + col])
            }
            val cw = width / 2
            val ch = height / 2
            val uFrom = width * height
            val vFrom = uFrom + cw * ch
            val u = up.buffer
            val v = vp.buffer
            if (up.pixelStride == 1 && vp.pixelStride == 1) {
                for (row in 0 until ch) {
                    u.position(row * up.rowStride); u.put(i420, uFrom + row * cw, cw)
                    v.position(row * vp.rowStride); v.put(i420, vFrom + row * cw, cw)
                }
                return
            }
            // Interleaved. U then V in memory (NV12) when U's second byte is V's first.
            val nv12 = run {
                val old = v.get(0)
                u.put(1, (old + 1).toByte())
                val shared = v.get(0) != old
                if (shared) v.put(0, old) else u.put(1, 0)
                shared
            }
            val (first, firstFrom, secondFrom) = if (nv12) Triple(u, uFrom, vFrom) else Triple(v, vFrom, uFrom)
            val stride = if (nv12) up.rowStride else vp.rowStride
            val span = 2 * cw - 1
            for (row in 0 until ch) {
                for (c in 0 until cw) {
                    chromaRow[2 * c] = i420[firstFrom + row * cw + c]
                    if (2 * c + 1 < span) chromaRow[2 * c + 1] = i420[secondFrom + row * cw + c]
                }
                first.position(row * stride)
                first.put(chromaRow, 0, minOf(span, first.remaining()))
                // The very last chroma byte sits outside the first plane's buffer.
                val lastSecond = i420[secondFrom + row * cw + cw - 1]
                if (nv12) v.put(row * vp.rowStride + (cw - 1) * vp.pixelStride, lastSecond)
                else u.put(row * up.rowStride + (cw - 1) * up.pixelStride, lastSecond)
            }
        }

        private fun drain(end: Boolean) {
            while (true) {
                val o = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
                when {
                    o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!end) return
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        videoTrack = muxer.addTrack(codec.outputFormat)
                        audioFormat?.let { audioTrack = muxer.addTrack(it) }
                        muxer.start()
                        started = true
                    }
                    o >= 0 -> {
                        val buffer = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && started) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer.writeSampleData(videoTrack, buffer, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        fun finish() {
            // End of the picture.
            while (true) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    break
                }
                drain(false)
            }
            drain(true)
            // The sound, as it was.
            if (audioTrack >= 0 && started) {
                val extractor = MediaExtractor().apply { setDataSource(soundFrom.absolutePath) }
                extractor.selectTrack(audioSource)
                val buffer = ByteBuffer.allocate(1 shl 20)
                val sample = MediaCodec.BufferInfo()
                while (true) {
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0) break
                    sample.set(0, size, extractor.sampleTime, if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    muxer.writeSampleData(audioTrack, buffer, sample)
                    extractor.advance()
                }
                extractor.release()
            }
        }

        fun release() {
            rgba.release(); yuv.release()
            runCatching { codec.stop() }
            codec.release()
            runCatching { if (started) muxer.stop() }
            muxer.release()
        }
    }
}
