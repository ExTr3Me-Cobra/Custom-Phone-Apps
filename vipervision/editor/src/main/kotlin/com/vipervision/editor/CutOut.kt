package com.vipervision.editor

import android.graphics.Bitmap
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arkivanov.essenty.lifecycle.LifecycleRegistry
import com.arkivanov.essenty.lifecycle.destroy
import com.t8rin.imagetoolbox.core.domain.model.pt
import com.t8rin.imagetoolbox.core.resources.Icons
import com.t8rin.imagetoolbox.core.resources.icons.AutoAwesome
import com.t8rin.imagetoolbox.core.resources.icons.Close
import com.t8rin.imagetoolbox.core.resources.icons.Done
import com.t8rin.imagetoolbox.core.resources.icons.Eraser
import com.t8rin.imagetoolbox.core.resources.icons.MoreVert
import com.t8rin.imagetoolbox.core.resources.icons.Redo
import com.t8rin.imagetoolbox.core.resources.icons.TouchApp
import com.t8rin.imagetoolbox.core.resources.icons.Undo
import com.t8rin.imagetoolbox.core.settings.presentation.provider.LocalSettingsState
import com.t8rin.imagetoolbox.core.settings.presentation.provider.LocalSimpleSettingsInteractor
import com.t8rin.imagetoolbox.core.ui.widget.modifier.HelperGridParams
import com.t8rin.imagetoolbox.feature.draw.domain.DrawPathMode
import com.t8rin.imagetoolbox.feature.erase_background.domain.model.BgModelType
import com.t8rin.imagetoolbox.feature.erase_background.presentation.components.BitmapEraser
import com.t8rin.imagetoolbox.feature.erase_background.presentation.screenLogic.EraseBackgroundComponent
import com.t8rin.neural_tools.bgremover.BgRemover
import com.t8rin.neural_tools.bgremover.Sam2
import com.t8rin.neural_tools.bgremover.MobileSAM
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt



/**
 * One use of the Cut out tool. It runs Image Toolbox's Background Remover ([component]) on the
 * upright photo: its auto models, brushes and trimming, plus Smart select, which turns rough
 * painting into SAM 2.1 (Segment Anything) prompts, optionally with BiRefNet refining the edge.
 */
class CutOutSession internal constructor(
    val component: EraseBackgroundComponent,
    private val lifecycle: LifecycleRegistry
) {
    /** Bumped to set Smart select up again (after its model was downloaded). */
    var setupRuns by mutableIntStateOf(0)
    var shape by mutableStateOf<DrawPathMode>(DrawPathMode.Free)
    var strokeWidth by mutableFloatStateOf(20f)
    var softness by mutableFloatStateOf(0f)
    var ghostAlpha by mutableFloatStateOf(0.2f)
    var panEnabled by mutableStateOf(false)
    var busyMessage by mutableStateOf<String?>(null)

    /**
     * What's highlighted in each mode: Cut out's (red) marks what to keep, Restore's (green)
     * erases from that: what not to keep after all. Both stay when switching modes; nothing
     * happens to the photo until Process.
     */
    val cutPaint = PaintSession(PaintPurpose.Heal).apply { brushRadiusDp = 22f }
    val restorePaint = PaintSession(PaintPurpose.Heal).apply { brushRadiusDp = 22f }

    /** The highlights of the mode that's on. */
    val smartPaint: PaintSession get() = if (smartRestore) restorePaint else cutPaint

    /** Whether anything is highlighted and not processed yet. */
    val hasHighlights: Boolean get() = cutPaint.strokes.any { !it.exclude } || restorePaint.strokes.any { !it.exclude }

    /**
     * Everything Undo can take back, oldest first: a highlight painted in one of the modes, or
     * a change to the cut-out (Process, Refine edges).
     */
    internal sealed class Step {
        class Painted(val restore: Boolean) : Step()

        /** [cut] and [restore]: the highlights Process used up (put back by Undo); null for Refine edges. */
        class Changed(val previous: Bitmap, val cut: List<ScreenStroke>?, val restore: List<ScreenStroke>?) : Step()
    }

    internal val steps = androidx.compose.runtime.mutableStateListOf<Step>()

    init {
        cutPaint.onStroke = { steps.add(Step.Painted(false)) }
        restorePaint.onStroke = { steps.add(Step.Painted(true)) }
    }

    /** Remembers the cut-out as it was before a change, for Undo. */
    internal fun rememberChange(previous: Bitmap, cut: List<ScreenStroke>?, restore: List<ScreenStroke>?) {
        steps.add(Step.Changed(previous, cut, restore))
        // Each holds a whole photo: only the last few can be undone.
        val changes = steps.indices.filter { steps[it] is Step.Changed }
        if (changes.size > MAX_CHANGES) steps.removeRange(0, changes[changes.size - MAX_CHANGES - 1] + 1)
    }

    /** The photo Smart select works on (the current cut-out state), full size and screen size. */
    internal var samSource: Bitmap? = null
    var samPreviewSource by mutableStateOf<Bitmap?>(null)
        internal set

    /**
     * Smart select's latest guess for each mode at screen size, as a tint over what would be
     * kept (Cut out, red) or brought back (Restore, green), or null. The photo itself isn't
     * changed until Process / ✓. Both are drawn, Restore's on top: where they overlap Restore
     * wins, as it does when processed (cut out first, then brought back).
     */
    /**
     * Refine edges on paint that isn't processed yet: what Process would give, with its edge
     * refined, for exactly these highlights. Process applies it as it is; painting more drops it.
     */
    class Refined(val result: Bitmap, val cut: List<ScreenStroke>, val restore: List<ScreenStroke>)
    var refined: Refined? = null
    var cutPreview by mutableStateOf<Bitmap?>(null)
        internal set
    var restorePreview by mutableStateOf<Bitmap?>(null)
        internal set
    internal var samSession: Sam2.Session? = null

    /** The mode: Restore (green: what's highlighted is taken out of the red, "not this part") or Cut out (red: kept). */
    var smartRestore by mutableStateOf(false)
    internal val samLock = Mutex()

    /** Forget Smart select's prepared photo (after the cut-out or the mode changed); highlights stay. */
    internal fun resetSmart() {
        samSession?.close()
        samSession = null
        samSource = null
        samPreviewSource = null
    }

    /** After the cut-out changed: Smart select works on the cut-out, so it's prepared again. */
    internal fun cutOutChanged() = resetSmart()

    private companion object {
        const val MAX_CHANGES = 4
    }

    fun close() {
        resetSmart()
        lifecycle.destroy()
    }
}

