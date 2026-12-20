package com.labelrescue.app.ui

import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import android.graphics.Bitmap
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.labelrescue.app.LiveCrops
import com.labelrescue.core.fusion.LiveDigits
import com.labelrescue.core.fusion.Progress
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Night palette of the live scan view (owner picked the dark default, Dec 14). */
internal object Night {
    val bg = Color(0xFF070B12)
    val bg2 = Color(0xFF101A28)
    val ink = Color(0xFFEAF3FF)
    val dim = Color(0xFF7F8DA3)
    val acc = Color(0xFF38C8FF)
    val good = Color(0xFF3EE08F)
    val warn = Color(0xFFFFC247)
    val bad = Color(0xFFFF5A6A)
    fun sure(p: Double) = if (p >= 0.9) good else if (p >= 0.6) warn else bad
}

/** What the scan is doing, from its progress text (any order: steps can repeat, be skipped or end early). */
internal enum class LiveStep(val title: String, val seg: Int) {
    TURN("Turning the label upright", 0),
    BARCODE("Looking for a readable barcode", 0),
    NUMBER("Reading the printed number", 1),
    STEP2("Checking the barcodes", 2),
    STRAIGHTEN("Reading the straightened label", 1),
    STICKER("Reading the UPS sticker", 1),
    SETTLED("Answer settled", 3),
    FINISH("Finishing", 3),
    WORKING("Working", -1);

    companion object {
        fun of(phase: String?): LiveStep = when {
            phase == null -> WORKING
            // Sideways Label Check: before every other step, the photos are turned upright.
            "upright" in phase -> TURN
            // Sticker First / Sticker Hand-Over: the UPS Sticker reader looks for the sticker's printed line on the photo.
            "sticker" in phase -> STICKER
            "Step 2" in phase -> STEP2
            // Scan Planner: the 2D code read first, or the Barcode Peek on the sharpest photos: the same close-up scene.
            "2D code" in phase || "sharpest photos" in phase -> STEP2
            "Step 1" in phase -> NUMBER
            "barcode" in phase -> BARCODE
            "straightened" in phase -> STRAIGHTEN
            "Answer settled" in phase -> SETTLED
            "Finishing" in phase -> FINISH
            else -> WORKING
        }
        val SEGMENTS = listOf("Barcode", "Printed number", "Barcodes", "Answer")
    }
}

/**
 * The live scan view (owner, Dec 14): the real photo, the Number Line and each Digit Crop as the scan finds
 * them, the Digit Reader's sureness, the barcode step, the website check and the leading numbers, driven
 * only by what the scan reports, so it follows any order. Every scene keeps moving while its step takes
 * long (sweeping lines, marching outline, shimmer, rings), so it never looks frozen.
 */
