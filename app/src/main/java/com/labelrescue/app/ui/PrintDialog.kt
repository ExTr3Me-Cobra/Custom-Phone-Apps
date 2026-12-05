package com.labelrescue.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.labelrescue.app.data.Settings
import com.labelrescue.app.print.BluetoothPrinting
import com.labelrescue.app.print.LabelImage
import com.labelrescue.app.print.LabelRenderer
import com.labelrescue.app.print.QuickPrint
import com.labelrescue.app.print.SystemPrinting
import com.labelrescue.core.print.LabelSize
import com.labelrescue.core.print.PrintProfile
import com.labelrescue.core.print.PrinterCommands
import com.labelrescue.core.print.PrinterLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private val Blue = Color(0xFF004B87)

/** Inches as typed: "1.125", "1 1/8", "1-1/8", "7/8". Null if it isn't a size. */
internal fun parseInches(s: String): Double? {
    val t = s.trim().replace(Regex("\\s*(in|inch|inches|\")$"), "")
    Regex("^(\\d+)[ -]+(\\d+)/(\\d+)$").find(t)?.let { m ->
        val (a, b, c) = m.destructured; if (c.toInt() == 0) return null
        return a.toDouble() + b.toDouble() / c.toDouble()
    }
    Regex("^(\\d+)/(\\d+)$").find(t)?.let { m -> val (b, c) = m.destructured; return if (c.toInt() == 0) null else b.toDouble() / c.toDouble() }
    return t.toDoubleOrNull()?.takeIf { it > 0 }
}

private fun inches(mm: Double) = "%.3f".format(Locale.US, mm / 25.4).trimEnd('0').trimEnd('.')
private fun mm1(v: Double) = "%.1f".format(Locale.US, v)

/**
 * Print setup: printer, label stock, a live preview, fine adjustments (bar thickness and height,
 * text sizes, digit spacing, position), printer settings, and Copy/Paste of the whole setup as one
 * line (so it can be built in as the default). Saves only these settings; nothing about the scan.
 */