/** The highlight colours: Cut out (what to keep) red, Restore (what to bring back) green. */
internal const val CUT_RGB = 0xFF3B30
internal const val RESTORE_RGB = 0x34C759
/** How dark the preview tints are: the same as a stroke looks once it lies on its tint (0.5 over 0.45 before). */
internal const val TINT_OPACITY = 0.72f

/**
 * Turns Smart select's painting into Segment Anything prompts: points along the strokes (the box
 * is always null now).
 *
 * [other] is what the other colour painted (Restore's green when these are Cut out's red, and
 * the other way round). Two overlapping things, like a cat walking behind a rifle, can't be
 * painted without one colour's stroke crossing the other's: where a stroke crosses the other
 * colour's paint, its points there are left out, so it doesn't claim that thing too. A stroke
 * painted wholly on the other colour is meant ("not this part after all") and stays. With
 * [otherIsNot], the other colour's points also go along as "not this".
 * Tested on such a photo: a green line over the cat, straight across the rifle, took most of the
 * rifle away before (stronger Smart select model); now only the cat.
 */
internal fun samPrompt(
    strokes: List<ScreenStroke>,
    shownWidthPx: Float,
    aspect: Float,
    other: List<ScreenStroke> = emptyList(),
    otherIsNot: Boolean = false
): Pair<List<MobileSAM.Point>, RectF?> {
    // No box around the painting. One used to go along, and Smart select then kept inside it:
    // paint a single line across an object and it found next to nothing (0.11 match on 56 photos
    // with known outlines; 0.84 from the points alone, and no worse for fully painted objects).
    val box: RectF? = null
    fun picks(stroke: ScreenStroke): List<Offset> {
        val pts = stroke.points
        return if (pts.size <= 3) pts else listOf(pts.first(), pts[pts.size / 4], pts[pts.size / 2], pts[pts.size * 3 / 4], pts.last())
    }
    fun onPaint(p: Offset, paint: List<ScreenStroke>) = isOnPaint(p, paint, shownWidthPx, aspect)
    /** A stroke's points, less those where it only crosses [paint]. */
    fun clear(stroke: ScreenStroke, paint: List<ScreenStroke>): List<Offset> {
        val all = picks(stroke)
        val free = all.filterNot { onPaint(it, paint) }
        return if (free.isEmpty()) all else free
    }
    val points = mutableListOf<MobileSAM.Point>()
    for (stroke in strokes) clear(stroke, other).forEach { points += MobileSAM.Point(it.x, it.y, positive = !stroke.exclude) }
    if (otherIsNot) {
        val mine = strokes.filterNot { it.exclude }
        for (stroke in other) if (!stroke.exclude) {
            picks(stroke).filterNot { onPaint(it, mine) }.forEach { points += MobileSAM.Point(it.x, it.y, positive = false) }
        }
    }
    // Spread over everything painted (not just the latest strokes, now that no box covers the rest).
    fun spread(all: List<MobileSAM.Point>) = if (all.size <= 12) all else List(12) { all[it * all.size / 12] }
    val include = spread(points.filter { it.positive })
    val exclude = spread(points.filterNot { it.positive })
    return (include + exclude) to box
}

