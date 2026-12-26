package com.vipervision.editor

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Retinexformer (LOL v2 real weights): the stronger Low light model. Brightens dark photos and
 * cleans up their noise and colour far better than Zero-DCE++, which only lifts the tones, but
 * it is heavy: seconds per megapixel, and one to two GB of memory per tile.
 *
 * It looks at a whole tile at once to decide how bright to make it, so small tiles would each
 * come out a slightly different brightness. The tiles are as large as the phone's memory
 * allows (1024, 768 or 512 px) and overlap by 96 px, blended across the overlap. A photo
 * that needs several tiles is first run whole at a reduced size, and each tile's brightness
 * and colour are matched to that (on a PC this cut the tile-to-tile drift to about a third).
 */
object Retinexformer {

    const val FILE = "retinexformer_lol_v2_real.onnx"

    /** Below this (a phone sold as 6 GB) even the smallest tile is too much: Zero-DCE++ instead. */
    const val MIN_RAM_MB = 5_200L

    private const val OVERLAP = 96

    private fun file(context: Context) = File(File(context.filesDir, "ai_models"), FILE)

    /** The largest tile this phone's memory takes (a 1024 px tile peaks at about 2 GB). */
    fun tileSide(context: Context): Int {
        val ram = BestModels.totalRamMb(context)
        return when {
            ram >= 10_500 -> 1024
            ram >= 7_000 -> 768
            else -> 512
        }
    }

    /** Why this phone can't use it (too little memory, or it failed here before); null if it can. */
    fun unavailable(context: Context): String? = when {
        !BestModels.hasMemory(context, MIN_RAM_MB) -> "this phone has too little memory for it"
        BestModels.failure(context, BestModels.RETINEXFORMER) != null -> "it didn't work on this phone before"
        else -> null
    }

    private fun open(context: Context): OrtSession {
        val options = OrtSession.SessionOptions().apply {
            addConfigEntry("mlas.disable_kleidiai", "1")
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            // A quarter less memory at its peak, for a little speed.
            setMemoryPatternOptimization(false)
            setCPUArenaAllocator(false)
        }
        return options.use { OrtEnvironment.getEnvironment().createSession(file(context).absolutePath, it) }
    }

    /** Tile starts along [length]: steps of tile minus overlap, the last one flush with the end. */
    private fun starts(length: Int, tile: Int): List<Int> {
        if (length <= tile) return listOf(0)
        val step = tile - OVERLAP
        val result = ArrayList<Int>()
        var at = 0
        while (at + tile < length) {
            result += at
            at += step
        }
        result += length - tile
        return result
    }

    /** How many times smaller the whole photo is made to fit one tile (for the matching pass). */
    private fun shrink(width: Int, height: Int, tile: Int) = (max(width, height) + tile - 1) / tile

    /** [pixels] ([w]×[h]) as RGB planes 0..1 of [pw]×[ph], the last row and column repeated to fill. */
    private fun planes(pixels: IntArray, w: Int, h: Int, pw: Int, ph: Int, into: FloatArray) {
        val plane = pw * ph
        for (y in 0 until ph) {
            val sy = min(y, h - 1) * w
            for (x in 0 until pw) {
                val p = pixels[sy + min(x, w - 1)]
                val i = y * pw + x
                into[i] = (p shr 16 and 255) / 255f
                into[plane + i] = (p shr 8 and 255) / 255f
                into[2 * plane + i] = (p and 255) / 255f
            }
        }
    }

    /** Megapixels the model actually works through for a [width]×[height] photo (tiles overlap). */
    fun workMegapixels(context: Context, width: Int, height: Int): Float {
        val tile = tileSide(context)
        val w = min(tile, width)
        val h = min(tile, height)
        val tiles = starts(width, tile).size * starts(height, tile).size
        val guide = if (tiles > 1) { val k = shrink(width, height, tile); (width / k).toFloat() * (height / k) / 1e6f } else 0f
        return tiles * (w.toFloat() * h / 1e6f) + guide
    }

    /**
     * About how long a [width]×[height] photo takes on this phone. The first time, the model is
     * timed on one small tile (a second or so); after that the speed of the last real run is used.
     */
    fun estimateSeconds(context: Context, width: Int, height: Int): Float {
        if (BestModels.msPerMegapixel(context, BestModels.RETINEXFORMER) == null) {
            open(context).use { session ->
                val side = 256
                val input = FloatArray(3 * side * side) { 0.2f }
                infer(session, input, side, side) // loads everything; not timed
                val started = System.nanoTime()
                infer(session, input, side, side)
                val ms = max(1L, (System.nanoTime() - started) / 1_000_000)
                BestModels.noteSpeed(context, BestModels.RETINEXFORMER, side * side / 1e6f, ms)
            }
        }
        return BestModels.estimateSeconds(context, BestModels.RETINEXFORMER, workMegapixels(context, width, height)) ?: 0f
    }

    /** One tile through the model: [input] is RGB planes 0..1, [w]×[h] (multiples of 8). */
    private fun infer(session: OrtSession, input: FloatArray, w: Int, h: Int): FloatArray {
        val environment = OrtEnvironment.getEnvironment()
        return OnnxTensor.createTensor(environment, FloatBuffer.wrap(input), longArrayOf(1, 3, h.toLong(), w.toLong())).use { tensor ->
            session.run(mapOf("input" to tensor)).use { result ->
                val values = (result[0] as OnnxTensor).floatBuffer
                FloatArray(values.remaining()).also(values::get)
            }
        }
    }