@Composable
fun LiveScanView(
    progress: Progress?,
    status: String?,
    log: List<String>,
    digits: LiveDigits?,
    crops: LiveCrops,
    photo: Bitmap?,
    startedAt: Long,
    web: Boolean,
    /** The open website check asks ups.com (a 1Z was the first number the scan was sure of), not USPS.com. */
    webUps: Boolean = false,
    onCancel: () -> Unit,
    gauges: Boolean,
    step2: com.labelrescue.app.LiveStep2? = null,
    ups: com.labelrescue.core.fusion.UpsLive? = null,
) {
    // The scene holds at least a second (parallel parts reporting in turn can't make it flicker); the
    // website check is a corner badge over whatever is running, never a scene of its own.
    val raw = LiveStep.of(progress?.phase)
    var step by remember { mutableStateOf(raw) }
    var stepAt by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(raw) {
        if (raw == step) return@LaunchedEffect
        val wait = 1000 - (System.currentTimeMillis() - stepAt)
        if (wait > 0) kotlinx.coroutines.delay(wait)
        step = raw; stepAt = System.currentTimeMillis()
    }
    // One clock for every idle animation; read only while drawing, so it redraws without recomposing.
    val clock = remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameMillis { clock.longValue = it } }
    var elapsed by remember { mutableStateOf(0.0) }
    LaunchedEffect(startedAt) { while (true) { elapsed = (System.currentTimeMillis() - startedAt) / 1000.0; kotlinx.coroutines.delay(100) } }
    val image = remember(photo) { photo?.asImageBitmap() }
    val step2Image = remember(step2) { step2?.image?.asImageBitmap() }
    val cropImages = remember(crops) { crops.crops.mapValues { it.value.asImageBitmap() } }
    // The newest Digit Crop, for the focus card: shown ~1.6 s after each new one, only while reading the
    // Number Line, so it never covers a later step (owner, Dec 14).
    var newest by remember { mutableStateOf<Int?>(null) }
    var newestAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    var seen by remember { mutableStateOf(emptySet<Int>()) }
    // Each new Digit Crop flies from its place on the label to its tile, one after another in position order
    // (a fast wave, ~50 ms apart), and the tile shows it only once it has landed (owner, Dec 14).
    val flights = remember { mutableStateMapOf<Int, Long>() }
    var landed by remember { mutableStateOf(emptySet<Int>()) }
    var lastLaunch by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(crops) {
        if (crops.crops.isEmpty()) { flights.clear(); landed = emptySet(); seen = emptySet(); newest = null; return@LaunchedEffect }
        val fresh = (crops.crops.keys - seen).sorted()
        val now = clock.longValue
        if (fresh.isNotEmpty()) { newest = fresh.max(); newestAt = now }
        for (k in fresh) {
            if (image == null || now == 0L) { landed = landed + k; continue }
            val at = max(now, lastLaunch + FLY_GAP); lastLaunch = at; flights[k] = at
            scope.launch { kotlinx.coroutines.delay(at - now + FLY_MS); landed = landed + k; flights.remove(k) }
        }
        seen = crops.crops.keys
    }
    var rootPos by remember { mutableStateOf(Offset.Zero) }
    var stageBounds by remember { mutableStateOf(Rect.Zero) }
    val slots = remember { mutableStateMapOf<Int, Rect>() }
    val pct = progress?.takeIf { it.total > 0 }?.let { it.done.toFloat() / it.total }?.coerceIn(0f, 1f)

    Box(Modifier.fillMaxSize().background(Night.bg).onGloballyPositioned { rootPos = it.positionInRoot() }) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (gauges) DeviceGauges()
        Caption(step, progress?.phase, elapsed, pct, clock)
        status?.let { Text(it, color = Night.bad, fontSize = 14.sp) }
        Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { stageBounds = it.boundsInRoot() }.clip(RoundedCornerShape(14.dp)).background(Night.bg2)) {
            androidx.compose.animation.Crossfade(step, animationSpec = androidx.compose.animation.core.tween(450), label = "scene") { s ->
                Stage(s, image, digits, crops, progress, clock, step2Image, step2?.view?.twoD == true)
            }
            // Step 2: which barcode area and which image cleanup the readers are on (owner, Dec 14).
            val v = step2?.view
            if (step == LiveStep.STEP2 && v != null) Column(Modifier.align(Alignment.TopCenter).padding(top = 14.dp, start = 12.dp, end = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("${if (v.twoD) "Data Matrix area" else "Barcode area"} ${v.area} of ${v.areas} · photo ${v.frame + 1}",
                    color = Night.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Text("Cleanup ${v.cleanup} of ${v.cleanups}: ${v.name}", color = Night.acc, fontSize = 14.sp, maxLines = 1)
            }
            val showFocus = step == LiveStep.NUMBER && newest != null && clock.longValue - newestAt < 1600
            androidx.compose.animation.AnimatedVisibility(showFocus, Modifier.align(Alignment.TopCenter).padding(10.dp),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(400))) {
                newest?.let { k -> cropImages[k]?.let { FocusCard(k, it, digits, Modifier) } }
            }
            Ticker(log, Modifier.align(Alignment.BottomStart))
            // UPS digit gathering: whenever 1Z lines are being read, in any step (there is no UPS step of its own).
            if (ups != null && (ups.reads.isNotEmpty() || ups.barcode != null))
                UpsGather(ups, clock, Modifier.align(Alignment.BottomCenter).padding(start = 8.dp, end = 8.dp, bottom = 46.dp))
            androidx.compose.animation.AnimatedVisibility(web, Modifier.align(Alignment.TopCenter).padding(8.dp),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(500)),
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(500))) { WebBadge(clock, webUps) }
        }
        DigitPanel(digits, cropImages.filterKeys { it in landed }, step, clock, slots)
        OutlinedButton(
            onClick = onCancel, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Night.ink),
        ) { Text("Cancel") }
    }
    // The flying Digit Crops, over everything.
    Canvas(Modifier.fillMaxSize()) {
        val t = clock.longValue
        val img = image ?: return@Canvas
        if (flights.isEmpty() || stageBounds.width <= 0f) return@Canvas
        val sc = min(stageBounds.width / img.width, stageBounds.height / img.height)
        val pw = img.width * sc; val ph = img.height * sc
        val px = stageBounds.left + (stageBounds.width - pw) / 2 - rootPos.x; val py = stageBounds.top + (stageBounds.height - ph) / 2 - rootPos.y
        for ((k, at) in flights.toList().sortedBy { it.second }) {
            if (t < at) continue
            val bm = cropImages[k] ?: continue; val b = crops.boxes[k] ?: continue; val dst0 = slots[k] ?: continue
            val src = Rect(px + b.left * pw, py + b.top * ph, px + b.right * pw, py + b.bottom * ph)
            val dst = dst0.translate(-rootPos.x, -rootPos.y)
            val q = ((t - at).toFloat() / FLY_MS).coerceIn(0f, 1f)
            val e = 1f - (1f - q) * (1f - q) * (1f - q)
            fun lerp(a: Float, c: Float) = a + (c - a) * e
            val lift = sin(PI * q).toFloat() * 26.dp.toPx()
            val r = Rect(lerp(src.left, dst.left), lerp(src.top, dst.top) - lift, lerp(src.right, dst.right), lerp(src.bottom, dst.bottom) - lift)
            val grow = 1f + 0.35f * sin(PI * q).toFloat()
            val rr = Rect(r.center.x - r.width * grow / 2, r.center.y - r.height * grow / 2, r.center.x + r.width * grow / 2, r.center.y + r.height * grow / 2)
            drawRoundRect(Night.acc.copy(alpha = 0.35f * (1f - q)), rr.topLeft - Offset(4f, 4f), Size(rr.width + 8f, rr.height + 8f), CornerRadius(6f))
            drawImage(bm, dstOffset = IntOffset(rr.left.roundToInt(), rr.top.roundToInt()),
                dstSize = IntSize(rr.width.roundToInt().coerceAtLeast(1), rr.height.roundToInt().coerceAtLeast(1)), filterQuality = FilterQuality.None)
            drawRect(Night.acc, rr.topLeft, rr.size, style = Stroke(1.5.dp.toPx()))
        }
    }
    }
}

