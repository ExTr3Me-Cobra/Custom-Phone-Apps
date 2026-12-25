// Badges: what each one takes and how it's earned from your history. Translated from the Android app (Badges.kt).
// Nothing here touches the screen, so it runs (and is tested) on its own: tools/test/badge-rules.mjs.
//
// Badges come in families ("Iron Habit I…VI"): the same thing with higher targets. Nothing compares you with other
// people or asks for a particular weight. Every badge is worked out from your history as it stood after each workout,
// so nothing extra is saved: a badge's date is the end of the workout that earned it.
import { TIERS, e1rm, exercise, setVolume } from '../core.js';

/** id, name, heading it sits under in the export, targets (levels I, II, III…), unit, requirement ({n} = the level's target), what it counts. */
const F = (id, name, category, targets, unit, requirement, value) => ({ id, name, category, targets, unit, requirement, value });
const routines = (id, name, what, requirement, value) => F(id, name, 'Muscle focus', [40, 80, 120, 160, 200], `${what} routines`, requirement, value);
export const FAMILIES = [
  F('workouts', 'Iron Habit', 'Showing up', [50, 100, 150, 200, 250, 300], 'workouts', 'Finish {n} routines.', p => p.workouts),
  F('streak', 'Steady Rhythm', 'Showing up', [13, 26, 39, 52], 'weeks in a row', 'Train at least once a week for {n} weeks in a row. One missed week is forgiven; a second resets the streak.', p => p.bestWeekly),
  F('hours', 'Time Under Iron', 'Showing up', [50, 100, 150, 200, 250, 300, 350], 'hours', 'Spend {n} hours working out.', p => p.hours),

  F('volume', 'Mountain Mover', 'Hard work', [400000, 800000, 1200000, 1600000, 2000000], 'lbs', 'Lift a total of {n} lbs (all your sets added up: weight × reps).', p => p.volumeLb),
  F('reps', 'Rep Machine', 'Hard work', [10000, 20000, 30000, 40000, 50000], 'reps', 'Do {n} reps in total.', p => p.reps),
  F('ownbody', 'Own Body', 'Hard work', [2000, 4000, 6000, 8000, 10000], 'reps', 'Do {n} reps of bodyweight exercises.', p => p.bodyReps),
  F('sets', 'Set Collector', 'Hard work', [800, 1600, 2400, 3200, 4000], 'sets', 'Finish {n} sets in total.', p => p.sets),
  F('failure', 'To the Edge', 'Hard work', [250, 500, 750, 1000, 1250], 'failure sets', 'Take {n} sets to failure (marked F).', p => p.failure),
  F('holds', 'Hold Steady', 'Hard work', [150, 300, 450, 600, 750], 'minutes', 'Hold timed exercises for {n} minutes in total.', p => p.holdSeconds / 60),
  F('distance', 'Distance', 'Hard work', [500, 1000, 1500, 2000, 2500], 'miles', 'Cover {n} miles in cardio.', p => p.miles),

  F('bests', 'Record Breaker', 'Getting stronger', [100, 200, 300, 400, 500, 600, 700], 'new bests', "Set {n} new personal bests (a set that beats everything you'd done on that exercise before).", p => p.bests),
  F('overload', 'Overload', 'Getting stronger', [100, 200, 300, 400, 500, 600], 'times', "Beat last time's total volume (weight × reps) on an exercise ({n} times).", p => p.overloads),
  F('bwclub', 'Body Weight Club', 'Getting stronger', [1, 1.5, 2, 2.5], '× your body weight', 'Do a working set with {n} times your body weight on any exercise.', p => p.bestXbw),

  // Muscle focus: the exercise's main muscle groups.
  routines('legday', 'Never Skip Leg Day', 'leg', 'Train your legs (quads, hamstrings, glutes or calves) in {n} routines.', p => p.legDays),
  routines('core', 'Core Strength', 'core', 'Train your abs or obliques in {n} routines.', p => p.coreDays),
  routines('chest', 'Chest Day', 'chest', 'Train your chest in {n} routines.', p => p.chestDays),
  routines('arms', 'Arm Day', 'arm', 'Train your arms or shoulders (biceps, triceps, forearms or shoulders) in {n} routines.', p => p.armDays),
  routines('back', 'Back Day', 'back', 'Train your back (lats, middle or lower back, or traps) in {n} routines.', p => p.backDays),
  routines('cardio', 'Cardio Day', 'cardio', 'Do cardio in {n} routines.', p => p.cardioDays),

  F('tests', 'Tested', 'Testing', [10, 20, 30, 40, 50, 60, 70, 80, 90, 100], '1 Rep Max tests', 'Do {n} 1 Rep Max tests.', p => p.tests),
];