/** Whether [p] (0..1 over the photo) lies on [paint]. Distances in screen px: x by the shown width, y by the shown height. */
internal fun isOnPaint(p: Offset, paint: List<ScreenStroke>, shownWidthPx: Float, aspect: Float): Boolean {
    val shownHeightPx = if (aspect > 0f) shownWidthPx / aspect else shownWidthPx
    return shownWidthPx > 0f && paint.any { stroke ->
        if (stroke.exclude) return@any false
        val pts = stroke.points
        fun px(o: Offset) = Offset(o.x * shownWidthPx, o.y * shownHeightPx)
        val at = px(p)
        if (pts.size == 1) return@any (px(pts[0]) - at).getDistance() <= stroke.radiusPx
        (0 until pts.size - 1).any { i ->
            val a = px(pts[i])
            val ab = px(pts[i + 1]) - a
            val length = ab.x * ab.x + ab.y * ab.y
            val t = if (length <= 0f) 0f else (((at.x - a.x) * ab.x + (at.y - a.y) * ab.y) / length).coerceIn(0f, 1f)
            (Offset(a.x + ab.x * t, a.y + ab.y * t) - at).getDistance() <= stroke.radiusPx
        }
    }
}

/**
 * What the red and green highlights select between them, on Smart select's grid (above 0: in).
 * [keep]: what red keeps once green has had its say (null with no red). [gone]: what green takes
 * out (null with no green).
 */
internal class Picked(val keep: FloatArray?, val gone: FloatArray?)

/**
 * Works out [Picked] for these highlights. The tints and Process both go through here, so the
 * tints show exactly what Process does. The rules, each measured on 106 photos made for it (one
 * object partly behind another, with known outlines) and on a photo of a rifle with a cat behind it:
 *  - Several strokes of one colour are asked about together and stroke by stroke, the answers
 *    joined; which of the two is used depends on the model (see below). Painting all down the
 *    rifle used to select only a thin strip of it.
 *  - Where both colours claim a spot, green only takes it if Smart select is surer of green
 *    there than of red: a green stroke over the cat used to punch holes in the rifle in front.
 *  - Small loose specks are dropped and small holes filled.
 * Match with the true outline, sloppy green crossing the object: 0.83 → 0.88 (default model),
 * 0.84 → 0.88 (stronger model).
 */
internal fun pickOutlines(
    sam: Sam2.Session,
    cut: List<ScreenStroke>,
    restore: List<ScreenStroke>,
    cutWidthPx: Float,
    restoreWidthPx: Float,
    aspect: Float
): Picked {
    val grid = Sam2.GRID
    fun ask(strokes: List<ScreenStroke>, widthPx: Float, other: List<ScreenStroke>, otherIsNot: Boolean): FloatArray {
        val (points, box) = samPrompt(strokes, widthPx, aspect, other, otherIsNot)
        return sam.outline(points = points, box = box)
    }
    /** How much of [mine]'s own paint (not also the other colour's) [outline] covers, 0..1. */
    fun covered(outline: FloatArray, mine: List<ScreenStroke>, mineWidthPx: Float, other: List<ScreenStroke>, otherWidthPx: Float): Float {
        var painted = 0
        var inside = 0
        val step = 4
        for (gy in step / 2 until grid step step) for (gx in step / 2 until grid step step) {
            val p = Offset((gx + 0.5f) / grid, (gy + 0.5f) / grid)
            if (!isOnPaint(p, mine, mineWidthPx, aspect) || isOnPaint(p, other, otherWidthPx, aspect)) continue
            painted++
            if (outline[gy * grid + gx] > 0f) inside++
        }
        return if (painted == 0) 1f else inside.toFloat() / painted
    }
    fun outline(strokes: List<ScreenStroke>, widthPx: Float, other: List<ScreenStroke>, otherWidthPx: Float, otherIsNot: Boolean): FloatArray? {
        val mine = strokes.filterNot { it.exclude }
        if (mine.isEmpty()) return null
        val together = ask(strokes, widthPx, other, otherIsNot)
        if (mine.size < 2) return together
        val nots = strokes.filter { it.exclude }
        // One by one (at most STROKE_GROUPS asks, so many strokes don't make it slow), joined.
        val groups = if (mine.size <= STROKE_GROUPS) mine.map { listOf(it) }
        else List(STROKE_GROUPS) { g -> mine.subList(g * mine.size / STROKE_GROUPS, (g + 1) * mine.size / STROKE_GROUPS) }
        var joined: FloatArray? = null
        for (group in groups) {
            val one = ask(group + nots, widthPx, other, otherIsNot)
            val so = joined
            if (so == null) joined = one else for (i in so.indices) if (one[i] > so[i]) so[i] = one[i]
        }
        val each = joined ?: return together
        // The stronger models do best joined stroke by stroke (0.92 against 0.90 match); the
        // default one only when that covers clearly more of the paint (0.89 against 0.88).
        if (sam.variant != Sam2.Variant.Tiny) return each
        return if (covered(each, mine, widthPx, other, otherWidthPx) > covered(together, mine, widthPx, other, otherWidthPx) + JOIN_GAIN) each else together
    }
    val red = outline(cut, cutWidthPx, restore, restoreWidthPx, otherIsNot = false)
    val green = outline(restore, restoreWidthPx, cut, cutWidthPx, otherIsNot = true)
    if (red == null) return Picked(null, green?.also { tidy(it, grid) })
    if (green == null) return Picked(red.also { tidy(it, grid) }, null)
    // Green takes a spot from red only where it is the surer of the two.
    val keep = FloatArray(red.size) { if (green[it] > 0f) minOf(red[it], red[it] - green[it]) else red[it] }
    tidy(keep, grid)
    val gone = FloatArray(red.size) { if (keep[it] > 0f) -TIDIED else if (red[it] > 0f) minOf(green[it], green[it] - red[it]) else green[it] }
    return Picked(keep, gone)
}

