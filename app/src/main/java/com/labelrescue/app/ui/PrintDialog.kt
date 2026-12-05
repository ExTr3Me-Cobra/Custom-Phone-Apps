package com.labelrescue.app.ui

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
import com.labelrescue.app.print.SystemPrinting
import com.labelrescue.core.print.LabelSize
import com.labelrescue.core.print.PrintOptions
import com.labelrescue.core.print.PrinterLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SYSTEM = "system"
private const val CUSTOM = "custom"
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

private fun inches(mm: Double) = "%.3f".format(java.util.Locale.US, mm / 25.4).trimEnd('0').trimEnd('.')

/**
 * Print the tracking label: pick a paired Bluetooth printer (or Android printing), the label stock
 * and, if needed, the printer's language; a preview shows exactly what goes on the label.
 * Saves only these printer settings; nothing about the scan.
 */
@Composable
fun PrintDialog(tracking: String, zip: String?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by produceState<Settings?>(null) { value = withContext(Dispatchers.IO) { Settings(ctx.applicationContext) } }
    val s = settings
    if (s == null) return
    var refresh by remember { mutableIntStateOf(0) }
    var allowed by remember { mutableStateOf(BluetoothPrinting.hasPermission(ctx)) }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> allowed = ok; refresh++ }
    val printers = remember(allowed, refresh) { BluetoothPrinting.paired(ctx) }
    var printer by remember { mutableStateOf(s.printerAddress ?: SYSTEM) }
    var label by remember { mutableStateOf(s.printLabel ?: LabelSize.PRESETS.first().name) }
    var acrossText by remember { mutableStateOf(inches(s.printCustomAcrossMm.toDouble())) }
    var alongText by remember { mutableStateOf(inches(s.printCustomAlongMm.toDouble())) }
    var language by remember { mutableStateOf(runCatching { PrinterLanguage.valueOf(s.printLanguage) }.getOrDefault(PrinterLanguage.TSPL)) }
    var dpi by remember { mutableIntStateOf(s.printDpi) }
    var invert by remember { mutableStateOf(s.printInvert) }
    var gapText by remember { mutableStateOf(s.printGapMm.toString()) }
    var shiftText by remember { mutableStateOf(s.printShiftMm.toString()) }
    var feedText by remember { mutableStateOf(s.printAlongMm.toString()) }
    var showMore by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    val size: LabelSize? = if (label == CUSTOM) {
        val a = parseInches(acrossText); val l = parseInches(alongText)
        if (a != null && l != null && a in 0.4..4.5 && l in 0.4..12.0) LabelSize("Custom ${acrossText.trim()} x ${alongText.trim()} in", a * 25.4, l * 25.4) else null
    } else LabelSize.PRESETS.firstOrNull { it.name == label } ?: LabelSize.PRESETS.first()
    val image by produceState<LabelImage?>(null, size, dpi, tracking, zip) {
        value = size?.let { sz -> withContext(Dispatchers.Default) { LabelRenderer.render(tracking, zip, sz, dpi) } }
    }

    fun save() {
        s.printerAddress = printer; s.printLabel = label; s.printLanguage = language.name; s.printDpi = dpi; s.printInvert = invert
        parseInches(acrossText)?.let { s.printCustomAcrossMm = (it * 25.4).toFloat() }
        parseInches(alongText)?.let { s.printCustomAlongMm = (it * 25.4).toFloat() }
        gapText.toFloatOrNull()?.takeIf { it in 0f..10f }?.let { s.printGapMm = it }
        shiftText.toFloatOrNull()?.takeIf { it in 0f..60f }?.let { s.printShiftMm = it }
        feedText.toFloatOrNull()?.takeIf { it in -30f..30f }?.let { s.printAlongMm = it }
    }

    Dialog(onDismissRequest = { if (!busy) onClose() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = RoundedCornerShape(16.dp), color = Color.White) {
            Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Print label", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.Black)

                Section("Printer")
                if (!allowed) {
                    Text("To list your Bluetooth printer, allow the app to connect to paired Bluetooth devices.", color = Color.DarkGray)
                    OutlinedButton(onClick = { BluetoothPrinting.permission()?.let { askPermission.launch(it) } }) { Text("Allow Bluetooth", color = Blue) }
                } else if (!BluetoothPrinting.bluetoothOn(ctx)) {
                    Text("Bluetooth is off. Turn it on, then tap Refresh.", color = Color.DarkGray)
                } else if (printers.isEmpty()) {
                    Text("No paired Bluetooth devices. Pair the printer in the phone's Bluetooth settings, then tap Refresh.", color = Color.DarkGray)
                }
                printers.forEach { p ->
                    Choice(printer == p.address, p.name + if (p.looksLikePrinter) "" else "  (not sure it's a printer)") { printer = p.address }
                }
                Choice(printer == SYSTEM, "Other printers (Android printing: Wi-Fi printers, print apps)") { printer = SYSTEM }
                if (allowed) TextButton(onClick = { refresh++ }) { Text("Refresh", color = Blue) }

                Section("Label")
                LabelSize.PRESETS.forEach { p -> Choice(label == p.name, p.name) { label = p.name } }
                Choice(label == CUSTOM, "Custom size (measure the label)") { label = CUSTOM }
                if (label == CUSTOM) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(acrossText, { acrossText = it }, Modifier.weight(1f), label = { Text("Width, in") },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
                        OutlinedTextField(alongText, { alongText = it }, Modifier.weight(1f), label = { Text("Length, in") },
                            singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
                    }
                    Text("Width: side to side as the label comes out of the printer. Length: along the roll. Fractions work (1-1/8).",
                        fontSize = 13.sp, color = Color.DarkGray)
                    if (size == null) Text("Enter a width of 0.4 to 4.5 in and a length of 0.4 to 12 in.", color = Color(0xFFB00020))
                }

                Section("Preview")
                val img = image
                if (size != null && img == null) Text("The barcode doesn't fit this label at a readable size. Pick a longer label.", color = Color(0xFFB00020))
                if (img != null) {
                    Image(
                        img.reading.asImageBitmap(), "Label preview",
                        Modifier.fillMaxWidth().aspectRatio(img.reading.width.toFloat() / img.reading.height).border(1.dp, Color.Gray),
                        contentScale = ContentScale.Fit, filterQuality = FilterQuality.None,
                    )
                    Text(
                        (if (img.plan.rotated) "The barcode runs along the label's length. " else "") +
                            (if (!img.plan.withZip) "Printed without the ZIP part (the longer barcode doesn't fit). " else "") +
                            "Bars %.2f mm.".format(java.util.Locale.US, img.plan.module * 25.4 / dpi),
                        fontSize = 13.sp, color = Color.DarkGray,
                    )
                }

                if (printer != SYSTEM) {
                    TextButton(onClick = { showMore = !showMore }) { Text(if (showMore) "Hide printer settings" else "Printer settings (if the print comes out wrong)", color = Blue) }
                    if (showMore) {
                        Text("Printer language", fontWeight = FontWeight.Bold, color = Color.Black)
                        PrinterLanguage.entries.forEach { l -> Choice(language == l, l.title) { language = l } }
                        Text("Print resolution (on the printer's sticker or box)", fontWeight = FontWeight.Bold, color = Color.Black)
                        listOf(203, 300).forEach { d -> Choice(dpi == d, "$d dpi") { dpi = d } }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { invert = !invert }) {
                            Checkbox(invert, { invert = it }); Text("Swap black and white (if it prints a black block)", color = Color.Black)
                        }
                        Text("If the print lands across two labels: tap Calibrate once (the printer feeds a few labels and learns where each starts). Still off? Move it along the label (+ later, - earlier).",
                            fontSize = 13.sp, color = Color.DarkGray)
                        OutlinedButton(enabled = !busy && size != null && language == PrinterLanguage.TSPL, onClick = {
                            val sz = size ?: return@OutlinedButton; save(); busy = true; status = "Calibrating..."; val address = printer
                            scope.launch {
                                status = try {
                                    withContext(Dispatchers.IO) { BluetoothPrinting.send(ctx, address, com.labelrescue.core.print.PrinterCommands.calibrate(sz)) }
                                    "Sent calibration. Tear off the fed labels, then print."
                                } catch (e: Exception) { e.message ?: "Calibration failed" }
                                busy = false
                            }
                        }) { Text("Calibrate to these labels", color = Blue) }
                        OutlinedTextField(feedText, { feedText = it }, Modifier.fillMaxWidth(), label = { Text("Move along the label, mm (+/-)") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(gapText, { gapText = it }, Modifier.weight(1f), label = { Text("Gap between labels, mm") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                            OutlinedTextField(shiftText, { shiftText = it }, Modifier.weight(1f), label = { Text("Move right, mm") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        }
                    }
                }

                status?.let { Text(it, color = if (it.startsWith("Sent") || it.startsWith("Sent calibration") || it.startsWith("Opened")) Color(0xFF1B5E20) else Color(0xFFB00020), fontWeight = FontWeight.Bold) }
                Spacer(Modifier.height(4.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    OutlinedButton(onClick = onClose, enabled = !busy, modifier = Modifier.heightIn(min = 52.dp)) { Text("Close", color = Blue, fontSize = 17.sp) }
                    Button(
                        enabled = !busy && img != null && size != null && (printer == SYSTEM || allowed),
                        modifier = Modifier.heightIn(min = 52.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Blue, contentColor = Color.White),
                        onClick = {
                            val im = img ?: return@Button; val sz = size ?: return@Button
                            save()
                            if (printer == SYSTEM) {
                                try { SystemPrinting.print(ctx, im, sz, "Tracking label"); status = "Opened Android printing." }
                                catch (e: Exception) { status = "Couldn't open printing: ${e.message}" }
                                return@Button
                            }
                            val o = PrintOptions(language = language, dpi = dpi, invert = invert,
                                gapMm = gapText.toDoubleOrNull()?.coerceIn(0.0, 10.0) ?: 3.0,
                                shiftMm = shiftText.toDoubleOrNull()?.coerceIn(0.0, 60.0) ?: 0.0,
                                alongMm = feedText.toDoubleOrNull()?.coerceIn(-30.0, 30.0) ?: 0.0)
                            busy = true; status = "Sending to the printer..."
                            val address = printer
                            scope.launch {
                                status = try {
                                    withContext(Dispatchers.IO) { BluetoothPrinting.send(ctx, address, BluetoothPrinting.job(im, sz, o)) }
                                    "Sent. If nothing printed, open Printer settings and try the other language."
                                } catch (e: Exception) { e.message ?: "Printing failed" }
                                busy = false
                            }
                        },
                    ) { Text(if (busy) "Printing..." else "Print", fontSize = 17.sp) }
                }
            }
        }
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
