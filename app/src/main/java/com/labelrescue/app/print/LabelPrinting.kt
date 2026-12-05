package com.labelrescue.app.print

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.pdf.PrintedPdfDocument
import com.google.zxing.common.BitMatrix
import com.labelrescue.core.print.LabelPlan
import com.labelrescue.core.print.LabelPlanner
import com.labelrescue.core.print.LabelSize
import com.labelrescue.core.print.LayoutTweaks
import com.labelrescue.core.print.MonoImage
import com.labelrescue.core.print.PrintOptions
import com.labelrescue.core.print.PrinterCommands
import com.labelrescue.core.usps.BarcodeImages
import com.labelrescue.core.usps.TrackingFormat
import java.io.FileOutputStream
import java.util.UUID

/** One drawn label: [mono] in the printer's frame (for Bluetooth), [reading] upright (preview, Android printing). */
class LabelImage(val plan: LabelPlan, val mono: MonoImage, val reading: Bitmap)

/**
 * Draws the USPS tracking label for one number: "USPS TRACKING #", the IMpb barcode (GS1-128,
 * whole dots per bar, quiet zones kept) and the grouped number. No DataMatrix.
 */
object LabelRenderer {
    fun render(tracking: String, zip: String?, size: LabelSize, dpi: Int, tweaks: LayoutTweaks = LayoutTweaks()): LabelImage? {
        val full = BarcodeImages.impb(tracking, zip)
        val plain = if (zip != null) BarcodeImages.impb(tracking) else null
        val dm = if (tweaks.dataMatrix) BarcodeImages.immb(tracking, zip) else null
        val plan = LabelPlanner.plan(size, dpi, full.width, plain?.width, tweaks, dm?.width) ?: return null
        val bars: BitMatrix = if (plan.withZip) full else plain!!
        val bmp = Bitmap.createBitmap(plan.readW, plan.readH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val fill = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL; isAntiAlias = false }
        if (dm != null) for (k in 0 until plan.dmCount) for (y in 0 until dm.height) for (x in 0 until dm.width) if (dm.get(x, y)) {
            val l = plan.dmX(k) + x * plan.module; val t = plan.barY + y * plan.module
            c.drawRect(l.toFloat(), t.toFloat(), (l + plan.module).toFloat(), (t + plan.module).toFloat(), fill)
        }
        // Bars: one rectangle per run of black modules.
        var x = 0
        while (dm == null && x < bars.width) {
            if (bars.get(x, 0)) {
                var e = x; while (e < bars.width && bars.get(e, 0)) e++
                val l = plan.barEdge(x); val r = plan.barEdge(e)
                c.drawRect(l.toFloat(), plan.barY.toFloat(),
                    (if (r - l > plan.barThin) r - plan.barThin else r).toFloat(), (plan.barY + plan.barH).toFloat(), fill)
                x = e
            } else x++
        }
        if (plan.titleH > 0) text(c, "USPS TRACKING #", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD), plan.titleY, plan.titleH, plan, 0f)
        text(c, TrackingFormat.grouped(tracking), Typeface.create(Typeface.MONOSPACE, Typeface.BOLD), plan.numberY, plan.numberH, plan, plan.digitSpacingPct / 100f)
        return LabelImage(plan, toMono(bmp, plan), bmp)
    }

    /** Centred text, as large as fits the box's height and the label's width. */
    private fun text(c: Canvas, s: String, face: Typeface, top: Int, h: Int, plan: LabelPlan, spacing: Float) {
        val p = Paint().apply { color = Color.BLACK; typeface = face; isAntiAlias = true; textAlign = Paint.Align.CENTER; letterSpacing = spacing }
        p.textSize = h / 0.72f                    // capitals and digits are ~0.72 of the text size
        val maxW = (plan.readW - 2 * plan.margin).toFloat()
        val w = p.measureText(s)
        if (w > maxW) p.textSize *= maxW / w
        c.drawText(s, plan.readW / 2f + plan.dx, top + (h + 0.72f * p.textSize) / 2f, p)
    }

    /** Threshold to black/white and turn into the printer's frame (dots across x feed). */
    private fun toMono(bmp: Bitmap, plan: LabelPlan): MonoImage {
        val src = if (plan.rotated) Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(90f) }, false) else bmp
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        val black = BooleanArray(w * h) { i -> val v = px[i]; ((v shr 16 and 0xFF) + (v shr 8 and 0xFF) + (v and 0xFF)) < 384 }
        return MonoImage(w, h, black)
    }
}

/** A paired Bluetooth device the user can pick. */
data class PairedPrinter(val name: String, val address: String, val looksLikePrinter: Boolean)

/**
 * Bluetooth label printers: the paired list, and sending one job over the classic serial port
 * (SPP). Android's own print system can't see these printers (it only lists printers that come
 * through a print service), which is why Google Photos doesn't offer it.
 */
object BluetoothPrinting {
    private val SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    fun permission(): String? = if (Build.VERSION.SDK_INT >= 31) Manifest.permission.BLUETOOTH_CONNECT else null

    fun hasPermission(ctx: Context): Boolean =
        permission()?.let { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } ?: true

    @SuppressLint("MissingPermission")
    fun paired(ctx: Context): List<PairedPrinter> {
        if (!hasPermission(ctx)) return emptyList()
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices.orEmpty().map { d ->
            val cls = d.bluetoothClass
            val printer = cls?.majorDeviceClass == android.bluetooth.BluetoothClass.Device.Major.IMAGING ||
                (d.name ?: "").contains(Regex("(?i)print|jadens|jd-?\\d|label|thermal|tspl|pos"))
            PairedPrinter(d.name ?: d.address, d.address, printer)
        }.sortedWith(compareBy({ !it.looksLikePrinter }, { it.name.lowercase() }))
    }