/**
 * Drops loose specks (pieces under [TIDY] of the largest piece) and fills small holes (under
 * [TIDY] of the whole selection) in [logits], a [grid]×[grid] outline (above 0: in).
 */
private fun tidy(logits: FloatArray, grid: Int) {
    val label = IntArray(logits.size)
    val stack = IntArray(logits.size)
    /** Labels each connected piece of the cells that are in (or, for holes, out); gives the piece sizes. */
    fun pieces(inside: Boolean): List<Int> {
        java.util.Arrays.fill(label, 0)
        val sizes = mutableListOf<Int>()
        for (start in logits.indices) {
            if (label[start] != 0 || (logits[start] > 0f) != inside) continue
            val id = sizes.size + 1
            var top = 0
            var size = 0
            stack[top++] = start
            label[start] = id
            while (top > 0) {
                val i = stack[--top]
                size++
                val x = i % grid
                val y = i / grid
                if (x > 0) (i - 1).let { if (label[it] == 0 && (logits[it] > 0f) == inside) { label[it] = id; stack[top++] = it } }
                if (x < grid - 1) (i + 1).let { if (label[it] == 0 && (logits[it] > 0f) == inside) { label[it] = id; stack[top++] = it } }
                if (y > 0) (i - grid).let { if (label[it] == 0 && (logits[it] > 0f) == inside) { label[it] = id; stack[top++] = it } }
                if (y < grid - 1) (i + grid).let { if (label[it] == 0 && (logits[it] > 0f) == inside) { label[it] = id; stack[top++] = it } }
            }
            sizes += size
        }
        return sizes
    }
    val parts = pieces(inside = true)
    val largest = parts.maxOrNull() ?: return
    if (parts.size > 1) for (i in logits.indices) {
        val id = label[i]
        if (id != 0 && parts[id - 1] < TIDY * largest) logits[i] = -TIDIED
    }
    val total = logits.count { it > 0f }
    val holes = pieces(inside = false)
    if (holes.size > 1) for (i in logits.indices) {
        val id = label[i]
        if (id != 0 && holes[id - 1] < TIDY * total) logits[i] = TIDIED
    }
}

/** See [pickOutlines]. */
private const val STROKE_GROUPS = 6
private const val JOIN_GAIN = 0.1f
private const val TIDY = 0.02f
private const val TIDIED = 4f

/** The Manual background remover, highlighted in the app's own colour. */
@Composable
internal fun CutOutScreen(
    session: CutOutSession,
    onCancel: () -> Unit,
    onApply: () -> Unit,
    onNeedSamDownload: () -> Unit
) {
    val context = LocalContext.current
    val accent = remember { appAccentColor(context) }
    CompositionLocalProvider(LocalAccent provides accent) {
        CutOutContent(session, onCancel, onApply, onNeedSamDownload)
    }
}

