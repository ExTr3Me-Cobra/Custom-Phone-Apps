package com.cobrakeys.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.cobrakeys.app.data.Settings

/**
 * The game screen at its real size, with tiles falling as they do in a song: the perfect line lies exactly
 * where it will in a song, and can be dragged up or down. [share] is its place as a share of the screen's height.
 */
@Composable
fun LinePicker(share: Float, approachMs: Int, onChange: (Float) -> Unit, onDone: () -> Unit) {
    var now by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { now = (it - start) / 1_000_000 }
    }
    val current by rememberUpdatedState(share)
    Canvas(
        Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { onChange((it.y / size.height).coerceIn(Settings.LINE_MIN, Settings.LINE_MAX)) },
                    onDragEnd = { onDone() },
                ) { change, _ ->
                    change.consume()
                    onChange((change.position.y / size.height).coerceIn(Settings.LINE_MIN, Settings.LINE_MAX))
                }
            },
    ) {
        val w = size.width
        val h = size.height
        val u = 1.dp.toPx()
        val laneW = w / 4
        drawRect(Color(0xFF0A0F0C))
        for (l in 0 until 4) drawRect(if (l % 2 == 0) Color(0xFF0E1511) else Color(0xFF0B110E), Offset(l * laneW, 0f), Size(laneW, h))
        for (l in 1 until 4) drawRect(Color(0xFF1C2A22), Offset(l * laneW - u / 2, 0f), Size(u, h))
        // The limits the line can be moved between.
        drawRect(Color.White.copy(alpha = 0.12f), Offset(0f, h * Settings.LINE_MIN), Size(w, u))
        drawRect(Color.White.copy(alpha = 0.12f), Offset(0f, h * Settings.LINE_MAX), Size(w, u))
        val lineY = h * current
        val pxPerMs = lineY / approachMs
        val tileH = minOf(h * 0.12f, laneW * 1.2f)               // the same size as in a song
        // A short tune on a loop: a tile every 400 ms, wandering across the lanes.
        val every = 400
        val first = (now / every).toInt() - 2
        var flash = 0f
        for (k in first..first + approachMs / every + 3) {
            if (k < 0) continue
            val t = k.toLong() * every
            val lane = (k * 7 + k / 3) % 4
            val y = lineY - (t - now) * pxPerMs
            val past = now - t
            if (past in 0..160) flash = maxOf(flash, 1f - past / 160f)
            if (past > 160 || y < -tileH) continue
            val fade = if (past >= 0) 1f - past / 160f else 1f
            val color = if (past >= 0) Color(0xFFF5D547).copy(alpha = fade) else Color(0xFF2EE86B)
            drawRoundRect(color, Offset(lane * laneW + 3 * u, y - tileH / 2), Size(laneW - 6 * u, tileH), CornerRadius(10 * u, 10 * u))
            if (past < 0) {
                drawCircle(Color(0xFF06140C).copy(alpha = 0.55f), tileH * 0.17f, Offset((lane + 0.5f) * laneW, y))
                drawCircle(Color.White.copy(alpha = 0.95f), tileH * 0.09f, Offset((lane + 0.5f) * laneW, y))
            }
        }
        // The line, brightening as a tile crosses it, and a grip to show it can be moved.
        drawRect(Color(0xFF2EE86B).copy(alpha = 0.55f + 0.45f * flash), Offset(0f, lineY - u - u * flash), Size(w, 2 * u + 2 * u * flash))
        drawRoundRect(Color.White.copy(alpha = 0.92f), Offset(w / 2 - 34 * u, lineY - 13 * u), Size(68 * u, 26 * u), CornerRadius(13 * u, 13 * u))
        drawRect(Color(0xFF0A0F0C), Offset(w / 2 - 14 * u, lineY - 4 * u), Size(28 * u, 2 * u))
        drawRect(Color(0xFF0A0F0C), Offset(w / 2 - 14 * u, lineY + 2 * u), Size(28 * u, 2 * u))
    }
}
