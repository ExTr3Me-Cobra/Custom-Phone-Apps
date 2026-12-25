// Loadout's logic, translated from the Android app (Model.kt, Stats.kt, Standards.kt, Muscles.kt, BodyFat.kt).
// Workouts and routines use the app's own saved format, so backups move both ways:
//   workout {id, routine, name, start, end, bw, test, items:[{ex, rest, note, sets:[{w, r, t, d, f, wu, x}]}]}
//   w = pounds, r = reps, t = seconds, d = miles, f = failure, wu = warm-up, x = ticked

export const DB = { exercises: new Map(), standards: new Map(), routines: [], workouts: [], active: null, profile: {}, custom: [], edited: [] };

export const DEFAULT_PROFILE = { male: true, kg: false, rest: 90, rankMode: 'accurate', webRank: 'all', range: 'week', sort: 'az', grip: true, restVibrate: true };
export const newId = () => ([...crypto.getRandomValues(new Uint8Array(6))].map(b => b.toString(16).padStart(2, '0')).join(''));
export const titleCase = s => s.split(' ').map(w => w.charAt(0).toUpperCase() + w.slice(1)).join(' ');

// ---------- Muscles ----------
export const GROUPS = {
  chest: { 'chest (upper)': .8, 'chest (middle)': 1, 'chest (lower)': .8 },
  shoulders: { 'shoulders (front delt)': 1, 'shoulders (side delt)': .7, 'shoulders (rear delt)': .5 },
  biceps: { 'biceps (long head)': 1, 'biceps (short head)': .9, brachialis: .8 },
  triceps: { 'triceps (long head)': .8, 'triceps (lateral head)': 1, 'triceps (medial head)': 1 },
  forearms: { 'forearms (brachioradialis)': .6, 'forearms (wrist flexors)': 1, 'forearms (wrist extensors)': .6, 'forearms (finger flexors)': 0 },
  abdominals: { 'abs (upper)': 1, 'abs (lower)': .9, obliques: .7 },
  serratus: { 'serratus (serratus anterior)': 1 },
  'hip flexors': { 'hip flexors (iliopsoas)': 1 },
  lats: { lats: 1, 'teres major': .7 },
  'middle back': { 'middle back (rhomboids)': 1 },
  'lower back': { 'lower back (erector spinae)': 1 },
  traps: { 'traps (upper)': 1, 'traps (middle)': .7, 'traps (lower)': .5 },
  neck: { neck: 1 },
  'rotator cuff': { 'rotator cuff (supraspinatus)': 1, 'rotator cuff (infraspinatus)': 1, 'rotator cuff (teres minor)': .8, 'rotator cuff (subscapularis)': .8 },
  glutes: { 'glutes (maximus)': 1 },
  abductors: { 'abductors (glute medius)': 1, 'abductors (TFL)': .6 },
  adductors: { 'adductors (longus & brevis)': 1, 'adductors (magnus)': .8 },
  quadriceps: { 'quadriceps (rectus femoris)': .8, 'quadriceps (vastus lateralis)': 1, 'quadriceps (vastus medialis)': .9 },
  hamstrings: { 'hamstrings (biceps femoris)': 1, 'hamstrings (semitendinosus & semimembranosus)': 1 },
  calves: { 'calves (gastrocnemius)': 1, 'calves (soleus)': .8 },
  shins: { 'shins (tibialis anterior)': 1 },
};
const groupOf = {};
for (const [g, hs] of Object.entries(GROUPS)) for (const h in hs) groupOf[h] = g;
export const muscleGroup = m => groupOf[m] ?? m;
export const HANDS = 'forearms (finger flexors)';
export const GRIP = 'grip';
/** Groups with no rank on Home (their exercises still have their own rank). */
export const NOT_ON_HOME = new Set(['abductors', 'adductors', 'neck', 'rotator cuff', 'hip flexors', 'serratus', 'shins']);

