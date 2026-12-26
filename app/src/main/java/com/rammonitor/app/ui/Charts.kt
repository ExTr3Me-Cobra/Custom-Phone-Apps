package com.rammonitor.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.rammonitor.app.data.Mem
import com.rammonitor.app.widget.RamWidget
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

fun levelColor(pct: Int) = Color(RamWidget.levelColor(pct))

/** The same filling circle as the widget. */
@Composable
fun Gauge(pct: Int, modifier: Modifier = Modifier) {
    val ring = MaterialTheme.colorScheme.outline
    val bg = MaterialTheme.colorScheme.surfaceVariant
    val fill = levelColor(pct)
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.matchParentSize()) {
            val r = size.minDimension / 2 - 4.dp.toPx()
            val circle = Path().apply { addOval(Rect(center = center, radius = r)) }
            drawCircle(bg, r)
            clipPath(circle) {
                val top = center.y + r - 2 * r * pct.coerceIn(0, 100) / 100f
                drawRect(fill, Offset(0f, top), Size(size.width, size.height - top))
            }
            drawCircle(ring, r, style = Stroke(3.dp.toPx()))
        }
        Text("$pct%", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
fun AppIcon(pkg: String, modifier: Modifier = Modifier.size(40.dp)) {
    val ctx = LocalContext.current
    val bmp = remember(pkg) { Mem.icon(ctx, pkg) }
    if (bmp != null) Image(bmp.asImageBitmap(), contentDescription = null, modifier = modifier.clip(RoundedCornerShape(10.dp)))
    else Box(modifier)
}

data class ChartPoint(val ts: Long, val value: Float)

/**
 * A simple line chart over time. [maxY] is the top of the scale, [fmtY] turns a value into its
 * label. The line breaks where there is no data (phone off, monitor not running).
 */
@Composable
fun TimeChart(
    points: List<ChartPoint>,
    from: Long,
    to: Long,
    maxY: Float,
    fmtY: (Float) -> String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    val grid = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = TextStyle(fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val span = (to - from).coerceAtLeast(1)
    val timeFmt = remember(span) {
        SimpleDateFormat(if (span <= 26 * 3600000L) "HH:mm" else "d MMM", Locale.getDefault())
    }
    Canvas(modifier) {
        val left = 44.dp.toPx()
        val bottom = 18.dp.toPx()
        val top = 6.dp.toPx()
        val w = size.width - left - 4.dp.toPx()
        val h = size.height - bottom - top
        if (w <= 0 || h <= 0 || maxY <= 0f) return@Canvas

        // Horizontal grid lines with value labels.
        for (i in 0..4) {
            val y = top + h - h * i / 4f
            drawLine(grid, Offset(left, y), Offset(left + w, y), 1f)
            val t = measurer.measure(fmtY(maxY * i / 4f), labelStyle)
            drawText(t, topLeft = Offset(left - t.size.width - 4.dp.toPx(), y - t.size.height / 2f))
        }
        // Time labels.
        for (i in 0..3) {
            val ts = from + span * i / 3
            val t = measurer.measure(timeFmt.format(Date(ts)), labelStyle)
            val x = (left + w * i / 3f - t.size.width / 2f).coerceIn(left, left + w - t.size.width)
            drawText(t, topLeft = Offset(x, top + h + 3.dp.toPx()))
        }
        if (points.isEmpty()) return@Canvas

        fun x(ts: Long) = left + w * (ts - from).toFloat() / span
        fun y(v: Float) = top + h - h * (v / maxY).coerceIn(0f, 1f)

        // A gap of more than three typical steps means missing data.
        val steps = points.zipWithNext { a, b -> b.ts - a.ts }.sorted()
        val typical = if (steps.isEmpty()) span else steps[steps.size / 2]
        val maxGap = typical * 3 + 1

        val line = Path()
        val area = Path()
        var segStart = -1f
        var lastX = 0f
        var prev: ChartPoint? = null
        fun closeArea() {
            if (segStart >= 0) { area.lineTo(lastX, top + h); area.lineTo(segStart, top + h); area.close() }
        }
        for (p in points) {
            val px = x(p.ts); val py = y(p.value)
            if (prev == null || p.ts - prev.ts > maxGap) {
                closeArea()
                line.moveTo(px, py); area.moveTo(px, py); segStart = px
            } else {
                line.lineTo(px, py); area.lineTo(px, py)
            }
            lastX = px
            prev = p
        }
        closeArea()
        drawPath(area, color.copy(alpha = 0.18f))
        drawPath(line, color, style = Stroke(2.dp.toPx()))
        if (points.size == 1) drawCircle(color, 3.dp.toPx(), Offset(x(points[0].ts), y(points[0].value)))
    }
}
