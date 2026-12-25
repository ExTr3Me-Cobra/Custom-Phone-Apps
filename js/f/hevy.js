// Imports a workout history CSV exported from Hevy (Settings → Export data), as HevyImport.kt does. Workouts are added
// (ones already here are skipped); you match each Hevy exercise to a Loadout one, or it becomes one of your own exercises.
import { DB, exercise } from '../core.js';
import { A, S, act, api, applyBackup, back, choose, depth, esc, fileJson, go, listed, on, plural, put, redraw, reindex, setFileJson, sheet, toast, top, topBar } from '../ui.js';

/** Hevy exercise -> Loadout exercise name. Only shown as a hint: you confirm every match. */
const MAP = {
  'Bench Press (Barbell)': 'Barbell Bench Press - Medium Grip', 'Bicep Curl (Dumbbell)': 'Dumbbell Bicep Curl', 'Hammer Curl (Dumbbell)': 'Hammer Curls', 'Pull Up': 'Pullups',
  'Hip Thrust (Barbell)': 'Barbell Hip Thrust', 'Leg Extension (Machine)': 'Leg Extensions', 'Lying Leg Curl (Machine)': 'Lying Leg Curls', 'Seated Leg Curl (Machine)': 'Seated Leg Curl',
  'Lateral Raise (Band)': 'Lateral Raise - With Bands', 'Chest Fly (Band)': 'Cross Over - With Bands', 'External Shoulder Rotation (Cable)': 'External Rotation with Cable',
  'Seated Clamshell': 'Clamshell', 'Reverse Crunch': 'Reverse Crunch', 'Triceps Rope Pushdown': 'Triceps Pushdown - Rope Attachment', '90-Degree External Rotation (Cable)': 'Cable External Rotation at 90°',
  'Triceps Pushdown': 'Triceps Pushdown', 'Kneeling Hip Flexor Stretch': 'Kneeling Hip Flexor Stretch', 'Plank': 'Plank', 'Doorway Pec Stretch': 'Doorway Pec Stretch',
  'Seated Forward Fold': 'Seated Floor Hamstring Stretch', 'Ab Wheel': 'Ab Wheel Rollout', 'Seated Wrist Curl (Barbell)': 'Seated Palm-Up Barbell Wrist Curl',
  'Seated Wrist Extension (Barbell)': 'Seated Palms-Down Barbell Wrist Curl', 'Triceps Extension (Dumbbell)': 'Standing Dumbbell Triceps Extension', 'Chest Supported Reverse Fly (Dumbbell)': 'Reverse Flyes',
  'Reverse Curl (Dumbbell)': 'Standing Dumbbell Reverse Curl', 'Lat Pulldown (Cable)': 'Medium-Grip Lat Pulldown', 'Glute Bridge': 'Glute Bridge', 'Seated Cable Row - Bar Wide Grip': 'Seated Cable Rows',
  'External Shoulder Rotation (Band)': 'External Rotation with Band', 'Dead Hang': 'Dead Hang', 'Full Can Raises': 'Full Can Scaption', 'Seated Incline Hammer Curl (Dumbbell)': 'Incline Hammer Curls',
  'Standing Calf Raise (Dumbbell)': 'Standing Dumbbell Calf Raise', 'Lateral Raise (Dumbbell)': 'Side Lateral Raise', 'Cable Crunch': 'Cable Crunch', 'Squat (Band)': 'Squats - With Bands',
  'Squat (Bodyweight)': 'Bodyweight Squat', 'Chin Up': 'Chin-Up', 'Low Row (Suspension)': 'Suspended Row', 'Push Up': 'Pushups', 'Push Up Plus': 'Push-Up Plus',
  'Preacher Curl (Dumbbell)': 'Two-Arm Dumbbell Preacher Curl', 'Sit Up': 'Sit-Up', 'Squat (Barbell)': 'Barbell Squat', 'Deadlift (Barbell)': 'Barbell Deadlift', 'Overhead Press (Barbell)': 'Standing Military Press',
  'Bent Over Row (Barbell)': 'Bent Over Barbell Row', 'Incline Bench Press (Barbell)': 'Barbell Incline Bench Press - Medium Grip', 'Bench Press (Dumbbell)': 'Dumbbell Bench Press',
  'Incline Bench Press (Dumbbell)': 'Incline Dumbbell Press', 'Shoulder Press (Dumbbell)': 'Dumbbell Shoulder Press', 'Romanian Deadlift (Barbell)': 'Romanian Deadlift', 'Leg Press (Machine)': 'Leg Press',
  'Seated Cable Row - V Grip (Cable)': 'Seated Cable Rows', 'Dumbbell Row': 'One-Arm Dumbbell Row', 'Bicep Curl (Barbell)': 'Barbell Curl', 'Skullcrusher (Barbell)': 'Lying Triceps Press',
  'Shrug (Dumbbell)': 'Dumbbell Shrug', 'Shrug (Barbell)': 'Barbell Shrug', 'Face Pull': 'Face Pull', 'Lunge (Dumbbell)': 'Dumbbell Lunges', 'Goblet Squat': 'Goblet Squat',
  'Standing Calf Raise (Machine)': 'Standing Calf Raises', 'Seated Calf Raise': 'Seated Calf Raise', 'Hanging Leg Raise': 'Hanging Leg Raise', 'Chest Dip': 'Dips - Chest Version',
  'Triceps Dip': 'Dips - Triceps Version', 'Front Squat': 'Front Barbell Squat',
};
/** Hevy exercises with no Loadout match: your own exercise [based on, equipment, logged as]. */
const CUSTOM = {
  'Hammer Curl (Band)': ['Hammer Curls', 'Bands', 'WEIGHT'], 'Kneeling Pulldown (band)': ['Medium-Grip Lat Pulldown', 'Bands', 'WEIGHT'],
  'Supine Barbell Serratus Punch': ['Serratus Punch (Dumbbell, Lying)', 'Barbell', 'WEIGHT'], 'Triceps Extension (Suspension)': ['Body Tricep Press', 'Other', 'BODYWEIGHT'],
};
/** Choice meaning "don't import this exercise". */
const SKIP = '-';
const KG = 0.45359237, KM = 1.609344;

