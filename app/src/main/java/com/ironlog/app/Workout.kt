package com.ironlog.app

import kotlinx.coroutines.launch

import androidx.compose.runtime.rememberCoroutineScope

import androidx.compose.ui.draw.drawBehind

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Starting, changing and finishing the workout in progress. */
object Workouts {
    /** Bumped when numbers are filled in for you, so the boxes show them. */
    var refresh by androidx.compose.runtime.mutableIntStateOf(0)
    /** [exercises]: for a freestyle workout, the exercises you picked (3 empty sets each). */
    fun start(c: Context, r: Routine?, exercises: List<String> = emptyList()) {
        val current = Store.active.value
        if (current != null) {
            // Already going: just go back to it.
            Nav.go(Route.Active)
            return
        }
        val w = Workout(
            id = Store.newId(),
            routineId = r?.id,
            name = r?.name ?: "Routine",
            start = System.currentTimeMillis(),
            items = r?.items?.map { i ->
                // Each set starts with what you did in that set last time (as shown under Previous); the routine's
                // own numbers are only used where there's no previous set.
                val prev = Stats.previous(i.exerciseId, Store.workouts.value)
                WorkoutItem(i.exerciseId, i.sets.mapIndexed { n, p ->
                    val q = prev.getOrNull(n) ?: prev.lastOrNull()
                    DoneSet(q?.weight ?: p.weight, q?.reps ?: p.reps, q?.seconds ?: p.seconds, q?.distance ?: p.distance, p.failure, false, p.warmup)
                }, i.restSec, i.note)
            } ?: exercises.map { WorkoutItem(it, List(3) { DoneSet() }, Store.profile.value.defaultRest) },
            bodyweight = Store.profile.value.bodyweight,
        )
        Store.setActive(w)
        Rest.stop(c)
        WorkoutService.start(c)
        Nav.go(Route.Active)
    }

    fun update(change: (Workout) -> Workout) {
        touched()
        val w = Store.active.value ?: return
        Store.setActive(change(w))
    }

    /** Idle this long and the time after it isn't counted in the saved duration (the first 5 minutes still are). */
    const val IDLE_MS = 5 * 60 * 1000L

    /**
     * A tap, scroll or swipe anywhere in the app (or typing): ends any idle stretch. Screen off, app in the background
     * or closed all count as idle, because only the time since your last touch matters.
     */
    fun touched(at: Long = System.currentTimeMillis()) {
        val w = Store.active.value ?: return
        val last = if (w.lastTouch > 0) w.lastTouch else w.start
        // Saved at most every 10 s (a gap that short can't be over 5 minutes).
        if (at - last < 10_000) return
        Store.setActive(settle(w, at))
    }

    /** Ends the idle stretch at [at]: any of it beyond 5 minutes is left out. (While paused nothing is counted anyway.) */
    private fun settle(w: Workout, at: Long): Workout {
        if (w.paused > 0) return w.copy(lastTouch = at)
        val last = if (w.lastTouch > 0) w.lastTouch else w.start
        return w.copy(lastTouch = at, idleMs = w.idleMs + (at - last - IDLE_MS).coerceAtLeast(0))
    }

    /** The workout's time so far, as Duration shows it: pauses and idle time beyond 5 minutes are left out. */
    fun activeMs(w: Workout, now: Long = System.currentTimeMillis()): Long {
        if (w.paused > 0) return (w.paused - w.start - w.idleMs).coerceAtLeast(0)
        val last = if (w.lastTouch > 0) w.lastTouch else w.start
        return (now - w.start - w.idleMs - (now - last - IDLE_MS).coerceAtLeast(0)).coerceAtLeast(0)
    }

    fun pause(c: Context) {
        val w = Store.active.value ?: return
        if (w.paused > 0) return
        val now = System.currentTimeMillis()
        Store.setActive(settle(w, now).copy(paused = now))
        WorkoutService.start(c)
    }

    fun resume(c: Context) {
        val w = Store.active.value ?: return
        if (w.paused == 0L) return
        val now = System.currentTimeMillis()
        Store.setActive(w.copy(idleMs = w.idleMs + (now - w.paused), paused = 0, lastTouch = now))
        WorkoutService.start(c)
    }

    /** Sets Duration to [ms] (it carries on from there, or stays paused). */
    fun setDuration(c: Context, ms: Long) {
        val w0 = Store.active.value ?: return
        val now = System.currentTimeMillis()
        val w = settle(w0, now)
        val ref = if (w.paused > 0) w.paused else now
        val target = ms.coerceAtLeast(0)
        val idle = ref - w.start - target
        // Longer than it's been: the workout started earlier.
        Store.setActive(if (idle >= 0) w.copy(idleMs = idle) else w.copy(start = ref - target, idleMs = 0))
        WorkoutService.start(c)
    }

