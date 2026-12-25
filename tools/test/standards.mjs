// Checks core.js's port of Standards.kt / BodyFat.kt against the Kotlin formulas, re-worked here step by step from the
// V1 table (data/standards.json). Run: node tools/test/standards.mjs   (exits 1 on any mismatch)
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import * as C from '../../js/core.js';

const root = fileURLToPath(new URL('../../', import.meta.url));
const read = f => JSON.parse(readFileSync(root + f, 'utf8'));
const std = read('data/standards.json'), byId = new Map(std.map(s => [s.i, s]));
C.DB.standards = byId;
C.setExercises(read('data/exercises.json'), [], []);
let bad = 0, n = 0;
const near = (name, got, want, tol = 1e-9) => {
  n++;
  const ok = got == null || want == null ? got === want : typeof want === 'number' ? Math.abs(got - want) <= tol * Math.max(1, Math.abs(want)) : JSON.stringify(got) === JSON.stringify(want);
  if (!ok) { bad++; console.log(`MISMATCH ${name}: core.js gives ${JSON.stringify(got)}, Kotlin formula gives ${JSON.stringify(want)}`); }
};
const use = p => { C.DB.profile = { ...C.DEFAULT_PROFILE, ...p }; return C.DB.profile; };

// ---- The Kotlin formulas, written out plainly ----
const PCT = [5, 20, 50, 80, 95];
const AGE = { m: [[13, .657], [15, .742], [17, .862], [19, .935], [22, .988], [27, 1], [32, 1], [37, .978], [42, .951], [47, .92], [52, .878], [57, .843], [62, .785], [67, .731], [72, .666], [77, .613], [82, .556]],
  f: [[13, .701], [15, .772], [17, .871], [19, .94], [22, 1], [27, 1], [32, .992], [37, .977], [42, .946], [47, .915], [52, .87], [57, .824], [62, .763], [67, .712], [72, .64], [77, .607], [82, .576]] };