/** Exercise -> {individual muscle: 0..1}. Older saved exercises only have groups, so those are split the usual way. */
export function muscles(e) {
  if (e._m) return e._m;
  let out = {};
  const put = (k, v) => { out[k] = Math.max(out[k] ?? 0, v); };
  for (const [k0, v] of Object.entries(e.m ?? {})) {
    const k = k0 === 'grip (finger flexors)' ? HANDS : k0;
    if (k === 'abdominals (rectus abdominis)') { put('abs (upper)', v); put('abs (lower)', v * .9); }
    else if (k === 'abdominals (obliques)') put('obliques', v);
    else if (k in groupOf) put(k, v);
  }
  if (!Object.keys(out).length) {
    const spread = (g, w) => {
      if (g === GRIP) return put(HANDS, w);
      for (const [h, s] of Object.entries(GROUPS[g] ?? (g in groupOf ? { [g]: 1 } : {}))) if (s > 0) put(h, w * s);
    };
    (e.s ?? []).forEach((g, i) => spread(g, e.w?.[i] ?? .3));
    (e.p ?? []).forEach(g => spread(g, 1));
  }
  Object.defineProperty(e, '_m', { value: out, configurable: true, enumerable: false });
  return out;
}

export const exercise = id => DB.exercises.get(id);

/** Rebuilds the exercise list: built-in ones, your changes to them, and your own. */
export function setExercises(builtIn, edited, custom) {
  const ed = new Map(edited.map(e => [e.i, e]));
  DB.exercises = new Map();
  for (const e of builtIn) DB.exercises.set(e.i, ed.get(e.i) ?? e);
  for (const e of custom) DB.exercises.set(e.i, { ...e, custom: true });
}

// ---------- Units ----------
const KG = 0.45359237, KM = 1.609344;
export const Units = {
  get w() { return DB.profile.kg ? 'kg' : 'lbs'; },
  get dist() { return DB.profile.kg ? 'km' : 'mi'; },
  toShown: lb => DB.profile.kg ? lb * KG : lb,
  fromShown: v => DB.profile.kg ? v / KG : v,
  distShown: mi => DB.profile.kg ? mi * KM : mi,
  distFromShown: v => DB.profile.kg ? v / KM : v,
  weight: lb => lb == null ? '' : String(Math.round(Units.toShown(lb) * 100) / 100),
  weightU: lb => `${Units.weight(lb)} ${Units.w}`,
  estU: lb => `${Math.round(Units.toShown(lb) * 10) / 10} ${Units.w}`,
  volume: lb => `${Math.round(Units.toShown(lb)).toLocaleString()} ${Units.w}`,
  distance: mi => mi == null ? '' : String(Math.round(Units.distShown(mi) * 100) / 100),
  time(sec) {
    if (sec == null) return '';
    const p = n => String(n).padStart(2, '0'); sec = Math.max(0, Math.floor(sec));
    return sec >= 3600 ? `${Math.floor(sec / 3600)}:${p(Math.floor(sec / 60) % 60)}:${p(sec % 60)}` : `${Math.floor(sec / 60)}:${p(sec % 60)}`;
  },
  /** "1:30" or "90" -> seconds. */
  parseTime(s) {
    const p = s.trim().split(':').map(x => x.trim());
    return p.some(x => !/^\d+$/.test(x)) ? null : p.reduce((a, x) => a * 60 + Number(x), 0);
  },
  duration(ms) {
    const s = Math.max(0, Math.floor(ms / 1000));
    return s >= 3600 ? `${Math.floor(s / 3600)}h ${Math.floor(s / 60) % 60}min` : `${Math.floor(s / 60)}min ${s % 60}s`;
  },
  rest: sec => sec <= 0 ? 'OFF' : sec % 60 === 0 ? `${sec / 60}min 0s` : sec > 60 ? `${Math.floor(sec / 60)}min ${sec % 60}s` : `${sec}s`,
  date: ms => new Date(ms).toLocaleDateString(undefined, { weekday: 'short', month: 'short', day: 'numeric', year: 'numeric' }),
  shortDate: ms => new Date(ms).toLocaleDateString(undefined, { month: 'short', day: 'numeric' }),
  /** One logged set as text. */
  set(type, s) {
    switch (type) {
      case 'WEIGHT': return `${Units.weight(s.w ?? 0)}${Units.w} x ${s.r ?? 0}`;
      case 'BODYWEIGHT': return `${s.r ?? 0} reps`;
      case 'TIMED': return Units.time(s.t ?? 0);
      case 'CARDIO': return `${Units.distance(s.d ?? 0)} ${Units.dist} · ${Units.time(s.t ?? 0)}`;
      default: return `${Units.weight(s.w ?? 0)}${Units.w} · ${Units.time(s.t ?? 0)}`;
    }
  },
};

