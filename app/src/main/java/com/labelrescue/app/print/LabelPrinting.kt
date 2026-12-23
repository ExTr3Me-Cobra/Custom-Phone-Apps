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
import java.util.UUID

/** One drawn label: [mono] in the printer's frame (for Bluetooth), [reading] upright (preview, Android printing). */
class LabelImage(val plan: LabelPlan, val mono: MonoImage, val reading: Bitmap)

/**
 * Draws the USPS tracking label for one number: "USPS TRACKING #", the IMpb barcode (GS1-128,
 * whole dots per bar, quiet zones kept) and the grouped number. No DataMatrix.
 */
object LabelRenderer {
    fun render(tracking: String, zip: String?, size: LabelSize, dpi: Int, tweaks: LayoutTweaks = LayoutTweaks()): LabelImage? {
        val ups = BarcodeImages.isUps(tracking)   // a UPS 1Z number: UPS's own barcode / a plain Data Matrix, "UPS TRACKING #"
        val full = if (ups) BarcodeImages.ups(tracking) else BarcodeImages.impb(tracking, zip)
        val plain = if (zip != null && !ups) BarcodeImages.impb(tracking) else null
        val dm = if (!tweaks.dataMatrix) null else if (ups) BarcodeImages.upsMatrix(tracking) else BarcodeImages.immb(tracking, zip)
        val plan = LabelPlanner.plan(size, dpi, full.width, plain?.width, tweaks, dm?.width) ?: return null
        val bars: BitMatrix = if (plan.withZip || plain == null) full else plain
        val bmp = Bitmap.createBitmap(plan.readW, plan.readH, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        val fill = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL; isAntiAlias = false }
        // Each copy turned 90° from the last (owner, Dec 14: the USPS/Amazon redundancy habit): a scratch or dead
        // print-head line then crosses different modules in each copy. Square codes only.
        if (dm != null) for (k in 0 until plan.dmCount) for (y in 0 until dm.height) for (x in 0 until dm.width) if (dm.get(x, y)) {
            val n = dm.width - 1
            val (px, py) = if (dm.width != dm.height) x to y else when (k % 4) { 1 -> (n - y) to x; 2 -> (n - x) to (n - y); 3 -> y to (n - x); else -> x to y }
            val l = plan.dmX(k) + px * plan.module; val t = plan.barY + py * plan.module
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
        if (plan.titleH > 0) text(c, if (ups) "UPS TRACKING #" else "USPS TRACKING #", Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD), plan.titleY, plan.titleH, plan, 0f)
        text(c, if (ups) BarcodeImages.upsGrouped(tracking) else TrackingFormat.grouped(tracking), Typeface.create(Typeface.MONOSPACE, Typeface.BOLD), plan.numberY, plan.numberH, plan, plan.digitSpacingPct / 100f)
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

    /**
     * Sends one job and checks the printer before and after (TSPL status query ESC ! ?).
     * Returns null when it printed (or the printer doesn't answer status), else a short problem
     * ("out of labels", ...). Throws with a readable reason when it can't connect. Off the main thread.
     */
    @SuppressLint("MissingPermission")
    fun send(ctx: Context, address: String, data: ByteArray, checkStatus: Boolean = true): String? {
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
        val s = sock ?: error("Can't reach the printer. Is it on, and not connected to another phone?" +
            (last?.message?.let { " [$it]" } ?: ""))
        try {
            if (checkStatus) problem(status(s))?.let { return it }
            val out = s.outputStream
            var i = 0
            while (i < data.size) { val n = minOf(4096, data.size - i); out.write(data, i, n); i += n }
            out.flush()
            // Let the printer take the last bytes before the link closes (closing early cuts the job).
            Thread.sleep(1500L + data.size / 20)
            if (checkStatus) {
                // Wait for the label to finish, then look for a jam / running out mid-print.
                var st = status(s)
                val end = System.currentTimeMillis() + 8000
                while (st != null && st and 0x20 != 0 && problem(st) == null && System.currentTimeMillis() < end) { Thread.sleep(400); st = status(s) }
                problem(st)?.let { return it }
            }
            return null
        } finally {
            try { s.close() } catch (_: Exception) { }
        }
    }

    /** TSPL status byte, or null when the printer doesn't answer within 1.5 s. */
    private fun status(s: BluetoothSocket): Int? {
        val inp = s.inputStream
        while (inp.available() > 0) inp.read()
        s.outputStream.write(byteArrayOf(0x1B, 0x21, 0x3F)); s.outputStream.flush()
        val end = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < end) {
            if (inp.available() > 0) return inp.read().takeIf { it >= 0 }
            Thread.sleep(50)
        }
        return null
    }

    /** TSPL status bits: 0x01 head open, 0x02 jam, 0x04 out of paper, 0x10 pause, 0x40 cover open, 0x80 other error. */
    internal fun problem(st: Int?): String? {
        if (st == null) return null
        return when {
            // The JD-268BT reports out-of-labels and lid-open the same way (owner, Dec 5).
            st and 0x45 != 0 -> "Printer Error: Out of labels, or lid is open."
            st and 0x02 != 0 -> "Printer error: labels jammed. Check the printer."
            st and 0x10 != 0 -> "Printer error: the printer is paused. Check the printer."
            st and 0x80 != 0 -> "Printer error. Check the printer."
            else -> null
        }
    }

    fun job(img: LabelImage, size: LabelSize, o: PrintOptions): ByteArray = PrinterCommands.build(img.mono, size, o)
}

/** One-tap printing with a saved [com.labelrescue.core.print.PrintProfile]. */
object QuickPrint {
    /** The paired printer this profile means: its saved address if still paired, else a paired device with its name. */
    fun resolve(ctx: Context, p: com.labelrescue.core.print.PrintProfile): PairedPrinter? {
        val paired = BluetoothPrinting.paired(ctx)
        return paired.firstOrNull { it.address == p.printerAddress }
            ?: p.printerName?.let { n -> paired.firstOrNull { it.name.equals(n, ignoreCase = true) } }
    }

    /** Renders with the built-in label and sends; returns null when printed, else what's wrong. Off the main thread. */
    fun print(ctx: Context, p: com.labelrescue.core.print.PrintProfile, tracking: String, zip: String?): String? {
        val dev = resolve(ctx, p) ?: return "Printer not found."
        val img = LabelRenderer.render(tracking, zip, p.label, p.options.dpi, p.tweaks) ?: return "The code doesn't fit the label."
        return BluetoothPrinting.send(ctx, dev.address, BluetoothPrinting.job(img, p.label, p.options))
    }
}
