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
 * Warm-up detector: once an exercise's last set is ticked, it looks at the whole exercise. Sets at the start that
 * are very easy next to your working sets (weight and reps together, as an estimated max) and not marked W look
 * like warm-ups, so it asks. Once per exercise per routine. Exercises whose last set was never ticked are checked
 * when you finish the routine, before it's saved.
 * Not in 1 Rep Max tests, and tests never count as your usual working sets.
 */
object Warmup {
    /** [sets]: (set index, "Set 1:  45 lbs × 10") for each set that looks like a warm-up; [apply] marks the chosen ones W. */
    class Pending(val exercise: String, val sets: List<Pair<Int, String>>, val working: String, val apply: (List<Int>) -> Unit)

    var pending by mutableStateOf<Pending?>(null)
    /** Finishing a routine: the questions still to ask, then [afterAll] (the finish itself). */
    private val queue = ArrayDeque<Pending>()
    private var afterAll: (() -> Unit)? = null

    /** The question on show was answered: the next one, or finish once they're all done. */
    fun answered() {
        pending = queue.removeFirstOrNull()
        if (pending == null) afterAll?.let { afterAll = null; it() }
    }

    /** At or below this share of your working sets' estimated max, a set looks like a warm-up. */
    private const val EASY = 0.40

    private val asked = HashSet<String>()

    private fun weighted(ex: Exercise) = (ex.type == ExType.WEIGHT || ex.type == ExType.WEIGHT_TIME) && !Standards.isFlat(ex.id)

    /** How hard a set is: its estimated max from weight and reps together (timed sets: just the weight). */
    private fun effort(ex: Exercise, s: DoneSet): Double {
        val w = s.weight ?: return 0.0
        return if (ex.type == ExType.WEIGHT) Stats.e1rm(w, s.reps ?: 1) else w
    }

    /** The sets at the start of [sets] that look like warm-ups, given your working effort elsewhere ([usual]). */
    private fun candidates(ex: Exercise, sets: List<DoneSet>, usual: Double): Pair<List<Int>, Double> {
        val working = maxOf(usual, sets.filter { it.done && !it.warmup }.maxOfOrNull { effort(ex, it) } ?: 0.0)
        if (working <= 0) return emptyList<Int>() to 0.0
        val out = mutableListOf<Int>()
        for ((j, s) in sets.withIndex()) {
            if (s.warmup || !s.done) continue
            // Warm-ups come first: the first set that isn't easy ends the search (later light sets are drop sets).
            if ((s.weight ?: 0.0) > 0 && effort(ex, s) <= working * EASY) out += j else break
        }
        return out to working
    }

    /** Your usual working effort on [ex]: the top set of the last regular routine with it (never a 1 Rep Max test). */
    private fun usual(ex: Exercise, exclude: String?): Double =
        Store.workouts.value.filter { it.end != null && !it.test && it.id != exclude }.sortedByDescending { it.start }
            .firstOrNull { o -> o.items.any { it.exerciseId == ex.id } }
            ?.items?.filter { it.exerciseId == ex.id }?.flatMap { it.sets }?.filter { it.done && !it.warmup }
            ?.maxOfOrNull { effort(ex, it) } ?: 0.0

    private fun label(ex: Exercise, working: Double) =
        if (ex.type == ExType.WEIGHT) "an estimated max of ${Units.estU(working)}" else Units.weightU(working)

    /** A routine: call after a set is ticked. Checks item [i] once its last set is ticked. */
    fun checkRoutine(c: Context, w: Workout, i: Int, ex: Exercise) {
        if (w.items.getOrNull(i)?.sets?.lastOrNull()?.done != true) return
        question(c, w, i, ex)?.let { pending = it }
    }

    /**
     * Finishing a routine: checks every exercise not checked yet (its last set was never ticked), one question each,
     * then runs [finish]. With nothing to ask, [finish] runs straight away.
     */
    fun checkAtFinish(c: Context, w: Workout, finish: () -> Unit) {
        queue.clear()
        w.items.forEachIndexed { i, item -> Store.exercise(item.exerciseId)?.let { ex -> question(c, w, i, ex)?.let { queue += it } } }
        if (queue.isEmpty()) { finish(); return }
        afterAll = finish
        pending = queue.removeFirst()
    }

    private fun question(c: Context, w: Workout, i: Int, ex: Exercise): Pending? {
        if (!weighted(ex)) return null
        val item = w.items.getOrNull(i) ?: return null
        val key = "${w.id}:$i:${ex.id}"
        if (key in asked) return null
        val (found, working) = candidates(ex, item.sets, usual(ex, w.editOf))
        asked += key
        if (found.isEmpty()) return null
        return Pending(ex.name, found.map { it to "Set ${setNumber(item.sets.map { s -> s.warmup }, it) + 1}:  ${Units.set(ex.type, item.sets[it])}" }, label(ex, working)) { chosen ->
            val a = Store.active.value ?: return@Pending
            if (a.id != w.id || a.items.getOrNull(i)?.exerciseId != ex.id) return@Pending
            chosen.forEach { n -> Workouts.updateSet(i, n) { it.copy(warmup = true, failure = false) } }
            Store.active.value?.let { Ranks.onSetUndone(c, it, ex.id) }
        }
    }

}

@Composable
fun WarmupOverlay() {
    val q = Warmup.pending ?: return
    // An unusually high set asks first.
    if (Sanity.pending != null) return
    val chosen = remember(q) { androidx.compose.runtime.mutableStateListOf<Int>().apply { addAll(q.sets.map { it.first }) } }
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
            Text(q.exercise, color = Blue, fontSize = 17.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
            val one = q.sets.size == 1
            Text(
                (if (one) "This set is" else "These sets are") + " much easier than your working sets (${q.working}). " +
                    "Were they warm-ups? Warm-up sets don't count toward your ranks, records or volume.".let { if (one) it.replace("Were they warm-ups?", "Was it a warm-up?") else it },
                color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center, lineHeight = 22.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
            // Tap a set to leave it out.
            q.sets.forEach { (n, what) ->
                val on = n in chosen
                androidx.compose.foundation.layout.Row(
                    Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Card2)
                        .clickable { if (on) chosen.remove(n) else chosen.add(n) }.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (on) "☑" else "☐", color = if (on) Orange else Sub, fontSize = 20.sp)
                    Text("  $what", color = Color.White, fontSize = 16.sp)
                }
            }
            Box(
                Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(27.dp)).background(if (chosen.isEmpty()) Card2 else Orange)
                    .clickable(enabled = chosen.isNotEmpty()) { q.apply(chosen.sorted()); Warmup.answered() }.padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text(if (one) "Yes, make it a warm-up" else "Yes, make them warm-ups", color = if (chosen.isEmpty()) Sub else Color.Black, fontSize = 18.sp, fontWeight = FontWeight.Bold) }
            Box(
                Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(27.dp)).background(Card2)
                    .clickable { Warmup.answered() }.padding(vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) { Text(if (one) "No, it's a working set" else "No, they're working sets", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium) }
        }
    }
}
