package com.vipervision.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.t8rin.neural_tools.ocr.PaddleOCR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.max

/**
 * Remove text: tap some text and PaddleOCR looks for it just there (nothing is searched for or
 * picked until tapped); what's found turns red, tap it again to let it go, and LaMa fills in
 * where the red text was.
 */
class RemoveTextTool(private val context: Context, private val preview: Bitmap) : StudioTool {
    override val stepName = "Remove text"

    /** The picked bits of text, each as its four corners (fractions of the photo). */
    private var texts by mutableStateOf(listOf<List<Offset>>())

    /** Set while looking for text at a tap. */
    private var busy by mutableStateOf(false)
    private var note by mutableStateOf<String?>(null)

    /** The text finder that ran last (shown under the hint): the server one, or the quick mobile one. */
    private var finder by mutableStateOf<String?>(null)

    /**
     * Whether the stronger (server) text finder is used: downloaded, enough memory, hasn't
     * failed on this phone, and a look around a tap doesn't take very long with it. Otherwise
     * the quick mobile one (always here). Falls back by itself: tapping text is no moment for
     * a question.
     */
    private fun useServerFinder(megapixels: Float): Boolean {
        if (!PaddleOCR.isServerDetectorDownloaded()) return false
        if (!BestModels.hasMemory(context, SERVER_FINDER_RAM_MB)) return false
        if (BestModels.failure(context, BestModels.TEXT_FINDER) != null) return false
        val seconds = BestModels.estimateSeconds(context, BestModels.TEXT_FINDER, megapixels)
        return seconds == null || seconds <= BestModels.SLOW_SECONDS
    }