@Composable
fun PrintDialog(tracking: String, zip: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by produceState<Settings?>(null) { value = withContext(Dispatchers.IO) { Settings(ctx.applicationContext) } }
    val s = settings ?: return
    var p by remember { mutableStateOf(s.printProfile) }
    var refresh by remember { mutableIntStateOf(0) }
    var allowed by remember { mutableStateOf(BluetoothPrinting.hasPermission(ctx)) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> allowed = ok; refresh++ }
    val printers = remember(allowed, refresh) { BluetoothPrinting.paired(ctx) }
    val chosen = remember(p, printers) { if (p.system) null else QuickPrint.resolve(ctx, p) }
    val isPreset = LabelSize.PRESETS.any { it == p.label }
    var custom by remember { mutableStateOf(!isPreset) }
    var acrossText by remember { mutableStateOf(inches(p.label.acrossMm)) }
    var alongText by remember { mutableStateOf(inches(p.label.alongMm)) }
    var gapText by remember { mutableStateOf(mm1(p.options.gapMm)) }
    var shiftText by remember { mutableStateOf(mm1(p.options.shiftMm)) }
    var feedText by remember { mutableStateOf(mm1(p.options.alongMm)) }
    var showFine by remember { mutableStateOf(false) }
    var actual by remember { mutableStateOf(false) }
    var showPrinter by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val customSize: LabelSize? = run {
        val a = parseInches(acrossText); val l = parseInches(alongText)
        if (a != null && l != null && a in 0.4..4.5 && l in 0.4..12.0) LabelSize("Custom ${acrossText.trim()} x ${alongText.trim()} in", a * 25.4, l * 25.4) else null
    }
    val size: LabelSize? = if (custom) customSize else p.label
    // The profile as it stands, with the typed fields folded in.
    fun current(): PrintProfile = p.copy(
        label = size ?: p.label,
        options = p.options.copy(
            gapMm = gapText.toDoubleOrNull()?.coerceIn(0.0, 10.0) ?: p.options.gapMm,
            shiftMm = shiftText.toDoubleOrNull()?.coerceIn(0.0, 60.0) ?: p.options.shiftMm,
            alongMm = feedText.toDoubleOrNull()?.coerceIn(-30.0, 30.0) ?: p.options.alongMm,
        ),
    )
    fun save() { s.printProfile = current() }
    fun load(n: PrintProfile) {
        p = n; custom = LabelSize.PRESETS.none { it == n.label }
        acrossText = inches(n.label.acrossMm); alongText = inches(n.label.alongMm)
        gapText = mm1(n.options.gapMm); shiftText = mm1(n.options.shiftMm); feedText = mm1(n.options.alongMm)
    }
    val image by produceState<LabelImage?>(null, size, p.options.dpi, p.tweaks, tracking, zip) {
        value = size?.let { sz -> withContext(Dispatchers.Default) { LabelRenderer.render(tracking, zip, sz, p.options.dpi, p.tweaks) } }
    }
    fun close() { save(); onClose() }

    Dialog(onDismissRequest = { if (!busy) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Print setup", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.Black)

                Section("Printer")
                if (!allowed) {
                    Text("To list your Bluetooth printer, allow the app to connect to paired Bluetooth devices.", color = Color.DarkGray)
                    OutlinedButton(onClick = { BluetoothPrinting.permission()?.let { askPermission.launch(it) } }) { Text("Allow Bluetooth", color = Blue) }
                } else if (!BluetoothPrinting.bluetoothOn(ctx)) {
                    Text("Bluetooth is off. Turn it on, then tap Refresh.", color = Color.DarkGray)
                } else if (printers.isEmpty()) {
                    Text("No paired Bluetooth devices. Pair the printer in the phone's Bluetooth settings, then tap Refresh.", color = Color.DarkGray)
                }
                printers.forEach { d ->
                    Choice(!p.system && chosen?.address == d.address, d.name + if (d.looksLikePrinter) "" else "  (not sure it's a printer)") {
                        p = p.copy(system = false, printerAddress = d.address, printerName = d.name)
                    }
                }
                Choice(p.system, "Other printers (Android printing: Wi-Fi printers, print apps)") { p = p.copy(system = true) }
                if (allowed) TextButton(onClick = { refresh++ }) { Text("Refresh", color = Blue) }

                Section("Label")
                LabelSize.PRESETS.forEach { l -> Choice(!custom && p.label == l, l.name) { custom = false; p = p.copy(label = l) } }
                Choice(custom, "Custom size (measure the label)") { custom = true }
                if (custom) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Field(acrossText, { acrossText = it }, "Width, in", Modifier.weight(1f), decimal = false)
                        Field(alongText, { alongText = it }, "Length, in", Modifier.weight(1f), decimal = false)
                    }
                    Text("Width: side to side as the label comes out of the printer. Length: along the roll. Fractions work (1-1/8).",
                        fontSize = 13.sp, color = Color.DarkGray)
                    if (customSize == null) Text("Enter a width of 0.4 to 4.5 in and a length of 0.4 to 12 in.", color = Color(0xFFB00020))
                }

                Section("Preview")
                val img = image
                if (size != null && img == null) Text("The barcode doesn't fit this label with these settings. Pick a longer label or make the bars thinner.", color = Color(0xFFB00020))
                if (img != null) {
                    val dpi = p.options.dpi
                    LabelPreview(img, size ?: p.label, current().options, actual, nativeDpi(p))
                    nativeDpi(p)?.takeIf { it != p.options.dpi }?.let { n ->
                        Text("This printer prints at $n dpi. Set to ${p.options.dpi}, everything comes out %.2fx %s (the preview shows it).".format(Locale.US, n.toDouble() / p.options.dpi, if (n > p.options.dpi) "smaller" else "larger") + " Printer settings -> $n dpi.",
                            color = Color(0xFFB00020), fontWeight = FontWeight.Bold)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { actual = !actual }) {
                        Checkbox(actual, { actual = it }); Text("Actual size (hold a label against the screen)", color = Color.Black)
                    }
                    Text(
                        (if (img.plan.rotated) "The barcode runs along the label's length. " else "") +
                            (if (!img.plan.withZip) "Printed without the ZIP part (the longer barcode doesn't fit). " else "") +
                            (if (img.plan.dmCount > 0) "%d squares, %.1f mm each, cells %.2f mm.".format(Locale.US, img.plan.dmCount, img.plan.barH * 25.4 / dpi, img.plan.module * 25.4 / dpi)
                            else "Barcode %.1f x %.1f mm, thinnest bar %.2f mm."
                                .format(Locale.US, img.plan.barW * 25.4 / dpi, img.plan.barH * 25.4 / dpi, img.plan.barW * 25.4 / dpi / img.plan.modules)),
                        fontSize = 13.sp, color = Color.DarkGray,
                    )
                }

                TextButton(onClick = { showFine = !showFine }) { Text(if (showFine) "Hide fine adjustments" else "Fine adjustments (barcode and number size, spacing, position)", color = Blue) }
                if (showFine) {
                    val t = p.tweaks
                    Text("Code", fontWeight = FontWeight.Bold, color = Color.Black)
                    Choice(!t.dataMatrix, "Barcode (Code 128, like USPS labels)") { p = p.copy(tweaks = t.copy(dataMatrix = false)) }
                    Choice(t.dataMatrix, "Row of DataMatrix squares (same number, try if bars blur)") { p = p.copy(tweaks = t.copy(dataMatrix = true)) }
                    if (t.dataMatrix) {
                        val autoS = img?.plan?.let { it.barH * 25.4 / p.options.dpi } ?: 10.0
                        Stepper("How many squares", "${t.dmCount}", { p = p.copy(tweaks = t.copy(dmCount = (t.dmCount - 1).coerceAtLeast(1))) }, { p = p.copy(tweaks = t.copy(dmCount = (t.dmCount + 1).coerceAtMost(8))) })
                        Stepper("Square size", if (t.dmSizeMm == 0.0) "Auto" else "${mm1(t.dmSizeMm)} mm",
                            { p = p.copy(tweaks = t.copy(dmSizeMm = ((if (t.dmSizeMm == 0.0) autoS else t.dmSizeMm) - 0.5).coerceAtLeast(3.0))) },
                            { p = p.copy(tweaks = t.copy(dmSizeMm = ((if (t.dmSizeMm == 0.0) autoS else t.dmSizeMm) + 0.5).coerceAtMost(100.0))) })
                        Stepper("Space between squares", "${mm1(t.dmGapMm)} mm", { p = p.copy(tweaks = t.copy(dmGapMm = (t.dmGapMm - 0.5).coerceAtLeast(0.0))) }, { p = p.copy(tweaks = t.copy(dmGapMm = (t.dmGapMm + 0.5).coerceAtMost(30.0))) })
                        Text("Squares use whole dots per cell, so sizes step in small jumps.", fontSize = 13.sp, color = Color.DarkGray)
                    } else {
                    val autoW = img?.plan?.let { it.barW * 25.4 / p.options.dpi } ?: 80.0
                    val autoH = img?.plan?.let { it.barH * 25.4 / p.options.dpi } ?: 15.0
                    Stepper("Barcode width", if (t.barWidthMm == 0.0) "Auto" else "${mm1(t.barWidthMm)} mm",
                        { p = p.copy(tweaks = t.copy(barWidthMm = ((if (t.barWidthMm == 0.0) autoW else t.barWidthMm) - 1.0).coerceAtLeast(10.0))) },
                        { p = p.copy(tweaks = t.copy(barWidthMm = ((if (t.barWidthMm == 0.0) autoW else t.barWidthMm) + 1.0).coerceAtMost(300.0))) })
                    Stepper("Barcode height", if (t.barHeightMm == 0.0) "Auto" else "${mm1(t.barHeightMm)} mm",
                        { p = p.copy(tweaks = t.copy(barHeightMm = ((if (t.barHeightMm == 0.0) autoH else t.barHeightMm) - 0.5).coerceAtLeast(3.0))) },
                        { p = p.copy(tweaks = t.copy(barHeightMm = ((if (t.barHeightMm == 0.0) autoH else t.barHeightMm) + 0.5).coerceAtMost(100.0))) })
                    Stepper("Bar thickness (whole dots)", if (t.barDots == 0) "Auto" else "${t.barDots} dots",
                        { p = p.copy(tweaks = t.copy(barWidthMm = 0.0, barDots = (t.barDots - 1).coerceAtLeast(0))) },
                        { p = p.copy(tweaks = t.copy(barWidthMm = 0.0, barDots = (t.barDots + 1).coerceAtMost(12))) })
                    Stepper("Thin each bar by", "${t.barThinDots} dots", { p = p.copy(tweaks = t.copy(barThinDots = (t.barThinDots - 1).coerceAtLeast(0))) }, { p = p.copy(tweaks = t.copy(barThinDots = (t.barThinDots + 1).coerceAtMost(3))) })
                    Text("Width in mm stays the same at any resolution; whole dots give the crispest bars.", fontSize = 13.sp, color = Color.DarkGray)
                    Text("Thermal printers spread black a little; thinning bars by 1 dot keeps the white gaps open.", fontSize = 13.sp, color = Color.DarkGray)
                    }
                    Stepper("Number size", "${t.numberPct}%", { p = p.copy(tweaks = t.copy(numberPct = (t.numberPct - 5).coerceAtLeast(20))) }, { p = p.copy(tweaks = t.copy(numberPct = (t.numberPct + 5).coerceAtMost(300))) })
                    Stepper("Space between digits", "${t.digitSpacingPct}%", { p = p.copy(tweaks = t.copy(digitSpacingPct = (t.digitSpacingPct - 2).coerceAtLeast(0))) }, { p = p.copy(tweaks = t.copy(digitSpacingPct = (t.digitSpacingPct + 2).coerceAtMost(60))) })
                    Stepper("\"USPS TRACKING #\" size", if (t.titlePct == 0) "Hidden" else "${t.titlePct}%", { p = p.copy(tweaks = t.copy(titlePct = (t.titlePct - 10).coerceAtLeast(0))) }, { p = p.copy(tweaks = t.copy(titlePct = (t.titlePct + 10).coerceAtMost(300))) })
                    Stepper("Space between text and bars", "${mm1(t.textGapMm)} mm", { p = p.copy(tweaks = t.copy(textGapMm = (t.textGapMm - 0.2).coerceAtLeast(0.0))) }, { p = p.copy(tweaks = t.copy(textGapMm = (t.textGapMm + 0.2).coerceAtMost(10.0))) })
                    Stepper("Edge margin", "${mm1(t.marginMm)} mm", { p = p.copy(tweaks = t.copy(marginMm = (t.marginMm - 0.2).coerceAtLeast(0.0))) }, { p = p.copy(tweaks = t.copy(marginMm = (t.marginMm + 0.2).coerceAtMost(10.0))) })
                    Stepper("Move right / left", "${mm1(t.offsetXMm)} mm", { p = p.copy(tweaks = t.copy(offsetXMm = (t.offsetXMm - 0.5).coerceAtLeast(-30.0))) }, { p = p.copy(tweaks = t.copy(offsetXMm = (t.offsetXMm + 0.5).coerceAtMost(30.0))) })
                    Stepper("Move down / up", "${mm1(t.offsetYMm)} mm", { p = p.copy(tweaks = t.copy(offsetYMm = (t.offsetYMm - 0.25).coerceAtLeast(-30.0))) }, { p = p.copy(tweaks = t.copy(offsetYMm = (t.offsetYMm + 0.25).coerceAtMost(30.0))) })
                    TextButton(onClick = { p = p.copy(tweaks = PrintProfile.DEFAULT.tweaks) }) { Text("Reset adjustments", color = Blue) }
                }

                if (!p.system) {
                    TextButton(onClick = { showPrinter = !showPrinter }) { Text(if (showPrinter) "Hide printer settings" else "Printer settings (if the print comes out wrong)", color = Blue) }
                    if (showPrinter) {
                        Text("Printer resolution (must match the printer: the JD-268BT is 203 dpi)", fontWeight = FontWeight.Bold, color = Color.Black)
                        listOf(203, 300).forEach { d -> Choice(p.options.dpi == d, "$d dpi") { p = p.copy(options = p.options.copy(dpi = d)) } }
                        val o = p.options
                        Stepper("Darkness", if (o.density < 0) "Printer's" else "${o.density}", { p = p.copy(options = o.copy(density = if (o.density < 0) 7 else (o.density - 1).coerceAtLeast(0))) }, { p = p.copy(options = o.copy(density = if (o.density < 0) 9 else (o.density + 1).coerceAtMost(15))) })
                        Stepper("Speed", if (o.speed == 0) "Printer's" else "${o.speed} in/s", { p = p.copy(options = o.copy(speed = if (o.speed == 0) 2 else (o.speed - 1).coerceAtLeast(1))) }, { p = p.copy(options = o.copy(speed = if (o.speed == 0) 4 else (o.speed + 1).coerceAtMost(6))) })
                        Text("If the white gaps between bars blur: lower the darkness a step or two and slow the speed.", fontSize = 13.sp, color = Color.DarkGray)
                        TextButton(onClick = { p = p.copy(options = o.copy(density = -1, speed = 0)) }) { Text("Use the printer's darkness and speed", color = Blue) }
                        Text("Printer language", fontWeight = FontWeight.Bold, color = Color.Black)
                        PrinterLanguage.entries.forEach { l -> Choice(p.options.language == l, l.title) { p = p.copy(options = p.options.copy(language = l)) } }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { p = p.copy(options = p.options.copy(invert = !p.options.invert)) }) {
                            Checkbox(p.options.invert, { p = p.copy(options = p.options.copy(invert = it)) }); Text("Swap black and white (if it prints a black block)", color = Color.Black)
                        }
                        Text("If the print lands across two labels: tap Calibrate once (the printer feeds a few labels and learns where each starts). Still off? Move it along the label (+ later, - earlier).",
                            fontSize = 13.sp, color = Color.DarkGray)
                        OutlinedButton(enabled = !busy && size != null && chosen != null && p.options.language == PrinterLanguage.TSPL, onClick = {
                            val sz = size ?: return@OutlinedButton; val address = chosen?.address ?: return@OutlinedButton
                            save(); busy = true; status = "Calibrating..."
                            scope.launch {
                                status = try {
                                    withContext(Dispatchers.IO) { BluetoothPrinting.send(ctx, address, PrinterCommands.calibrate(sz)) }
                                    "Sent calibration. Tear off the fed labels, then print."
                                } catch (e: Exception) { e.message ?: "Calibration failed" }
                                busy = false
                            }
                        }) { Text("Calibrate to these labels", color = Blue) }
                        Field(feedText, { feedText = it }, "Move along the label, mm (+/-)", Modifier.fillMaxWidth(), decimal = false)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Field(gapText, { gapText = it }, "Gap between labels, mm", Modifier.weight(1f))
                            Field(shiftText, { shiftText = it }, "Move right, mm", Modifier.weight(1f))
                        }
                    }
                }

                Section("Settings")
                Text("Copy settings puts this whole setup (printer, label, sizes) on the clipboard as one line: send it to Claude to make it the app's default.",
                    fontSize = 13.sp, color = Color.DarkGray)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        val text = current().encode(); save()
                        copyPrintSettings(ctx, text)
                        ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send print settings"))
                        status = "Sent print settings: copied to the clipboard."
                    }) { Text("Copy settings", color = Blue) }
                    OutlinedButton(onClick = {
                        val clip = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.text?.toString()
                        val n = clip?.let { PrintProfile.decode(it) }
                        if (n != null) { load(n); status = "Sent: settings pasted. Tap Print to use them." } else status = "The clipboard has no print settings."
                    }) { Text("Paste", color = Blue) }
                    OutlinedButton(onClick = { load(PrintProfile.DEFAULT); status = "Sent: back to the built-in settings." }) { Text("Default", color = Blue) }
                }

                status?.let { Text(it.removePrefix("Sent: "), color = if (it.startsWith("Sent") || it.startsWith("Printed")) Color(0xFF1B5E20) else Color(0xFFB00020), fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(onClick = { close() }, enabled = !busy, modifier = Modifier.heightIn(min = 52.dp)) { Text("Close", color = Blue, fontSize = 17.sp) }
                    Button(
                        enabled = !busy && img != null && size != null && (p.system || (allowed && chosen != null)),
                        modifier = Modifier.heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
                        onClick = {
                            val im = img ?: return@Button; val sz = size ?: return@Button
                            save()
                            val prof = current()
                            if (prof.system) {
                                try { SystemPrinting.print(ctx, im, sz, "Tracking label"); status = "Sent: opened Android printing." }
                                catch (e: Exception) { status = "Couldn't open printing: ${e.message}" }
                                return@Button
                            }
                            busy = true; status = "Sent: sending to the printer..."
                            scope.launch {
                                status = try { withContext(Dispatchers.IO) { QuickPrint.print(ctx, prof, tracking, zip) } }
                                catch (e: Exception) { e.message ?: "Printing failed" }
                                busy = false
                            }
                        },
                    ) { Text(if (busy) "Printing..." else "Print", fontSize = 17.sp) }
                }
            }
        }
    }
}