export const roman = n => ['', 'I', 'II', 'III', 'IV', 'V', 'VI', 'VII', 'VIII', 'IX', 'X'][n] ?? String(n);
/** How a target or a count reads: 400,000 · 26 · 1.5 */
export const fmt = v => v >= 10000 ? Math.trunc(v).toLocaleString('en-US') : v === Math.floor(v) ? String(v) : v.toFixed(1);

/** Every badge: a family's level. tier counts from 0; the id is "<family>_<level>", which is also its picture's name. */
export const ALL = FAMILIES.flatMap(family => family.targets.map((target, tier) => ({
  family, tier, target, id: `${family.id}_${tier + 1}`,
  name: family.targets.length === 1 ? family.name : `${family.name} ${roman(tier + 1)}`,
  requirement: family.requirement.replace('{n}', fmt(target)),
})));
export const badge = id => ALL.find(b => b.id === id);

/** Ring colours, the rank tiers' colours: wood, bronze, silver, gold, platinum, diamond, champion, legend. */
const COLORS = [1, 4, 7, 10, 13, 16, 18, 19].map(i => TIERS[i].color);
/** Which of the eight looks a badge gets: its level spread over wood to legend, so every family's top level is legend. A single-level badge is gold. */
export const step = b => { const n = b.family.targets.length; return n === 1 ? 3 : Math.round(b.tier * (COLORS.length - 1) / (n - 1)); };
export const color = b => COLORS[step(b)];

const LEGS = ['quadriceps', 'hamstrings', 'glutes', 'calves'], ARMS = ['biceps', 'triceps', 'forearms', 'shoulders'], BACK = ['lats', 'middle back', 'lower back', 'traps'];
/** The Monday of a day's week, as a day count (whole days, so a clock change can't shift a week). */
const mondayOf = ms => { const d = new Date(ms); return Math.floor(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 864e5) - (d.getDay() + 6) % 7; };

/** One finished workout added to the counts in p. Only ticked sets count, and warm-up sets count for nothing but "which muscles and exercises you did". */
function add(p, w, profile) {
  p.workouts++;
  p.hours += ((w.end ?? w.start) - w.start) / 3600e3;
  if (w.test) p.tests++;
  const groups = new Set();
  for (const id of new Set(w.items.map(i => i.ex))) {
    const ex = exercise(id), done = w.items.filter(i => i.ex === id).flatMap(i => i.sets).filter(s => s.x);
    if (!done.length) continue;
    ex?.p?.forEach(g => groups.add(g));
    const work = done.filter(s => !s.wu);
    for (const s of work) {
      const r = s.r ?? 0;
      p.sets++; p.reps += r;
      if (s.f) p.failure++;
      // Volume: bodyweight moves count the share of body weight they lift (see setVolume in core.js).
      p.volumeLb += setVolume(ex, s, w.bw ?? profile.bw);
      if (ex?.t === 'BODYWEIGHT') p.bodyReps += r;
      if (ex?.t === 'WEIGHT' && r > 0) p.bestXbw = Math.max(p.bestXbw, (s.w ?? 0) / p.bodyweight);
      p.miles += s.d ?? 0;
      if (ex?.t === 'TIMED' || ex?.t === 'WEIGHT_TIME') p.holdSeconds += s.t ?? 0;
    }
    // Overload: this exercise's volume beat the last session of it. 1 Rep Max tests are neither compared nor remembered.
    if (ex?.t === 'WEIGHT' && !w.test) {
      const vol = work.reduce((a, s) => a + (s.w ?? 0) * (s.r ?? 0), 0), last = p.lastVolume.get(id);
      if (last != null && vol > last + .01) p.overloads++;
      if (vol > 0) p.lastVolume.set(id, vol);
    }
    // Personal bests: this session's best set against everything before it (so not the first time you do an exercise).
    const key = { BODYWEIGHT: s => s.r ?? 0, TIMED: s => s.t ?? 0, CARDIO: s => s.d ?? 0 }[ex?.t] ?? (s => e1rm(s.w, s.r));
    const value = work.reduce((m, s) => Math.max(m, key(s)), 0);
    if (value > 0) {
      const before = p.best.get(id);
      if (before != null && value > before + .01) p.bests++;
      p.best.set(id, Math.max(before ?? 0, value));
    }
  }
  const any = list => list.some(g => groups.has(g));
  if (any(LEGS)) p.legDays++;
  if (groups.has('abdominals')) p.coreDays++;
  if (groups.has('chest')) p.chestDays++;
  if (any(ARMS)) p.armDays++;
  if (any(BACK)) p.backDays++;
  if (w.items.some(i => exercise(i.ex)?.t === 'CARDIO' && i.sets.some(s => s.x))) p.cardioDays++;
  // Steady Rhythm: count this week once. Each week missed since the last one uses the spare, or with none left resets the
  // streak (which also hands the spare back).
  const monday = mondayOf(w.start);
  if (p.lastWeek == null) { p.weekly = 1; p.spare = 1; }
  else if (monday !== p.lastWeek) {
    for (let missed = (monday - p.lastWeek) / 7 - 1; missed > 0; missed--) { if (p.spare > 0) p.spare--; else { p.weekly = 0; p.spare = 1; } }
    p.weekly++;
  }
  p.lastWeek = monday;
  p.bestWeekly = Math.max(p.bestWeekly, p.weekly);
}