private const val FLY_MS = 380L
private const val FLY_GAP = 55L

/** UPS digit gathering: the 18 places of the 1Z number filling from every 1Z line read, coloured by how well the reads agree. */
@Composable
private fun UpsGather(u: com.labelrescue.core.fusion.UpsLive, clock: androidx.compose.runtime.MutableLongState, modifier: Modifier) {
    val brown = Color(0xFF351C15); val gold = Color(0xFFFFB500)
    var waveAt by remember { androidx.compose.runtime.mutableLongStateOf(0L) }
    LaunchedEffect(u.reads.size, u.barcode) { waveAt = clock.longValue }
    val proven = u.barcode
    val shown = proven ?: u.vote
    Column(modifier.fillMaxWidth().background(brown.copy(alpha = 0.95f), RoundedCornerShape(12.dp)).border(1.5.dp, gold, RoundedCornerShape(12.dp))
        .padding(horizontal = 8.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(if (proven != null) "UPS barcode read" else "UPS number: gathering ${u.reads.size} 1Z read${if (u.reads.size == 1) "" else "s"}",
            color = gold, fontWeight = FontWeight.Bold, fontSize = 13.sp, maxLines = 1)
        u.reads.lastOrNull()?.takeIf { proven == null }?.let { last ->
            Text(last, color = Night.dim, fontFamily = FontFamily.Monospace, fontSize = 11.sp, maxLines = 1)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            for (i in 0 until 18) {
                val a = if (proven != null) 1.0 else u.agree.getOrElse(i) { 0.0 }
                val c = shown.getOrNull(i) ?: '·'
                val col = if (proven != null || a >= 0.75) Night.good else if (a >= 0.5) Night.warn else Night.bad
                Box(Modifier.weight(1f).height(26.dp)
                    .graphicsLayer {
                        val q = (clock.longValue - waveAt - i * 35L) / 260f
                        val s = if (q in 0f..1f) 1f + 0.45f * sin(PI * q).toFloat() else 1f
                        scaleX = s; scaleY = s; translationY = if (q in 0f..1f) -sin(PI * q).toFloat() * 6.dp.toPx() else 0f
                    }
                    .drawBehind {
                        val q = (clock.longValue - waveAt - i * 35L) / 260f
                        drawRoundRect(Night.bg.copy(alpha = 0.6f), cornerRadius = CornerRadius(4f))
                        if (q in 0f..1f) drawRoundRect(gold.copy(alpha = 0.55f * (1f - q)), cornerRadius = CornerRadius(4f))
                        drawRect(col, Offset(0f, size.height - 2.dp.toPx()), Size(size.width * a.toFloat().coerceIn(0.1f, 1f), 2.dp.toPx()))
                    }, contentAlignment = Alignment.Center) {
                    Text(c.toString(), color = if (i < 2) gold else Night.ink, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                }
            }
        }
    }
}

@Composable
private fun Caption(step: LiveStep, phase: String?, elapsed: Double, pct: Float?, clock: androidx.compose.runtime.MutableLongState) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(phase ?: step.title, color = Night.ink, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 2, modifier = Modifier.weight(1f))
            Text("%.1f s".format(elapsed), color = Night.dim, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
        }
        // One segment per kind of step; the current one fills with the scan's percent and shimmers while it works.
        Canvas(Modifier.fillMaxWidth().height(5.dp)) {
            val n = LiveStep.SEGMENTS.size
            val gap = 4.dp.toPx(); val w = (size.width - gap * (n - 1)) / n
            val t = clock.longValue
            val fill = pct ?: 0f
            for (j in 0 until n) {
                val x = j * (w + gap)
                drawRoundRect(Night.dim.copy(alpha = 0.27f), Offset(x, 0f), Size(w, size.height), CornerRadius(3f))
                // Rough share of the overall percent per segment: barcode 0-5 %, number 5-40, barcodes 40-95, answer 95-100.
                val (a, b) = when (j) { 0 -> 0f to 0.05f; 1 -> 0.05f to 0.4f; 2 -> 0.4f to 0.95f; else -> 0.95f to 1f }
                val f = if (j < step.seg) 1f else if (j == step.seg) ((fill - a) / (b - a)).coerceIn(0.08f, 1f) else 0f
                if (f > 0f) drawRoundRect(Night.acc, Offset(x, 0f), Size(w * f, size.height), CornerRadius(3f))
                if (j == step.seg) {
                    val s = ((t % 1400) / 1400f) * (w + 60f) - 30f
                    drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.55f), Color.Transparent), x + s - 30f, x + s + 30f),
                        Offset(x + max(0f, s - 30f), 0f), Size(min(60f, w - max(0f, s - 30f)).coerceAtLeast(0f), size.height))
                }
            }
        }
    }
}