@Composable
private fun CutOutContent(
    session: CutOutSession,
    onCancel: () -> Unit,
    onApply: () -> Unit,
    onNeedSamDownload: () -> Unit
) {
    val accent = LocalAccent.current
    val component = session.component
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    /** What Process gives for these highlights on [current]: red's selection (or [current]), less green's. */
    suspend fun pending(cut: List<ScreenStroke>, restore: List<ScreenStroke>, current: Bitmap): Bitmap {
        // Both modes work on the cut-out so far, which is normally prepared already.
        val live = session.samSession.takeIf { session.samSource != null }
        val source = if (live != null) session.samSource!! else current
        val aspect = source.width.toFloat() / source.height
        fun pick(sam: Sam2.Session) = pickOutlines(sam, cut, restore, session.cutPaint.shownWidthPx, session.restorePaint.shownWidthPx, aspect)
        val picked = if (live != null) session.samLock.withLock { pick(live) }
        else BestModels.openSam(source, announce = false).use { pick(it) }
        picked.keep?.let { return Sam2.render(it, source, crisp = true) }
        val gone = picked.gone ?: return current
        val selection = Sam2.render(gone, current, crisp = true)
        return subtract(current, selection).also { selection.recycle() }
    }

    /**
     * Process: keeps what's highlighted in Cut out mode (red), less what's highlighted in
     * Restore mode (green: "not this part"). Green alone takes its part out of the cut-out as
     * it is. False if it didn't (nothing highlighted, or it failed).
     */
    suspend fun process(): Boolean {
        if (session.busyMessage != null) return false
        val cut = session.cutPaint.strokes.toList()
        val restore = session.restorePaint.strokes.toList()
        val cuts = cut.any { !it.exclude }
        val restores = restore.any { !it.exclude }
        if (!cuts && !restores) {
            Toast.makeText(context, "Paint over something first", Toast.LENGTH_SHORT).show()
            return false
        }
        session.busyMessage = "Processing…"
        var previous: Bitmap? = null
        val done = runCatching {
            withContext(Dispatchers.Default) {
                val before = component.getErasedBitmap(false) ?: error("no photo")
                previous = before
                // Already refined for exactly these highlights (Refine edges before Process): that.
                session.refined?.takeIf { it.cut == cut && it.restore == restore }?.result
                    ?: pending(cut, restore, before.scaledToFit(SMART_MAX_SIDE))
            }
        }.onSuccess {
            ViperLog.i("CUTOUT", "Processed: ${cut.size} cut out and ${restore.size} restore highlights, ${ViperLog.transparency(it)}")
            previous?.let { before -> session.rememberChange(before, cut, restore) }
            component.applySubjectSelection(it)
            session.cutPaint.strokes.clear()
            session.restorePaint.strokes.clear()
            session.refined = null
            session.cutPreview = null
            session.restorePreview = null
            session.samLock.withLock { session.cutOutChanged() }
        }.onFailure {
            ViperLog.error("CUTOUT", "process failed", it)
            Toast.makeText(context, "Couldn't process: ${it.message}", Toast.LENGTH_LONG).show()
        }.isSuccess
        session.busyMessage = null
        return done
    }

    /** Undo: the last highlight, or the last Process or Refine edges (its highlights come back). */
    suspend fun undo() {
        if (session.busyMessage != null) return
        when (val step = session.steps.removeLastOrNull() ?: return) {
            is CutOutSession.Step.Painted -> (if (step.restore) session.restorePaint else session.cutPaint).strokes.removeLastOrNull()
            is CutOutSession.Step.Changed -> {
                component.applySubjectSelection(step.previous)
                step.cut?.let { session.cutPaint.strokes.apply { clear(); addAll(it) } }
                step.restore?.let { session.restorePaint.strokes.apply { clear(); addAll(it) } }
                // Never while Smart select is mid-run (closing it then crashes in native code).
                session.samLock.withLock { session.cutOutChanged() }
            }
        }
    }

    /** Refine edges: BiRefNet redraws the edge of the cut-out as it is now. Every tap runs it again. */
    suspend fun refineNow() {
        if (session.busyMessage != null) return
        // With red or green still painted, nothing is cut yet: the edge of what they select is
        // refined, the tints show it, and Process then applies exactly that.
        if (session.hasHighlights) {
            val cut = session.cutPaint.strokes.toList()
            val restore = session.restorePaint.strokes.toList()
            session.busyMessage = "Refining edges… (this can take a minute)"
            runCatching {
                withContext(Dispatchers.Default) {
                    val before = component.getErasedBitmap(false) ?: error("no photo")
                    val current = before.scaledToFit(SMART_MAX_SIDE)
                    val original = (component.internalBitmap ?: error("no original"))
                        .let { if (it.width == current.width && it.height == current.height) it else Bitmap.createScaledBitmap(it, current.width, current.height, true) }
                    val rough = pending(cut, restore, current)
                    val result = EdgeRefiner.refine(original, rough)
                    // The tints: red is what stays; green alone, what it takes out of the cut-out.
                    val kept = SoftMask.ofAlpha(result)
                    val red = if (cut.any { !it.exclude }) kept.tint(CUT_RGB, TINT_OPACITY) else null
                    val green = if (red == null) subtract(current, result).let { gone -> SoftMask.ofAlpha(gone).tint(RESTORE_RGB, TINT_OPACITY).also { gone.recycle() } } else null
                    Triple(result, red, green)
                }
            }.onSuccess { (result, red, green) ->
                ViperLog.i("CUTOUT", "Refine edges on pending highlights: ${ViperLog.transparency(result)}")
                session.refined = CutOutSession.Refined(result, cut, restore)
                if (red != null) session.cutPreview = red
                if (green != null) session.restorePreview = green
            }.onFailure {
                ViperLog.error("CUTOUT", "Refine edges (pending) failed", it)
                Toast.makeText(context, "Refine edges failed: ${it.message}", Toast.LENGTH_LONG).show()
            }
            session.busyMessage = null
            return
        }
        session.busyMessage = "Refining edges… (this can take a minute)"
        var previous: Bitmap? = null
        runCatching {
            withContext(Dispatchers.Default) {
                val before = component.getErasedBitmap(false) ?: error("no photo")
                previous = before
                val current = before.scaledToFit(SMART_MAX_SIDE)
                if (!hasTransparency(current)) return@withContext null
                val original = (component.internalBitmap ?: error("no original"))
                    .let { if (it.width == current.width && it.height == current.height) it else Bitmap.createScaledBitmap(it, current.width, current.height, true) }
                EdgeRefiner.refine(original, current)
            }
        }.onSuccess { refined ->
            if (refined == null) {
                Toast.makeText(context, "Cut something out first, then refine its edges", Toast.LENGTH_SHORT).show()
            } else {
                ViperLog.i("CUTOUT", "Refine edges: ${ViperLog.transparency(refined)}")
                previous?.let { session.rememberChange(it, null, null) }
                component.applySubjectSelection(refined)
                session.samLock.withLock { session.cutOutChanged() }
            }
        }.onFailure {
            ViperLog.error("CUTOUT", "Refine edges failed", it)
            Toast.makeText(context, "Refine edges failed: ${it.message}", Toast.LENGTH_LONG).show()
        }
        session.busyMessage = null
    }
    var askRefineDownload by remember { mutableStateOf(false) }
    val settings = LocalSettingsState.current
    val settingsInteractor = LocalSimpleSettingsInteractor.current

    BackHandler(onBack = onCancel)

    if (askRefineDownload) {
        AlertDialog(
            onDismissRequest = { askRefineDownload = false },
            title = { Text("Download Refine edges?") },
            text = {
                Text(
                    "Refine edges uses the BiRefNet AI model (the same one as Auto background remover) to redraw " +
                            "the edge of what you select: hair and fur strands, no background fringe, no " +
                            "shadows.\n\nIt needs a one-time download of about 250 MB, and takes a while " +
                            "each time you cut out."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    askRefineDownload = false
                    scope.launch {
                        session.busyMessage = "Downloading Refine edges…"
                        runCatching {
                            BgRemover.downloadModel(EdgeRefiner.model).collect {
                                session.busyMessage = "Downloading Refine edges… ${(it.currentPercent * 100).toInt()}%"
                            }
                        }.onSuccess {
                            session.busyMessage = null
                            refineNow()
                        }.onFailure {
                            ViperLog.error("CUTOUT", "Refine edges download failed", it)
                            Toast.makeText(context, "Couldn't download Refine edges: ${it.message}", Toast.LENGTH_LONG).show()
                        }
                        session.busyMessage = null
                    }
                }) { Text("Download") }
            },
            dismissButton = {
                TextButton(onClick = { askRefineDownload = false }) { Text("Cancel") }
            }
        )
    }

    LaunchedEffect(component) {
        component.bgModelState.checkModels()
        // In the editor the photo keeps its size unless asked (see Options).
        if (component.trimImage) component.setTrimImage(false)
    }

    // Smart select: prepare SAM 2.1 on the current cut-out, then re-segment after every stroke.
    LaunchedEffect(session.setupRuns, component.bitmap) {
        if (component.bitmap == null) return@LaunchedEffect
        if (!Sam2.isDownloaded()) {
            onNeedSamDownload()
            return@LaunchedEffect
        }
        if (session.samSession == null) {
            session.busyMessage = "Preparing Smart select…"
            runCatching {
                withContext(Dispatchers.Default) {
                    // Big camera photos are capped at 16 MP so the extra copies Smart select
                    // needs don't run the phone out of memory.
                    val full = component.getErasedBitmap(false) ?: error("no photo")
                    val source = full.scaledToFit(SMART_MAX_SIDE)
                    session.samSource = source
                    session.samPreviewSource = source.scaledToFit(1536)
                    session.samSession = BestModels.openSam(source)
                }
            }.onFailure {
                session.resetSmart()
                // Left before it was ready (e.g. switched tools): nothing went wrong.
                if (it is kotlinx.coroutines.CancellationException) {
                    session.busyMessage = null
                    throw it
                }
                ViperLog.error("CUTOUT", "Smart select setup failed", it)
                Toast.makeText(context, "Smart select couldn't start: ${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
            }
            session.busyMessage = null
        }
        // The tints: what red would keep, with what green takes out of it shown in green instead.
        snapshotFlow { session.cutPaint.strokes.toList() to session.restorePaint.strokes.toList() }.collectLatest { (cut, restore) ->
            session.refined?.let { if (it.cut == cut && it.restore == restore) return@collectLatest else session.refined = null }
            val preview = session.samPreviewSource ?: return@collectLatest
            val sam = session.samSession ?: return@collectLatest
            val cuts = cut.any { !it.exclude }
            val restores = restore.any { !it.exclude }
            if (!cuts) session.cutPreview = null
            if (!restores) session.restorePreview = null
            if (!cuts && !restores) return@collectLatest
            delay(120)
            val aspect = preview.width.toFloat() / preview.height
            runCatching {
                withContext(Dispatchers.Default) {
                    // The same working-out as Process, so the tints show what it will do.
                    session.samLock.withLock {
                        val picked = pickOutlines(sam, cut, restore, session.cutPaint.shownWidthPx, session.restorePaint.shownWidthPx, aspect)
                        fun tint(outline: FloatArray?, rgb: Int) = outline?.let {
                            val shown = Sam2.render(it, preview, crisp = true)
                            SoftMask.ofAlpha(shown).tint(rgb, TINT_OPACITY).also { shown.recycle() }
                        }
                        session.cutPreview = tint(picked.keep, CUT_RGB)
                        session.restorePreview = tint(picked.gone, RESTORE_RGB)
                    }
                }
            }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        // Top bar: cancel, undo/redo for brush strokes, pan, apply.
        Row(
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onCancel) { Icon(Icons.Rounded.Close, "Cancel", tint = Color.White) }
            Text("Manual background remover", color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            // Undo: highlights, Refine edges and Process alike, newest first.
            IconButton(
                onClick = { scope.launch { undo() } },
                enabled = session.steps.isNotEmpty()
            ) { Icon(Icons.Rounded.Undo, "Undo", tint = if (session.steps.isNotEmpty()) Color.White else Color.Gray) }
            // ✓ finishes. Highlights not processed yet are processed first, so they aren't
            // silently thrown away.
            IconButton(onClick = {
                if (session.busyMessage != null) return@IconButton
                if (session.hasHighlights) {
                    scope.launch { if (process()) onApply() }
                } else {
                    onApply()
                }
            }) { Icon(Icons.Rounded.Done, "Apply", tint = accent) }
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // A zoomed-in photo stays in its own space, behind the top bar and the buttons.
                .clipToBounds(),
            contentAlignment = Alignment.Center
        ) {
            val bitmap = component.bitmap
            val shownSource = session.samPreviewSource
            if (shownSource != null) {
                // The whole photo while marking, with what would be kept tinted green; nothing is
                // removed until Process (or ✓).
                val shown = session.samPreviewSource
                if (shown != null) {
                    val zoom = remember(session.samPreviewSource) { PaintZoom() }
                    Checkerboard(Modifier.fillMaxSize().then(with(zoom) { Modifier.zoomed() }), shown.width, shown.height)
                    Image(
                        bitmap = remember(shown) { shown.asImageBitmap() },
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = with(zoom) { Modifier.fillMaxSize().zoomed() }
                    )
                    // Cut out's highlights (red) underneath, Restore's (green) on top. The mode
                    // that's on is painted into; the other's are only shown.
                    for (restore in listOf(false, true)) {
                        (if (restore) session.restorePreview else session.cutPreview)?.let { tint ->
                            Image(
                                bitmap = remember(tint) { tint.asImageBitmap() },
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = with(zoom) { Modifier.fillMaxSize().zoomed() }
                            )
                        }
                        val paint = if (restore) session.restorePaint else session.cutPaint
                        val color = Color(0xFF000000 or (if (restore) RESTORE_RGB else CUT_RGB).toLong()).copy(alpha = 0.5f)
                        if (restore == session.smartRestore) {
                            PaintOverlay(
                                imageWidth = shown.width,
                                imageHeight = shown.height,
                                session = paint,
                                zoom = zoom,
                                brushColor = color
                            )
                        } else {
                            PaintedStrokes(shown.width, shown.height, paint.strokes, zoom, color)
                        }
                    }
                    var adjusting by remember { mutableStateOf(false) }
                    if (adjusting) {
                        Box(
                            Modifier
                                .size((session.smartPaint.brushRadiusDp * 2).dp)
                                .border(2.dp, Color.White, CircleShape)
                        )
                    }
                    BrushSizeSlider(
                        session = session.smartPaint,
                        onAdjusting = { adjusting = it },
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 6.dp)
                    )
                }
            } else if (bitmap != null) {
                // Smart select isn't ready yet (preparing or downloading): still show the photo.
                val plain = remember(bitmap) { bitmap.scaledToFit(1536).asImageBitmap() }
                Image(
                    bitmap = plain,
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(16.dp)
                )
            }
            val busy = session.busyMessage ?: if (component.isErasingBG) "Removing background…" else null
            if (busy != null || component.isImageLoading || bitmap == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(20.dp)
                ) {
                    CircularProgressIndicator(color = accent)
                    busy?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(it, color = Color.White, fontSize = 14.sp)
                    }
                }
            }
        }

        // Smart select's controls (it's the whole tool).
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                if (session.smartRestore) "Paint green over what NOT to keep: it's taken out of the red, then tap Process."
                else "Roughly paint over what to keep (red), then tap Process — the AI finds its exact edge.",
                color = Color.Gray, fontSize = 12.sp, textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(8.dp))
            // Switching modes keeps the highlights of both (a dot marks a mode that has some).
            fun switchTo(restore: Boolean) {
                if (session.smartRestore == restore) return
                (if (restore) session.restorePaint else session.cutPaint).brushRadiusDp = session.smartPaint.brushRadiusDp
                session.smartRestore = restore
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Pill(if (session.cutPaint.strokes.isNotEmpty()) "Cut out •" else "Cut out", !session.smartRestore) { switchTo(false) }
                Pill(if (session.restorePaint.strokes.isNotEmpty()) "Restore •" else "Restore", session.smartRestore) { switchTo(true) }
                // Acts every time it's tapped (not a mode), on the cut-out as it is now.
                Pill("Refine edges", selected = false) {
                    if (EdgeRefiner.isDownloaded) scope.launch { refineNow() } else askRefineDownload = true
                }
            }
            Spacer(Modifier.height(12.dp))
            // Process: runs the AI on what's highlighted in both modes.
            val ready = session.hasHighlights && session.busyMessage == null
            Text(
                "Process",
                color = if (ready) accent.contentOn() else Color.Gray,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (ready) accent else BubbleGrey)
                    .clickable { scope.launch { process() } }
                    .padding(vertical = 13.dp)
            )
        }
    }
}