    private fun inside(p: Offset, q: List<Offset>): Boolean {
        var inside = false
        var j = q.size - 1
        for (i in q.indices) {
            val a = q[i]
            val b = q[j]
            if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x - a.x) * (p.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    /** A tap on picked text lets it go; anywhere else, looks for text there and picks it. */
    private fun tap(p: Offset, scope: kotlinx.coroutines.CoroutineScope) {
        if (busy) return
        val picked = texts.indexOfFirst { inside(p, grown(it, 0.25f)) }
        if (picked >= 0) {
            texts = texts.filterIndexed { i, _ -> i != picked }
            note = null
            return
        }
        busy = true
        note = null
        scope.launch {
            val found = runCatching { withContext(Dispatchers.Default) { findAt(p) } }
                .onFailure { ViperLog.error("TEXT", "looking for text at the tap failed", it) }
                .getOrNull()
            if (found != null) texts = texts + listOf(found) else note = "No text found there. Tap right on the text."
            busy = false
        }
    }

    /**
     * The text under [p], looked for only in the part of the photo around it (a square a third
     * of the photo's longer side across, enlarged when small so fine print is found too).
     */
    private fun findAt(p: Offset): List<Offset>? {
        val pw = preview.width
        val ph = preview.height
        val side = (max(pw, ph) / 3).coerceAtLeast(64)
        val cw = minOf(side, pw)
        val ch = minOf(side, ph)
        val left = ((p.x * pw).toInt() - cw / 2).coerceIn(0, pw - cw)
        val top = ((p.y * ph).toInt() - ch / 2).coerceIn(0, ph - ch)
        val crop = Bitmap.createBitmap(preview, left, top, cw, ch)
        val scale = (960f / max(cw, ch)).coerceIn(1f, 3f)
        val image = if (scale > 1f) Bitmap.createScaledBitmap(crop, (cw * scale).toInt(), (ch * scale).toInt(), true) else crop
        val input = image.copy(Bitmap.Config.ARGB_8888, false)
        // What the finder works on: at most 960 px on the long side.
        val megapixels = (input.width.toFloat() * input.height / 1e6f).coerceAtMost(0.92f)
        var found: List<List<PointF>>? = null
        if (useServerFinder(megapixels)) {
            val started = System.currentTimeMillis()
            runCatching { PaddleOCR.detectText(input, PaddleOCR.Model.English, server = true) }
                .onSuccess {
                    found = it
                    finder = "PP-OCRv5 server (best)"
                    BestModels.noteSpeed(context, BestModels.TEXT_FINDER, megapixels, System.currentTimeMillis() - started)
                }
                .onFailure { BestModels.markFailed(context, BestModels.TEXT_FINDER, it) }
        }
        val boxes = (found ?: PaddleOCR.detectText(input, PaddleOCR.Model.English).also { finder = "PP-OCRv5 mobile (quick)" })
            .filter { it.size == 4 }
            .map { q -> q.map { c: PointF -> Offset((left + c.x / scale) / pw, (top + c.y / scale) / ph) } }
        // The one tapped: the smallest box the tap is in (a line inside a block, not the block).
        return boxes.filter { inside(p, grown(it, 0.25f)) }.minByOrNull { area(it) }
    }

    private fun area(q: List<Offset>): Float =
        hypot(q[1].x - q[0].x, q[1].y - q[0].y) * hypot(q[2].x - q[1].x, q[2].y - q[1].y)

    /** [q] made bigger by [by] of its height all round (text has strokes and shadows past its box). */
    private fun grown(q: List<Offset>, by: Float): List<Offset> {
        val cx = q.sumOf { it.x.toDouble() }.toFloat() / q.size
        val cy = q.sumOf { it.y.toDouble() }.toFloat() / q.size
        // The text's height: the box's shorter side.
        val height = max(1e-4f, minOf(hypot(q[1].x - q[0].x, q[1].y - q[0].y), hypot(q[2].x - q[1].x, q[2].y - q[1].y)))
        return q.map { o ->
            val dx = o.x - cx
            val dy = o.y - cy
            val d = max(1e-6f, hypot(dx, dy))
            Offset(o.x + dx / d * height * by, o.y + dy / d * height * by)
        }
    }

    override suspend fun render(context: Context, full: Bitmap): Bitmap {
        check(texts.isNotEmpty()) { "tap the text to remove first" }
        val w = full.width.toFloat()
        val h = full.height.toFloat()
        val mask = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(mask)
        canvas.drawColor(AColor.BLACK)
        val paint = Paint().apply { color = AColor.WHITE; isAntiAlias = true; style = Paint.Style.FILL }
        texts.forEach { q ->
            val g = grown(q, 0.18f)
            val path = Path().apply {
                moveTo(g[0].x * w, g[0].y * h)
                for (k in 1 until g.size) lineTo(g[k].x * w, g[k].y * h)
                close()
            }
            canvas.drawPath(path, paint)
        }
        ObjectEraser.chooseFillSize(context)
        return ObjectEraser.eraseMask(full, mask).also { mask.recycle() }
    }

    private companion object {
        /** The server text finder peaks at about 1 GB: not for phones with 4 GB or less. */
        const val SERVER_FINDER_RAM_MB = 5_200L
    }

    @Composable
    override fun Screen(onCancel: () -> Unit, onApply: () -> Unit) {
        val red = Color(0xFFFF3030)
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        StudioFrame(
            title = "Remove text",
            shown = preview,
            original = preview,
            photoWidth = preview.width,
            photoHeight = preview.height,
            onCancel = onCancel,
            onApply = onApply,
            onTap = { tap(it, scope) },
            overlay = { rect ->
                texts.forEach { q ->
                    val g = grown(q, 0.18f)
                    val path = androidx.compose.ui.graphics.Path().apply {
                        moveTo(rect.left + g[0].x * rect.width, rect.top + g[0].y * rect.height)
                        for (k in 1 until g.size) lineTo(rect.left + g[k].x * rect.width, rect.top + g[k].y * rect.height)
                        close()
                    }
                    drawPath(path, red.copy(alpha = 0.45f), style = Fill)
                    drawPath(path, red, style = Stroke(1.5.dp.toPx()))
                }
            }
        ) {
            StudioHint(
                when {
                    busy -> "Looking for text there…"
                    note != null -> note!!
                    texts.isEmpty() -> "Tap the text to remove."
                    else -> "Red text is removed (${texts.size}). Tap more, or tap red text to keep it."
                }
            )
            finder?.let { StudioHint("Text finder: $it") }
            if (texts.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Clear", selected = false) { texts = emptyList() }
                }
            }
        }
    }
}