/** The photo with the step drawn over it. */
@Composable
private fun Stage(step: LiveStep, image: ImageBitmap?, d: LiveDigits?, crops: LiveCrops, progress: Progress?, clock: androidx.compose.runtime.MutableLongState,
                  step2: ImageBitmap? = null, twoD: Boolean = false) {
    Canvas(Modifier.fillMaxSize()) {
        val t = clock.longValue
        // Photo fitted, breathing slowly (alive even when nothing new arrives).
        val photoRect = image?.let { img ->
            val s = min(size.width / img.width, size.height / img.height) * (1f + 0.025f * sin(t / 2600f).toFloat())
            val w = img.width * s; val h = img.height * s
            val r = Rect(Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h))
            drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset(r.left.roundToInt(), r.top.roundToInt()), IntSize(w.roundToInt(), h.roundToInt()),
                alpha = when (step) { LiveStep.BARCODE, LiveStep.NUMBER, LiveStep.STICKER -> 0.92f; LiveStep.STEP2 -> 0.45f; else -> 0.28f })
            r
        } ?: Rect(Offset(size.width * 0.1f, size.height * 0.1f), Size(size.width * 0.8f, size.height * 0.8f))
        fun map(r: android.graphics.RectF) = Rect(photoRect.left + r.left * photoRect.width, photoRect.top + r.top * photoRect.height,
            photoRect.left + r.right * photoRect.width, photoRect.top + r.bottom * photoRect.height)
        corners(photoRect, t)
        when (step) {
            LiveStep.BARCODE -> sweep(photoRect, t, Night.acc)
            LiveStep.NUMBER -> {
                val boxes = crops.boxes.values.map(::map)
                if (boxes.isEmpty()) lineHunt(photoRect, t)
                else numberLine(boxes, crops, d, t, ::map)
            }
            LiveStep.STEP2 -> if (step2 != null) cleanedArea(step2, twoD, t) else barcodes(photoRect, d, progress, t)
            LiveStep.STRAIGHTEN -> straighten(photoRect, t)
            LiveStep.STICKER -> lineHunt(photoRect, t)
            LiveStep.TURN -> turnUpright(photoRect, t)
            LiveStep.SETTLED -> settled(t)
            LiveStep.FINISH -> leaders(d, t)
            LiveStep.WORKING -> orbit(t)
        }
    }
}

private fun DrawScope.corners(r: Rect, t: Long) {
    val a = 0.55f + 0.35f * sin(t / 500f).toFloat()
    val l = min(r.width, r.height) * 0.08f
    val c = Night.acc.copy(alpha = a); val w = 3.dp.toPx()
    for ((x, y, dx, dy) in listOf(listOf(r.left, r.top, 1f, 1f), listOf(r.right, r.top, -1f, 1f), listOf(r.right, r.bottom, -1f, -1f), listOf(r.left, r.bottom, 1f, -1f))) {
        drawLine(c, Offset(x, y), Offset(x + l * dx, y), w); drawLine(c, Offset(x, y), Offset(x, y + l * dy), w)
    }
}

/** A glowing line sweeping up and down the label: the barcode readers looking. */
private fun DrawScope.sweep(r: Rect, t: Long, c: Color) {
    val q = (t % 2400) / 2400f
    val tri = if (q < 0.5f) q * 2 else 2 - q * 2
    val y = r.top + r.height * (0.04f + 0.92f * tri)
    val trail = if (q < 0.5f) -40.dp.toPx() else 40.dp.toPx()
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, c.copy(alpha = 0.35f)), y + trail, y), Offset(r.left, min(y, y + trail)), Size(r.width, abs(trail)))
    drawLine(c, Offset(r.left, y), Offset(r.right, y), 3.dp.toPx())
    drawLine(c.copy(alpha = 0.3f), Offset(r.left, y), Offset(r.right, y), 10.dp.toPx())
}

