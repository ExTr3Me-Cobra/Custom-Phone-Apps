package com.labelrescue.app

import android.app.Application
import android.os.Build
import com.labelrescue.app.data.StickerSamples
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.ups.StickerSampleReport
import com.labelrescue.core.ups.UpsLiveConfirm
import com.labelrescue.core.ups.UpsNumber
import com.labelrescue.core.ups.UpsSticker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sticker Collect mode (Developer Mode, owner Dec 13): photograph UPS stickers one after another; for each, the
 * reader runs, the owner checks or types the 1Z number and tags anything unusual, and everything is kept
 * (see StickerSamples). Nothing here runs in User Mode.
 */
class StickerCollect(private val app: Application, private val scope: CoroutineScope) {
    private val samples by lazy { StickerSamples(app) }

    data class Review(
        val busy: Boolean = true,
        val reader: UpsSticker.Result? = null,
        val turn: Int? = null,
        val live: UpsLiveConfirm.Confirmed? = null,
        val readMs: Long = 0,
        val error: String? = null,
    )

    private val _review = MutableStateFlow<Review?>(null)
    /** Null: the camera is showing. Otherwise the sticker just photographed. */
    val review: StateFlow<Review?> = _review
    private val _kept = MutableStateFlow(0)
    val kept: StateFlow<Int> = _kept
    private val _note = MutableStateFlow<String?>(null)
    val note: StateFlow<String?> = _note

    // The sticker in progress.
    private var jpeg: ByteArray? = null
    private var jpegRotation = 0
    private var shot: GrayImage? = null
    private var details: List<Pair<Int, UpsSticker.Detail>> = emptyList()
    private val liveFrames = ArrayDeque<Pair<GrayImage, String>>()
    private val liveLog = StringBuilder()
    private var started = 0L
    private var firstLeaderMs = -1L
    private var liveConfirmed: Pair<UpsLiveConfirm.Confirmed, Long>? = null
    private var guideAtShot = ""

    fun open() { scope.launch { _kept.value = withContext(Dispatchers.IO) { samples.pending().size } }; reset() }

    private fun reset() {
        jpeg = null; shot = null; details = emptyList(); jpegRotation = 0
        synchronized(liveFrames) { liveFrames.clear(); liveLog.setLength(0) }
        started = System.currentTimeMillis(); firstLeaderMs = -1; liveConfirmed = null; guideAtShot = ""
        _review.value = null
    }

    /** Each live text read in the sticker camera (text thread): keeps the last [LIVE_KEEP] frames and a line per read. */
    fun onLive(frame: GrayImage, lines: List<String>, exact: List<String>, raw: List<String>, leader: String?, confirmed: UpsLiveConfirm.Confirmed?, guide: String) {
        val t = System.currentTimeMillis() - started
        if (leader != null && firstLeaderMs < 0) firstLeaderMs = t
        if (confirmed != null && liveConfirmed == null) liveConfirmed = confirmed to t
        val line = "t=${t}ms exact=${exact.joinToString("/")} raw=${raw.joinToString("/")} leader=${leader ?: "-"}" +
            (confirmed?.let { " CONFIRMED ${it.tracking} frames=${it.frames} fused=${it.fused}" } ?: "") + " guide=[$guide] lines=" + lines.joinToString(" | ")
        synchronized(liveFrames) {
            liveLog.append(line).append('\n')
            liveFrames.addLast(frame to line)
            while (liveFrames.size > LIVE_KEEP) liveFrames.removeFirst()
        }
        guideAtShot = guide
    }

    fun onJpeg(bytes: ByteArray, rotation: Int) { jpeg = bytes; jpegRotation = rotation }

    /** The photo was taken: run the sticker reader on every quarter turn until one reads (all kept for the files). */
    fun onShot(img: GrayImage?) {
        shot = img
        _review.value = Review(busy = true, live = liveConfirmed?.first)
        if (img == null) { _review.value = Review(busy = false, error = "No photo was taken.", live = liveConfirmed?.first); return }
        scope.launch {
            val t0 = System.currentTimeMillis()
            val r = withContext(Dispatchers.Default) {
                runCatching {
                    val t = com.labelrescue.app.pipeline.TextReader.single(app)
                    try {
                        val out = ArrayList<Pair<Int, UpsSticker.Detail>>()
                        for (q in listOf(0, 2, 1, 3)) {
                            val d0 = UpsSticker.readDetailed(t, if (q == 0) img else img.rotated90(q).first)
                            // Keep the pages, not the six variant images (memory): the files and the cut need only pages + d.image.
                            val d = UpsSticker.Detail(d0.result, d0.image, d0.variants.map { UpsSticker.VariantRead(it.name, d0.image, it.toFrame, it.page, it.numbers, it.ms) })
                            out += q to d
                            if (d.result != null) break
                        }
                        out
                    } finally { (t as? AutoCloseable)?.close() }
                }
            }
            r.onSuccess { list ->
                details = list
                val hit = list.firstOrNull { it.second.result != null }
                _review.value = Review(false, hit?.second?.result, hit?.first, liveConfirmed?.first, System.currentTimeMillis() - t0)
            }.onFailure { e ->
                _review.value = Review(false, error = "Reader failed: ${e.javaClass.simpleName}: ${e.message}", live = liveConfirmed?.first, readMs = System.currentTimeMillis() - t0)
            }
        }
    }

