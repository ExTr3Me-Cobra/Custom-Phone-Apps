// The badge rules against small hand-built histories, checked against what the Android app's Badges.kt would give.
// Run: node tools/test/badge-rules.mjs
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import * as C from '../../js/core.js';
import * as R from '../../js/f/badge-rules.js';

const root = new URL('../../', import.meta.url);
C.setExercises(JSON.parse(readFileSync(new URL('data/exercises.json', root))), [], []);
const BENCH = 'Barbell_Bench_Press_-_Medium_Grip', SQUAT = 'Barbell_Squat', CURL = 'Barbell_Curl', ROW = 'Bent_Over_Barbell_Row', PULLUPS = 'Pullups', PLANK = 'Plank', CRUNCH = 'Crunches', JOG = 'Jogging_Treadmill';
for (const id of [BENCH, SQUAT, CURL, ROW, PULLUPS, PLANK, CRUNCH, JOG]) assert(C.exercise(id), id);

const WEEK = 7 * 864e5, T0 = new Date(2024, 0, 3, 18).getTime(); // a Wednesday evening
const profile = { ...C.DEFAULT_PROFILE, bw: 180 };
let n = 0;
/** A finished one-hour workout in week [week]: items = [[exercise, ...sets]], sets ticked unless they say otherwise. */
const workout = (week, items, extra = {}) => ({ id: `w${n++}`, name: 'T', start: T0 + week * WEEK, end: T0 + week * WEEK + 3600e3, bw: 180,
  items: items.map(([ex, ...sets]) => ({ ex, rest: 90, note: '', sets: sets.map(s => ({ f: false, x: true, ...s })) })), ...extra });
const progress = (ws, p = profile) => R.compute(ws, p).progress;
const has = (ws, id, p = profile) => R.compute(ws, p).earned.has(id);

// ---- The list itself ----
assert.equal(R.FAMILIES.length, 20); assert.equal(R.ALL.length, 109);
for (const b of R.ALL) assert(existsSync(new URL(`img/badges/${b.id}.webp`, root)), `picture for ${b.id}`);
assert.equal(R.badge('workouts_3').name, 'Iron Habit III'); assert.equal(R.badge('tests_10').name, 'Tested X');
assert.equal(R.badge('volume_1').requirement, 'Lift a total of 400,000 lbs (all your sets added up: weight × reps).');
assert.equal(R.badge('bwclub_2').requirement, 'Do a working set with 1.5 times your body weight on any exercise.');
assert.deepEqual([400000, 9999, 26, 1.5, 12.34].map(R.fmt), ['400,000', '9999', '26', '1.5', '12.3']);
// Levels spread over wood..legend: the top level is always legend (7).
const steps = f => R.ALL.filter(b => b.family.id === f).map(R.step);
assert.deepEqual(steps('volume'), [0, 2, 4, 5, 7]); assert.deepEqual(steps('streak'), [0, 2, 5, 7]);
assert.deepEqual(steps('workouts'), [0, 1, 3, 4, 6, 7]); assert.deepEqual(steps('bests'), [0, 1, 2, 4, 5, 6, 7]); assert.deepEqual(steps('tests'), [0, 1, 2, 2, 3, 4, 5, 5, 6, 7]);
assert.equal(R.color(R.badge('volume_1')), '#C1925F'); assert.equal(R.color(R.badge('volume_5')), '#A64DFF');

// ---- What counts: ticked working sets only ----
let p = progress([workout(0, [[BENCH, { w: 45, r: 10, wu: true }, { w: 100, r: 10 }, { w: 100, r: 8, f: true }, { w: 100, r: 8, x: false }]])]);
assert.deepEqual([p.workouts, p.sets, p.reps, p.failure, p.volumeLb, p.hours], [1, 2, 18, 1, 1800, 1]);
// A workout still in progress doesn't count until it's passed through live(), which keeps only ticked sets.
const open = { ...workout(1, [[BENCH, { w: 100, r: 5 }, { w: 100, r: 5, x: false }], [CURL, { w: 50, r: 5, x: false }]]), end: null };
assert.equal(progress([open]).workouts, 0);
const now = R.live(open, open.start + 1800e3);
assert.deepEqual([now.items.length, now.items[0].sets.length, now.end], [1, 1, open.start + 1800e3]);
assert.deepEqual([progress([now]).sets, progress([now]).hours, progress([now]).armDays], [1, .5, 0]);
// Bodyweight moves lift a share of your body weight (a pull-up: all of it) and count as Own Body reps.
p = progress([workout(0, [[PULLUPS, { r: 10 }, { r: 5, wu: true }]])]);
assert.deepEqual([p.volumeLb, p.bodyReps, p.reps], [1800, 10, 10]);
// Timed holds, cardio miles.
p = progress([workout(0, [[PLANK, { t: 90 }, { t: 30 }], [JOG, { d: 3.5, t: 1800 }]])]);
assert.deepEqual([p.holdSeconds, p.miles, p.cardioDays, p.coreDays, p.legDays, p.chestDays], [120, 3.5, 1, 1, 1, 0]);

// ---- Muscle focus: the main muscle groups of what you did (a warm-up set alone is enough) ----
p = progress([workout(0, [[SQUAT, { w: 100, r: 5 }], [CURL, { w: 20, r: 5, wu: true }], [ROW, { w: 50, r: 5, x: false }]])]);
assert.deepEqual([p.legDays, p.armDays, p.backDays, p.chestDays, p.coreDays, p.cardioDays], [1, 1, 0, 0, 0, 0]);

