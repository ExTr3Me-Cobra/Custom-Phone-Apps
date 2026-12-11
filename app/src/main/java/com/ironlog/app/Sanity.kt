package com.ironlog.app

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Catches typos before they count: a ticked set with a weight or rep count far above what you've done before
 * (or, with no history, above what almost anyone lifts) asks "are you sure?" before ranks and badges see it.
 */
object Sanity {
    class Pending(val text: String, val onYes: () -> Unit, val onNo: () -> Unit)

    /** The question on show (it sits above every other pop-up). */
    var pending by mutableStateOf<Pending?>(null)

    /** Weight jump that's unusual: 1.5× your heaviest before, and at least this much more (lb). */
    private const val JUMP_LB = 20.0
    /** Never usual, whatever your history (lb / reps). */
    private const val MAX_LB = 1000.0
    private const val MAX_REPS = 300

    /**
     * What's unusual about [s] on exercise [ex] ("405 lbs", "60 reps", or both), or null if nothing is.
     * [others]: your other ticked sets of it right now (this routine or test), which count as history too.
     */
    fun check(ex: Exercise, s: DoneSet, others: List<DoneSet> = emptyList()): String? {
        if (s.warmup) return null
        val past = Store.workouts.value.filter { it.end != null }
            .flatMap { w -> w.items.filter { it.exerciseId == ex.id }.flatMap { it.sets } } + others
        val done = past.filter { it.done && !it.warmup }
        val usesWeight = ex.type == ExType.WEIGHT || ex.type == ExType.WEIGHT_TIME || (ex.type == ExType.BODYWEIGHT && (s.weight ?: 0.0) > 0)
        val usesReps = ex.type == ExType.WEIGHT || ex.type == ExType.BODYWEIGHT
        val w = s.weight?.takeIf { usesWeight && it > 0 }
        val r = s.reps?.takeIf { usesReps && it > 0 }

        val prevW = done.mapNotNull { it.weight }.filter { it > 0 }.maxOrNull()
        // Reps are judged against your sets at this weight or lighter: lots of reps with a light weight is normal.
        // Lighter than anything you've logged: nothing to compare with, so only the always-unusual limit applies.
        val comparable = if (w == null) done else done.filter { (it.weight ?: 0.0) <= w }
        val prevR = comparable.mapNotNull { it.reps }.filter { it > 0 }.maxOrNull()
        val lighterThanEver = w != null && done.isNotEmpty() && comparable.none { (it.reps ?: 0) > 0 }
        val p = Store.profile.value
        // With no history, a set in the top half percent of lifters (above Legend) is worth a second look.
        val elite = prevW == null && Standards.covers(ex.id, p) &&
            (Standards.percentile(ex.id, Standards.oneSet(ex.id, s.copy(done = true), false), p) ?: 0.0) >= 99.5

        val highW = w != null && (w > MAX_LB || (prevW != null && w > prevW * 1.5 && w - prevW >= JUMP_LB) || (prevW == null && elite))
        val highR = r != null && (r > MAX_REPS || when {
            prevR != null -> r > maxOf(prevR * 2, prevR + 15)
            lighterThanEver -> false
            else -> r > (if (ex.type == ExType.BODYWEIGHT) 100 else 50) || elite
        })
        return when {
            highW && highR -> "${Units.weightU(w!!)} × $r reps"
            highW -> Units.weightU(w!!)
            highR -> "$r reps"
            else -> null
        }
    }

    /** Ask about [what]; [onYes] lets the set count, [onNo] unticks it. */
    fun ask(what: String, onYes: () -> Unit, onNo: () -> Unit) {
        pending = Pending("$what has been detected as unusually high. Are you sure?", onYes, onNo)
    }
}

@Composable
fun SanityOverlay() {
    val q = Sanity.pending ?: return
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f))
            // Only the buttons answer it.
            .clickable(remember { MutableInteractionSource() }, null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(24.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("⚠️", fontSize = 44.sp)
            Text("Unusually high", color = Red, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            Text(q.text, color = Color.White, fontSize = 17.sp, textAlign = TextAlign.Center, lineHeight = 23.sp,
                modifier = Modifier.padding(top = 10.dp))
            Row(Modifier.fillMaxWidth().padding(top = 22.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                // No: red and pulsing, the safe answer.
                val t = rememberInfiniteTransition(label = "no")
                val s by t.animateFloat(1f, 1.07f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "scale")
                val glow by t.animateFloat(0.2f, 0.55f, infiniteRepeatable(tween(650), RepeatMode.Reverse), label = "glow")
                Box(Modifier.weight(1f).graphicsLayer { scaleX = s; scaleY = s }, contentAlignment = Alignment.Center) {
                    Box(Modifier.fillMaxWidth().height(62.dp).clip(RoundedCornerShape(31.dp)).background(Red.copy(alpha = glow)))
                    Box(
                        Modifier.fillMaxWidth().padding(4.dp).clip(RoundedCornerShape(27.dp)).background(Red)
                            .clickable { Sanity.pending = null; q.onNo() }.padding(vertical = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) { Text("No", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold) }
                }
                Box(
                    Modifier.weight(1f).padding(4.dp).clip(RoundedCornerShape(27.dp)).background(Card2)
                        .clickable { Sanity.pending = null; q.onYes() }.padding(vertical = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("Yes", color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Medium) }
            }
            Text(
                "If this is just for fun, make sure to untick the set after, as this ruins your badge progress and rankings.",
                color = Sub, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 17.sp,
                modifier = Modifier.padding(top = 18.dp).width(280.dp),
            )
        }
    }
}