function ageFactor(age, male) {
  if (age == null) return 1;
  const t = male ? AGE.m : AGE.f;
  if (age <= t[0][0]) return t[0][1];
  if (age >= t[t.length - 1][0]) { const [a0, f0] = t[t.length - 2], [a1, f1] = t[t.length - 1]; return Math.max(.3, f1 + (f1 - f0) / (a1 - a0) * (age - a1)); }
  let i = 0; while (t[i + 1][0] <= age) i++;
  return t[i][1] + (t[i + 1][1] - t[i][1]) * (age - t[i][0]) / (t[i + 1][0] - t[i][0]);
}
function compareWeight(p, bw, reps) {
  const mid = p.male ? [.09, .15, .21, .28, .35] : [.17, .225, .28, .35, .42];
  if (p.bf == null || p.bf < 1 || p.bf > 5) return bw;
  const lean = (1 - mid[p.bf - 1]) / (1 - mid[2]);
  if (lean === 1) return bw;
  return bw * Math.min(1.35, Math.max(.75, reps ? 1 / lean : Math.sqrt(lean)));
}
function levels(id, p) {
  const s = byId.get(id), rows = p.male ? s.m : s.f;
  if (!rows) return null;
  if (s.u) return rows[0].slice(1);
  if (p.bw == null) return null;
  const bw = compareWeight(p, p.bw, s.r || s.t === true), f = ageFactor(p.age, p.male) * (s.k ?? 1);
  let i;
  if (bw <= rows[0][0]) i = 0; else if (bw >= rows[rows.length - 1][0]) i = rows.length - 2;
  else { i = 0; while (i + 1 < rows.length && rows[i + 1][0] <= bw) i++; i = Math.min(i, rows.length - 2); }
  return [1, 2, 3, 4, 5].map(k => {
    const v0 = Math.log(Math.max(rows[i][k], .5)), v1 = Math.log(Math.max(rows[i + 1][k], .5)), x0 = Math.log(rows[i][0]), x1 = Math.log(rows[i + 1][0]);
    const slope = Math.max(-2, Math.min(1.5, (v1 - v0) / (x1 - x0)));
    return Math.exp(v0 + slope * (Math.log(bw) - x0)) * f;
  });
}
function percentile(id, value, p) {
  if (value <= 0) return null;
  const lv = levels(id, p); if (!lv) return null;
  let r;
  if (value <= lv[0]) r = 5 * value / lv[0];
  else if (value >= lv[4]) r = 95 + 4.9 * (1 - Math.exp(-(value - lv[4]) / Math.max(1, lv[4] - lv[3])));
  else { let i = 0; while (!(value < lv[i + 1])) i++; r = PCT[i] + (PCT[i + 1] - PCT[i]) * (value - lv[i]) / (lv[i + 1] - lv[i]); }
  return Math.min(99.9, Math.max(0, r));
}
const e1rm = (w, r) => (w == null || r == null || w <= 0 || r <= 0) ? 0 : r === 1 ? w : 100 * w / (48.8 + 53.8 * Math.exp(-.075 * Math.min(r, 20)));
const approxFor = (s, male) => male ? s.a : 'af' in s ? s.af : s.a;
const aiFor = (s, male) => male ? !!s.ai : 'aif' in s ? !!s.aif : !!s.ai;
/** Standards.fit's count of problems (its wording isn't compared, only whether the fit is exact). */
function problems(id, p) {
  const s = byId.get(id), rows = p.male ? s.m : s.f;
  if (!rows) return null;
  if (s.u) return 0;
  if (p.bw == null) return null;
  const bw = compareWeight(p, p.bw, s.r || s.t === true), lo = rows[0][0], hi = rows[rows.length - 1][0];
  let c = 0;
  if (p.bw < lo || p.bw > hi || bw < lo * .9 || bw > hi * 1.1) c++;
  else if (bw >= lo && bw <= hi) { const below = Math.max(...rows.map(r => r[0]).filter(w => w <= bw)), above = Math.min(...rows.map(r => r[0]).filter(w => w >= bw)); if (above - below > 50) c++; }
  if (p.age == null || p.age < 14 || p.age > 75) c++;
  if (approxFor(s, p.male)) c++;
  return c;
}
const MODE = { off: 0, accurate: 1, all: 2, ai: 3 };
function covers(id, p) {
  const m = MODE[p.webRank] ?? 2, s = byId.get(id);
  if (!m || !s || (aiFor(s, p.male) && m !== 3)) return false;
  const c = problems(id, p);
  return c != null && (m >= 2 || c === 0);
}
function star(id, p) {
  const m = MODE[p.webRank] ?? 2, s = byId.get(id);
  if (!m || !s) return '';
  if (aiFor(s, p.male)) return m === 3 ? 'ai' : '';
  if (p.bw == null && !s.u) return approxFor(s, p.male) == null ? 'gold' : m >= 2 ? 'blue' : '';
  const c = problems(id, p);
  return c == null ? '' : c === 0 ? 'gold' : m >= 2 ? 'blue' : '';
}

