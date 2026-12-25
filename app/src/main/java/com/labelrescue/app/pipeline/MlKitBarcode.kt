package com.labelrescue.app.pipeline

import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.labelrescue.core.barcode.BarcodeDecoder
import com.labelrescue.core.barcode.BarcodeKind
import com.labelrescue.core.barcode.BarcodeRead
import com.labelrescue.core.image.GrayImage
import com.labelrescue.core.image.IntRect
import java.util.concurrent.TimeUnit

/** ML Kit Barcode Scanning (bundled model): Code 128 and DataMatrix. Call off the main thread. */
class MlKitBarcode(
    /** Background Training Pass (owner's crash, Dec 18: SIGABRT inside ML Kit's barcode library, twice in one scan's pass):
     *  one read at a time, and what is in flight is written to crash_logs/training_pass_native.txt so a crash shows it. */
    private val trainingPass: String? = null,
    /** A Training Pass tried again after the app stopped during it: read without ML Kit's barcode reader. */
    private val off: Boolean = false,
) : BarcodeDecoder, AutoCloseable {
    override fun decode(img: GrayImage): List<BarcodeRead> {
        if (off) return emptyList()
        // Own process (Dec 24): a crash inside ML Kit's barcode library ends only the helper, this read comes back empty.
        // Never read inside the app once the helper exists (Dec 25: the helper had died twice on a thin strip, Android then
        // would not start it again, the same strip was read inside the app as the fallback and the whole app froze):
        // helper not reachable = this reader gives nothing, the ZXing readers stay on.
        if (OWN_PROCESS && !inApp) {
            val bp = BarcodeProcess.orNull() ?: return emptyList()
            val id = com.labelrescue.app.data.NativeWatch.begin("ML Kit barcode helper [${img.width}x${img.height}]")
            try { return bp.decode(img) } finally { com.labelrescue.app.data.NativeWatch.end(id, "ML Kit barcode helper") }
        }
        if (System.currentTimeMillis() < offUntil) return emptyList()
        passGate.acquireUninterruptibly()
        try {
            val id = com.labelrescue.app.data.NativeWatch.begin("ML Kit barcode [${img.width}x${img.height}]")
            try { com.labelrescue.app.data.CrashLog.passNative(trainingPass ?: "answer pass"); return readHere(img) }
            finally { com.labelrescue.app.data.NativeWatch.end(id, "ML Kit barcode") }
        } finally { passGate.release() }
    }

    /** Nothing to close: the scanner is shared and lives as long as the app. */
    override fun close() {}

    companion object {
        /** ML Kit Barcode Reader In Its Own Process: on. false = every read inside the app (the Crash Guard alone). */
        const val OWN_PROCESS = true
        /** Only for the on-phone benchmark test, which has no helper: reads inside the calling process. Never set by the app. */
        @Volatile var inApp = false
        /** One scanner for the app's life, never closed (see [MlKitText]). */
        private val passGate = java.util.concurrent.Semaphore(1)
        /** ML Kit Barcode Crash Guard (owner's crashes Dec 18 and 19: SIGABRT inside libbarhopper, every time with several reads
         *  running at once): every read in the app goes one at a time, and after a crash inside that library the reader stays
         *  off until this time (set by ScanSpeed.init; the ZXing readers stay on), so the same label can be scanned again.
         *  Since Dec 25 no scan read runs inside the app any more (only before the helper exists). */
        @Volatile var offUntil = 0L
        private val shared by lazy {
            BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_CODE_128, Barcode.FORMAT_DATA_MATRIX).build())
        }

        /** The read itself, in whichever process calls it (the helper, or the app as the fallback). */
        fun readHere(given: GrayImage): List<BarcodeRead> {
        // Reader Shape Guard: a very long thin strip (the Bar Straightener's copy) ended this library every time.
        val fit = com.labelrescue.core.barcode.ReaderShape.fit(given)
        val img = fit?.image ?: given
        val input = InputImage.fromByteArray(Images.toNv21(img), img.width, img.height, 0, InputImage.IMAGE_FORMAT_NV21)
        val result = shared.process(input).awaitFully(20_000) ?: return emptyList()
        return result.mapNotNull { b ->
            val text = b.rawValue ?: b.displayValue ?: return@mapNotNull null
            val kind = when (b.format) {
                Barcode.FORMAT_CODE_128 -> BarcodeKind.CODE_128
                Barcode.FORMAT_DATA_MATRIX -> BarcodeKind.DATA_MATRIX
                else -> BarcodeKind.OTHER
            }
            BarcodeRead(kind, text, "ML Kit", b.boundingBox?.let { IntRect(it.left, it.top, it.right, it.bottom) }?.let { fit?.back(it) ?: it })
        }
        }
    }
}
