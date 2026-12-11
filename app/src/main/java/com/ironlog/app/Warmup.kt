package com.ironlog.app

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Warm-up detector: a ticked set that's much lighter than your working weight, before any heavy set of that
 * exercise, and not marked W looks like a warm-up. It asks once per exercise per routine.
 */
object Warmup {
    class Pending(val text: String, val workoutId: String, val item: Int, val set: Int, val exerciseId: String)

    var pending by mutableStateOf<Pending?>(null)

    /** At or below this share of your working weight, a set looks like a warm-up. */
    private const val LIGHT = 0.6

    /** Exercises already asked about ("routine id:item"), so it never nags. */
    private val asked = HashSet<String>()

    /** After set [n] of item [i] in [w] is ticked: ask if it looks like a warm-up. */
    fun check(w: Workout, i: Int, n: Int, ex: Exercise) {
        if (ex.type != ExType.WEIGHT && ex.type != ExType.WEIGHT_TIME) return
        val key = "${w.id}:$i"
        if (key in asked) return
        val item = w.items.getOrNull(i) ?: return
        val s = item.sets.getOrNull(n) ?: return
        val wt = s.weight?.takeIf { it > 0 } ?: return
        if (s.warmup || !s.done) return
        // Your working weight: the heaviest other set of it in this routine (planned or done), or last time's top set.
        val here = item.sets.filterIndexed { j, o -> j != n && !o.warmup }.mapNotNull { it.weight }.maxOrNull() ?: 0.0
        val last = Store.workouts.value.filter { it.end != null && it.id != w.editOf }.sortedByDescending { it.start }
            .firstOrNull { o -> o.items.any { it.exerciseId == ex.id } }
            ?.items?.filter { it.exerciseId == ex.id }?.flatMap { it.sets }?.filter { it.done && !it.warmup }
            ?.mapNotNull { it.weight }?.maxOrNull() ?: 0.0
        val working = maxOf(here, last)
        if (working <= 0 || wt > working * LIGHT) return
        // Warm-ups come first: a light set after a heavy one is a drop set or back-off set, not a warm-up.
        if (item.sets.take(n).any { !it.warmup && (it.weight ?: 0.0) > working * LIGHT }) return
        asked += key
        val what = Units.set(ex.type, s)
        pending = Pending(
            "This set ($what) is much lighter than your working weight (${Units.weightU(working)}). " +
                "Was it a warm-up? Warm-up sets don't count toward your ranks, records or volume.",
            w.id, i, n, ex.id,
        )
    }

    /** Make it a warm-up (W), exactly as choosing Warm-up set from the set number menu does. */
    fun makeWarmup(c: Context, q: Pending) {
        val a = Store.active.value ?: return
        if (a.id != q.workoutId) return
        if (a.items.getOrNull(q.item)?.exerciseId != q.exerciseId) return
        Workouts.updateSet(q.item, q.set) { it.copy(warmup = true, failure = false) }
        Store.active.value?.let { Ranks.onSetUndone(c, it, q.exerciseId) }
    }
}

@Composable
fun WarmupOverlay() {
    val q = Warmup.pending ?: return
    // An unusually high set asks first.
    if (Sanity.pending != null) return
    val context = androidx.compose.ui.platform.LocalContext.current
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f))
            .clickable(remember { MutableInteractionSource() }, null) {},
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(24.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(Card).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("🔥", fontSize = 44.sp)
            Text("Warm-up detected?", color = Orange, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
            Text(q.text, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center, lineHeight = 22.sp,
                modifier = Modifier.padding(top = 10.dp))
            Box(
                Modifier.padding(top = 22.dp).fillMaxWidth().clip(RoundedCornerShape(27.dp)).background(Orange)
                    .clickable { Warmup.pending = null; Warmup.makeWarmup(context, q) }.padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text("Yes, make it a warm-up", color = Color.Black, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Box(
                Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(27.dp)).background(Card2)
                    .clickable { Warmup.pending = null }.padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text("No, it's a working set", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium) }
        }
    }
}