// ---- Hand-worked numbers ----
near('e1rm 200x5', C.e1rm(200, 5), 100 * 200 / (48.8 + 53.8 * Math.exp(-.375)));
near('e1rm 200x5 literal', C.e1rm(200, 5), 233.165, 1e-5);
near('e1rm 1 rep', C.e1rm(315, 1), 315);
near('e1rm reps over 20 count as 20', C.e1rm(100, 35), C.e1rm(100, 20));
near('ageFactor 40 male', C.ageFactor(40, true), .978 + (.951 - .978) * 3 / 5);
near('ageFactor 10 female', C.ageFactor(10, false), .701);
near('ageFactor 90 male', C.ageFactor(90, true), .556 + (.556 - .613) / 5 * 8);
near('ageFactor none', C.ageFactor(null, true), 1);
near('tier 0', C.tierOf(0).label, 'Wood 1'); near('tier 49.99', C.tierOf(49.99).label, 'Gold 1'); near('tier 50', C.tierOf(50).label, 'Gold 2');
near('tier 94.9', C.tierOf(94.9).label, 'Champion'); near('tier 99.9', C.tierOf(99.9).label, 'Legend');
near('topLabel 58.2', C.topLabel(58.2), 'Top 41%'); near('topLabel 99.9', C.topLabel(99.9), 'Top 1%'); near('topLabel 0', C.topLabel(0), 'Top 100%');
{ // Bench press, a 180 lb man aged 30: exactly on the 180 row, no age change, so the levels are the row itself.
  const p = use({ male: true, bw: 180, age: 30 }), row = byId.get('Barbell_Bench_Press_-_Medium_Grip').m.find(r => r[0] === 180);
  const r6 = l => l.map(x => +x.toFixed(6));
  near('bench levels on a row', r6(C.levels('Barbell_Bench_Press_-_Medium_Grip', p)), row.slice(1));
  near('bench pct at Intermediate', C.percentile('Barbell_Bench_Press_-_Medium_Grip', row[3], p), 50);
  near('bench pct halfway Novice to Intermediate', C.percentile('Barbell_Bench_Press_-_Medium_Grip', (row[2] + row[3]) / 2, p), 35);
  near('bench pct half of Beginner', C.percentile('Barbell_Bench_Press_-_Medium_Grip', row[1] / 2, p), 2.5);
  near('bench pct one Advanced-to-Elite gap past Elite', C.percentile('Barbell_Bench_Press_-_Medium_Grip', row[5] + (row[5] - row[4]), p), 95 + 4.9 * (1 - Math.exp(-1)));
  near('bench fit exact', C.fit('Barbell_Bench_Press_-_Medium_Grip', p).problems.length, 0);
  near('bodyfat 3 changes nothing', r6(C.levels('Barbell_Bench_Press_-_Medium_Grip', use({ male: true, bw: 180, age: 30, bf: 3 }))), row.slice(1));
}

// ---- Everything in the table, for a spread of people ----
const people = [];
for (const male of [true, false]) for (const bw of [null, 95, 123, 180, 187.5, 265, 330, 420]) for (const age of [null, 13, 16, 30, 44, 68, 80])
  for (const bf of [undefined, 1, 3, 5]) for (const webRank of ['all', 'accurate', 'ai', 'off']) { if ((bf && age !== 30) || (webRank !== 'all' && age !== 30 && age != null)) continue; people.push({ male, bw, age, bf, webRank }); }
for (const q of people) {
  const p = use(q), tag = JSON.stringify(q);
  for (const s of std) {
    const id = s.i;
    near(`covers ${id} ${tag}`, C.covers(id, p), covers(id, p));
    near(`star ${id} ${tag}`, C.star(id, p), star(id, p));
    const f = C.fit(id, p), c = problems(id, p);
    near(`fit ${id} ${tag}`, f ? f.problems.length : null, c);
    const lv = c == null ? null : levels(id, p), got = C.levels(id, p);
    near(`levels ${id} ${tag}`, got ? got.map(x => +x.toPrecision(12)) : null, lv ? lv.map(x => +x.toPrecision(12)) : null);
    if (lv) for (const v of [lv[0] * .4, lv[1], (lv[2] + lv[3]) / 2, lv[4], lv[4] * 1.3, lv[4] * 5]) near(`percentile ${id} ${v} ${tag}`, C.percentile(id, v, p), percentile(id, v, p));
  }
}

// ---- bestValue ----
{
  use({ male: true, bw: 180, age: 30 });
  const B = 'Barbell_Bench_Press_-_Medium_Grip', G = 'x_Grip_Dynamometer_Test';
  const sets = [{ w: 135, r: 10, x: true, wu: true }, { w: 185, r: 5, x: true }, { w: 205, r: 1, x: true }, { w: 400, r: 1 }, { w: 0, r: 30, x: true }];
  near('bestValue: best est. max, warm-ups and unticked sets left out', C.bestValue(B, sets), Math.max(e1rm(185, 5), 205, e1rm(1, 20)));
  near('bestValue in a test: the heaviest single', C.bestValue(B, sets, true), 205);
  near('bestValue in a test without a single', C.bestValue(B, [{ w: 185, r: 5, x: true }], true), e1rm(185, 5));
  near('bestValue 0 lb counts as 1 lb', C.bestValue(B, [{ w: 0, r: 5, x: true }]), e1rm(1, 5));
  near('bestValue grip: best squeeze', C.bestValue(G, [{ w: 90, x: true }, { w: 112, x: true }, { w: 150, x: true, wu: true }]), 112);
  const reps = std.find(s => s.r && !s.u)?.i;
  if (reps) near('bestValue reps: most reps', C.bestValue(reps, [{ r: 8, x: true }, { r: 12, x: true }, { r: 40, x: true, wu: true }]), 12);
}