/** The Number Line: a marching outline round the digits found so far, a box per digit, a reading light moving along. */
private fun DrawScope.numberLine(boxes: List<Rect>, crops: LiveCrops, d: LiveDigits?, t: Long, map: (android.graphics.RectF) -> Rect) {
    val u = boxes.reduce { a, b -> Rect(min(a.left, b.left), min(a.top, b.top), max(a.right, b.right), max(a.bottom, b.bottom)) }.inflate(6.dp.toPx())
    drawRect(Night.acc.copy(alpha = 0.10f), u.topLeft, u.size)
    drawRect(Night.acc, u.topLeft, u.size, style = Stroke(2.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(18f, 10f), -(t % 1000) / 1000f * 28f)))
    val keys = crops.boxes.keys.sorted()
    val lit = if (keys.isEmpty()) -1 else keys[((t / 160) % keys.size).toInt()]
    for (k in keys) {
        val b = map(crops.boxes.getValue(k))
        val p = d?.let { it.sure.getOrNull(k + it.routing) } ?: 0.0
        drawRect(Night.sure(p).copy(alpha = if (k == lit) 1f else 0.7f), b.topLeft, b.size, style = Stroke((if (k == lit) 2.5f else 1.2f).dp.toPx()))
        if (k == lit) drawRect(Night.warn.copy(alpha = 0.25f), b.topLeft, b.size)
    }
    // Digit Locator on: a marker sweeps along the line and a tick under each digit lights as it passes (the model
    // marks every digit's centre along the line; the boxes above are laid over those marks).
    if (com.labelrescue.core.fusion.DigitLocator.MARKER != null && keys.isNotEmpty()) {
        val q = (t % 1600) / 1600f; val sx = u.left + u.width * q; val half = 14.dp.toPx()
        drawRect(Brush.horizontalGradient(listOf(Color.Transparent, Night.warn.copy(alpha = 0.5f), Color.Transparent), sx - half, sx + half), Offset(sx - half, u.top), Size(2 * half, u.height))
        for (k in keys) {
            val b = map(crops.boxes.getValue(k)); val cx = b.center.x
            val since = ((sx - cx) / u.width).let { if (it < 0f) it + 1f else it }          // how long ago the marker passed (0..1 of a sweep)
            val a = (1f - since * 3f).coerceIn(0.25f, 1f)
            drawLine(Night.warn.copy(alpha = a), Offset(cx, u.bottom + 1.dp.toPx()), Offset(cx, u.bottom + (if (a > 0.6f) 7 else 4).dp.toPx()), strokeWidth = 2.dp.toPx())
        }
    }
}

/** Step 2: the barcode's parts lighting up as the photos are checked, a beam crossing it, Data Matrix cells blinking. */
private fun DrawScope.barcodes(r: Rect, d: LiveDigits?, progress: Progress?, t: Long) {
    val k = progress?.phase?.let { Regex("\\((\\d+) of (\\d+) photos\\)").find(it) }?.destructured?.let { (a, b) -> a.toFloat() / max(1f, b.toFloat()) } ?: 0f
    val w = size.width * 0.86f; val h = size.height * 0.22f
    val x0 = (size.width - w) / 2; val y0 = size.height * 0.30f
    // Bars from a fixed pattern (the scan's own number when known), parts coloured by the digits' sureness.
    val seed = d?.digits ?: "9400111202555842332211"
    var x = x0; var i = 0
    while (x < x0 + w) {
        val c = seed[i % seed.length].digitToIntOrNull() ?: 3
        val bw = (1 + c % 4) * 1.6f.dp.toPx()
        if (i % 2 == 0) {
            val part = ((x - x0) / w * 6).toInt()
            val sure = d?.sure?.let { s -> s.getOrNull(((x - x0) / w * s.size).toInt().coerceIn(0, s.size - 1)) } ?: 0.5
            val done = part < (k * 6).toInt() + 1
            drawRect((if (!done) Night.ink.copy(alpha = 0.5f) else Night.sure(sure)), Offset(x, y0), Size(bw, h))
        }
        x += bw + 1.2f.dp.toPx(); i++
    }
    val q = (t % 1800) / 1800f
    val bx = x0 + w * (if (q < 0.5f) q * 2 else 2 - q * 2)
    drawLine(Night.acc, Offset(bx, y0 - 8f), Offset(bx, y0 + h + 8f), 3.dp.toPx())
    drawLine(Night.acc.copy(alpha = 0.3f), Offset(bx, y0 - 8f), Offset(bx, y0 + h + 8f), 12.dp.toPx())
    // Data Matrix: a 12x12 grid of cells blinking on (the repair trying cells).
    val cell = min(size.width, size.height) * 0.022f
    val gx = size.width / 2 - cell * 6; val gy = y0 + h + 24.dp.toPx()
    for (yy in 0 until 12) for (xx in 0 until 12) {
        val on = ((xx * 7 + yy * 13 + (t / 220).toInt() * (if ((xx + yy) % 3 == 0) 1 else 0)) % 5) < 2 || xx == 0 || yy == 11
        if (on) drawRect(Night.acc.copy(alpha = 0.75f), Offset(gx + xx * cell, gy + yy * cell), Size(cell * 0.86f, cell * 0.86f))
    }
    drawRect(Night.acc, Offset(gx - 4f, gy - 4f), Size(cell * 12 + 8f, cell * 12 + 8f), style = Stroke(1.5.dp.toPx()))
}