@Composable
internal fun Pill(text: String, selected: Boolean, filled: Boolean = false, onClick: () -> Unit) {
    val accent = LocalAccent.current
    Text(
        text,
        color = if (selected) accent.contentOn() else Color.White,
        fontSize = 13.sp,
        fontWeight = if (filled) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) accent else BubbleGrey)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp)
    )
}

@Composable
internal fun LabeledSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(label, color = Color.White, fontSize = 13.sp, modifier = Modifier.width(96.dp))
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.weight(1f),
            colors = SliderDefaults.colors(thumbColor = LocalAccent.current, activeTrackColor = LocalAccent.current)
        )
    }
}

/** Grey and white squares behind transparent areas, sized to a photo shown with ContentScale.Fit. */
@Composable
internal fun Checkerboard(modifier: Modifier, imageWidth: Int, imageHeight: Int) {
    Canvas(modifier) {
        val rect = fittedImageRect(size.width, size.height, imageWidth, imageHeight)
        val cell = 12.dp.toPx()
        drawRect(Color(0xFFDDDDDD), topLeft = Offset(rect.left, rect.top), size = Size(rect.width, rect.height))
        var y = rect.top
        var row = 0
        while (y < rect.bottom) {
            var x = rect.left + if (row % 2 == 0) 0f else cell
            while (x < rect.right) {
                drawRect(
                    Color(0xFFAAAAAA),
                    topLeft = Offset(x, y),
                    size = Size(min(cell, rect.right - x), min(cell, rect.bottom - y))
                )
                x += cell * 2
            }
            y += cell
            row++
        }
    }
}