    /** Stopwatches running in timed sets: set key -> when it started. Kept here so scrolling away doesn't stop them. */
    val timers = androidx.compose.runtime.mutableStateMapOf<String, Long>()
    /** Sets whose stopwatch has already chimed for passing last time. */
    val chimed = mutableSetOf<String>()
    /** Last time's hold for each running stopwatch (seconds), to chime when you pass it. */
    val timerTargets = HashMap<String, Int>()
    /** Ticks while a workout is open, for the stopwatches. */
    var clock by androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis())

    /**
     * A set (or, with [set] null, a whole exercise) was removed: stopwatches move with their own set rather than
     * jumping to whichever set slides into its place; the removed one's stopwatch stops.
     */
    fun shiftTimers(wid: String, item: Int, set: Int?) {
        fun parse(k: String): Triple<String, Int, Int>? {
            val p = k.split(":"); if (p.size != 3) return null
            return Triple(p[0], p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null)
        }
        fun remap(m: MutableMap<String, *>) = m.keys.toList().mapNotNull { k -> parse(k)?.let { k to it } }.filter { it.second.first == wid }
        val moves = remap(timers).mapNotNull { (k, t) ->
            val (_, i, n) = t
            val to = when {
                set == null && i == item -> null
                set == null && i > item -> "$wid:${i - 1}:$n"
                set != null && i == item && n == set -> null
                set != null && i == item && n > set -> "$wid:$i:${n - 1}"
                else -> k
            }
            Triple(k, to, timers[k])
        }
        val targets = HashMap(timerTargets)
        val wasChimed = chimed.toSet()
        moves.forEach { (k, _, _) -> timers.remove(k); timerTargets.remove(k); chimed.remove(k) }
        moves.forEach { (k, to, started) ->
            if (to != null && started != null) {
                timers[to] = started
                targets[k]?.let { timerTargets[to] = it }
                if (k in wasChimed) chimed += to
            }
        }
    }

    /** Moves exercise [from] to position [to]; running stopwatches move with their sets. */
    fun move(from: Int, to: Int) {
        val w = Store.active.value ?: return
        if (from == to || from !in w.items.indices || to !in w.items.indices) return
        fun newIndex(i: Int) = when {
            i == from -> to
            from < to && i in (from + 1)..to -> i - 1
            from > to && i in to until from -> i + 1
            else -> i
        }
        val keys = timers.keys.filter { it.startsWith("${w.id}:") }
        val moved = keys.mapNotNull { k ->
            val p = k.split(":"); val i = p.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
            val nk = "${p[0]}:${newIndex(i)}:${p[2]}"
            arrayOf(k, nk, timers[k], timerTargets[k], k in chimed)
        }
        moved.forEach { m -> val k = m[0] as String; timers.remove(k); timerTargets.remove(k); chimed.remove(k) }
        moved.forEach { m ->
            val nk = m[1] as String
            (m[2] as Long?)?.let { timers[nk] = it }
            (m[3] as Int?)?.let { timerTargets[nk] = it }
            if (m[4] as Boolean) chimed += nk
        }
        update { ww -> ww.copy(items = ww.items.toMutableList().also { it.add(to, it.removeAt(from)) }) }
        // The boxes are keyed by position: redraw them with their new exercises.
        refresh++
    }

    private val ticker = android.os.Handler(android.os.Looper.getMainLooper())
    private var ticking = false

    /**
     * Keeps checking the running stopwatches 4 times a second for as long as any is running, whatever screen you're on
     * or with the phone locked (the workout's notification keeps Loadout running), so passing last time's hold always chimes.
     */
    fun startTicker(c: Context) {
        if (ticking) return
        ticking = true
        val app = c.applicationContext
        ticker.post(object : Runnable {
            override fun run() {
                if (timers.isEmpty() || Store.active.value == null) { ticking = false; return }
                checkTimers(app, System.currentTimeMillis())
                ticker.postDelayed(this, 250)
            }
        })
    }

    /** Checks every running stopwatch: passing last time's hold plays the level-up chime, once per set. */
    fun checkTimers(c: Context, now: Long) {
        for ((k, started) in timers) {
            val target = timerTargets[k] ?: continue
            if (target > 0 && k !in chimed && (now - started) / 1000 > target) { chimed += k; Chime.play(c) }
        }
    }

    fun updateItem(i: Int, change: (WorkoutItem) -> WorkoutItem) = update { w ->
        w.copy(items = w.items.toMutableList().also { if (i in it.indices) it[i] = change(it[i]) })
    }

    fun updateSet(i: Int, n: Int, change: (DoneSet) -> DoneSet) = updateItem(i) { item ->
        item.copy(sets = item.sets.toMutableList().also { if (n in it.indices) it[n] = change(it[n]) })
    }

    fun saveNoteToRoutine(routineId: String?, exerciseId: String, note: String) {
        val r = Store.routines.value.firstOrNull { it.id == routineId } ?: return
        if (r.items.none { it.exerciseId == exerciseId }) return
        Store.saveRoutine(r.copy(items = r.items.map { if (it.exerciseId == exerciseId) it.copy(note = note) else it }))
    }

    /**
     * Opens a finished workout for editing in the workout screen. Its timer starts paused at the saved duration;
     * Finish saves the changes over the original (same date), Discard leaves the original untouched.
     */
    fun edit(c: Context, done: Workout) {
        if (Store.active.value != null) { android.widget.Toast.makeText(c, "Finish or discard the routine in progress first.", android.widget.Toast.LENGTH_LONG).show(); return }
        val now = System.currentTimeMillis()
        val dur = ((done.end ?: done.start) - done.start).coerceAtLeast(0)
        Store.setActive(done.copy(id = Store.newId(), editOf = done.id, start = now - dur, end = null, paused = now, lastTouch = now, idleMs = 0))
        Nav.go(Route.Active)
    }

    /**
     * Picks a finished workout back up (within 24 hours of finishing): the timer carries on from its saved duration (the
     * time since it ended isn't counted), and Finish saves over it with the same date. Discard leaves it as it was.
     */
    fun resume(c: Context, done: Workout) {
        if (Store.active.value != null) { android.widget.Toast.makeText(c, "Finish or discard the routine in progress first.", android.widget.Toast.LENGTH_LONG).show(); return }
        val now = System.currentTimeMillis()
        val end = done.end ?: return
        Store.setActive(done.copy(id = Store.newId(), editOf = done.id, end = null, paused = 0, lastTouch = now, idleMs = now - end))
        WorkoutService.start(c)
        Nav.go(Route.Active)
    }

    /** Ends the workout: keeps finished sets, saves it, and returns its id (null if nothing was done). */
    fun finish(c: Context): String? {
        val now = System.currentTimeMillis()
        val w = Store.active.value ?: return null
        Rest.stop(c)
        WorkoutService.stop(c)
        timers.clear(); chimed.clear()
        val kept = w.copy(
            // The saved duration is your active time, as Duration showed it: pauses and long idle stretches left out.
            end = w.start + activeMs(w, now), lastTouch = 0, idleMs = 0, paused = 0,
            items = w.items.map { it.copy(sets = it.sets.filter { s -> s.done }) }.filter { it.sets.isNotEmpty() },
        )
        Store.setActive(null)
        if (kept.items.isEmpty()) return null
        w.editOf?.let { id ->
            // An edit: same id and start date as the original, with the (possibly changed) duration.
            val orig = Store.workouts.value.firstOrNull { it.id == id }
            val start = orig?.start ?: kept.start
            Store.saveWorkout(kept.copy(id = id, start = start, end = start + activeMs(w, now), editOf = null))
            AutoSave.soon(c)
            return id
        }
        Store.saveWorkout(kept)
        // Auto-save (Settings → Backup) after every finished workout.
        AutoSave.soon(c)
        return kept.id
    }

    fun discard(c: Context) {
        // Kept in the Recycle Bin if any set was ticked (not for an edit: the original is still saved).
        Store.active.value?.takeIf { it.editOf == null }?.takeIf { w -> w.items.any { i -> i.sets.any { it.done } } }?.let { RecycleBin.discarded(it) }
        Rest.stop(c)
        WorkoutService.stop(c)
        timers.clear(); chimed.clear()
        Store.setActive(null)
    }
}

// ---------------- The workout in progress ----------------