// ---------- Stats ----------
const max = (a, f) => a.reduce((m, x) => Math.max(m, f(x)), 0);
const sum = (a, f) => a.reduce((m, x) => m + f(x), 0);

/** Estimated 1-rep max, Wathen (1994). Reps over 20 count as 20. */
export function e1rm(w, r) {
  if (w == null || r == null || w <= 0 || r <= 0) return 0;
  return r === 1 ? w : 100 * w / (48.8 + 53.8 * Math.exp(-.075 * Math.min(r, 20)));
}

export const METRICS = {
  E1RM: { label: 'Est. 1-rep max', of: s => max(s, x => e1rm(x.w, x.r)), show: v => Units.estU(v) },
  MAX_WEIGHT: { label: 'Heaviest', of: s => max(s, x => x.w ?? 0), show: v => Units.weightU(v) },
  VOLUME: { label: 'Volume', of: s => sum(s, x => (x.w ?? 0) * (x.r ?? 0)), show: v => Units.volume(v) },
  BEST_REPS: { label: 'Most reps', of: s => max(s, x => x.r ?? 0), show: v => `${Math.trunc(v)} reps` },
  TOTAL_REPS: { label: 'Total reps', of: s => sum(s, x => x.r ?? 0), show: v => `${Math.trunc(v)} reps` },
  TIME: { label: 'Longest time', of: s => max(s, x => x.t ?? 0), show: v => Units.time(v) },
  DISTANCE: { label: 'Distance', of: s => sum(s, x => x.d ?? 0), show: v => `${Units.distance(v)} ${Units.dist}` },
};
export const metricsFor = t => ({
  WEIGHT: ['E1RM', 'MAX_WEIGHT', 'VOLUME', 'BEST_REPS'], BODYWEIGHT: ['BEST_REPS', 'TOTAL_REPS'],
  TIMED: ['TIME'], CARDIO: ['DISTANCE', 'TIME'], WEIGHT_TIME: ['MAX_WEIGHT', 'TIME'],
}[t]);

const setsOf = (w, id) => w.items.filter(i => i.ex === id).flatMap(i => i.sets);

/** Every finished workout that included the exercise, oldest first. */
export const sessions = (id, workouts = DB.workouts) => workouts.filter(w => w.end != null)
  .map(w => ({ w, sets: setsOf(w, id).filter(s => s.x) })).filter(s => s.sets.length).sort((a, b) => a.w.start - b.w.start);

/** The sets from the last time this exercise was done (1 Rep Max tests don't count). */
export const previous = (id, exclude) => sessions(id, DB.workouts.filter(w => w.id !== exclude && !w.test)).at(-1)?.sets ?? [];

/** Compared with the last time you did each exercise, best single working set each time. */
export function changes(w) {
  const up = [], down = []; let compared = false;
  if (w.test) return { up, down, compared };
  const before = DB.workouts.filter(o => o.id !== w.id && o.start < w.start && !o.test && o.end != null).sort((a, b) => b.start - a.start);
  const working = (o, id) => setsOf(o, id).filter(s => s.x && !s.wu);
  for (const id of new Set(w.items.map(i => i.ex))) {
    const ex = exercise(id); const now = working(w, id);
    if (!ex || !now.length) continue;
    const last = before.map(o => working(o, id)).find(s => s.length);
    if (!last) continue;
    compared = true;
    const keys = { WEIGHT: ['MAX_WEIGHT', 'E1RM'], BODYWEIGHT: ['BEST_REPS'], TIMED: ['TIME'], WEIGHT_TIME: ['MAX_WEIGHT', 'TIME'], CARDIO: [] }[ex.t];
    const cmp = (label, a, b, show) => { if (a > 0 && b > 0 && Math.abs(a - b) >= .005) (b > a ? up : down).push({ ex, label, was: show(a), now: show(b) }); };
    for (const k of keys) cmp(METRICS[k].label, METRICS[k].of(last), METRICS[k].of(now), METRICS[k].show);
    if (ex.t === 'CARDIO') cmp('Furthest', max(last, s => s.d ?? 0), max(now, s => s.d ?? 0), METRICS.DISTANCE.show);
  }
  return { up, down, compared };
}