/** Step 2 with the real picture: the cleaned-up copy the readers are on, a beam crossing it as they read. */
private fun DrawScope.cleanedArea(img: ImageBitmap, twoD: Boolean, t: Long) {
    val top = 64.dp.toPx(); val bottom = size.height * 0.80f
    val s = min(size.width * 0.92f / img.width, (bottom - top) / img.height)
    val w = img.width * s; val h = img.height * s
    val x0 = (size.width - w) / 2; val y0 = top + ((bottom - top) - h) / 2
    drawImage(img, IntOffset.Zero, IntSize(img.width, img.height), IntOffset(x0.roundToInt(), y0.roundToInt()), IntSize(w.roundToInt(), h.roundToInt()))
    drawRect(Night.acc, Offset(x0 - 3f, y0 - 3f), Size(w + 6f, h + 6f), style = Stroke(2.dp.toPx()))
    val q = (t % 1600) / 1600f
    val tri = if (q < 0.5f) q * 2 else 2 - q * 2
    if (twoD) {
        // 2D codes are read whole: a frame closing in.
        val k = 1f - 0.08f * tri
        drawRect(Night.warn, Offset(x0 + w * (1 - k) / 2, y0 + h * (1 - k) / 2), Size(w * k, h * k), style = Stroke(2.5.dp.toPx()))
    } else {
        // Barcode readers cross the bars: a beam moving left to right and back.
        val bx = x0 + w * tri
        drawLine(Night.warn, Offset(bx, y0 - 8f), Offset(bx, y0 + h + 8f), 3.dp.toPx())
        drawLine(Night.warn.copy(alpha = 0.3f), Offset(bx, y0 - 8f), Offset(bx, y0 + h + 8f), 12.dp.toPx())
    }
}

/** Looking for the Number Line: text-line brackets hopping from row to row, each row lighting left to right. */
private fun DrawScope.lineHunt(r: Rect, t: Long) {
    val rows = 7
    val row = ((t / 700) % rows).toInt()
    val q = (t % 700) / 700f
    for (i in 0 until rows) {
        val y = r.top + r.height * (0.12f + 0.76f * i / (rows - 1))
        val on = i == row
        drawLine(Night.ink.copy(alpha = if (on) 0.25f else 0.10f), Offset(r.left + r.width * 0.08f, y), Offset(r.right - r.width * 0.08f, y), 6.dp.toPx())
        if (on) {
            val x0 = r.left + r.width * 0.08f; val x1 = x0 + (r.width * 0.84f) * q
            drawLine(Night.warn, Offset(x0, y), Offset(x1, y), 6.dp.toPx())
            val h = 14.dp.toPx(); val w = 2.5.dp.toPx()
            drawLine(Night.acc, Offset(x0 - 8f, y - h), Offset(x0 - 8f, y + h), w)
            drawLine(Night.acc, Offset(r.right - r.width * 0.08f + 8f, y - h), Offset(r.right - r.width * 0.08f + 8f, y + h), w)
        }
    }
}

/** The straightened label: a skewed grid easing flat, again and again. */
private fun DrawScope.straighten(r: Rect, t: Long) {
    val q = (t % 2200) / 2200f
    val k = (1 - kotlin.math.min(1f, q * 1.6f)).let { it * it }  // skew fades to 0, then holds flat
    val n = 6
    fun pt(u: Float, v: Float) = Offset(r.left + r.width * (u + k * 0.12f * (v - 0.5f) + k * 0.05f * sin((v * 6.0).toFloat())),
        r.top + r.height * (v + k * 0.10f * (u - 0.5f)))
    val c = (if (k < 0.02f) Night.good else Night.acc).copy(alpha = 0.8f)
    for (i in 0..n) {
        val a = i / n.toFloat()
        drawLine(c, pt(a, 0f), pt(a, 1f), 1.5.dp.toPx()); drawLine(c, pt(0f, a), pt(1f, a), 1.5.dp.toPx())
    }
}

/** Sideways Label Check: the photo's outline swings a quarter turn upright, a curved arrow showing the way. */
private fun DrawScope.turnUpright(r: Rect, t: Long) {
    val q = (t % 1800) / 1800f
    val k = kotlin.math.min(1f, q * 1.5f).let { 1 - (1 - it) * (1 - it) }  // eases into upright, then holds
    val c = r.center
    val w = r.width * 0.62f; val h = r.height * 0.62f
    val done = k >= 0.999f
    rotate(-90f * (1 - k), c) {
        val box = Rect(Offset(c.x - w / 2, c.y - h / 2), Size(w, h))
        drawRect((if (done) Night.good else Night.acc).copy(alpha = 0.85f), box.topLeft, box.size, style = Stroke(2.5.dp.toPx()))
        // Text lines on the label: lying flat once upright.
        for (i in 1..4) {
            val y = box.top + box.height * (0.18f + 0.16f * i)
            drawLine(Night.dim, Offset(box.left + box.width * 0.12f, y), Offset(box.left + box.width * (0.88f - 0.1f * (i % 2)), y), 2.dp.toPx())
        }
    }
    val rad = min(r.width, r.height) * 0.42f
    val arc = Rect(Offset(c.x - rad, c.y - rad), Size(rad * 2, rad * 2))
    drawArc(Night.acc.copy(alpha = 0.6f * (1 - k) + 0.15f), -150f, 90f * kotlin.math.max(0.15f, k), false, arc.topLeft, arc.size, style = Stroke(3.dp.toPx()))
}