private fun copyPrintSettings(ctx: Context, text: String) {
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Label Rescue print settings", text))
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier, decimal: Boolean = true) =
    OutlinedTextField(value, onChange, modifier, label = { Text(label) }, singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = if (decimal) KeyboardType.Decimal else KeyboardType.Text))

@Composable
private fun Stepper(label: String, value: String, minus: () -> Unit, plus: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Color.Black, fontSize = 15.sp, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = minus, modifier = Modifier.width(52.dp)) { Text("-", color = Blue, fontSize = 18.sp) }
        Text(value, color = Color.Black, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(84.dp).padding(horizontal = 4.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        OutlinedButton(onClick = plus, modifier = Modifier.width(52.dp)) { Text("+", color = Blue, fontSize = 18.sp) }
    }
}

@Composable
private fun Section(t: String) = Text(t, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Blue, modifier = Modifier.padding(top = 8.dp))

@Composable
private fun Choice(selected: Boolean, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).background(if (selected) Color(0xFFE8F0F8) else Color.Transparent, RoundedCornerShape(8.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected, onClick)
        Text(text, color = Color.Black, fontSize = 15.sp)
    }
}

/**
 * The label as it will come out: the whole label at its true proportions (rounded corners, on
 * its backing), the print placed with the printer nudges, everything outside the label cut off.
 * [actual]: drawn at true physical size using the screen's real density (scrolls sideways).
 */
