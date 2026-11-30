package com.labelrescue.app.pipeline

import android.content.Context
import com.labelrescue.core.ocr.TextRecognizer

/**
 * Which engine reads the printed text: the scan, the UPS sticker and the camera's live text.
 *
 * PaddleOCR for now (the user is trying it on real labels). ML Kit is kept, complete, and comes
 * back by setting [USE_ML_KIT] to true: the scan then reads text in the ML Kit helper processes
 * ([OcrProcessPool]) with PaddleOCR as the second reader, as in APK 95 (commit 543c825,
 * the last one built that way). ML Kit is also the fallback if PaddleOCR can't load.
 */
object TextReader {
    const val USE_ML_KIT = false

    /** The scan's whole-page text reader, and its name for the diagnostic log. */
    fun forScan(ctx: Context): Pair<TextRecognizer, String> {
        if (!USE_ML_KIT) OnDeviceModels.paddlePage(ctx)?.let { return it to "PaddleOCR" }
        val pool = OcrProcessPool.get(ctx)
        return pool to "ML Kit (${pool.level} helper processes)"
    }

    /** A reader for one-off and live reads. Close it if it's [AutoCloseable] (ML Kit). */
    fun single(ctx: Context): TextRecognizer =
        (if (!USE_ML_KIT) OnDeviceModels.paddlePage(ctx) else null) ?: MlKitText()
}