/** [current] with what [selection] covers taken out (made see-through by how solid the selection is). */
private fun subtract(current: Bitmap, selection: Bitmap): Bitmap {
    val w = current.width
    val h = current.height
    val sel = if (selection.width == w && selection.height == h) selection else Bitmap.createScaledBitmap(selection, w, h, true)
    val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val a = IntArray(w)
    val b = IntArray(w)
    for (y in 0 until h) {
        current.getPixels(a, 0, w, 0, y, w, 1)
        sel.getPixels(b, 0, w, 0, y, w, 1)
        for (x in 0 until w) {
            val keep = (a[x] ushr 24) * (255 - (b[x] ushr 24)) / 255
            a[x] = (keep shl 24) or (a[x] and 0xFFFFFF)
        }
        result.setPixels(a, 0, w, 0, y, w, 1)
    }
    if (sel !== selection) sel.recycle()
    result.setHasAlpha(true)
    return result
}

/** Whether anything in [bitmap] is see-through (sampled, so it's quick). */
private fun hasTransparency(bitmap: Bitmap): Boolean {
    if (!bitmap.hasAlpha()) return false
    val w = bitmap.width
    val row = IntArray(w)
    val step = maxOf(1, bitmap.height / 400)
    for (y in 0 until bitmap.height step step) {
        bitmap.getPixels(row, 0, w, 0, y, w, 1)
        if (row.any { (it ushr 24) < 250 }) return true
    }
    return false
}

/** Longest side Smart select works on (about 16 MP). */
private const val SMART_MAX_SIDE = 4096
