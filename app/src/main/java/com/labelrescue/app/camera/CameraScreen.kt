package com.labelrescue.app.camera

import com.labelrescue.app.ui.AppIcons
import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.util.Size
import android.view.MotionEvent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.labelrescue.app.pipeline.Images
import com.labelrescue.core.capture.CaptureGuide
import com.labelrescue.core.image.GrayImage
import kotlinx.coroutines.delay
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min
import kotlin.math.abs
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.graphics.nativeCanvas

/** Frames to collect in one burst from the analysis stream (plus [STILLS] full-resolution stills). */
const val BURST_FRAMES = 12
const val STILLS = 2
/** A burst with no new frame for this long finishes with what it has. */
private const val BURST_STALL_MS = 5000L

/** After this long without a good alignment, offer "Capture anyway" (e.g. barcode torn away). */
private const val OVERRIDE_AFTER_MS = 8000L
private const val OVERRIDE_NUMBER_SEEN_MS = 3000L
/** How long the Burst button stays on after the label was last lined up and sharp. */
private const val READY_HOLD_MS = 2000L
/** How long Take photo waits for a new frame to read the live-found number again before bursting instead. */
private const val SAME_LABEL_CHECK_MS = 1500L
/** A live-found number not read again for this long is cleared (the label left the view). */
private const val LIVE_FOUND_KEEP_MS = 4000L
/** Sticker mode: how long a 1Z confirmed on the preview stays usable after the last frame that read it (shorter: a wrong sticker's number must not ride along with the photo). */
private const val UPS_HELD_KEEP_MS = 2000L

/**
 * Live camera with four corner marks for the label's corners. A burst is allowed once the label
 * fills the marks, a barcode on it is big enough, straight, well exposed and in focus. The burst then grabs [BURST_FRAMES]
 * frames from the stream and [STILLS] full-resolution stills.
 */