// ---- allRanks, groupRanks, overall ----
{
  const p = use({ male: true, bw: 180, age: 30 }), B = 'Barbell_Bench_Press_-_Medium_Grip', Q = 'Barbell_Squat', D = 'Barbell_Deadlift', H = 3600e3, t0 = 1.7e12;
  const w = (start, ex, wt, r, test) => ({ id: `w${start}${ex}`, start, end: start + H, test, items: [{ ex, sets: [{ w: wt, r, x: true }] }] });
  const rank = ws => C.allRanks(ws, p).get(B)?.value;
  near('weaker session within 24 h does not lower', rank([w(t0, B, 200, 1), w(t0 + 23 * H, B, 150, 1)]), 200);
  near('weaker session after 24 h lowers', rank([w(t0, B, 200, 1), w(t0 + 25 * H, B, 150, 1)]), 150);
  near('a test sets the rank', rank([w(t0, B, 250, 1), w(t0 + 48 * H, B, 180, 1, true)]), 180);
  near('workouts after a test only raise', rank([w(t0, B, 180, 1, true), w(t0 + 48 * H, B, 150, 1), w(t0 + 96 * H, B, 190, 1)]), 190);
  near('workouts after a test never lower', rank([w(t0, B, 180, 1, true), w(t0 + 48 * H, B, 150, 1)]), 180);
  near('weaker test within 24 h of a better one', rank([w(t0, B, 200, 1, true), w(t0 + 2 * H, B, 180, 1, true)]), 200);
  near('weaker test 24 h after a better one', rank([w(t0, B, 200, 1, true), w(t0 + 30 * H, B, 180, 1, true)]), 180);
  near('unfinished workouts do not count', C.allRanks([{ ...w(t0, B, 200, 1), end: null }], p).size, 0);
  const ranks = C.allRanks([w(t0, B, 200, 1), w(t0, Q, 250, 1), w(t0, D, 300, 1)], p), g = C.groupRanks(ranks, p);
  const pb = percentile(B, 200, p), pq = percentile(Q, 250, p), pd = percentile(D, 300, p);
  near('bench percentile through allRanks', ranks.get(B).pct, pb);
  const groups = {};
  for (const [id, v] of [[B, pb], [Q, pq], [D, pd]]) (groups[C.mainGroup(C.exercise(id))] ??= []).push(v);
  const want = Object.fromEntries(Object.entries(groups).map(([k, l]) => { const top = l.sort((a, b) => b - a).slice(0, 2); return [k, top.reduce((a, b) => a + b) / top.length]; }));
  near('group ranks: average of the top two', Object.fromEntries(Object.entries(g).map(([k, v]) => [k, +v.pct.toFixed(9)])), Object.fromEntries(Object.entries(want).map(([k, v]) => [k, +v.toFixed(9)])));
  const all = Object.values(want);
  near('overall: average of the groups', C.overall(ranks, p), all.reduce((a, b) => a + b) / all.length);
  const gb = C.mainGroup(C.exercise(B));
  near('a group left out with "-"', gb in C.groupRanks(ranks, { ...p, gp: { [`${p.rankMode}/lifters|${gb}`]: ['-'] } }), false);
  // rankUpNeed: the fewest reps at 185 lb that reach the next rank.
  const target = 60, need = C.rankUpNeed(C.exercise(B), { w: 185 }, null, target);
  let k = 1; while (k <= 30 && percentile(B, e1rm(185, Math.min(k, 20)), p) < target) k++;
  near('rankUpNeed reps', need, k > 30 ? 'N/A' : String(k));
  near('rankUpNeed without a weight', C.rankUpNeed(C.exercise(B), {}, null, target), 'N/A');
}
console.log(bad ? `${bad} of ${n} checks differ` : `all ${n} checks match`);
process.exit(bad ? 1 : 0);