/** How hard each muscle worked in a workout: 0..1 (most-worked muscle = 1). */
export function muscleLoad(w) {
  const load = {};
  for (const i of w.items) {
    const e = exercise(i.ex), n = i.sets.filter(s => s.x).length;
    if (e && n) for (const [m, v] of Object.entries(muscles(e))) load[m] = (load[m] ?? 0) + n * v;
  }
  const top = Math.max(0, ...Object.values(load));
  if (top > 0) for (const m in load) load[m] /= top;
  return load;
}

/** The share of your body weight a bodyweight exercise moves (0 = not counted). */
export function bodyShare(e) {
  const n = e?.n.toLowerCase(); if (!n) return 0;
  const has = (...w) => w.some(x => n.includes(x));
  if (has('scapular', 'wall push', 'mini squat', 'plank to push')) return 0;
  if (has('assisted') && has('pull', 'chin')) return .7;
  if (has('pull-up', 'pull up', 'pullup', 'chin-up', 'chin up', 'muscle up')) return 1;
  if (has('handstand push')) return .92;
  if (has('bench dip')) return .5;
  if (/\bdips?\b/.test(n)) return .95;
  if (has('push-up', 'push up', 'pushup')) return has('knee') ? .49 : has('feet elevated', 'decline', 'exercise ball') ? .72 : has('incline') ? .48 : .64;
  if (has('inverted row', 'bodyweight row', 'australian')) return .6;
  if (e.t === 'BODYWEIGHT' && has('squat', 'lunge', 'step-up', 'step up')) return .88;
  return 0;
}
export function setVolume(e, s, bw) {
  const reps = s.r ?? 0; if (reps <= 0) return 0;
  const share = bodyShare(e);
  if (!(e?.t === 'BODYWEIGHT' || (share > 0 && e?.n.toLowerCase().includes('weighted')))) return (s.w ?? 0) * reps;
  return Math.max(0, (bw ?? 0) * share + (s.w ?? 0)) * reps;
}
export const volume = w => sum(w.items, i => sum(i.sets.filter(s => s.x), s => setVolume(exercise(i.ex), s, w.bw ?? DB.profile.bw)));
export const doneSets = w => sum(w.items, i => i.sets.filter(s => s.x).length);

// ---------- Time in a workout: pauses and idle time beyond 5 minutes are left out ----------
const IDLE = 5 * 60e3;
export function settle(w, at = Date.now()) {
  if (!w.pz) w.idle = (w.idle ?? 0) + Math.max(0, at - (w.lt || w.start) - IDLE);
  w.lt = at;
}
export function activeMs(w, now = Date.now()) {
  if (w.pz) return Math.max(0, w.pz - w.start - (w.idle ?? 0));
  return Math.max(0, now - w.start - (w.idle ?? 0) - Math.max(0, now - (w.lt || w.start) - IDLE));
}

// ---------- Body fat: compared as if you weighed a little more or less ----------
export const BODY_FAT = { m: ['6–12%', '13–17%', '18–24%', '25–31%', '32%+'], f: ['14–20%', '21–24%', '25–31%', '32–38%', '39%+'] };
function compareWeight(p, bw, reps) {
  if (!(p.bf >= 1 && p.bf <= 5)) return bw;
  const mid = p.male ? [.09, .15, .21, .28, .35] : [.17, .225, .28, .35, .42];
  const l = (1 - mid[p.bf - 1]) / (1 - mid[2]);
  return bw * Math.min(1.35, Math.max(.75, reps ? 1 / l : Math.sqrt(l)));
}