@Composable
fun ActiveWorkoutScreen() {
    val w = Store.active.collectAsState().value
    val context = LocalContext.current
    if (w == null) { closeScreen(); return }
    val workouts by Store.workouts.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis(); Workouts.clock = now
            Workouts.checkTimers(context, now)
            delay(250)
        }
    }
    var restFor by remember { mutableStateOf<Int?>(null) }
    var confirmEnd by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var editDuration by remember { mutableStateOf(false) }

    // Hold an exercise's header for 2 seconds, then drag: every exercise shrinks to its name while you move it.
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val rowH = with(density) { 56.dp.toPx() }
    var dragFrom by remember { mutableStateOf<Int?>(null) }
    var dragY by remember { mutableStateOf(0f) }   // finger, in the list's coordinates
    var listTop by remember { mutableStateOf(0f) } // where the short list starts (scrolls while you drag near an edge)
    var boxH by remember { mutableStateOf(1f) }    // height of the list area
    val navInset = WindowInsets.navigationBars.getBottom(density).toFloat()
    var released by remember { mutableStateOf(0L) }
    fun dragTo(): Int = ((dragY - listTop) / rowH).toInt().coerceIn(0, (Store.active.value?.items?.lastIndex ?: 0).coerceAtLeast(0))
    fun dragModifier(i: Int) = Modifier.pointerInput(i, w.items.size) {
        detectDragAfterHold(
            2000,
            onDragStart = { o ->
                val top = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == i }?.offset ?: return@detectDragAfterHold
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                dragY = top + o.y
                // The held row starts under your finger; the short list never hangs past either end of the screen.
                listTop = (dragY - rowH * i - rowH / 2).coerceIn(minOf(0f, boxH - rowH * w.items.size), 0f)
                dragFrom = i
            },
            onDrag = { d -> dragY += d },
            onDragEnd = {
                dragFrom?.let { from -> Workouts.move(from, dragTo()) }
                dragFrom = null; released = System.currentTimeMillis()
            },
            onDragCancel = { dragFrom = null; released = System.currentTimeMillis() },
        )
    }

    Column(Modifier.fillMaxSize()) {
        // Top bar: calculator, reference weights, Discard, Finish (the phone's back button leaves the workout running).
        var bigMap by remember { mutableStateOf(false) }
        var calc by remember { mutableStateOf(false) }
        // The four buttons spaced evenly across the bar.
        Row(Modifier.fillMaxWidth().background(Card).statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            PausePlayButton(w.paused > 0) { if (w.paused > 0) Workouts.resume(context) else Workouts.pause(context) }
            CalculatorIcon(Modifier.clip(RoundedCornerShape(8.dp)).clickable { calc = true }.padding(horizontal = 8.dp, vertical = 6.dp))
            ReferenceButton()
            OutlinedLabel("Discard", 17.sp, Modifier.clip(RoundedCornerShape(8.dp)).background(Red).clickable { confirmDiscard = true }
                .padding(horizontal = 14.dp, vertical = 9.dp), bg = Red)
            OutlinedLabel("Finish", 17.sp, Modifier.clip(RoundedCornerShape(8.dp)).background(Blue).clickable { confirmEnd = true }
                .padding(horizontal = 18.dp, vertical = 9.dp), bg = Blue)
        }
        if (calc) Calculator { calc = false }
        if (editDuration) DurationDialog(Workouts.activeMs(w, now), { Workouts.setDuration(context, it); editDuration = false }) { editDuration = false }
        // Stats row with the live muscle map (tap it to enlarge).
        val doneSets = w.items.flatMap { it.sets }.filter { it.done }
        val load = remember(w.items) { Stats.muscleLoad(w) }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            // Tap to change it.
            val paused = w.paused > 0
            Column(Modifier.weight(1.2f).clip(RoundedCornerShape(6.dp)).clickable { editDuration = true }) {
                Text(if (paused) "Paused" else "Duration", color = if (paused) Color(0xFFFFB020) else Sub, fontSize = 13.sp)
                Text(Units.clock(Workouts.activeMs(w, now)), color = if (paused) Color(0xFFFFB020) else Blue, fontSize = 17.sp)
            }
            StatBox("Volume", "${Units.volume(Stats.volume(w))} ${Units.w}", Modifier.weight(1.3f))
            StatBox("Sets", "${doneSets.size}", Modifier.weight(0.8f))
            StatBox("Reps", "${doneSets.sumOf { it.reps ?: 0 }}", Modifier.weight(0.8f))
            Box(Modifier.size(width = 64.dp, height = 56.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black).clickable { bigMap = !bigMap }) {
                BodyMapView(load, Modifier.fillMaxSize())
            }
        }
        // Tapping the map: a bigger one in the middle of the screen, the rest dimmed behind it (tap anywhere to close).
        if (bigMap) androidx.compose.ui.window.Dialog({ bigMap = false }) {
            Box(Modifier.fillMaxWidth().height(420.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black).clickable { bigMap = false }) {
                BodyMapView(load, Modifier.fillMaxSize().padding(8.dp))
                if (load.isEmpty()) Text("Tick off a set to see the muscles you've worked", color = Sub, fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp))
            }
        }
        androidx.compose.material3.HorizontalDivider(color = Card2)
        // Lots of room at the bottom so the last sets can scroll up above the keyboard.
      Box(Modifier.weight(1f).onSizeChanged {
          // The usable height stops above the phone's navigation buttons, which are drawn over the bottom of the list.
          boxH = it.height.toFloat() - navInset
      }) {
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 400.dp)) {
            items(w.items.size) { i ->
                val item = w.items[i]
                val ex = Store.exercise(item.exerciseId)
                var menu by remember { mutableStateOf(false) }
                ExerciseHeader(ex, dragModifier(i), noClick = { dragFrom != null || System.currentTimeMillis() - released < 400 }) {
                    Box {
                        Text("•••", color = Sub, fontSize = 18.sp, modifier = Modifier.clickable { menu = true }.padding(8.dp))
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem({ Text("Replace exercise") }, {
                                menu = false
                                Nav.go(Route.Picker("Replace Exercise", false) { ids ->
                                    ids.firstOrNull()?.let { id ->
                                        // A different exercise: its stopwatches stop.
                                        Workouts.timers.keys.filter { it.startsWith("${w.id}:$i:") }.forEach { Workouts.timers.remove(it) }
                                        Workouts.updateItem(i) { it.copy(exerciseId = id) }
                                    }
                                })
                            })
                            DropdownMenuItem({ Text("Remove exercise", color = Red) }, {
                                menu = false
                                Workouts.shiftTimers(w.id, i, null)
                                Workouts.update { ww -> ww.copy(items = ww.items.toMutableList().also { it.removeAt(i) }) }
                            })
                        }
                    }
                }
                // Notes (kept with the routine, so they're there next time).
                var note by remember(w.id, i, Workouts.refresh) { mutableStateOf(item.note) }
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp).typing()) {
                    if (note.isEmpty()) Text("Add notes here...", color = Sub, fontSize = 17.sp)
                    androidx.compose.foundation.text.BasicTextField(
                        note, { t ->
                            note = t
                            Workouts.updateItem(i) { it.copy(note = t) }
                            Workouts.saveNoteToRoutine(w.routineId, item.exerciseId, t)
                        },
                        textStyle = androidx.compose.ui.text.TextStyle(color = Color(0xFFB0B0B5), fontSize = 17.sp),
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(Blue),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { RestLine(item.restSec) { restFor = i } }
                    if (ex != null) StackChip(ex, Modifier.padding(end = 16.dp))
                }
                // Developer trial: 1 Rep Max estimates and reps to failure at the weight in your F set (own line, so the
                // rest timer always fits).
                if (ex != null) DevOneRmBadge(ex.id, item.sets.lastOrNull { it.failure }?.weight, Modifier.fillMaxWidth().padding(end = 16.dp))
                if (ex != null) {
                    val prev = remember(workouts, ex.id) { Stats.previous(ex.id, workouts) }
                    val cols = columnsFor(ex.type, true)
                    // 👑 on the ticked set that set a new best (moves to a later set that beats it). Ranked (★) exercises use
                    // the number they're ranked on; others: est. 1-rep max, most reps, longest time, furthest distance,
                    // or for weight & time the heaviest weight (longer time breaks a tie).
                    val profileNow = Store.profile.collectAsState().value
                    val ranked = Standards.covers(ex.id, profileNow)
                    fun setValue(s: DoneSet): Double = when {
                        !s.done || s.warmup -> 0.0
                        ranked -> Standards.oneSet(ex.id, s, false)
                        else -> when (ex.type) {
                            ExType.WEIGHT -> Stats.e1rm(s.weight, s.reps)
                            ExType.BODYWEIGHT -> (s.reps ?: 0).toDouble()
                            ExType.TIMED -> (s.seconds ?: 0).toDouble()
                            ExType.CARDIO -> s.distance ?: 0.0
                            ExType.WEIGHT_TIME -> if ((s.seconds ?: 0) <= 0) 0.0 else (s.weight ?: 0.0) * 100_000 + (s.seconds ?: 0)
                        }
                    }
                    val bestBefore = remember(workouts, ex.id, w.id, ranked) {
                        workouts.filter { it.id != w.id && it.end != null }.flatMap { o -> o.items.filter { it.exerciseId == ex.id }.flatMap { it.sets } }
                            .maxOfOrNull(::setValue) ?: 0.0
                    }
                    val crown = run {
                        var best = bestBefore; var at = -1
                        item.sets.forEachIndexed { n, s -> val v = setValue(s); if (v > best) { best = v; at = n } }
                        at
                    }
                    // Rank up: what this set needs (reps at the typed weight, or seconds) to reach your next rank on this exercise.
                    val profile = Store.profile.value
                    // The next rank above the one on show (what a rank up pop-up starts from), so it's always one rank up.
                    val shown = Ranks.shownTierFor(w.id, ex.id)
                    val rankTarget = if (Standards.covers(ex.id, profile) && ex.type != ExType.CARDIO) remember(workouts, profile, ex.id, shown) {
                        val tier = shown ?: Ranks.all(workouts, profile)[ex.id]?.tier?.ordinal ?: -1
                        ((tier.coerceAtLeast(0) + 1) * 5.0).takeIf { it < 100 }
                    } else null
                    val rankCol = if (Standards.covers(ex.id, profile) && ex.type != ExType.CARDIO) listOf("RANK UP" to 1.1f) else emptyList()
                    // With the Rank up column, Previous gives up a little room so everything stays on one line.
                    val cols2 = if (rankCol.isEmpty()) cols else cols.map { if (it.first == "PREVIOUS") it.first to 1.8f else it }
                    TableHeader(cols2 + rankCol + ("✓" to 0.8f))
                    item.sets.forEachIndexed { n, s ->
                        ActiveSetRow(ex, i, n, s, prev.getOrNull(n) ?: prev.lastOrNull(), cols2 + rankCol, item.restSec, w.id, crown = n == crown,
                            rankUp = if (rankCol.isEmpty()) null else rankTarget ?: -1.0)
                    }
                    GreyButton("+ Add Set", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                        Workouts.updateItem(i) { it.copy(sets = it.sets + (it.sets.lastOrNull()?.copy(done = false) ?: DoneSet())) }
                    }
                }
                Spacer(16)
            }
            item {
                BigButton("+ Add Exercise", modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Nav.go(Route.Picker("Add Exercises", true) { ids ->
                        val rest = Store.profile.value.defaultRest
                        Workouts.update { ww -> ww.copy(items = ww.items + ids.map { WorkoutItem(it, List(3) { DoneSet() }, rest) }) }
                    })
                }
                BigButton("Finish Routine", Green, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) { confirmEnd = true }
                GreyButton("Discard Routine", Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), Red) { confirmDiscard = true }
            }
        }
        // While moving: every exercise as a short row with just its name; the held one follows your finger.
        // Near the top or bottom while moving: the short list scrolls (faster the closer you are to the edge).
        LaunchedEffect(dragFrom) {
            if (dragFrom == null) return@LaunchedEffect
            val edge = rowH * 1.2f
            while (true) {
                val minTop = minOf(0f, boxH - rowH * w.items.size)
                val v = when {
                    dragY < edge -> (edge - dragY) / edge * 18f
                    dragY > boxH - edge -> -(dragY - (boxH - edge)) / edge * 18f
                    else -> 0f
                }
                if (v != 0f) listTop = (listTop + v).coerceIn(minTop, 0f)
                kotlinx.coroutines.delay(16)
            }
        }
        dragFrom?.let { from ->
            val to = dragTo()
            val order = w.items.indices.toMutableList().also { if (from in it.indices) it.add(to, it.removeAt(from)) }
            Box(Modifier.matchParentSize().background(Bg)) {
                order.forEachIndexed { pos, idx ->
                    val held = idx == from
                    val y = if (held) dragY - rowH / 2 else listTop + pos * rowH
                    Row(
                        Modifier.offset { androidx.compose.ui.unit.IntOffset(0, y.toInt()) }.fillMaxWidth().height(56.dp)
                            .padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (held) Blue.copy(alpha = 0.35f) else Card).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("≡", color = Sub, fontSize = 20.sp)
                        HSpacer(12)
                        Text(Store.exercise(w.items[idx].exerciseId)?.name ?: "Missing exercise", fontSize = 16.sp,
                            fontWeight = if (held) FontWeight.Bold else FontWeight.Normal, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
        }
      }
        RestBar()
    }
    restFor?.let { i ->
        RestPicker(w.items.getOrNull(i)?.restSec ?: 90, { restFor = null }) { sec -> Workouts.updateItem(i) { it.copy(restSec = sec) }; restFor = null }
    }
    if (confirmEnd) {
        val unfinished = w.items.sumOf { it.sets.count { s -> !s.done } }
        ConfirmText(
            if (unfinished > 0) "Finish the routine? $unfinished set${if (unfinished == 1) "" else "s"} not ticked off won't be saved." else "Finish the routine and save it?",
            {
                confirmEnd = false
                val editing = w.editOf != null
                // Exercises whose last set wasn't ticked get their warm-up check now, before the routine is saved.
                Warmup.checkAtFinish(context, w) {
                    val id = Workouts.finish(context)
                    Nav.home(0)
                    if (id != null) Nav.go(if (editing) Route.WorkoutDetail(id) else Route.Summary(id))
                }
            },
            { confirmEnd = false }, "Finish",
        )
    }
    if (confirmDiscard) ConfirmText(
        if (w.editOf != null) "Stop editing? Your changes won't be saved; the routine stays as it was."
        else "Throw away this routine? It won't be saved, but if you ticked any sets it waits in the Recycle Bin (Settings) for 30 days.",
        { confirmDiscard = false; Workouts.discard(context); Nav.home(1) }, { confirmDiscard = false }, "Discard",
    )
}