    fun bluetoothOn(ctx: Context): Boolean = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    /** Sends one job; throws with a short, readable reason on failure. Call off the main thread. */
    @SuppressLint("MissingPermission")
    fun send(ctx: Context, address: String, data: ByteArray) {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: error("This phone has no Bluetooth")
        if (!adapter.isEnabled) error("Bluetooth is off")
        val dev: BluetoothDevice = adapter.getRemoteDevice(address)
        try { adapter.cancelDiscovery() } catch (_: SecurityException) { }
        var sock: BluetoothSocket? = null
        val tries = listOf<() -> BluetoothSocket>(
            { dev.createRfcommSocketToServiceRecord(SPP) },
            { dev.createInsecureRfcommSocketToServiceRecord(SPP) },
        )
        var last: Exception? = null
        for (make in tries) {
            try { sock = make().also { it.connect() }; break } catch (e: Exception) { last = e; try { sock?.close() } catch (_: Exception) { }; sock = null }
        }
        val s = sock ?: error("Couldn't connect to the printer (is it on and not connected to another phone or app?)" +
            (last?.message?.let { " [$it]" } ?: ""))
        try {
            val out = s.outputStream
            var i = 0
            while (i < data.size) { val n = minOf(4096, data.size - i); out.write(data, i, n); i += n }
            out.flush()
            // Let the printer take the last bytes before the link closes (closing early cuts the job).
            Thread.sleep(1500L + data.size / 20)
        } finally {
            try { s.close() } catch (_: Exception) { }
        }
    }

    fun job(img: LabelImage, size: LabelSize, o: PrintOptions): ByteArray = PrinterCommands.build(img.mono, size, o)
}

/** Android's print system (Wi-Fi printers, or Bluetooth printers through an installed print service). */
object SystemPrinting {
    fun print(ctx: Context, img: LabelImage, size: LabelSize, jobName: String) {
        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
        // The page in portrait/landscape as the label reads; Android scales to the chosen paper.
        val readWmm = if (img.plan.rotated) size.alongMm else size.acrossMm
        val readHmm = if (img.plan.rotated) size.acrossMm else size.alongMm
        val media = PrintAttributes.MediaSize("labelrescue_label", size.name,
            (minOf(readWmm, readHmm) / 25.4 * 1000).toInt(), (maxOf(readWmm, readHmm) / 25.4 * 1000).toInt())
        val attrs = PrintAttributes.Builder()
            .setMediaSize(if (readWmm > readHmm) media.asLandscape() else media.asPortrait())
            .setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        pm.print(jobName, LabelAdapter(ctx, img.reading), attrs)
    }

    private class LabelAdapter(private val ctx: Context, private val bmp: Bitmap) : PrintDocumentAdapter() {
        private var attrs: PrintAttributes? = null
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
            attrs = new
            if (cancel?.isCanceled == true) { cb.onLayoutCancelled(); return }
            cb.onLayoutFinished(PrintDocumentInfo.Builder("tracking-label.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO).setPageCount(1).build(), true)
        }

        override fun onWrite(pages: Array<out PageRange>?, dest: ParcelFileDescriptor, cancel: CancellationSignal?, cb: WriteResultCallback) {
            val doc = PrintedPdfDocument(ctx, attrs ?: PrintAttributes.Builder().build())
            try {
                val page = doc.startPage(0)
                val c = page.canvas
                val sw = c.width.toFloat() / bmp.width; val sh = c.height.toFloat() / bmp.height
                val s = minOf(sw, sh)
                c.translate((c.width - bmp.width * s) / 2f, (c.height - bmp.height * s) / 2f)
                c.scale(s, s)
                c.drawBitmap(bmp, 0f, 0f, Paint().apply { isFilterBitmap = false })
                doc.finishPage(page)
                FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) {
                cb.onWriteFailed(e.message)
            } finally {
                doc.close()
            }
        }
    }
}

/** One-tap printing with a saved [com.labelrescue.core.print.PrintProfile]. */
object QuickPrint {
    /** The paired printer this profile means: its saved address if still paired, else a paired device with its name. */
    fun resolve(ctx: Context, p: com.labelrescue.core.print.PrintProfile): PairedPrinter? {
        val paired = BluetoothPrinting.paired(ctx)
        return paired.firstOrNull { it.address == p.printerAddress }
            ?: p.printerName?.let { n -> paired.firstOrNull { it.name.equals(n, ignoreCase = true) } }
    }

    /** True when Print can go straight to the printer without asking anything. */
    fun ready(ctx: Context, p: com.labelrescue.core.print.PrintProfile): Boolean =
        !p.system && BluetoothPrinting.hasPermission(ctx) && BluetoothPrinting.bluetoothOn(ctx) && resolve(ctx, p) != null

    /** Renders and sends; returns a short status. Call off the main thread. */
    fun print(ctx: Context, p: com.labelrescue.core.print.PrintProfile, tracking: String, zip: String?): String {
        val dev = resolve(ctx, p) ?: return "Printer ${p.printerName ?: ""} isn't paired with this phone."
        val img = LabelRenderer.render(tracking, zip, p.label, p.options.dpi, p.tweaks) ?: return "The barcode doesn't fit this label."
        BluetoothPrinting.send(ctx, dev.address, BluetoothPrinting.job(img, p.label, p.options))
        return "Printed on ${dev.name}."
    }
}