// ---------- Standards (V1): stronger than 5 / 20 / 50 / 80 / 95% of people who lift ----------
const PCT = [5, 20, 50, 80, 95];
export const LEVEL_NAMES = ['Beginner', 'Novice', 'Intermediate', 'Advanced', 'Elite'];
const AGE_M = [[13, .657], [15, .742], [17, .862], [19, .935], [22, .988], [27, 1], [32, 1], [37, .978], [42, .951], [47, .92], [52, .878], [57, .843], [62, .785], [67, .731], [72, .666], [77, .613], [82, .556]];
const AGE_F = [[13, .701], [15, .772], [17, .871], [19, .94], [22, 1], [27, 1], [32, .992], [37, .977], [42, .946], [47, .915], [52, .87], [57, .824], [62, .763], [67, .712], [72, .64], [77, .607], [82, .576]];
export function ageFactor(age, male) {
  if (age == null) return 1;
  const t = male ? AGE_M : AGE_F;
  if (age <= t[0][0]) return t[0][1];
  if (age >= t.at(-1)[0]) { const [a0, f0] = t.at(-2), [a1, f1] = t.at(-1); return Math.max(.3, f1 + (f1 - f0) / (a1 - a0) * (age - a1)); }
  const i = t.findLastIndex(x => x[0] <= age), [a0, f0] = t[i], [a1, f1] = t[i + 1];
  return f0 + (f1 - f0) * (age - a0) / (a1 - a0);
}

const std = id => DB.standards.get(id);
export const isReps = id => std(id)?.r === true;
export const isTimed = id => std(id)?.t === true;
export const isFlat = id => std(id)?.u === true;
const forSex = (s, p, m, f) => (p.male ? s[m] : f in s ? s[f] : s[m]);

/** The rows to use for you, and anything that makes your percentile less exact. */
export function fit(id, p = DB.profile) {
  const s = std(id); if (!s) return null;
  const rows = p.male ? s.m : s.f; if (!rows) return null;
  if (s.u) return { rows, problems: [] };
  if (p.bw == null) return null;
  const bw = compareWeight(p, p.bw, s.r || s.t), lo = rows[0][0], hi = rows.at(-1)[0], problems = [];
  if (p.bw < lo || p.bw > hi || bw < lo * .9 || bw > hi * 1.1) problems.push(`Your body weight is outside the ${Units.weightU(lo)} to ${Units.weightU(hi)} the standard covers.`);
  else if (bw >= lo && bw <= hi && rows.find(r => r[0] >= bw)[0] - rows.findLast(r => r[0] <= bw)[0] > 50) problems.push('The nearest body-weight rows are far apart.');
  if (p.age == null) problems.push("Your age isn't set, so no age adjustment is made.");
  else if (p.age < 14 || p.age > 75) problems.push(`The adjustment for age ${p.age} is less certain.`);
  const approx = forSex(s, p, 'a', 'af'); if (approx) problems.push(approx);
  return { rows, problems };
}

const MODES = { off: 0, accurate: 1, all: 2, ai: 3 };
/** V1 has research-grade data for only 11 exercises, so the website includes estimates unless you change it. Kept apart from the app's own setting. */
export const rankMode = p => MODES[p.webRank] ?? 2;
const isAi = (id, p) => !!forSex(std(id), p, 'ai', 'aif');

/** Does this exercise get a rank for you in your current mode? */
export function covers(id, p = DB.profile) {
  const m = rankMode(p);
  if (!m || !std(id) || (isAi(id, p) && m < 3)) return false;
  const f = fit(id, p);
  return !!f && (m >= 2 || !f.problems.length);
}

/** The star after an exercise's name: 'gold' (fits you closely), 'blue' (estimate), 'ai' or ''. */
export function star(id, p = DB.profile) {
  const m = rankMode(p), s = std(id);
  if (!m || !s) return '';
  if (isAi(id, p)) return m === 3 ? 'ai' : '';
  if (p.bw == null && !s.u) return forSex(s, p, 'a', 'af') == null ? 'gold' : m >= 2 ? 'blue' : '';
  const f = fit(id, p);
  return !f ? '' : !f.problems.length ? 'gold' : m >= 2 ? 'blue' : '';
}

/** Est. 1-rep max (or reps, or seconds) at each level for your sex, body weight and age. */
export function levels(id, p = DB.profile) {
  const rows = fit(id, p)?.rows; if (!rows) return null;
  if (isFlat(id)) return rows[0].slice(1);
  const bw = compareWeight(p, p.bw, isReps(id) || isTimed(id)), f = ageFactor(p.age, p.male) * (std(id).k ?? 1);
  let i = bw <= rows[0][0] ? 0 : Math.min(rows.findLastIndex(r => r[0] <= bw), rows.length - 2);
  const x0 = Math.log(rows[i][0]), x1 = Math.log(rows[i + 1][0]);
  return PCT.map((_, k) => {
    const v = j => Math.log(Math.max(rows[j][k + 1], .5));
    const slope = Math.min(1.5, Math.max(-2, (v(i + 1) - v(i)) / (x1 - x0)));
    return Math.exp(v(i) + slope * (Math.log(bw) - x0)) * f;
  });
}