@Composable
fun CameraScreen(
    onFrame: (GrayImage) -> Unit, onBurstDone: () -> Unit,
    /**
     * UPS sticker mode: the same live checks and overlay, with marks for the horizontal sticker
     * (upright marks when it's held sideways), and one full-resolution photo instead of a burst,
     * turned upright when the sticker was sideways.
     */
    sticker: Boolean = false,
    /**
     * User Mode: read the USPS barcode on the live preview; once it's confirmed (see LiveConfirm) the
     * screen shows it was found and waits for Take photo (owner, Dec 15). The press starts a quick
     * same-label check: a preview frame taken after the press must read the same number (valid check
     * digit); then those frames go to the scan, with no burst. A different number, or none within
     * [SAME_LABEL_CHECK_MS], drops the live read and runs the normal burst.
     */
    liveFinish: Boolean = false,
    /**
     * Sticker mode: the 1Z number confirmed on the live preview (UpsLiveConfirm: two frames read it
     * exactly, or 3+ frames fused). It is only held in the background (owner, Dec 22: the camera used to close the
     * moment it was confirmed, so no photo was ever taken or exported): the screen stays as it is until the user
     * takes the sticker photo; then this is called right before [onBurstDone], if the preview still read that
     * number within [UPS_HELD_KEEP_MS] of the press (a sticker that left the view is forgotten: the photo decides).
     * Null: photo only.
     */
    onUpsLive: ((com.labelrescue.core.ups.UpsLiveConfirm.Confirmed) -> Unit)? = null,
    /** Sticker Collect mode: the still's original JPEG bytes and the camera's rotation, before decoding. */
    onStillJpeg: ((ByteArray, Int) -> Unit)? = null,
    /** Sticker Collect mode: each live text read (frame, lines, exact 1Z reads, raw reads, leader, confirmed, guide note). */
    onLiveRead: ((GrayImage, List<String>, List<String>, List<String>, String?, com.labelrescue.core.ups.UpsLiveConfirm.Confirmed?, String) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    if (!granted) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
            Text("Label Rescue needs the camera to photograph labels. Photos stay on this phone.", style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.size(16.dp))
            Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }, modifier = Modifier.heightIn(min = 56.dp)) { Text("Allow camera") }
            Spacer(Modifier.size(8.dp))
            // A permission denied for good shows no dialog: open the app's settings instead.
            TextButton(onClick = {
                runCatching {
                    ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", ctx.packageName, null)))
                }
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Open settings") }
        }
        return
    }

    val lifecycle = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val framesLeft = remember { AtomicInteger(0) }
    val stillsLeft = remember { AtomicInteger(0) }
    /** Which burst a late callback belongs to: one from an earlier (timed-out) burst is dropped. */
    val burstId = remember { AtomicInteger(0) }
    val midStillTaken = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val frameTick = remember { AtomicInteger(0) }
    val checking = remember { AtomicBoolean(false) }
    // Live text reading for the overlay, on its own thread so the alignment check stays fast.
    val textExecutor = remember { Executors.newSingleThreadExecutor() }
    val textBusy = remember { AtomicBoolean(false) }
    val liveText = remember { com.labelrescue.app.pipeline.TextReader.single(ctx) }
    // Live USPS barcode reading (User Mode), on its own thread.
    val barcodeExecutor = remember { Executors.newSingleThreadExecutor() }
    val barcodeBusy = remember { AtomicBoolean(false) }
    val liveDecoder = remember { com.labelrescue.app.pipeline.MlKitBarcode() }
    // A background Training Pass waits while this screen is open (owner's freeze, Dec 22).
    DisposableEffect(Unit) {
        com.labelrescue.app.CameraHold.openSince = System.currentTimeMillis()
        onDispose { com.labelrescue.app.CameraHold.openSince = 0L }
    }
    val liveConfirm = remember { com.labelrescue.core.usps.LiveConfirm() }
    /** The latest preview frame that read each USPS number, for the scan to read again. */
    val liveFrames = remember { java.util.concurrent.ConcurrentHashMap<String, GrayImage>() }
    val liveDone = remember { AtomicBoolean(false) }
    /** The number confirmed on the live preview, waiting for Take photo (User Mode). */
    var liveFound by remember { mutableStateOf<String?>(null) }
    var liveSeenAt by remember { mutableLongStateOf(0L) }
    /** Take photo pressed with a live-found number: the number to read again, and the last frame before the press. */
    val checkTarget = remember { java.util.concurrent.atomic.AtomicReference<String?>(null) }
    val checkAfterTick = remember { AtomicInteger(0) }
    var checkingSame by remember { mutableStateOf(false) }
    /** The same-label check's result: the frame that read the number again, or null (no match: burst). */
    var checkOutcome by remember { mutableStateOf<Pair<String, GrayImage?>?>(null) }
    var textLines by remember { mutableStateOf<List<LiveLine>>(emptyList()) }
    val upsConfirm = remember { com.labelrescue.core.ups.UpsLiveConfirm() }
    /** Sticker mode: the 1Z confirmed on the live preview and when the preview last confirmed it; held until the photo is taken. */
    var upsHeld by remember { mutableStateOf<com.labelrescue.core.ups.UpsLiveConfirm.Confirmed?>(null) }
    var upsHeldAt by remember { mutableLongStateOf(0L) }
    /** The held 1Z as it stood when Take sticker photo was pressed (null: none, or stale). */
    var upsAtPress by remember { mutableStateOf<com.labelrescue.core.ups.UpsLiveConfirm.Confirmed?>(null) }
    /** The 1Z number the live reader leads with (sticker mode), shown on screen. */
    var upsLeader by remember { mutableStateOf<String?>(null) }
    val guide = remember { CaptureGuide(sticker = sticker) }
    var status by remember { mutableStateOf<CaptureGuide.Status?>(null) }
    var notReadySince by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var collected by remember { mutableIntStateOf(0) }
    var burstRunning by remember { mutableStateOf(false) }
    var torch by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var cameraError by remember { mutableStateOf(false) }
    var overrideOk by remember { mutableStateOf(false) }
    val capture = remember { ImageCapture.Builder().setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).build() }
    val previewView = remember { PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER } }
    val mainExecutor = remember { ContextCompat.getMainExecutor(ctx) }

    fun finishIfDone() {
        if (framesLeft.get() <= 0 && stillsLeft.get() <= 0 && burstRunning) {
            burstRunning = false
            val live = upsAtPress; upsAtPress = null
            // The photo is taken: now the live-confirmed 1Z (if any) is handed over, then the photo.
            // No photo came back but the preview had confirmed the number: the number alone, as before.
            if (live != null && onUpsLive != null && liveDone.compareAndSet(false, true)) { onUpsLive.invoke(live); onBurstDone() }
            // Nothing captured: give the button back instead of opening an empty scan.
            else if (collected > 0) onBurstDone()
            else android.widget.Toast.makeText(ctx, "No pictures were captured. Please try again.", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    DisposableEffect(lifecycle) {
        val future = ProcessCameraProvider.getInstance(ctx)
        future.addListener({
            val provider = try { future.get() } catch (e: Exception) { cameraError = true; return@addListener }
            val aspect = AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY
            val preview = Preview.Builder()
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(aspect).build())
                .build().also { it.surfaceProvider = previewView.surfaceProvider }
            val analysis = ImageAnalysis.Builder()
                .setResolutionSelector(
                    ResolutionSelector.Builder()
                        .setAspectRatioStrategy(aspect)
                        .setResolutionStrategy(ResolutionStrategy(Size(2560, 1920), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                        .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                        .build(),
                )
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                .build()
            analysis.setAnalyzer(executor) { image: ImageProxy ->
                try {
                    val tick = frameTick.incrementAndGet()
                    if (framesLeft.get() > 0) {
                        // Burst: every third frame, so hand movement and focus vary a little.
                        if (tick % 3 == 0) {
                            val g = Images.fromYuv(image)
                            if (framesLeft.getAndDecrement() > 0) { val id = burstId.get(); mainExecutor.execute { if (id == burstId.get() && burstRunning) { onFrame(g); collected++; finishIfDone() } } }
                        }
                    } else if (liveFinish && !liveDone.get() && (tick % 3 == 1 || checkTarget.get() != null) && barcodeBusy.compareAndSet(false, true)) {
                        // Live USPS barcode: a clean label is found before any photo is taken; Take photo
                        // then checks a new frame reads the same number.
                        val g = Images.fromYuv(image)
                        barcodeExecutor.execute {
                            try {
                                val reads = try { liveDecoder.decode(g) } catch (e: Exception) { emptyList() }
                                val nums = reads.flatMap { r -> com.labelrescue.core.usps.ImpbParser.extractFromPayload(r.text).filter { it.checkValid }.map { it.tracking } }.distinct()
                                val target = checkTarget.get()
                                if (target != null && tick > checkAfterTick.get() + 1) {
                                    // Same-label check: only frames taken after the press count.
                                    if (target in nums) mainExecutor.execute { if (checkTarget.compareAndSet(target, null)) checkOutcome = target to g }
                                    else if (nums.isNotEmpty()) mainExecutor.execute { if (checkTarget.compareAndSet(target, null)) checkOutcome = target to null }
                                } else if (target == null) {
                                    for (n in nums) liveFrames.put(n, g)?.let { old -> if (old !== g) liveFrames["$n#2"] = old }
                                    val t = liveConfirm.feed(reads, tick, SystemClock.elapsedRealtime())
                                    val now = SystemClock.elapsedRealtime()
                                    if (t != null || nums.isNotEmpty()) mainExecutor.execute {
                                        if (checkTarget.get() != null || burstRunning || liveDone.get()) return@execute
                                        if (t != null && t != liveFound) liveFound = t
                                        if (liveFound != null && (liveFound in nums || t == liveFound)) liveSeenAt = now
                                    }
                                }
                            } finally { barcodeBusy.set(false) }
                        }
                    } else if (tick % 3 == 0 && checking.compareAndSet(false, true)) {
                        // Live alignment + focus check on a downscaled frame.
                        val grabbedAt = SystemClock.elapsedRealtime()
                        val g = Images.fromYuv(image)
                        val s = guide.evaluate(g)
                        mainExecutor.execute { status = s; checking.set(false) }
                        if (textBusy.compareAndSet(false, true)) {
                            textExecutor.execute {
                                val read = try { LiveLine.readAll(liveText, g) } catch (e: Exception) { LiveLine.Companion.Read(emptyList(), emptyList(), emptyList()) }
                                val confirmed = if (sticker && (onUpsLive != null || onLiveRead != null)) upsConfirm.feed(read.ups, read.upsRaw) else null
                                val leader = upsConfirm.leader
                                onLiveRead?.let { cb ->
                                    runCatching {
                                        val note = "ready=${s.ready} aligned=${s.aligned} focused=${s.focused} sharp=${"%.1f".format(s.sharpness)} tilt=${"%.1f".format(s.tiltDegrees)} landscape=${guide.landscape} issue=${s.issue ?: "-"}"
                                        cb(g, read.lines.map { it.text }, read.ups, read.upsRaw, leader, confirmed, note)
                                    }
                                }
                                mainExecutor.execute {
                                    textLines = read.lines; upsLeader = leader; textBusy.set(false)
                                    // Held in the background; the screen changes only once the photo is taken.
                                    // It counts as "still in view" only when this very frame read it (exactly, or, for a fused answer, a raw
                                    // 1Z read at most 2 characters away): UpsLiveConfirm's window alone would keep an old sticker's number
                                    // alive for a few frames. The time is the frame's own, not the time its text read finished.
                                    if (confirmed != null && onUpsLive != null && !burstRunning && !liveDone.get() &&
                                        (confirmed.tracking in read.ups || (confirmed.fused && read.upsRaw.any { r ->
                                            r.length == confirmed.tracking.length && r.indices.count { r[it] != confirmed.tracking[it] } <= 2 }))) { upsHeld = confirmed; upsHeldAt = grabbedAt }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    checking.set(false)
                } finally {
                    image.close()
                }
            }
            try {
                provider.unbindAll()
                camera = provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis, capture)
            } catch (e: Exception) {
                try {
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                } catch (e2: Exception) {
                    cameraError = true  // no back camera, or another app holds it
                }
            }
        }, mainExecutor)
        onDispose {
            try { future.get().unbindAll() } catch (_: Exception) {}
            executor.shutdown()
            // Close the reader on its own thread, after any read in progress, then stop the thread.
            textExecutor.execute { runCatching { (liveText as? AutoCloseable)?.close() } }
            textExecutor.shutdown()
            barcodeExecutor.shutdown()
        }
    }

    // Track how long we've been not-ready, to offer an override.
    val ready = status?.ready == true
    // The Burst button stays usable while the label is lined up, and for a moment after the last
    // "ready": the focus check flickers with hand shake, and a burst keeps the sharpest frames anyway.
    var lastReadyAt by remember { mutableStateOf(0L) }
    var nowTick by remember { mutableStateOf(0L) }
    LaunchedEffect(ready) { if (ready) lastReadyAt = SystemClock.elapsedRealtime() }
    LaunchedEffect(Unit) { while (true) { nowTick = SystemClock.elapsedRealtime(); delay(250) } }
    val canBurst = ready || status?.aligned == true || (lastReadyAt > 0 && nowTick - lastReadyAt < READY_HOLD_MS)
        // Sticker: always allowed. The reader finds the 1Z anywhere in the photo, at any quarter turn
        // (26 of 31 archived photos); waiting for the paper check is what made stickers feel refused.
        || sticker
    LaunchedEffect(ready) { if (!ready) notReadySince = SystemClock.elapsedRealtime() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            // A number line seen without a findable barcode is the damaged label this app is for:
            // offer "Capture anyway" sooner.
            val wait = if (!sticker && textLines.any { it.kind == LiveLine.Kind.NUMBER }) OVERRIDE_NUMBER_SEEN_MS else OVERRIDE_AFTER_MS
            overrideOk = !ready && SystemClock.elapsedRealtime() - notReadySince > wait
        }
    }
    // Refocus on the guide while it's blurry.
    LaunchedEffect(status?.issue) {
        while (status?.issue == CaptureGuide.Issue.BLURRY) {
            val w = previewView.width.toFloat(); val h = previewView.height.toFloat()
            if (w > 0 && h > 0) {
                val g = status?.barcode ?: status?.guide ?: guide.guide
                val p = previewView.meteringPointFactory.createPoint(w * (g.left + g.right) / 2, h * (g.top + g.bottom) / 2)
                camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(p).build())
            }
            delay(2000)
        }
    }

    fun takeStill() {
        val id = burstId.get()
        try {
            capture.takePicture(executor, object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val raw = try {
                        onStillJpeg?.let { cb ->
                            runCatching {
                                val buf = image.planes[0].buffer.duplicate().apply { rewind() }
                                cb(ByteArray(buf.remaining()).also { buf.get(it) }, image.imageInfo.rotationDegrees)
                            }
                        }
                        Images.fromJpeg(image)
                    } finally { image.close() }
                    val g = if (sticker && raw != null && !guide.landscape) raw.rotated90(1).first else raw
                    mainExecutor.execute {
                        if (id != burstId.get() || !burstRunning) return@execute
                        if (g != null) { onFrame(g); collected++ }
                        stillsLeft.decrementAndGet(); finishIfDone()
                    }
                }
                override fun onError(exception: ImageCaptureException) {
                    mainExecutor.execute { if (id == burstId.get() && burstRunning) { stillsLeft.decrementAndGet(); finishIfDone() } }
                }
            })
        } catch (e: Exception) {
            stillsLeft.decrementAndGet(); finishIfDone()
        }
    }

    fun startBurst() {
        if (burstRunning) return
        collected = 0
        burstId.incrementAndGet()
        midStillTaken.set(false)
        upsAtPress = upsHeld?.takeIf { sticker && SystemClock.elapsedRealtime() - upsHeldAt <= UPS_HELD_KEEP_MS }
        burstRunning = true
        framesLeft.set(if (sticker) 0 else BURST_FRAMES)
        stillsLeft.set(if (sticker) 1 else STILLS)
        takeStill()
    }

    /** Forget the live-found number and its frames (a burst decides instead). */
    fun dropLiveRead() {
        liveFound = null; liveFrames.clear()
        runCatching { barcodeExecutor.execute { liveConfirm.reset() } }
    }

    /** Take photo: with a live-found number, check a new frame reads the same number; otherwise burst. */
    fun takePhoto() {
        val t = liveFound
        if (liveFinish && t != null && !burstRunning && !checkingSame) {
            checkAfterTick.set(frameTick.get()); checkingSame = true; checkTarget.set(t)
        } else startBurst()
    }
    LaunchedEffect(checkingSame) {
        if (!checkingSame) return@LaunchedEffect
        delay(SAME_LABEL_CHECK_MS)
        val t = checkTarget.get() ?: return@LaunchedEffect
        if (checkTarget.compareAndSet(t, null)) checkOutcome = t to null
    }
    LaunchedEffect(checkOutcome) {
        val (t, g) = checkOutcome ?: return@LaunchedEffect
        checkOutcome = null; checkingSame = false
        if (g != null && liveDone.compareAndSet(false, true)) {
            // Same label: the live frames plus the frame taken after the press.
            val shots = (listOfNotNull(liveFrames[t], liveFrames["$t#2"]) + g).distinctBy { System.identityHashCode(it) }
            shots.forEach(onFrame); collected = shots.size; onBurstDone()
        } else { dropLiveRead(); startBurst() }
    }
    // A found number the preview stopped reading (the label left the view) is cleared.
    LaunchedEffect(nowTick) {
        if (liveFound != null && !checkingSame && nowTick - liveSeenAt > LIVE_FOUND_KEEP_MS) dropLiveRead()
        // Same for a held sticker number: after the keep time without a new confirmation it is forgotten.
        if (upsHeld != null && !burstRunning && nowTick - upsHeldAt > UPS_HELD_KEEP_MS) upsHeld = null
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView({ previewView }, Modifier.fillMaxSize()) { pv ->
            pv.setOnTouchListener { v, ev ->
                if (ev.action == MotionEvent.ACTION_UP) {
                    val point = pv.meteringPointFactory.createPoint(ev.x, ev.y)
                    camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(point).build())
                    v.performClick()
                }
                true
            }
        }
        GuideOverlay(guide, status, burstRunning, if (burstRunning) emptyList() else textLines, upsSeen = sticker && textLines.any { it.ups },
            found = liveFound != null, checkingSame = checkingSame)
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).padding(12.dp)) {
            val s = status
            if (cameraError) Text("Camera unavailable. Close other camera apps and try again.", color = Color.White, style = MaterialTheme.typography.titleMedium)
            Text(
                if (burstRunning) "Capturing… hold still"
                else if (checkingSame) "Checking it's the same label… hold still"
                else if (liveFound != null) "Tracking number found: tap Take photo"
                else if (sticker && upsLeader != null) "Reading ${upsLeader!!.chunked(4).joinToString(" ")}… hold steady"
                else if (sticker && s?.ready != true && textLines.any { it.ups }) "1Z number seen: hold steady, or tap Take sticker photo"
                else if (!sticker && s?.issue == CaptureGuide.Issue.NO_BARCODE && textLines.any { it.kind == LiveLine.Kind.NUMBER })
                    "Number seen, no barcode found: line up the corners, or tap Capture anyway"
                else s?.message ?: if (sticker) "Point at the UPS sticker: line its 4 corners up with the corner marks" else "Point at the label: line its 4 corners up with the corner marks",
                color = Color.White, style = MaterialTheme.typography.titleMedium,
            )
            liveFound?.let { n ->
                Text(n.chunked(4).joinToString(" "), color = Color(0xFF66BB6A), style = MaterialTheme.typography.titleLarge,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (!burstRunning && s != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Indicator("Lined up", s.aligned)
                    Indicator("In focus", s.focused)
                    // Informational only: a damaged number may not be readable yet, and that's
                    // exactly the label this app is for.
                    if (sticker) Indicator("1Z seen", textLines.any { it.ups })
                    else Indicator("Number seen", textLines.any { it.kind == LiveLine.Kind.NUMBER })
                    if (liveFinish) Indicator("Barcode read", liveFound != null)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.55f)).padding(16.dp)) {
            if (burstRunning) {
                LinearProgressIndicator({ collected / (if (sticker) 1f else (BURST_FRAMES + STILLS).toFloat()) }, Modifier.fillMaxWidth())
                Spacer(Modifier.size(12.dp))
            } else if (checkingSame) {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color(0xFF66BB6A))
                Spacer(Modifier.size(12.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                FilledTonalIconButton(
                    onClick = { torch = !torch; camera?.cameraControl?.enableTorch(torch) },
                    modifier = Modifier.size(64.dp),
                ) { Icon(if (torch) AppIcons.FlashOn else AppIcons.FlashOff, "Torch") }
                Spacer(Modifier.width(12.dp))
                Button(
                    onClick = { takePhoto() },
                    enabled = !burstRunning && !checkingSame && (canBurst || liveFound != null || upsHeld != null),
                    modifier = Modifier.weight(1f).heightIn(min = 64.dp),
                    colors = if (liveFound != null) androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = Color(0xFF2E7D32), contentColor = Color.White)
                        else androidx.compose.material3.ButtonDefaults.buttonColors(),
                ) {
                    Icon(AppIcons.CameraAlt, null); Spacer(Modifier.width(8.dp))
                    Text(
                        when {
                            burstRunning -> "Capturing $collected…"
                            checkingSame -> "Checking…"
                            liveFound != null -> "Take photo"
                            sticker && (canBurst || upsHeld != null) -> "Take sticker photo"
                            sticker -> "Line up the sticker"
                            canBurst -> "Burst capture"
                            else -> "Line up the label"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            if (!burstRunning && !checkingSame && liveFound == null && !canBurst && overrideOk) {
                TextButton(onClick = { startBurst() }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(if (sticker) "Take the photo anyway" else "Capture anyway (barcode missing or badly damaged)", color = Color.White)
                }
            }
            if (!sticker && !burstRunning && collected > 0) {
                Spacer(Modifier.size(8.dp))
                FilledTonalButton(onClick = onBurstDone, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Use these $collected frames") }
            }
        }
    }
    // One more still near the middle of the burst, for a second sharp full-resolution view.
    // (At or past the middle: two frames can arrive between screen updates, so the count can skip
    // the exact middle; waiting for exactly it left the burst hanging on its last picture.)
    LaunchedEffect(collected, burstRunning) {
        if (!sticker && burstRunning && collected >= BURST_FRAMES / 2 && midStillTaken.compareAndSet(false, true)) takeStill()
    }
    // Never hang: if nothing new arrives for a while (a still the camera never returns), finish
    // with the frames collected so far, or give the Burst button back if there are none.
    LaunchedEffect(collected, burstRunning) {
        if (!burstRunning) return@LaunchedEffect
        delay(BURST_STALL_MS)
        if (!burstRunning) return@LaunchedEffect
        burstId.incrementAndGet()
        framesLeft.set(0); stillsLeft.set(0)
        // A sticker photo the camera never returned, with a 1Z held from the preview: finish with the number alone.
        if (collected > 0 || upsAtPress != null) finishIfDone() else burstRunning = false
    }
}

@Composable
private fun Indicator(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(if (ok) Color(0xFF66BB6A) else Color(0xFFEF5350), RoundedCornerShape(6.dp)))
        Spacer(Modifier.width(6.dp))
        Text(label, color = Color.White, style = MaterialTheme.typography.bodyMedium)
    }
}

/** A text line the live reader found, in fractions of the frame, and what it looks like. */
data class LiveLine(val box: com.labelrescue.core.fusion.NormRect, val kind: Kind, val text: String, val ups: Boolean = false) {
    enum class Kind { NUMBER, SERVICE, TEXT }

    companion object {
        /** Reads text on a downscaled frame (a few times a second) and classifies each line. */
        fun read(ocr: com.labelrescue.core.ocr.TextRecognizer, frame: GrayImage): List<LiveLine> = readAll(ocr, frame).lines

        /** The frame's lines plus its 1Z reads: exact valid numbers and raw 18-character candidates. */
        data class Read(val lines: List<LiveLine>, val ups: List<String>, val upsRaw: List<String>)

        fun readAll(ocr: com.labelrescue.core.ocr.TextRecognizer, frame: GrayImage): Read {
            val small = frame.limited(1280)
            val w = small.width.toFloat(); val h = small.height.toFloat()
            val page = ocr.recognize(small)
            // The sticker prints the 1Z number as 14 characters plus a separate bold group of 4, which
            // the reader returns as two lines: join them by position (both lines then count as the number).
            val split = com.labelrescue.core.ups.UpsNumber.findSplit(
                page.lines.mapNotNull { l -> l.box?.let { com.labelrescue.core.ups.UpsNumber.Companion.Placed(l.text, it.left.toFloat(), it.top.toFloat(), it.right.toFloat(), it.bottom.toFloat()) } },
                "live",
            ).map { it.tracking }
            fun inSplit(t: String): Boolean {
                val c = t.uppercase().filter { !it.isWhitespace() }
                return split.any { (c.length == 4 && it.endsWith(c)) || (c.length == 14 && it.startsWith(c)) }
            }
            val valid = com.labelrescue.core.ups.UpsNumber.find(page, "live").filter { !it.corrected }.map { it.tracking }
            val raw = (com.labelrescue.core.ups.UpsBurstFusion.rawReads(page.text) + split).distinct()
            return Read(page.lines.mapNotNull { l ->
                val b = l.box ?: return@mapNotNull null
                val ups = com.labelrescue.core.ups.UpsNumber.find(l.text, "live").isNotEmpty() || inSplit(l.text)
                val kind = when {
                    l.text.count { it.isDigit() } >= 12 || ups -> Kind.NUMBER
                    com.labelrescue.core.usps.ServiceHints.serviceHints(l.text).isNotEmpty() -> Kind.SERVICE
                    else -> Kind.TEXT
                }
                LiveLine(com.labelrescue.core.fusion.NormRect(b.left / w, b.top / h, b.right / w, b.bottom / h), kind, l.text, ups)
            }, valid, raw)
        }
    }
}

/**
 * Over the preview (the frame is 3:4 portrait, shown fit-centered): four corner marks for the
 * label's corners, colored by readiness; a scan sweep; every barcode-like area and every text
 * line the live check sees (the tracking number and the service highlighted).
 */
@Composable
private fun GuideOverlay(guide: CaptureGuide, status: CaptureGuide.Status?, burst: Boolean, lines: List<LiveLine>, upsSeen: Boolean = false,
    /** User Mode: the number was read on the live preview (green marks), and Take photo's same-label check runs (pulsing marks). */
    found: Boolean = false, checkingSame: Boolean = false) {
    val sweep = androidx.compose.animation.core.rememberInfiniteTransition(label = "sweep")
    val t by sweep.animateFloat(
        0f, 1f,
        androidx.compose.animation.core.infiniteRepeatable(androidx.compose.animation.core.tween(2200, easing = androidx.compose.animation.core.LinearEasing)),
        label = "sweepPos",
    )
    val labelPaint = remember {
        android.graphics.Paint().apply {
            isAntiAlias = true; textSize = 30f; typeface = android.graphics.Typeface.create(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD)
        }
    }
    val target = status?.guide ?: guide.guide
    val spec = androidx.compose.animation.core.tween<Float>(350)
    val gL by androidx.compose.animation.core.animateFloatAsState(target.left, spec, label = "gl")
    val gT by androidx.compose.animation.core.animateFloatAsState(target.top, spec, label = "gt")
    val gR by androidx.compose.animation.core.animateFloatAsState(target.right, spec, label = "gr")
    val gB by androidx.compose.animation.core.animateFloatAsState(target.bottom, spec, label = "gb")
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Canvas(Modifier.fillMaxSize()) {
            val vw = size.width; val vh = size.height
            // Fit a 3:4 frame in the view, like PreviewView.FIT_CENTER.
            val scale = min(vw / 3f, vh / 4f)
            val fw = 3f * scale; val fh = 4f * scale
            val ox = (vw - fw) / 2; val oy = (vh - fh) / 2
            fun rectOf(b: com.labelrescue.core.fusion.NormRect) = androidx.compose.ui.geometry.Rect(ox + b.left * fw, oy + b.top * fh, ox + b.right * fw, oy + b.bottom * fh)
            fun tag(text: String, x: Float, y: Float, c: Color) {
                labelPaint.color = android.graphics.Color.argb(230, (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt())
                val bg = android.graphics.Paint().apply { color = android.graphics.Color.argb(150, 0, 0, 0) }
                val tw = labelPaint.measureText(text)
                drawContext.canvas.nativeCanvas.drawRect(x - 4, y - 30, x + tw + 6, y + 6, bg)
                drawContext.canvas.nativeCanvas.drawText(text, x, y, labelPaint)
            }
            // The marks turn to landscape for a landscape label (animated, see below).
            val gl = ox + gL * fw; val gt = oy + gT * fh
            val gr = ox + gR * fw; val gb = oy + gB * fh
            val color = when {
                burst || found || status?.ready == true -> Color(0xFF66BB6A)
                status?.aligned == true || upsSeen -> Color(0xFFFFC107)
                else -> Color(0xFFEF5350)
            }
            // Scan sweep across the label area.
            if (!burst && !checkingSame) {
                val y = gt + (gb - gt) * t
                drawRect(
                    androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0x5500E5FF)), startY = y - 90f, endY = y),
                    Offset(gl, y - 90f), GSize(gr - gl, 90f),
                )
                drawLine(Color(0xCC00E5FF), Offset(gl, y), Offset(gr, y), strokeWidth = 3f)
            }
            // Text lines: faint for ordinary text, highlighted for the tracking number and service.
            for (l in lines) {
                val r = rectOf(l.box)
                val (c, w) = when {
                    // A 1Z read with a valid check digit: green, it can be read from this view.
                    l.ups -> Color(0xFF66BB6A) to 6f
                    l.kind == LiveLine.Kind.NUMBER -> Color(0xFFFFD54F) to 5f
                    l.kind == LiveLine.Kind.SERVICE -> Color(0xFFB388FF) to 4f
                    else -> Color.White.copy(alpha = 0.55f) to 2f
                }
                if (l.kind != LiveLine.Kind.TEXT) drawRect(c.copy(alpha = 0.18f), r.topLeft, r.size)
                drawRoundRect(c, r.topLeft, r.size, CornerRadius(6f, 6f), style = Stroke(w))
                when (l.kind) {
                    LiveLine.Kind.NUMBER -> tag(if (l.ups) "1Z OK" else if (guide.sticker) "1Z ?" else "TRACKING #", r.left, r.top - 8f, c)
                    LiveLine.Kind.SERVICE -> tag("SERVICE", r.left, r.top - 8f, c)
                    LiveLine.Kind.TEXT -> {}
                }
            }
            // Everything that looks like a barcode; the one the check uses in solid white.
            // A UPS sticker has no USPS barcode to find: its bold text rows only drew false "BARCODE?" boxes.
            val main = status?.barcode
            for (b in if (guide.sticker) emptyList() else status?.regions.orEmpty()) {
                val r = rectOf(b)
                val isMain = main != null && abs(b.left - main.left) < 0.02f && abs(b.top - main.top) < 0.02f
                val c = if (isMain) Color.White else Color(0xFF00E5FF)
                val tick = min(r.width, r.height) * 0.3f
                for ((x, y, sx, sy) in listOf(listOf(r.left, r.top, 1f, 1f), listOf(r.right, r.top, -1f, 1f), listOf(r.left, r.bottom, 1f, -1f), listOf(r.right, r.bottom, -1f, -1f))) {
                    drawLine(c, Offset(x, y), Offset(x + sx * tick, y), strokeWidth = 5f)
                    drawLine(c, Offset(x, y), Offset(x, y + sy * tick), strokeWidth = 5f)
                }
                drawRect(c.copy(alpha = 0.10f), r.topLeft, r.size)
                tag(if (isMain) "BARCODE ✓" else "BARCODE?", r.left, r.top - 8f, c)
            }
            // The label's paper, as the check sees it.
            status?.label?.let { b ->
                val r = rectOf(b)
                drawRect(Color.White.copy(alpha = 0.35f), r.topLeft, r.size, style = Stroke(2f))
            }
            // L-shaped corner marks, 14% of the label's width long.
            // Same-label check: the marks pulse while a new frame is read.
            val pulse = if (checkingSame) 0.5f + 0.5f * kotlin.math.sin(t * 8f * Math.PI.toFloat()) else 0f
            val len = (gr - gl) * (0.14f + 0.04f * pulse)
            val sw = 10f + 6f * pulse
            val shadow = Color.Black.copy(alpha = 0.5f)
            for ((c, w) in listOf(shadow to sw + 6f, color to sw)) {
                fun corner(x: Float, y: Float, sx: Float, sy: Float) {
                    drawLine(c, Offset(x, y), Offset(x + sx * len, y), strokeWidth = w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawLine(c, Offset(x, y), Offset(x, y + sy * len), strokeWidth = w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                }
                corner(gl, gt, 1f, 1f); corner(gr, gt, -1f, 1f); corner(gl, gb, 1f, -1f); corner(gr, gb, -1f, -1f)
            }
        }
    }
}