@Composable
private fun ActiveSetRow(ex: Exercise, i: Int, n: Int, s: DoneSet, prev: DoneSet?, cols: List<Pair<String, Float>>, rest: Int, wid: String, crown: Boolean = false,
                         rankUp: Double? = null) {
    val context0 = LocalContext.current
    // A new weight on a ticked set means it's a different set now: it's unticked (tick it again when it's done).
    fun setWeight(v: String) {
        val nw = v.toDoubleOrNull()?.let(Units::fromShown)
        val undo = s.done && nw != null && nw != s.weight
        Workouts.updateSet(i, n) { it.copy(weight = nw, done = if (undo) false else it.done) }
        if (undo) Store.active.value?.let { Ranks.onSetUndone(context0, it, ex.id) }
    }
    // Same for time and distance: a different number unticks a ticked set.
    fun setSeconds(sec: Int?) {
        val undo = s.done && sec != null && sec != s.seconds
        Workouts.updateSet(i, n) { it.copy(seconds = sec, done = if (undo) false else it.done) }
        if (undo) Store.active.value?.let { Ranks.onSetUndone(context0, it, ex.id) }
    }
    fun setDistance(v: String) {
        val nd = v.toDoubleOrNull()?.let(Units::distFromShown)
        val undo = s.done && nd != null && nd != s.distance
        Workouts.updateSet(i, n) { it.copy(distance = nd, done = if (undo) false else it.done) }
        if (undo) Store.active.value?.let { Ranks.onSetUndone(context0, it, ex.id) }
    }
    // Same for reps: a different rep count unticks a ticked set.
    fun setReps(v: String, bodyweight: Boolean) {
        val nr = v.toIntOrNull()
        val undo = s.done && nr != null && nr != s.reps
        Workouts.updateSet(i, n) { it.copy(reps = nr, weight = if (bodyweight) null else it.weight, done = if (undo) false else it.done) }
        if (undo) Store.active.value?.let { Ranks.onSetUndone(context0, it, ex.id) }
    }
    val context = LocalContext.current
    val bg = if (s.done) Green.copy(alpha = 0.15f) else Bg
    val k = "$wid:$i:${ex.id}:$n"
    var typeMenu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(bg).padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(cols[0].second), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(8.dp)).background(Card2)
                    .clickable { typeMenu = true },
                contentAlignment = Alignment.Center,
            ) {
                val item = Store.active.value?.items?.getOrNull(i)
                SetLabel(setNumber(item?.sets?.map { it.warmup } ?: emptyList(), n).coerceAtLeast(0), s.failure, Modifier, s.warmup)
            }
            // Grip dynamometer: squeezes take turns, right then left.
            if (Standards.isFlat(ex.id)) Standards.hands(Store.active.value?.items?.getOrNull(i)?.sets.orEmpty()).getOrNull(n)?.let { right ->
                Text(if (right) "R" else "L", color = Blue, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomStart).offset(x = 33.dp, y = 2.dp))
            }
            if (crown) Text("👑", fontSize = 15.sp, modifier = Modifier.align(Alignment.TopStart).offset(x = 30.dp, y = (-6).dp))
            // Developer trial: only the last set of an exercise can be F.
            val lastSet = n == (Store.active.value?.items?.getOrNull(i)?.sets?.lastIndex ?: n)
            SetTypeMenu(typeMenu, { typeMenu = false }, s.warmup, s.failure, !Store.profile.value.dev1rm || lastSet, onDelete = {
                Workouts.shiftTimers(wid, i, n)
                Workouts.updateItem(i) { it.copy(sets = it.sets.toMutableList().also { l -> if (n in l.indices) l.removeAt(n) }) }
                Store.active.value?.let { if (s.done) Ranks.onSetUndone(context, it, ex.id) }
            }) { w, f ->
                Workouts.updateSet(i, n) { it.copy(warmup = w, failure = f) }
                // A set that's already ticked changes what counts for ranks.
                Store.active.value?.let { if (s.done) { if (w) Ranks.onSetUndone(context, it, ex.id) else Ranks.onSetDone(it, ex.id) } }
            }
        }
        // Previous: tap to copy it in.
        NameText(
            androidx.compose.ui.text.AnnotatedString(prev?.let { Units.set(ex.type, it) } ?: "-"), color = Sub, fontSize = 16.sp, maxLines = 1, minScale = 0.65f, center = true,
            modifier = Modifier.weight(cols[1].second).clickable(enabled = prev != null) {
                prev?.let { p ->
                    Workouts.updateSet(i, n) { it.copy(weight = p.weight, reps = p.reps, seconds = p.seconds, distance = p.distance) }
                    Workouts.refresh++
                }
            },
        )
        // Refreshes the boxes when numbers are filled in for you (not while you type).
        val vk = "$k:${Workouts.refresh}:${s.done}"
        // A running stopwatch counts up from 0:00 inside the time box.
        val tk = "$wid:$i:$n"
        val running = Workouts.timers[tk]?.let { Units.time(((Workouts.clock - it) / 1000).toInt().coerceAtLeast(0)) }
        when (ex.type) {
            ExType.BODYWEIGHT -> NumField(s.reps?.toString() ?: "", prev?.reps?.toString() ?: if (s.failure) "max" else "0", "$vk:r",
                Modifier.weight(cols[2].second).padding(end = 6.dp), KeyboardType.Number, outlined = true, clearOnFocus = true) { v ->
                setReps(v, bodyweight = true)
            }
            ExType.WEIGHT -> {
                NumField(Units.weight(s.weight).takeIf { s.weight != null } ?: "", prev?.weight?.let { Units.weight(it) } ?: "0", "$vk:w",
                    Modifier.weight(cols[2].second).padding(end = 6.dp), outlined = true, clearOnFocus = true) { v -> setWeight(v) }
                NumField(s.reps?.toString() ?: "", prev?.reps?.toString() ?: if (s.failure) "max" else "0", "$vk:r",
                    Modifier.weight(cols[3].second).padding(end = 6.dp), KeyboardType.Number, outlined = true, clearOnFocus = true) { v ->
                    setReps(v, bodyweight = false)
                }
            }
            ExType.TIMED -> {
                Row(Modifier.weight(cols[2].second), verticalAlignment = Alignment.CenterVertically) {
                    NumField(Units.time(s.seconds), prev?.seconds?.let { Units.time(it) } ?: "0:30", "$vk:t",
                        Modifier.weight(1f).padding(end = 6.dp), outlined = true, time = true, running = running) { v ->
                        setSeconds(Units.parseTime(v))
                    }
                    Stopwatch(tk, prev?.seconds) { sec -> setSeconds(sec); Workouts.refresh++ }
                }
            }
            ExType.WEIGHT_TIME -> {
                NumField(Units.weight(s.weight).takeIf { s.weight != null } ?: "", prev?.weight?.let { Units.weight(it) } ?: "0", "$vk:w",
                    Modifier.weight(cols[2].second).padding(end = 6.dp), outlined = true) { v -> setWeight(v) }
                Row(Modifier.weight(cols[3].second), verticalAlignment = Alignment.CenterVertically) {
                    NumField(Units.time(s.seconds), prev?.seconds?.let { Units.time(it) } ?: "0:30", "$vk:t",
                        Modifier.weight(1f).padding(end = 6.dp), outlined = true, time = true, running = running) { v ->
                        setSeconds(Units.parseTime(v))
                    }
                    Stopwatch(tk, prev?.seconds) { sec -> setSeconds(sec); Workouts.refresh++ }
                }
            }
            ExType.CARDIO -> {
                NumField(Units.distance(s.distance), prev?.distance?.let { Units.distance(it) } ?: "0", "$vk:d",
                    Modifier.weight(cols[2].second).padding(end = 6.dp), outlined = true) { v ->
                    setDistance(v)
                }
                NumField(Units.time(s.seconds), prev?.seconds?.let { Units.time(it) } ?: "0:00", "$vk:t",
                    Modifier.weight(cols[3].second).padding(end = 6.dp), outlined = true, time = true) { v ->
                    setSeconds(Units.parseTime(v))
                }
            }
        }
        if (rankUp != null) {
            val need = remember(s.weight, prev?.weight, rankUp, ex.id) { rankUpNeed(ex, s, prev, rankUp) }
            Text(need, Modifier.weight(cols.last().second), color = Sub, fontSize = 16.sp,
                textAlign = TextAlign.Center, maxLines = 1)
        }
        // Finishing a set sends a small green ring out from the ✓.
        val ring = remember { androidx.compose.animation.core.Animatable(0f) }
        val ringScope = rememberCoroutineScope()
        val setHaptic = androidx.compose.ui.platform.LocalHapticFeedback.current
        Box(
            Modifier.weight(0.8f).drawBehind {
                val b = ring.value
                if (b > 0f && b < 1f) drawCircle(Green.copy(alpha = 1f - b), radius = size.minDimension / 2 * (1f + b * 1.8f),
                    center = androidx.compose.ui.geometry.Offset(size.width / 2, size.height / 2),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx() * (1.5f - b)))
            }.clip(RoundedCornerShape(10.dp)).background(if (s.done) Green else Card2)
                .clickable(
                    onClick = {
                        if (!s.done) {
                            // Empty boxes take the greyed-out numbers (last time's).
                            Workouts.updateSet(i, n) {
                                it.copy(
                                    weight = it.weight ?: prev?.weight,
                                    reps = it.reps ?: prev?.reps,
                                    seconds = it.seconds ?: prev?.seconds,
                                    distance = it.distance ?: prev?.distance,
                                    done = true,
                                )
                            }
                            // Paused and you finished a set: you forgot to unpause, so it carries on.
                            Workouts.resume(context)
                            // A weight or rep count far above normal asks first; ranks and badges wait for the answer.
                            val ticked = Store.active.value?.items?.getOrNull(i)?.sets?.getOrNull(n)
                            val others = Store.active.value?.items.orEmpty().filter { it.exerciseId == ex.id }
                                .flatMap { it.sets }.filter { it !== ticked && it.done }
                            val odd = ticked?.let { Sanity.check(ex, it, others) }
                            if (odd != null) Sanity.ask(odd,
                                onYes = { Store.active.value?.let { Ranks.onSetDone(it, ex.id); Warmup.checkRoutine(context, it, i, ex) } },
                                onNo = {
                                    if (Store.active.value?.id == wid) Workouts.updateSet(i, n) { it.copy(done = false) }
                                    Rest.stop(context)
                                })
                            else Store.active.value?.let { Ranks.onSetDone(it, ex.id); Warmup.checkRoutine(context, it, i, ex) }
                            // Two quick thuds, like a 1 Rep Max set.
                            ringScope.launch {
                                setHaptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                kotlinx.coroutines.delay(70)
                                setHaptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            }
                            if (extraAnims()) ringScope.launch {
                                ring.snapTo(0f); ring.animateTo(1f, androidx.compose.animation.core.tween(480, easing = androidx.compose.animation.core.FastOutSlowInEasing))
                            }
                            if (rest > 0) Rest.start(context, rest) else Rest.stop(context)
                        } else {
                            Workouts.updateSet(i, n) { it.copy(done = false) }
                            Store.active.value?.let { Ranks.onSetUndone(context, it, ex.id) }
                        }
                    },
                )
                .padding(vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) { if (s.done) OutlinedLabel("✓", 18.sp, bg = Green) else Text("✓", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp) }
    }
}