    /** Discards this sticker and goes back to the camera. */
    fun retake() = reset()

    /**
     * Keeps this sticker. [checked]: the owner compared [typed] with the sticker (training truth); otherwise the
     * number is only a guess and no Character Crops are cut. Returns an error message, or null when saved.
     */
    fun save(typed: String, checked: Boolean, tags: List<String>, note: String): String? {
        val truth = typed.filter { it.isLetterOrDigit() }.uppercase()
        if (checked && !UpsNumber.isValid(truth)) return "That isn't a valid 1Z number (the check digit fails). Fix it, or save as not sure."
        val rv = _review.value ?: return "Nothing to save."
        if (rv.busy) return "Still reading."
        val reader = rv.reader?.number
        val live = liveConfirmed
        val readsText = details.map { (q, d) -> q to StickerSampleReport.reads(d, q) }
        val hitDetail = details.firstOrNull { it.second.result != null }?.second ?: details.firstOrNull()?.second
        val frames = synchronized(liveFrames) { liveFrames.toList() }
        val log = synchronized(liveFrames) { liveLog.toString() }
        val img = shot
        val meta = listOf(
            "truth" to (if (checked) truth else ""),
            "typed" to truth,
            "truth_how" to when {
                !checked -> "not sure (not training truth)"
                reader != null && reader.tracking == truth -> "owner checked the reader's answer against the sticker"
                else -> "owner typed/corrected it from the sticker"
            },
            "tags" to tags.joinToString(";"),
            "note" to note,
            "reader_answer" to (reader?.tracking ?: "none"),
            "reader_confidence" to (reader?.confidence?.toString() ?: ""),
            "reader_corrected" to (reader?.corrected?.toString() ?: ""),
            "reader_votes" to (rv.reader?.let { "${it.agreeing}/${it.reads}" } ?: ""),
            "reader_right" to (if (checked && reader != null) (reader.tracking == truth).toString() else ""),
            "reader_turn" to (rv.turn?.toString() ?: "none read"),
            "reader_ms" to rv.readMs.toString(),
            "reader_error" to (rv.error ?: ""),
            "live_answer" to (live?.first?.tracking ?: "none"),
            "live_frames" to (live?.first?.let { "${it.frames}${if (it.fused) " fused" else " agree"}" } ?: ""),
            "live_confirm_ms" to (live?.second?.toString() ?: ""),
            "live_right" to (if (checked && live != null) (live.first.tracking == truth).toString() else ""),
            "live_first_leader_ms" to (if (firstLeaderMs >= 0) firstLeaderMs.toString() else ""),
            "live_reads" to log.lines().count { it.isNotBlank() }.toString(),
            "guide_at_photo" to guideAtShot,
            "photo_rotation_degrees" to jpegRotation.toString(),
            "photo_bytes" to (jpeg?.size?.toString() ?: "none"),
            "reader_input" to (img?.let { "${it.width}x${it.height}" } ?: "none"),
            "variant_image" to (hitDetail?.image?.let { "${it.width}x${it.height}" } ?: ""),
            "time_to_photo_ms" to (System.currentTimeMillis() - started).toString(),
            "phone" to "${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE})",
            "app" to BuildConfig.VERSION_NAME,
        )
        val sticker = jpeg
        val all = details
        val rotation = jpegRotation
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val cut = if (checked && hitDetail != null) UpsSticker.characterCrops(hitDetail, truth)
                        ?: all.firstNotNullOfOrNull { UpsSticker.characterCrops(it.second, truth) } else null
                    val m = meta + ("character_crops" to (cut?.let { "${it.first.size}: ${it.second}" } ?: if (checked) "none (no line matched)" else "not cut (not sure)"))
                    samples.save(StickerSamples.Sample(sticker, rotation, img, readsText, frames, log, cut?.first.orEmpty(), if (checked) truth else "", m))
                }
            }
            res.onSuccess { _kept.value = withContext(Dispatchers.IO) { samples.pending().size }; _note.value = "Sticker kept (${_kept.value} waiting for the next export)." }
                .onFailure { _note.value = "Couldn't keep the sticker: ${it.message}" }
        }
        reset()
        return null
    }

    fun noteShown() { _note.value = null }

    companion object {
        /** Preview frames kept per sticker (the last ones before the photo). */
        const val LIVE_KEEP = 8
        val TAGS = listOf(
            "On top of another label", "Damaged / torn / smudged", "Wrinkled or curved", "Different sticker layout",
            "Faded or light print", "Glare or shadow", "Partly covered",
        )
    }
}