/** CSV with quoted fields (commas, quotes and line breaks inside quotes). */
export function parseCsv(text) {
  const rows = []; let row = [], f = '', quoted = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (quoted) { if (ch === '"') { if (text[i + 1] === '"') { f += '"'; i++; } else quoted = false; } else f += ch; }
    else if (ch === '"') quoted = true;
    else if (ch === ',') { row.push(f); f = ''; }
    else if (ch === '\n') { row.push(f); f = ''; rows.push(row); row = []; }
    else if (ch !== '\r') f += ch;
  }
  if (f || row.length) { row.push(f); rows.push(row); }
  return rows;
}
const MONTHS = ['jan', 'feb', 'mar', 'apr', 'may', 'jun', 'jul', 'aug', 'sep', 'oct', 'nov', 'dec'];
/** Hevy's "12 Oct 2026, 20:12" (or 2026-10-12 20:12:00) -> "2026-10-12T20:12", read in the phone's time zone. */
export function localTime(s) {
  const t = (s ?? '').trim(), p = n => String(n).padStart(2, '0');
  let m = t.match(/^(\d{1,2}) ([A-Za-z]{3}) (\d{4}),? (\d{2}):(\d{2})$/);
  if (m) { const mo = MONTHS.indexOf(m[2].toLowerCase()); return mo < 0 ? null : `${m[3]}-${p(mo + 1)}-${p(m[1])}T${m[4]}:${m[5]}`; }
  m = t.match(/^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(:\d{2})?$/);
  return m ? `${m[1]}-${m[2]}-${m[3]}T${m[4]}:${m[5]}` : null;
}
export const looksLikeHevy = text => { const head = text.replace(/^\uFEFF/, '').split('\n')[0]; return head.includes('exercise_title') && head.includes('start_time'); };
const customId = hevy => 'custom_hevy_' + hevy.replace(/[^A-Za-z0-9]+/g, '_').replace(/^_+|_+$/g, '');
const routineId = name => 'hevy_routine_' + name.toLowerCase().replace(/[^a-z0-9]+/g, '_').replace(/^_+|_+$/g, '');
const library = () => new Map(listed().map(e => [e.n.toLowerCase(), e]));
const guessType = (w, t, r, d) => w && t && !r ? 'WEIGHT_TIME' : w ? 'WEIGHT' : t && !r ? 'TIMED' : d ? 'CARDIO' : 'BODYWEIGHT';