/**
 * Start/stop for a timed hold: ▶ starts the count (shown in the time box), ■ stops it and keeps the time. Passing
 * [previous] (last time's hold, seconds) plays the level-up chime once.
 */
@Composable
private fun Stopwatch(key: String, previous: Int?, onStop: (Int) -> Unit) {
    val started = Workouts.timers[key]
    val context = LocalContext.current
    Text(
        if (started != null) "■" else "▶",
        color = if (started != null) Red else Blue, fontWeight = FontWeight.Bold, fontSize = 18.sp,
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable {
            val now = System.currentTimeMillis()
            if (started != null) {
                Workouts.timers.remove(key); Workouts.timerTargets.remove(key)
                onStop(((now - started) / 1000).toInt())
            } else {
                Workouts.chimed.remove(key)
                Workouts.timerTargets[key] = previous ?: 0
                Workouts.timers[key] = now
                Workouts.clock = now
                Workouts.startTicker(context)
            }
        }.padding(horizontal = 6.dp, vertical = 4.dp),
    )
}

/** The rest countdown along the bottom while a rest is running. */
@Composable
private fun RestBar() {
    val context = LocalContext.current
    val endsAt by Rest.endsAt.collectAsState()
    val total by Rest.total.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endsAt) { while (endsAt > 0) { now = System.currentTimeMillis(); delay(200) } }
    if (endsAt <= 0) return
    val left = ((endsAt - now) / 1000).coerceAtLeast(0)
    if (endsAt - now <= 0) { LaunchedEffect(endsAt) { Rest.finished() }; return }
    Column(Modifier.fillMaxWidth().background(Card2).navigationBarsPadding()) {
        Box(Modifier.fillMaxWidth().height(4.dp)) {
            Box(Modifier.fillMaxWidth(((endsAt - now) / (total * 1000f)).coerceIn(0f, 1f)).fillMaxHeight().background(Blue))
        }
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            GreyButton("-15", Modifier.weight(1f)) { Rest.add(context, -15) }
            Text(Units.time(left.toInt()), fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, modifier = Modifier.weight(1.4f))
            GreyButton("+15", Modifier.weight(1f)) { Rest.add(context, 15) }
            HSpacer(8)
            BigButton("Skip", modifier = Modifier.weight(1f)) { Rest.stop(context) }
        }
    }
}