/** The answer settled: a tick drawing itself inside a pulsing ring. */
private fun DrawScope.settled(t: Long) {
    val c = Offset(size.width / 2, size.height * 0.36f)
    val r = min(size.width, size.height) * 0.13f
    drawCircle(Night.good.copy(alpha = 0.25f), r * (1.15f + 0.12f * sin(t / 300f).toFloat()), c)
    drawCircle(Night.good, r, c, style = Stroke(4.dp.toPx()))
    val q = ((t % 1600) / 900f).coerceAtMost(1f)
    val a = Offset(c.x - r * 0.45f, c.y); val b = Offset(c.x - r * 0.1f, c.y + r * 0.35f); val e = Offset(c.x + r * 0.5f, c.y - r * 0.35f)
    val w = 5.dp.toPx()
    if (q < 0.4f) drawLine(Night.good, a, a + (b - a) * (q / 0.4f), w)
    else { drawLine(Night.good, a, b, w); drawLine(Night.good, b, b + (e - b) * ((q - 0.4f) / 0.6f), w) }
}

/** The website check: a large USPS-blue banner with rings going out and a shine, over whatever step is running. */
@Composable
private fun WebBadge(clock: androidx.compose.runtime.MutableLongState, ups: Boolean = false) {
    val blue = Color(0xFF2A5BD7)
    val t = clock.longValue
    val glow = 0.55f + 0.45f * kotlin.math.abs(sin(t / 500.0)).toFloat()
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Color(0xFF0E2257))
            .border(2.dp, blue.copy(alpha = glow), RoundedCornerShape(16.dp))
            .drawWithContent {
                drawContent()
                val x = size.width * (((t % 2200) / 2200f) * 1.6f - 0.3f)
                drawRect(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color.Transparent, Color.White.copy(alpha = 0.16f), Color.Transparent),
                    Offset(x - 80f, 0f), Offset(x + 80f, size.height)))
            }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(44.dp)) {
            val c = center; val rMax = size.minDimension / 2
            for (i in 0 until 3) {
                val q = ((t / 1300f) + i / 3f) % 1f
                drawCircle(Night.acc.copy(alpha = (1 - q) * 0.95f), 4f + q * rMax, c, style = Stroke(2.dp.toPx()))
            }
            drawCircle(Color.White, 5.dp.toPx(), c)
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(if (ups) "Checking ups.com" else "Checking USPS.com", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text((if (ups) "Asking UPS for this package's USPS number" else "Asking USPS which guess is a real package") + ".".repeat(((t / 400) % 4).toInt()), color = Color(0xFFB8C8F0), fontSize = 13.sp)
        }
    }
}

/** Ranking: the leading numbers as bars, a ring turning while it settles. */
private fun DrawScope.leaders(d: LiveDigits?, t: Long) {
    val c = Offset(size.width / 2, size.height * 0.28f)
    val r = min(size.width, size.height) * 0.12f
    drawCircle(Night.dim.copy(alpha = 0.3f), r, c, style = Stroke(4.dp.toPx()))
    drawArc(Night.good, (t % 1200) / 1200f * 360f, 90f, false, Offset(c.x - r, c.y - r), Size(r * 2, r * 2), style = Stroke(4.dp.toPx()))
}

/** Anything else: three dots circling (never a still screen). */
private fun DrawScope.orbit(t: Long) {
    val c = Offset(size.width / 2, size.height * 0.42f)
    val r = min(size.width, size.height) * 0.12f
    for (i in 0 until 3) {
        val a = (t / 700.0 + i * 2 * PI / 3)
        drawCircle(Night.acc.copy(alpha = 0.9f - i * 0.2f), 6.dp.toPx(), Offset(c.x + (r * kotlin.math.cos(a)).toFloat(), c.y + (r * sin(a)).toFloat()))
    }
}