// The file waiting on the matching screen, your choices (Hevy name -> exercise id, '' = new exercise of your own, SKIP),
// the workout names ticked to become routines, and the exercises made here (deleted again if you leave without importing).
let plan = null, choices = {}, picks = {}, typeGuess = {}, createdNow = new Set(), busy = false;

/** A new exercise of your own for a Hevy exercise: no picture or directions; muscles only where a close base is known. */
function buildCustom(hevy, type) {
  const c = CUSTOM[hevy], base = c && library().get(c[0].toLowerCase());
  return { i: customId(hevy), n: hevy.replace('(band)', '(Band)'), e: c?.[1] ?? 'Other', t: c?.[2] ?? type, p: base?.p ?? [], s: base?.s ?? [], c: base?.c ?? 'strength', h: [],
    w: base?.w ?? [], x: 0, m: base?.m ?? {}, r: [] };
}
function saveCustom(e) { DB.custom = [...DB.custom.filter(x => x.i !== e.i), e]; reindex(); return put('custom'); }
function createCustom(hevy) {
  const id = customId(hevy);
  if (!exercise(id)) { saveCustom(buildCustom(hevy, typeGuess[hevy] ?? 'WEIGHT')); createdNow.add(id); }
  return id;
}
/** Deletes exercises made here that aren't used anywhere ([keep]: ones chosen for the import). */
function discardCreated(keep = []) {
  const used = new Set([...DB.workouts, ...DB.routines].flatMap(w => w.items.map(i => i.ex)).concat(keep)), drop = [...createdNow].filter(id => !used.has(id));
  createdNow = new Set();
  if (drop.length) { DB.custom = DB.custom.filter(e => !drop.includes(e.i)); reindex(); put('custom'); }
}

/** Reads the file and lists its exercises, most used first. Every exercise gets matched by you; only earlier choices are filled in. */
export function prepare(text) {
  const rows = parseCsv(text.replace(/^\uFEFF/, ''));
  if (rows.length < 2) throw new Error('Empty file');
  const head = rows[0], cEx = head.indexOf('exercise_title');
  if (cEx < 0) throw new Error('Missing column exercise_title');
  const body = rows.slice(1).filter(r => r.length > cEx && r[cEx].trim()), byName = library(), saved = fileJson('hevy_map.json', {}), counts = {};
  for (const r of body) counts[r[cEx]] = (counts[r[cEx]] ?? 0) + 1;
  const unmatched = Object.keys(counts).sort((a, b) => counts[b] - counts[a] || (a < b ? -1 : 1)).map(n => {
    const s = saved[n], ok = s === '' || s === SKIP || (s && exercise(s));
    return { hevy: n, sets: counts[n], saved: ok ? s : null, guess: (MAP[n] && byName.get(MAP[n].toLowerCase())?.i) ?? byName.get(n.toLowerCase())?.i ?? null };
  });
  choices = {}; createdNow = new Set(); typeGuess = {};
  for (const u of unmatched) if (u.saved != null) choices[u.hevy] = u.saved;
  const idx = (...n) => n.map(x => head.indexOf(x)).filter(i => i >= 0), cols = [idx('weight_lbs', 'weight_kg'), idx('duration_seconds'), idx('reps'), idx('distance_miles', 'distance_km')];
  for (const n in counts) { const rs = body.filter(r => r[cEx] === n); typeGuess[n] = guessType(...cols.map(c => rs.some(r => c.some(i => (r[i] ?? '').trim())))); }
  // Workout names -> possible routines (built from the most recent session with that name).
  const cTitle = head.indexOf('title'), cStart = head.indexOf('start_time'), groups = new Map();
  if (cTitle >= 0 && cStart >= 0) for (const r of body) {
    const name = r[cTitle] || 'Routine', g = groups.get(name) ?? groups.set(name, new Map()).get(name), at = localTime(r[cStart]) ?? '';
    (g.get(at) ?? g.set(at, new Set()).get(at)).add(r[cEx]);
  }
  const routines = [...groups].map(([name, g]) => { const last = [...g.keys()].sort().at(-1); return { name, times: g.size, last, exercises: g.get(last).size }; })
    .sort((a, b) => b.times - a.times || (a.last < b.last ? 1 : -1));
  picks = {}; for (const r of routines) picks[r.name] = r.times >= 2 && !DB.routines.some(x => x.id === routineId(r.name));
  return { text, unmatched, routines };
}