// ---------------- After the workout ----------------

@Composable
fun SummaryScreen(id: String) {
    val w = Store.workouts.collectAsState().value.firstOrNull { it.id == id } ?: return closeScreen()
    val history by Store.workouts.collectAsState()
    val profile by Store.profile.collectAsState()
    val context = LocalContext.current
    val cheer = androidx.compose.runtime.saveable.rememberSaveable(id) { Cheers.pick(context) }
    val changes = remember(id, history) { Stats.changes(w, history) }
    Column(Modifier.fillMaxSize()) {
        TopBar("Summary", back = false, action = "Done", lead = "Share", onLead = { Nav.go(Route.ShareWorkout(id)) }) { Nav.home(0) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(cheer, fontSize = 28.sp, fontWeight = FontWeight.Bold, lineHeight = 34.sp)
            Text("${w.name} · ${Units.date(w.start)}", color = Sub)
            FeelPanel(w)
            WorkoutStats(w)
            WorkoutHeatmap(w)
            MuscleBreakdown(w)
            // Compared with last time (best set each time); first-time exercises aren't shown.
            val (up, down, compared) = changes
            if (compared) {
                ChangePanel("What improved", up, "Nothing beat last time today – it happens. Next time.")
                ChangePanel("What got worse", down, "Nothing dropped since last time. 👌")
            }
            RankChanges(w, history, profile)
            BadgesEarned(w)
            BigButton("Done") { Nav.home(0) }
            Spacer(24)
        }
    }
}