@Composable
private fun LabelPreview(img: LabelImage, size: LabelSize, o: com.labelrescue.core.print.PrintOptions, actual: Boolean, printerDpi: Int?) {
    val realDpi = printerDpi ?: o.dpi
    val ctx = LocalContext.current
    val plan = img.plan
    val wMm = if (plan.rotated) size.alongMm else size.acrossMm
    val hMm = if (plan.rotated) size.acrossMm else size.alongMm
    // Ink only (white made clear), so it can be drawn shifted over the label.
    val ink = remember(img) {
        val b = img.reading.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (i in px.indices) if ((px[i] and 0xFF) > 200) px[i] = 0
        b.setPixels(px, 0, b.width, 0, 0, b.width, b.height); b.asImageBitmap()
    }
    // Printer nudges in the reading frame: across the head = up/down when the label runs lengthwise.
    val dxMm = if (plan.rotated) o.alongMm else o.shiftMm
    val dyMm = if (plan.rotated) o.shiftMm else o.alongMm
    val xdpi = ctx.resources.displayMetrics.xdpi
    val density = androidx.compose.ui.platform.LocalDensity.current
    val boxMod = if (actual) {
        val wDp = with(density) { (wMm / 25.4 * xdpi).toFloat().toDp() }
        val hDp = with(density) { (hMm / 25.4 * xdpi).toFloat().toDp() }
        Modifier.horizontalScroll(rememberScrollState()).width(wDp + with(density) { (2 * PAD_MM / 25.4 * xdpi).toFloat().toDp() }).height(hDp + with(density) { (2 * PAD_MM / 25.4 * xdpi).toFloat().toDp() })
    } else Modifier.fillMaxWidth().aspectRatio(((wMm + 2 * PAD_MM) / (hMm + 2 * PAD_MM)).toFloat())
    androidx.compose.foundation.layout.Box(Modifier.fillMaxWidth().background(Color(0xFFE9E4D8), RoundedCornerShape(6.dp))) {
        androidx.compose.foundation.Canvas(boxMod) {
            val pxPerMm0 = if (actual) (xdpi / 25.4).toFloat() else (this.size.width / (wMm + 2 * PAD_MM)).toFloat()
            val pad = (PAD_MM * pxPerMm0).toFloat()
            val pxPerMm = pxPerMm0
            val lw = (wMm * pxPerMm).toFloat(); val lh = (hMm * pxPerMm).toFloat()
            val r = 1.6f * pxPerMm
            val label = androidx.compose.ui.graphics.Path().apply {
                addRoundRect(androidx.compose.ui.geometry.RoundRect(pad, pad, pad + lw, pad + lh, r, r))
            }
            drawPath(label, Color.White)
            // Each image dot is one printer dot: at the printer's real resolution (a wrong dpi setting shows as the wrong size).
            val perDot = (pxPerMm * 25.4 / realDpi).toFloat()
            val ox = pad + (dxMm * pxPerMm).toFloat(); val oy = pad + (dyMm * pxPerMm).toFloat()
            withTransform({ translate(ox, oy); scale(perDot, perDot, androidx.compose.ui.geometry.Offset.Zero) }) {
                drawImage(ink, alpha = 0.3f, filterQuality = FilterQuality.None)   // off the label: faint
            }
            clipPath(label) {
                withTransform({ translate(ox, oy); scale(perDot, perDot, androidx.compose.ui.geometry.Offset.Zero) }) {
                    drawImage(ink, filterQuality = FilterQuality.None)
                }
            }
            drawPath(label, Color(0xFF9E9E9E), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
        }
    }
}

private const val PAD_MM = 6.0

/** The real resolution of known printers (the setting must match it). */
private fun nativeDpi(p: PrintProfile): Int? = when {
    p.system -> null
    (p.printerName ?: "").contains(Regex("(?i)jd-?268")) -> 203
    else -> null
}