/** The newest Digit Crop large, with what the Digit Reader read and how sure. */
@Composable
private fun FocusCard(k: Int, img: ImageBitmap, d: LiveDigits?, modifier: Modifier) {
    val pop = remember(k) { Animatable(0.6f) }
    LaunchedEffect(k) { pop.animateTo(1f, tween(260, easing = FastOutSlowInEasing)) }
    val p = d?.sure?.getOrNull(k + d.routing) ?: 0.0
    val c = d?.digits?.getOrNull(k + d.routing)
    Row(
        modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value; alpha = pop.value }
            .background(Night.bg.copy(alpha = 0.92f), RoundedCornerShape(12.dp)).border(1.dp, Night.acc.copy(alpha = 0.4f), RoundedCornerShape(12.dp)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Canvas(Modifier.size(56.dp, 74.dp)) { drawImage(img, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), filterQuality = FilterQuality.None) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Digit ${k + 1}", color = Night.dim, fontSize = 12.sp)
            Text(c?.toString() ?: "?", color = Night.ink, fontSize = 30.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Box(Modifier.width(110.dp).height(5.dp).background(Night.dim.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(p.toFloat().coerceIn(0.02f, 1f)).height(5.dp).background(Night.sure(p)))
            }
            Text("${(p * 100).roundToInt()}% sure", color = Night.ink, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

/** The last lines of the scan's log, newest in colour. */
@Composable
private fun Ticker(log: List<String>, modifier: Modifier) {
    Column(modifier.fillMaxWidth().background(Night.bg.copy(alpha = 0.85f)).padding(horizontal = 10.dp, vertical = 6.dp)) {
        val last = log.takeLast(3)
        last.forEachIndexed { i, l ->
            val newest = i == last.lastIndex
            Text((if (newest) "› " else "  ") + l, color = if (newest) Night.acc else Night.dim.copy(alpha = 0.6f + 0.2f * i),
                fontFamily = FontFamily.Monospace, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1)
        }
    }
}

/** The Digit Crops as tiles (two rows), each with its digit and a sureness bar; tiles not found yet shimmer. */
@Composable
private fun DigitPanel(d: LiveDigits?, crops: Map<Int, ImageBitmap>, step: LiveStep, clock: androidx.compose.runtime.MutableLongState,
                       slots: MutableMap<Int, Rect>) {
    val n = d?.let { it.digits.length - it.routing }?.takeIf { it > 0 } ?: 22
    BoxWithConstraints(Modifier.fillMaxWidth().background(Night.bg2, RoundedCornerShape(14.dp)).padding(10.dp)) {
        val cols = (n + 1) / 2
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (row in 0 until 2) Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                for (col in 0 until cols) {
                    val k = row * cols + col
                    if (k < n) Tile(k, crops[k], d, clock, Modifier.weight(1f), slots) else Spacer(Modifier.weight(1f))
                }
            }
            val lead = d?.leaders?.firstOrNull()
            val found = crops.size
            Text(
                when {
                    lead != null -> "Leading: ${groupNumber(lead.first)}  ${(lead.second * 100).roundToInt()}%"
                    d != null -> "Digit Reader: $found of $n Digit Crops, ${d.sure.drop(d.routing).count { it >= 0.9 }} sure"
                    step == LiveStep.BARCODE -> "Barcode first: if it reads, no digits are needed"
                    else -> "Waiting for the first Digit Crops"
                },
                color = if (lead != null) Night.good else Night.dim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
            )
        }
    }
}

@Composable
private fun Tile(k: Int, img: ImageBitmap?, d: LiveDigits?, clock: androidx.compose.runtime.MutableLongState, modifier: Modifier, slots: MutableMap<Int, Rect>) {
    val pop = remember(k, img != null) { Animatable(if (img != null) 0.82f else 1f) }
    LaunchedEffect(k, img != null) { if (img != null) pop.animateTo(1f, tween(320, easing = FastOutSlowInEasing)) }
    val p = d?.sure?.getOrNull(k + d.routing) ?: 0.0
    val c = d?.digits?.getOrNull(k + d.routing)
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Canvas(Modifier.fillMaxWidth().height(30.dp).onGloballyPositioned { slots[k] = it.boundsInRoot() }.graphicsLayer { scaleX = pop.value; scaleY = pop.value }) {
            drawRoundRect(Night.bg, cornerRadius = CornerRadius(4f))
            if (img != null) drawImage(img, dstOffset = IntOffset(1, 1), dstSize = IntSize((size.width - 2).roundToInt(), (size.height - 2).roundToInt()), filterQuality = FilterQuality.None)
            else {
                // Not found yet: a soft shimmer passing over the empty tile.
                val q = ((clock.longValue + k * 90) % 1600) / 1600f
                drawRect(Brush.verticalGradient(listOf(Color.Transparent, Night.acc.copy(alpha = 0.22f), Color.Transparent), size.height * (q * 2 - 0.5f), size.height * (q * 2)))
            }
            drawRoundRect(Night.dim.copy(alpha = 0.35f), cornerRadius = CornerRadius(4f), style = Stroke(1f))
        }
        Text(if (img != null || p > 0) (c?.toString() ?: "·") else "·", color = if (p >= 0.6) Night.ink else Night.bad, fontSize = 11.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
        Box(Modifier.fillMaxWidth().height(3.dp).background(Night.dim.copy(alpha = 0.2f))) {
            if (p > 0) Box(Modifier.fillMaxWidth(p.toFloat().coerceIn(0.02f, 1f)).height(3.dp).background(Night.sure(p)))
        }
    }
}

internal fun groupNumber(n: String) = n.chunked(4).joinToString(" ")

/**
 * The closing animation (owner, Dec 14): the answer card pops up over the night background, then zooms
 * toward the viewer and fades while the next screen (printing in User Mode, confirming in Developer Mode)
 * shows through it.
 */
@Composable
fun ScanOutro(number: String, onEnd: () -> Unit) {
    val q = remember(number) { Animatable(0f) }
    LaunchedEffect(number) { q.animateTo(1f, tween(1050, easing = androidx.compose.animation.core.LinearEasing)); onEnd() }
    val v = q.value
    val pop = (v / 0.28f).coerceIn(0f, 1f).let { 1f - (1f - it) * (1f - it) * (1f - it) }
    val zoom = ((v - 0.45f) / 0.55f).coerceIn(0f, 1f).let { it * it }
    Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f - zoom }.background(Night.bg), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp).graphicsLayer { val s = (0.85f + 0.15f * pop) * (1f + 1.6f * zoom); scaleX = s; scaleY = s; alpha = pop }
                .background(Night.bg2, RoundedCornerShape(18.dp)).border(2.dp, Night.good, RoundedCornerShape(18.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Tracking number", color = Night.dim, fontSize = 13.sp)
            Text(groupNumber(number), color = Night.ink, fontSize = 22.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
            Text("✓ Found", color = Night.good, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