/** Duration, volume and sets in one box. */
@Composable
fun WorkoutStats(w: Workout) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(16.dp)) {
        StatBox("Duration", Units.duration((w.end ?: w.start) - w.start), Modifier.weight(1f))
        StatBox("Volume", "${Units.volume(Stats.volume(w))} ${Units.w}", Modifier.weight(1f))
        StatBox("Sets", "${w.doneSets}", Modifier.weight(1f))
    }
}

/** What improved / what got worse since last time: one card per exercise, each line "was → now". */
@Composable
private fun ChangePanel(title: String, lines: List<Stats.Change>, empty: String) {
    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold)
    if (lines.isEmpty()) Text(empty, color = Sub)
    lines.groupBy { it.exercise }.forEach { (name, ls) ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Card).padding(12.dp)) {
            Text(name, color = Blue, fontWeight = FontWeight.Medium)
            ls.forEach { c ->
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    append("${c.label}: ${c.was} ")
                    withStyle(androidx.compose.ui.text.SpanStyle(color = if (c.up) Green else Red, fontWeight = FontWeight.Bold)) { append("→") }
                    append(" ${c.now}")
                }, modifier = Modifier.padding(top = 2.dp))
            }
        }
    }
}

/** Only ranks this workout changed: "old → new" (green arrow up, red down), or "New" for a first rank. */
@Composable
private fun RankChanges(w: Workout, history: List<Workout>, profile: Profile) {
    val ranked = w.items.map { it.exerciseId }.distinct().filter { Standards.covers(it, profile) }
    if (ranked.isEmpty()) return
    if (profile.bodyweight == null) {
        Text("Your ranks", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text("Add your body weight (and age) in Settings to see how you rank against other lifters.", color = Sub)
        GreyButton("Open Profile") { Nav.home(2) }
        return
    }
    // Each row: the exercise (null = your overall rank, always listed first), its rank before and after.
    val rows = remember(w.id, history, profile) {
        val before = Ranks.all(history.filter { it.id != w.id && it.start < w.start }, profile)
        val after = Ranks.all(history.filter { it.id == w.id || it.start < w.start }, profile)
        val ob = Ranks.overallOf(before, profile)?.let { Tier.of(it) }
        val oa = Ranks.overallOf(after, profile)?.let { Tier.of(it) }
        val overall = if (oa != null && ob != null && oa != ob) listOf(Triple(null as Exercise?, ob, oa)) else emptyList()
        overall + ranked.mapNotNull { id ->
            val a = after[id] ?: return@mapNotNull null
            val b = before[id]
            if (b != null && b.tier == a.tier) null else Triple(a.exercise as Exercise?, b?.tier, a.tier)
        }
    }
    if (rows.isEmpty()) return
    Text("Rank changes", fontSize = 20.sp, fontWeight = FontWeight.Bold)
    rows.forEach { (e, from, to) ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Card).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RankBadge(to, 44.dp)
            HSpacer(12)
            Column(Modifier.weight(1f)) {
                if (e == null) Text("Overall rank", color = Color.White, fontWeight = FontWeight.Bold)
                else NameText(starredName(e), color = Blue, fontWeight = FontWeight.Medium)
                Text(androidx.compose.ui.text.buildAnnotatedString {
                    if (from == null) {
                        append("New: ")
                        withStyle(androidx.compose.ui.text.SpanStyle(color = Color(to.color), fontWeight = FontWeight.Bold)) { append(to.label) }
                    } else {
                        withStyle(androidx.compose.ui.text.SpanStyle(color = Color(from.color), fontWeight = FontWeight.Bold)) { append(from.label) }
                        withStyle(androidx.compose.ui.text.SpanStyle(color = if (to.ordinal > from.ordinal) Green else Red, fontWeight = FontWeight.Bold)) { append("  →  ") }
                        withStyle(androidx.compose.ui.text.SpanStyle(color = Color(to.color), fontWeight = FontWeight.Bold)) { append(to.label) }
                    }
                })
            }
        }
    }
}

/** Every individual muscle's share of the workout (adds up to 100%), each exercise counting the same. */
@Composable
fun MuscleBreakdown(w: Workout) {
    val shares = remember(w.id, w.items) { Stats.muscleShares(w) }
    if (shares.isEmpty()) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(14.dp)) {
        Text("Muscle breakdown", fontWeight = FontWeight.Bold)
        val top = shares.first().second.coerceAtLeast(1)
        shares.forEach { (m, pct) ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(Muscles.label(m), Modifier.weight(1f), fontSize = 14.sp)
                Box(Modifier.size(width = 70.dp, height = 8.dp).clip(RoundedCornerShape(4.dp)).background(Card2)) {
                    Box(Modifier.fillMaxWidth(pct.toFloat() / top).fillMaxHeight().background(Color(BodyMap.heat(pct.toFloat() / top))))
                }
                Text("$pct%", Modifier.size(width = 48.dp, height = 20.dp), textAlign = TextAlign.End, fontSize = 14.sp)
            }
        }
        Text("Each muscle's share of the whole routine. Every exercise counts the same, however many sets.",
            color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
    }
}

/** Each muscle group's share of the workout, biggest first, with bars (for the share picture). */
@Composable
fun GroupBreakdown(w: Workout) {
    val shares = remember(w.id, w.items) { Stats.groupShares(w) }
    if (shares.isEmpty()) return
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(14.dp)) {
        Text("Muscles worked", fontWeight = FontWeight.Bold, fontSize = 18.sp)
        val top = shares.first().second.coerceAtLeast(1)
        shares.forEach { (g, pct) ->
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(titleCase(g), Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                Box(Modifier.size(width = 110.dp, height = 10.dp).clip(RoundedCornerShape(5.dp)).background(Card2)) {
                    Box(Modifier.fillMaxWidth(pct.toFloat() / top).fillMaxHeight().background(Color(BodyMap.heat(pct.toFloat() / top))))
                }
                Text("$pct%", Modifier.size(width = 52.dp, height = 22.dp), textAlign = TextAlign.End, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
        Text("Each muscle group's share of this routine's sets.", color = Sub, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
    }
}

@Composable
fun WorkoutHeatmap(w: Workout) = Heatmap(remember(w.id, w.end, w.items) { Stats.muscleLoad(w) }, "Muscles worked")

/** Front and back body picture shaded by how hard each muscle worked, with a key. */
@Composable
fun Heatmap(load: Map<String, Float>, title: String) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.Black).padding(12.dp)) {
        Text(title, color = Color.White, fontWeight = FontWeight.Bold)
        BodyMapView(load, Modifier.fillMaxWidth().height(340.dp))
        HeatKey()
    }
}