/** Percentile among lifters, 0 to 99.9. */
export function percentile(id, value, p = DB.profile) {
  const lv = value > 0 ? levels(id, p) : null; if (!lv) return null;
  let r;
  if (value <= lv[0]) r = 5 * value / lv[0];
  else if (value >= lv[4]) r = 95 + 4.9 * (1 - Math.exp(-(value - lv[4]) / Math.max(1, lv[4] - lv[3])));
  else { const i = [0, 1, 2, 3].find(k => value < lv[k + 1]); r = PCT[i] + (PCT[i + 1] - PCT[i]) * (value - lv[i]) / (lv[i + 1] - lv[i]); }
  return Math.min(99.9, Math.max(0, r));
}
export const formatRanked = (id, v) => isTimed(id) ? Units.time(Math.round(v)) : isReps(id) ? `${Math.trunc(v)} reps` : Units.weightU(Math.round(v));

// ---------- Cable stacks and pulleys ----------
const ONE_SIDE = /one[- ]arm|single[- ]arm|one[- ]hand|single[- ]hand|alternat|concentration|one[- ]leg|single[- ]leg/;
const TWO_STACK = /crossover|cable fl|cross over|iron cross|overhead cable curl|rear delt fly/;
function stackFactor(id) {
  const e = exercise(id); if (e?.e !== 'Cable') return 1;
  const n = e.n.toLowerCase(), p = DB.profile, clamp = (v, hi) => Math.min(hi, Math.max(1, v));
  const usual = TWO_STACK.test(n) ? 2 : 1;
  const choice = !ONE_SIDE.test(n) && !/pulldown|row|crunch|pull through|shrug/.test(n);
  return (choice ? clamp(p.stk?.[id] ?? usual, 2) / usual : 1) / clamp(p.pul?.[id] ?? 1, 4);
}

/** The rankable number in some sets: best est. 1-rep max, most reps or longest time. Warm-ups never count. */
export function bestValue(id, sets, test = false) {
  const done = sets.filter(s => s.x && !s.wu);
  if (isFlat(id)) return max(done, s => s.w ?? 0);
  if (std(id)?.ul) return DB.profile.bw == null ? 0 : max(done, s => e1rm(DB.profile.bw + 2 * Math.max(0, s.w ?? 0), s.r));
  if (isTimed(id)) return max(done, s => s.t ?? 0);
  if (isReps(id)) return max(done, s => s.r ?? 0);
  const k = stackFactor(id), w = s => (s.w > 0 ? s.w : 1) * k, cap = std(id)?.rc ?? 20;
  const single = test ? max(done.filter(s => s.r === 1), w) : 0;
  return single || max(done, s => e1rm(w(s), s.r == null ? null : Math.min(s.r, cap)));
}

// ---------- Ranks ----------
const T = (label, badge, color) => ({ label, badge, color });
export const TIERS = [
  T('Wood 1', 'wood_1', '#D9B48A'), T('Wood 2', 'wood_2', '#C1925F'), T('Wood 3', 'wood_3', '#A06A3A'),
  T('Bronze 1', 'bronze_1', '#F3A774'), T('Bronze 2', 'bronze_2', '#E0803F'), T('Bronze 3', 'bronze_3', '#C0601F'),
  T('Silver 1', 'silver_1', '#DCE3EC'), T('Silver 2', 'silver_2', '#B6C2D1'), T('Silver 3', 'silver_3', '#8E9DB2'),
  T('Gold 1', 'gold_1', '#FFE27D'), T('Gold 2', 'gold_2', '#F7C743'), T('Gold 3', 'gold_3', '#DDA21A'),
  T('Platinum 1', 'platinum_1', '#97F2EA'), T('Platinum 2', 'platinum_2', '#52D8D0'), T('Platinum 3', 'platinum_3', '#1FB4AE'),
  T('Diamond 1', 'diamond_1', '#94C8FF'), T('Diamond 2', 'diamond_2', '#529DFF'), T('Diamond 3', 'diamond_3', '#2371E0'),
  T('Champion', 'champion', '#FF6FB5'), T('Legend', 'legend', '#A64DFF'),
].map((t, i) => ({ ...t, i }));
export const tierOf = pct => TIERS[Math.min(19, Math.max(0, Math.floor(pct / 5)))];
export const topLabel = pct => `Top ${Math.min(100, Math.max(1, Math.trunc(100 - pct)))}%`;