/**
 * Every badge's progress and when each was earned: { progress, earned: Map(badge id -> time) }.
 * Workouts still in progress (no end) don't count; to see what one would earn, pass live(it).
 */
export function compute(workouts, profile) {
  const p = {
    workouts: 0, hours: 0, tests: 0, sets: 0, reps: 0, failure: 0, volumeLb: 0, bodyReps: 0, miles: 0, holdSeconds: 0, bests: 0, overloads: 0, bestXbw: 0,
    legDays: 0, coreDays: 0, chestDays: 0, armDays: 0, backDays: 0, cardioDays: 0, weekly: 0, bestWeekly: 0, spare: 1, lastWeek: null,
    // Body Weight Club measures against your body weight as it is now (170 lbs until you've set it).
    bodyweight: profile.bw > 50 ? profile.bw : 170, best: new Map(), lastVolume: new Map(),
  };
  const earned = new Map();
  for (const w of workouts.filter(w => w.end != null).sort((a, b) => a.start - b.start)) {
    add(p, w, profile);
    for (const b of ALL) if (!earned.has(b.id) && b.family.value(p) >= b.target) earned.set(b.id, w.end);
  }
  return { progress: p, earned };
}

/** A workout in progress as if it ended now with only its ticked sets. */
export const live = (w, now = Date.now()) => ({ ...w, end: w.end ?? now, items: w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length) });

/** Badges earned by this workout (shown on its Summary). */
export const earnedBy = (w, state) => w.end == null ? [] : ALL.filter(b => { const at = state.earned.get(b.id); return at != null && at >= w.end - 1000 && at <= w.end + 10 * 60e3; });

/** Every family's progress as plain text (Export on the Badges screen). */
export function report(state, workouts, now = Date.now()) {
  const day = ms => { const d = new Date(ms), two = n => String(n).padStart(2, '0'); return `${d.getFullYear()}-${two(d.getMonth() + 1)}-${two(d.getDate())}`; };
  const first = Math.min(...workouts.filter(w => w.end != null).map(w => w.start));
  let out = `Loadout badges: ${state.earned.size} of ${ALL.length} earned · ${state.progress.workouts} routines logged\n`;
  if (Number.isFinite(first)) out += `Training for ${Math.trunc((now - first) / 864e5)} days\n`;
  for (const cat of new Set(FAMILIES.map(f => f.category))) {
    out += `\n== ${cat} ==\n`;
    for (const f of FAMILIES.filter(x => x.category === cat)) {
      out += `${f.name} [${f.id}]: ${fmt(f.value(state.progress))} ${f.unit}\n`;
      for (const b of ALL.filter(x => x.family === f)) {
        const at = state.earned.get(b.id);
        out += `   ${at != null ? '✓' : '·'} ${b.name} – ${fmt(b.target)}${at != null ? ` (earned ${day(at)})` : ''}\n`;
      }
    }
  }
  return out;
}