/** Imports with your choices and makes a routine for each ticked workout name. Gives { workouts, routines } added. */
export async function importHevy(text, chosen, routineNames) {
  if (Object.keys(chosen).length) await setFileJson('hevy_map.json', { ...fileJson('hevy_map.json', {}), ...chosen });
  const rows = parseCsv(text.replace(/^\uFEFF/, '')), head = rows[0];
  const col = n => { const i = head.indexOf(n); if (i < 0) throw new Error(`Missing column ${n}`); return i; }, opt = n => head.indexOf(n);
  const cTitle = col('title'), cStart = col('start_time'), cEnd = col('end_time'), cEx = col('exercise_title'), cNotes = opt('exercise_notes'), cType = opt('set_type');
  const cW = opt('weight_lbs'), cKg = opt('weight_kg'), cR = opt('reps'), cD = opt('distance_miles'), cKm = opt('distance_km'), cT = opt('duration_seconds');
  const custom = new Map(), workouts = new Map();
  const exerciseFor = (hevy, r) => {
    const c = chosen[hevy]; if (c && exercise(c)) return c;
    const id = customId(hevy); if (exercise(id) || custom.has(id)) return id;
    const has = i => i >= 0 && (r[i] ?? '').trim();
    custom.set(id, buildCustom(hevy, typeGuess[hevy] ?? guessType(has(cW) || has(cKg), has(cT), has(cR), has(cD) || has(cKm))));
    return id;
  };
  for (const r of rows.slice(1)) {
    if (r.length <= cEx || !r[cEx].trim()) continue;
    const start = localTime(r[cStart]); if (!start || chosen[r[cEx]] === SKIP) continue;
    const key = r[cTitle] + '|' + r[cStart], end = localTime(r[cEnd] ?? '');
    const w = workouts.get(key) ?? workouts.set(key, { id: 'hevy_' + start.replace(/\D/g, ''), name: r[cTitle] || 'Routine', start: new Date(start).getTime(), ...(end ? { end: new Date(end).getTime() } : {}), items: [] }).get(key);
    const ex = exerciseFor(r[cEx], r);
    if (w.items.at(-1)?.ex !== ex) w.items.push({ ex, rest: 90, note: cNotes >= 0 ? r[cNotes] ?? '' : '', sets: [] });
    const num = i => { const v = i >= 0 ? (r[i] ?? '').trim() : ''; return v === '' || !Number.isFinite(Number(v)) ? null : Number(v); };
    const set = { f: cType >= 0 && r[cType] === 'failure', x: true }, wt = num(cW) ?? (num(cKg) != null ? num(cKg) / KG : null), d = num(cD) ?? (num(cKm) != null ? num(cKm) / KM : null);
    if (cType >= 0 && r[cType] === 'warmup') set.wu = true;
    if (wt != null) set.w = wt; if (num(cR) != null) set.r = Math.trunc(num(cR)); if (num(cT) != null) set.t = Math.trunc(num(cT)); if (d != null) set.d = d;
    w.items.at(-1).sets.push(set);
  }
  const all = [...workouts.values()].filter(w => w.end == null || w.end >= w.start).map(w => ({ ...w, end: w.end ?? w.start }));
  // Routines: the exercises and sets of the most recent session with that name.
  const made = routineNames.map(name => {
    const latest = all.filter(w => w.name === name).sort((a, b) => b.start - a.start)[0];
    return latest && { id: routineId(name), name, items: latest.items.map(i => ({ ex: i.ex, rest: 90, note: i.note, sets: i.sets.map(({ x, ...s }) => s) })) };
  }).filter(Boolean);
  const before = [DB.workouts.length, DB.routines.length];
  await applyBackup({ merge: true, workouts: all, routines: made, custom: [...custom.values()], edited: [] });
  return { workouts: DB.workouts.length - before[0], routines: DB.routines.length - before[1] };
}