// ---- Iron Habit: 50 routines; the badge is dated by the workout that earned it ----
const fifty = Array.from({ length: 50 }, (_, i) => workout(i, [[BENCH, { w: 100, r: 5 }]]));
let s = R.compute(fifty.slice(0, 49), profile);
assert(!s.earned.has('workouts_1'));
s = R.compute([...fifty].reverse(), profile); // order given doesn't matter
assert.equal(s.earned.get('workouts_1'), fifty[49].end); assert(!s.earned.has('workouts_2'));
assert.deepEqual(R.earnedBy(fifty[49], s).map(b => b.id), ['workouts_1', 'hours_1']); assert.deepEqual(R.earnedBy(fifty[48], s).map(b => b.id), []);
assert.equal(s.earned.get('chest_1'), fifty[39].end); assert.equal(s.earned.get('streak_1'), fifty[12].end); assert.equal(s.earned.get('streak_2'), fifty[25].end);

// ---- Steady Rhythm: one missed week is forgiven, a second resets (and hands the spare back) ----
const weeks = list => list.map(wk => workout(wk, [[BENCH, { w: 100, r: 5 }]]));
assert.equal(progress(weeks([0, 1, 2, 3])).bestWeekly, 4);
assert.equal(progress([...weeks([0, 1]), workout(1, [[CURL, { w: 20, r: 5 }]])]).bestWeekly, 2);      // twice in a week counts once
assert.equal(progress(weeks([0, 1, 3, 4, 5])).bestWeekly, 5);                                           // week 2 forgiven
assert.equal(progress(weeks([0, 1, 3, 4, 6, 7])).bestWeekly, 4);                                        // week 5 isn't: back to 1 at week 6
assert.equal(progress(weeks([0, 1, 4, 5, 6])).bestWeekly, 3);                                           // two missed in a row: reset
assert.equal(progress(weeks([0, 1, 3, 4, 6, 7, 9, 10, 11, 12])).bestWeekly, 6);                         // the spare came back at the reset, so week 8 is forgiven
assert(has(weeks([0, 1, 2, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13]), 'streak_1')); assert(!has(weeks([0, 1, 2, 3, 4, 6, 7, 8, 9, 10, 11, 12]), 'streak_1'));

// ---- Record Breaker: beats everything before it on that exercise; the first time and warm-ups don't count ----
p = progress([workout(0, [[BENCH, { w: 100, r: 5 }]]), workout(1, [[BENCH, { w: 100, r: 5 }, { w: 200, r: 5, wu: true }]]), workout(2, [[BENCH, { w: 105, r: 5 }, { w: 110, r: 5 }]]), workout(3, [[BENCH, { w: 100, r: 6 }]]),
  workout(4, [[PULLUPS, { r: 8 }], [PLANK, { t: 60 }]]), workout(5, [[PULLUPS, { r: 9 }], [PLANK, { t: 60 }]])]);
assert.equal(p.bests, 2); // bench 110x5, pull-ups 9

// ---- Overload: more total volume than the last session of that exercise; 1 Rep Max tests are skipped both ways ----
p = progress([workout(0, [[BENCH, { w: 100, r: 10 }]]), workout(1, [[BENCH, { w: 300, r: 1 }]], { test: true }), workout(2, [[BENCH, { w: 100, r: 10 }, { w: 500, r: 1, wu: true }]]), workout(3, [[BENCH, { w: 100, r: 11 }]]), workout(4, [[BENCH, { w: 50, r: 5 }]]), workout(5, [[BENCH, { w: 50, r: 6 }]])]);
assert.deepEqual([p.overloads, p.tests], [2, 1]);

// ---- Tested: 1 Rep Max tests (test: true) ----
const tests = Array.from({ length: 10 }, (_, i) => workout(i, [[BENCH, { w: 200, r: 1 }]], { test: true }));
assert(has(tests, 'tests_1')); assert(!has(tests.slice(1), 'tests_1')); assert(!has(tests, 'tests_2'));

// ---- Body Weight Club: a working set of a weighted exercise against your body weight now (170 lbs until it's set) ----
const lift = (w, extra) => [workout(0, [[SQUAT, { w, r: 1, ...extra }]])];
assert(has(lift(180), 'bwclub_1')); assert(!has(lift(179), 'bwclub_1')); assert(has(lift(270), 'bwclub_2')); assert(!has(lift(269), 'bwclub_2')); assert(has(lift(450), 'bwclub_4'));
assert(!has(lift(400, { wu: true }), 'bwclub_1')); assert(!has(lift(400, { r: 0 }), 'bwclub_1'));
assert(has(lift(170), 'bwclub_1', { ...profile, bw: null })); assert(!has(lift(169), 'bwclub_1', { ...profile, bw: null }));

// ---- Export ----
const text = R.report(s, fifty, fifty[49].end + 864e5);
assert(text.startsWith(`Loadout badges: ${s.earned.size} of 109 earned · 50 routines logged\nTraining for 344 days\n\n== Showing up ==\nIron Habit [workouts]: 50 workouts\n   ✓ Iron Habit I – 50 (earned 2024-12-11)\n   · Iron Habit II – 100\n`), text.slice(0, 300));
console.log('badge rules: ok');