const HOLD = 24 * 3600e3;
/** Each ranked exercise -> {ex, value, pct}. The best of your sessions in the 24 hours up to the last time you did it. */
export function allRanks(workouts = DB.workouts, p = DB.profile) {
  const by = new Map();
  for (const w of workouts) {
    if (w.end == null) continue;
    for (const id of new Set(w.items.map(i => i.ex))) {
      if (!covers(id, p)) continue;
      const value = bestValue(id, setsOf(w, id), w.test);
      if (value > 0) by.set(id, [...(by.get(id) ?? []), { start: w.start, value, test: w.test }]);
    }
  }
  const out = new Map();
  for (const [id, list] of by) {
    const ex = exercise(id); if (!ex) continue;
    // A 1 Rep Max test sets the rank; workouts since then can only raise it.
    const tests = list.filter(s => s.test), test = max(tests, s => s.start);
    const testValue = max(tests.filter(s => s.start >= test - HOLD), s => s.value);
    const after = list.filter(s => !s.test && (!tests.length || s.start > test)), latest = max(after, s => s.start);
    const value = Math.max(testValue, max(tests.length ? after : after.filter(s => s.start >= latest - HOLD), s => s.value));
    const pct = percentile(id, value, p);
    if (pct != null) out.set(id, { ex, value, pct });
  }
  return out;
}

export function isGrip(e) {
  if (isFlat(e.i)) return true;
  const m = muscles(e), f = m[HANDS];
  return f != null && f >= .75 && f >= Math.max(0, ...Object.values(m));
}
/** The muscle group of an exercise's top muscle. */
export function mainGroup(e) {
  const m = muscles(e), top = Math.max(0, ...Object.values(m));
  if (!top) return e.p?.[0] ?? '';
  const gs = [...new Set(Object.keys(m).filter(k => m[k] === top).map(muscleGroup))];
  return e.p?.find(g => gs.includes(g)) ?? gs[0];
}
export function shownGroup(e, p = DB.profile) { const g = mainGroup(e); return p.grip && isGrip(e) && g === 'forearms' ? GRIP : g; }
function groupsOf(e, p) {
  const main = [mainGroup(e)].filter(g => !NOT_ON_HOME.has(g));
  if (!p.grip || !isGrip(e)) return main;
  return isFlat(e.i) ? [GRIP] : [...main.filter(g => g !== 'forearms'), GRIP];
}

/** Muscle group -> {pct, top}: the average of two ranked exercises (your picks from the app, or your top two). */
export function groupRanks(ranks, p = DB.profile) {
  const by = {}, out = {};
  for (const r of ranks.values()) for (const g of groupsOf(r.ex, p)) (by[g] ??= []).push(r);
  for (const [g, l] of Object.entries(by)) {
    const picks = p.gp?.[`${p.rankMode}/lifters|${g}`] ?? [];
    if (picks.length === 1 && picks[0] === '-') continue;
    const chosen = picks.map(id => l.find(r => r.ex.i === id)).filter(Boolean).slice(0, 2);
    const top = chosen.length ? chosen : l.sort((a, b) => b.pct - a.pct).slice(0, 2);
    out[g] = { pct: sum(top, r => r.pct) / top.length, top };
  }
  return out;
}
/** Overall: the average of your muscle groups' ranks. */
export function overall(ranks, p = DB.profile) {
  const g = Object.values(groupRanks(ranks, p));
  return g.length ? sum(g, x => x.pct) / g.length : null;
}