// ---------- The matching screen ----------
const left = () => plan.unmatched.filter(u => choices[u.hevy] == null).length;
S.hevy = () => {
  if (!plan) { queueMicrotask(() => back()); return topBar(''); }
  const n = plan.unmatched.length, l = left(), skipped = plan.unmatched.filter(u => choices[u.hevy] === SKIP).length;
  return topBar('Import from Hevy', busy ? '' : act('hevyGo', 'Import'), act('hevyLeave', '‹ Back', '', 'aria-label="Back"')) + `<div class="scroll"><div><h3>Match exercises</h3>
    <p class="b" style="font-size:15px;margin-top:6px">Only match an exercise to the exact same Loadout exercise: same movement, equipment and grip. Before you pick one, read its Proper Form (tap Info) to be sure it's truly the same exercise. Choose carefully: a close-but-different match breaks the ranking system, because your Hevy numbers get compared against the wrong lift. If there's no exact match, add it as a custom exercise.</p>
    <p class="sub small" style="margin-top:4px">Tap each Hevy exercise and choose the Loadout exercise its sets go to, or add it as a new custom exercise (no picture or directions until you add them).</p>
    <p class="${l ? 'blue' : 'green'}" style="margin-top:6px">${l ? `${n - l} of ${n} done` : `✓ All ${n} done`}${skipped ? ` · ${skipped} not imported` : ''}</p></div>
    ${plan.unmatched.map((u, i) => { const c = choices[u.hevy], t = c && c !== SKIP ? exercise(c) : null, g = u.guess && exercise(u.guess);
      return `<button class="card hevyrow" data-a="hevyAsk" data-i="${i}"><b>${esc(u.hevy)}</b><p class="sub small">${plural(u.sets, 'set')} from Hevy</p>
        <p class="${c == null || c === SKIP ? 'sub' : 'blue'}" style="margin-top:4px">${c === SKIP ? "Won't be imported" : t ? `→ ${esc(t.n)}${t.custom ? ' (custom)' : ''}` : c === '' ? '→ New custom exercise' : `Not matched yet${g ? ` · maybe ${esc(g.n)}?` : ''}`}</p></button>`; }).join('')}
    ${plan.routines.length ? `<div><h3 style="margin-top:8px">Create routines (optional)</h3><p class="sub small" style="margin:4px 0 8px">Hevy's export doesn't include your saved routines, so Loadout can rebuild them from the names of your logged ones. Each ticked one becomes a saved routine with the exercises, sets, reps and weights from the most recent one you logged with that name. Names you did at least twice are ticked to start with.</p>
      <div class="row">${act('hevyAll', 'Tick all', 'blue', 'data-v="1" style="min-height:44px"')}${act('hevyAll', 'Untick all', 'blue', 'data-v="" style="min-height:44px"')}</div></div>
      ${plan.routines.map((r, i) => { const exists = DB.routines.some(x => x.id === routineId(r.name));
        return `<button class="card hevyrow row" data-a="hevyPick" data-i="${i}" ${exists ? 'disabled' : ''} aria-pressed="${!!picks[r.name]}"><span class="hevybox ${picks[r.name] && !exists ? 'on' : ''}">✓</span><span class="grow"><b>${esc(r.name)}</b><br><span class="sub small">${exists ? 'Already in your routines' : `Done ${plural(r.times, 'time')} · ${plural(r.exercises, 'exercise')} · last ${esc(r.last.slice(0, 10))}`}</span></span></button>`; }).join('')}` : ''}
    ${busy ? '<p class="sub center">Importing…</p>' : act('hevyGo', 'Import', 'btn go')}</div>`;
};
function leave() { discardCreated(); plan = null; back(); }
Object.assign(A, {
  /** Settings → Import from Hevy: asks for the CSV. */
  hevyImport: () => {
    if (DB.active) return toast('Finish or discard the routine in progress first.');
    const f = document.createElement('input'); f.type = 'file'; f.accept = '.csv,text/csv,text/comma-separated-values';
    f.onchange = async () => {
      if (!f.files[0]) return;
      try {
        const text = await f.files[0].text();
        if (!looksLikeHevy(text)) return toast("That doesn't look like a Hevy export. In Hevy: Settings → Export data, then choose the CSV file here.", 7000);
        plan = prepare(text); go('hevy');
      } catch (e) { toast(`Couldn't read that file: ${e.message}`, 6000); }
    };
    f.click();
  },
  hevyAsk: async d => {
    const u = plan.unmatched[d.i], g = u.guess && exercise(u.guess);
    const v = await choose(`${u.hevy}: where should these sets go?`, [...(g ? [['use', `Use "${g.n}"`, 'go'], ['read', `Read about "${g.n}"`]] : []), ['pick', 'Pick a Loadout exercise'], ['new', 'New custom exercise'], ['skip', "Don't import this exercise"]]);
    if (v === 'use') choices[u.hevy] = g.i;
    if (v === 'read') return go('exercise', { id: g.i });
    if (v === 'new') choices[u.hevy] = createCustom(u.hevy);
    if (v === 'skip') choices[u.hevy] = SKIP;
    if (v === 'pick') { const ids = await api.pickExercises?.({ title: u.hevy, multi: false }); if (ids?.[0]) { choices[u.hevy] = ids[0]; redraw(); } return; }
    if (v) redraw();
  },
  hevyPick: d => { const r = plan.routines[d.i]; picks[r.name] = !picks[r.name]; redraw(); },
  hevyAll: d => { for (const r of plan.routines) picks[r.name] = !!d.v; redraw(); },
  hevyLeave: async () => {
    if (!createdNow.size) return leave();
    const v = await sheet(`<h3>Leave without importing?</h3><p>The ${plural(createdNow.size, 'custom exercise')} you made here will be deleted.</p><button class="btn red" data-pick="y">Leave &amp; delete</button><button class="btn" data-pick="">Stay</button>`);
    if (v) leave();
  },
  hevyGo: async () => {
    if (busy) return;
    if (left()) return toast(`Match every exercise first: ${left()} still to go.`, 5000);
    busy = true; redraw();
    try {
      const names = plan.routines.filter(r => picks[r.name]).map(r => r.name), n = await importHevy(plan.text, { ...choices }, names);
      discardCreated(Object.values(choices)); plan = null; busy = false;
      await sheet(`<h3>Import finished</h3><p>Imported ${plural(n.workouts, 'routine')} from Hevy (any already here were skipped).${n.routines ? ` Made ${plural(n.routines, 'routine')}: find them on the Workout tab.` : ''}</p><button class="btn go" data-pick="y">OK</button>`);
      back();
    } catch (e) { busy = false; redraw(); toast(`Import failed: ${e.message}`, 7000); }
  },
});
// The phone's own back button can leave the matching screen without the question: tidy up once you're back on a tab.
on('rendered', st => { if (plan && !busy && depth() === 1 && top() === st) { discardCreated(); plan = null; } });