/** The colour key under a muscle-work heatmap: not worked → hardest. */
@Composable
fun HeatKey(modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = modifier.fillMaxWidth().padding(top = 6.dp)) {
        Text("Not worked", color = Sub, fontSize = 12.sp)
        HSpacer(6)
        (0..8).forEach { i ->
            Box(Modifier.height(12.dp).fillMaxWidth(0.035f).background(Color(BodyMap.heat(i / 8f))))
        }
        HSpacer(6)
        Text("Hardest", color = Sub, fontSize = 12.sp)
    }
}

/** The workout's pause / carry on button (top left). */
@Composable
fun PausePlayButton(paused: Boolean, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp)) {
        androidx.compose.foundation.Canvas(Modifier.size(22.dp)) {
            val c = if (paused) Color(0xFFFFB020) else Color.White
            if (paused) {
                // Play: a triangle.
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(size.width * 0.2f, size.height * 0.08f); lineTo(size.width * 0.92f, size.height / 2); lineTo(size.width * 0.2f, size.height * 0.92f); close()
                }
                drawPath(p, c)
            } else {
                // Pause: two bars.
                val bw = size.width * 0.26f
                drawRoundRect(c, androidx.compose.ui.geometry.Offset(size.width * 0.14f, size.height * 0.08f), androidx.compose.ui.geometry.Size(bw, size.height * 0.84f), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
                drawRoundRect(c, androidx.compose.ui.geometry.Offset(size.width * 0.60f, size.height * 0.08f), androidx.compose.ui.geometry.Size(bw, size.height * 0.84f), androidx.compose.ui.geometry.CornerRadius(2.dp.toPx()))
            }
        }
    }
}

/** Change the workout's duration: hours, minutes and seconds. */
@Composable
fun DurationDialog(ms: Long, onSet: (Long) -> Unit, onDismiss: () -> Unit) {
    val total = ms / 1000
    var h by remember { mutableStateOf((total / 3600).toString()) }
    var m by remember { mutableStateOf((total / 60 % 60).toString()) }
    var s by remember { mutableStateOf((total % 60).toString()) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Duration") },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                @Composable
                fun box(v: String, label: String, set: (String) -> Unit) = Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    androidx.compose.material3.OutlinedTextField(v, { t -> set(t.filter { it.isDigit() }.take(3)) }, singleLine = true,
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 20.sp, textAlign = TextAlign.Center, color = Color.White))
                    Text(label, color = Sub, fontSize = 12.sp)
                }
                box(h, "hours") { h = it }
                Text(":", fontSize = 22.sp, modifier = Modifier.padding(horizontal = 4.dp))
                box(m, "minutes") { m = it }
                Text(":", fontSize = 22.sp, modifier = Modifier.padding(horizontal = 4.dp))
                box(s, "seconds") { s = it }
            }
        },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                onSet(((h.toLongOrNull() ?: 0) * 3600 + (m.toLongOrNull() ?: 0) * 60 + (s.toLongOrNull() ?: 0)) * 1000)
            }) { Text("Set", color = Blue) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = onDismiss) { Text("Cancel", color = Sub) } },
    )
}

/** How you felt about a workout: 1–5 stars, tap to set (tap the same star again to clear). */
@Composable
fun FeelPanel(w: Workout, editable: Boolean = true) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Card).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("How did you feel?", color = Sub, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            for (n in 1..5) {
                Text(
                    "★", fontSize = 34.sp, color = if (n <= w.rating) Color(0xFFFFC107) else Color(0xFF48484A),
                    modifier = Modifier.clip(RoundedCornerShape(6.dp))
                        .clickable(enabled = editable) { Store.saveWorkout(w.copy(rating = if (w.rating == n) 0 else n)) }.padding(horizontal = 4.dp),
                )
            }
            HSpacer(8)
            Text(FEELS.getOrElse(w.rating) { "" }, color = if (w.rating > 0) Color.White else Sub, fontSize = 15.sp)
        }
    }
}

private val FEELS = listOf("Not rated", "Felt awful", "Felt bad", "Felt okay", "Felt good", "Felt great")

/**
 * Hold still for [holdMs], then drag. Moving or lifting before then lets the touch through (scrolling, tapping).
 * [onDrag] gets the vertical movement.
 */
suspend fun androidx.compose.ui.input.pointer.PointerInputScope.detectDragAfterHold(
    holdMs: Long, onDragStart: (androidx.compose.ui.geometry.Offset) -> Unit, onDrag: (Float) -> Unit,
    onDragEnd: () -> Unit, onDragCancel: () -> Unit,
) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    // A steady hold may wobble a little: allow about 3x the usual touch slop (~24 dp) before it counts as a scroll.
    val slop = viewConfiguration.touchSlop * 3
    // True when the finger lifted or moved away first; null when the hold time ran out (a hold).
    val gaveUp = withTimeoutOrNull(holdMs) {
        var stop = false
        while (!stop) {
            // Seen before the header's own tap handling (Initial pass), so a tap target under the finger can't cancel it.
            val c = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
            stop = c == null || !c.pressed || (c.position - down.position).getDistance() > slop
        }
        true
    }
    if (gaveUp != null) return@awaitEachGesture
    onDragStart(down.position)
    val ok = drag(down.id) { c ->
        val d = c.position - c.previousPosition
        c.consume(); onDrag(d.y)
    }
    if (ok) onDragEnd() else onDragCancel()
}

/**
 * Rank up: the fewest reps (or seconds) at this set's weight (the typed one, else last time's) that reach [target]
 * percentile on this exercise, worked out the same way your rank is. "max" at the top rank, "–" if no number of reps
 * at that weight is enough (the app counts at most this exercise's rep cap).
 */
fun rankUpNeed(ex: Exercise, s: DoneSet, prev: DoneSet?, target: Double): String {
    if (target < 0) return "max"
    val p = Store.profile.value
    val w = s.weight ?: prev?.weight
    fun pct(set: DoneSet) = Standards.percentile(ex.id, Standards.oneSet(ex.id, set.copy(done = true, warmup = false), false), p) ?: 0.0
    // Grip dynamometer: the squeeze needed (in your units).
    if (Standards.isFlat(ex.id)) return (1..400).firstOrNull { Standards.percentile(ex.id, it.toDouble(), p)?.let { v -> v >= target } == true }
        ?.let { Units.weight(it.toDouble()) } ?: "N/A"
    return when (ex.type) {
        ExType.WEIGHT -> if (w == null) "N/A" else (1..30).firstOrNull { pct(DoneSet(weight = w, reps = it)) >= target }?.toString() ?: "N/A"
        ExType.BODYWEIGHT -> (1..300).firstOrNull { pct(DoneSet(weight = s.weight, reps = it)) >= target }?.toString() ?: "N/A"
        ExType.TIMED -> (1..1800).firstOrNull { pct(DoneSet(seconds = it)) >= target }?.let { Units.time(it) } ?: "N/A"
        ExType.WEIGHT_TIME -> if (w == null) "N/A" else (1..1800).firstOrNull { pct(DoneSet(weight = w, seconds = it)) >= target }?.let { Units.time(it) } ?: "N/A"
        ExType.CARDIO -> ""
    }
}