/** What a set needs (reps, or time) to reach [target] percentile. */
export function rankUpNeed(ex, s, prev, target) {
  const id = ex.i, w = s.w ?? prev?.w;
  const first = (n, set, show) => {
    for (let i = 1; i <= n; i++) if ((percentile(id, bestValue(id, [{ ...set(i), x: true }])) ?? 0) >= target) return show(i);
    return 'N/A';
  };
  if (isFlat(id)) return first(400, i => ({ w: i }), i => Units.weight(i));
  switch (ex.t) {
    case 'WEIGHT': return w == null ? 'N/A' : first(30, i => ({ w, r: i }), String);
    case 'BODYWEIGHT': return first(300, i => ({ w: s.w, r: i }), String);
    case 'TIMED': return first(1800, i => ({ t: i }), Units.time);
    case 'WEIGHT_TIME': return w == null ? 'N/A' : first(1800, i => ({ w, t: i }), Units.time);
    default: return '';
  }
}

// ---------- Backups ----------
/** The same backup.json the Android app writes, so its Restore can read this file. */
export const backup = () => ({
  app: 'Loadout', version: 1, routines: DB.routines, workouts: DB.workouts, custom: DB.custom, profile: DB.profile, edited: DB.edited,
});

/** Reads one file out of a zip, without a library. */
async function unzip(buf, name) {
  const v = new DataView(buf), dec = new TextDecoder();
  let e = buf.byteLength - 22;
  while (e >= 0 && v.getUint32(e, true) !== 0x06054b50) e--;
  if (e < 0) throw new Error('That zip looks damaged.');
  let p = v.getUint32(e + 16, true);
  for (let n = v.getUint16(e + 10, true); n > 0; n--) {
    const method = v.getUint16(p + 10, true), size = v.getUint32(p + 20, true), nl = v.getUint16(p + 28, true), at = v.getUint32(p + 42, true);
    if (dec.decode(new Uint8Array(buf, p + 46, nl)) === name) {
      const from = at + 30 + v.getUint16(at + 26, true) + v.getUint16(at + 28, true), data = new Blob([new Uint8Array(buf, from, size)]);
      return method === 0 ? data.text() : new Response(data.stream().pipeThrough(new DecompressionStream('deflate-raw'))).text();
    }
    p += 46 + nl + v.getUint16(p + 30, true) + v.getUint16(p + 32, true);
  }
  throw new Error("That zip isn't a Loadout backup.");
}

/** Reads a Loadout backup (.zip or .json) and checks it. Changes nothing. */
export async function readBackup(file) {
  const buf = await file.arrayBuffer(), head = new Uint8Array(buf, 0, Math.min(2, buf.byteLength));
  const text = head[0] === 0x50 && head[1] === 0x4b ? await unzip(buf, 'backup.json') : new TextDecoder().decode(buf);
  let o; try { o = JSON.parse(text); } catch { throw new Error("That file isn't a Loadout backup."); }
  const items = l => Array.isArray(l) && l.every(x => typeof x?.id === 'string' && Array.isArray(x.items) && x.items.every(i => typeof i.ex === 'string' && Array.isArray(i.sets)));
  const ms = t => typeof t === 'string' ? new Date(t).getTime() : t;
  if (!o || (!o.workouts && !o.routines)) throw new Error("That file isn't a Loadout backup.");
  const r = { merge: !!o.merge, workouts: o.workouts ?? [], routines: o.routines ?? [], custom: o.custom ?? [], edited: o.edited ?? [], profile: o.profile ?? null,
    files: o.files && typeof o.files === 'object' ? o.files : {}, web: o.web && typeof o.web === 'object' ? o.web : {} };
  if (!items(r.workouts) || !items(r.routines) || ![...r.custom, ...r.edited].every(e => typeof e?.i === 'string' && typeof e.n === 'string' && e.t in TYPES))
    throw new Error('Some of that backup is damaged, so nothing was changed.');
  r.workouts = r.workouts.map(w => ({ ...w, start: ms(w.start), end: ms(w.end) }));
  if (!r.workouts.every(w => Number.isFinite(w.start) && (w.end == null || Number.isFinite(w.end)))) throw new Error('Some of that backup is damaged, so nothing was changed.');
  return r;
}
export const TYPES = { WEIGHT: 1, BODYWEIGHT: 1, TIMED: 1, CARDIO: 1, WEIGHT_TIME: 1 };