    /** [image] brightened, the same size. [onProgress]: tiles done so far, of how many. */
    suspend fun run(context: Context, image: Bitmap, onProgress: (done: Int, total: Int) -> Unit): Bitmap {
        check(file(context).isFile) { "Retinexformer isn't downloaded" }
        val width = image.width
        val height = image.height
        val tile = tileSide(context)
        val tw = min(tile, width)
        val th = min(tile, height)
        // The model wants multiples of 8: the tile's last row and column are repeated to fill.
        val pw = (tw + 7) / 8 * 8
        val ph = (th + 7) / 8 * 8
        val xs = starts(width, tile)
        val ys = starts(height, tile)
        val tiles = xs.size * ys.size
        val total = if (tiles > 1) tiles + 1 else 1
        ViperLog.i("AI", "Retinexformer: ${width}×$height in $tiles tiles of ${tw}×$th. ${ViperLog.memory()}")
        val output = image.copy(Bitmap.Config.ARGB_8888, true) ?: error("not enough memory")
        val source = IntArray(tw * th)
        val before = IntArray(tw * th)
        val input = FloatArray(3 * pw * ph)
        val plane = pw * ph
        val started = System.currentTimeMillis()
        var done = 0
        open(context).use { session ->
            // The whole photo, small: what each tile's brightness and colour are matched to.
            var guide: FloatArray? = null
            var guideW = 0
            var guideStride = 0
            var guideH = 0
            val k = shrink(width, height, tile)
            if (tiles > 1) {
                onProgress(0, total)
                guideW = max(8, width / k)
                guideH = max(8, height / k)
                val small = Bitmap.createScaledBitmap(image, guideW, guideH, true)
                val pixels = IntArray(guideW * guideH)
                small.getPixels(pixels, 0, guideW, 0, 0, guideW, guideH)
                if (small !== image) small.recycle()
                guideStride = (guideW + 7) / 8 * 8
                val gh = (guideH + 7) / 8 * 8
                val planes = FloatArray(3 * guideStride * gh)
                planes(pixels, guideW, guideH, guideStride, gh, planes)
                guide = infer(session, planes, guideStride, gh)
                done++
            }
            val gain = FloatArray(3)
            for ((row, top) in ys.withIndex()) {
                for ((column, left) in xs.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    onProgress(done, total)
                    image.getPixels(source, 0, tw, left, top, tw, th)
                    planes(source, tw, th, pw, ph, input)
                    val result = infer(session, input, pw, ph)
                    gain.fill(1f)
                    guide?.let { g ->
                        val x0 = (left / k).coerceIn(0, guideW - 1)
                        val x1 = ((left + tw) / k).coerceIn(x0 + 1, guideW)
                        val y0 = (top / k).coerceIn(0, guideH - 1)
                        val y1 = ((top + th) / k).coerceIn(y0 + 1, guideH)
                        val guidePlane = g.size / 3
                        for (c in 0 until 3) {
                            var wanted = 0.0
                            for (y in y0 until y1) for (x in x0 until x1) wanted += g[c * guidePlane + y * guideStride + x].coerceIn(0f, 1f)
                            wanted /= (x1 - x0) * (y1 - y0)
                            var got = 0.0
                            for (y in 0 until th step 2) for (x in 0 until tw step 2) got += result[c * plane + y * pw + x].coerceIn(0f, 1f)
                            got /= ((th + 1) / 2) * ((tw + 1) / 2)
                            gain[c] = (wanted / max(got, 1e-3)).toFloat().coerceIn(0.5f, 2f)
                        }
                    }
                    // Blended into what the tiles to the left and above already wrote, across
                    // the overlap with them.
                    val overlapX = if (column > 0) xs[column - 1] + tw - left else 0
                    val overlapY = if (row > 0) ys[row - 1] + th - top else 0
                    output.getPixels(before, 0, tw, left, top, tw, th)
                    for (y in 0 until th) {
                        val ay = if (y < overlapY) (y + 0.5f) / overlapY else 1f
                        for (x in 0 until tw) {
                            val ax = if (x < overlapX) (x + 0.5f) / overlapX else 1f
                            val a = min(ax, ay)
                            val i = y * pw + x
                            var r = (result[i] * gain[0]).coerceIn(0f, 1f) * 255f
                            var g = (result[plane + i] * gain[1]).coerceIn(0f, 1f) * 255f
                            var b = (result[2 * plane + i] * gain[2]).coerceIn(0f, 1f) * 255f
                            val o = y * tw + x
                            if (a < 1f) {
                                val p = before[o]
                                r = (p shr 16 and 255) * (1 - a) + r * a
                                g = (p shr 8 and 255) * (1 - a) + g * a
                                b = (p and 255) * (1 - a) + b * a
                            }
                            before[o] = (source[o] and -0x1000000) or
                                ((r + 0.5f).toInt() shl 16) or ((g + 0.5f).toInt() shl 8) or (b + 0.5f).toInt()
                        }
                    }
                    output.setPixels(before, 0, tw, left, top, tw, th)
                    done++
                }
            }
        }
        onProgress(total, total)
        BestModels.noteSpeed(context, BestModels.RETINEXFORMER, workMegapixels(context, width, height), System.currentTimeMillis() - started)
        return output
    }
}
