// 1 Rep Max mode: test your true max on a ranked exercise. The result is saved as a one-exercise workout marked as a
// test, and sets your rank for that exercise (later workouts only count if they beat it).
import * as C from '../core.js';
import { DB, Units, TIERS, exercise } from '../core.js';
import { $, $$, A, I, S, act, api, back, badge, buzz, choose, confirm, emit, esc, fileJson, go, gone, home, on, panel, persist, put, redraw, restorer, setFileJson, setProfile, sheet, starred, thumb, top, trash } from '../ui.js';
import { dumbbell } from './tools.js';

// The test in progress: {id, startedAt, rows: [{w, r, t, x}]}. The Android app keeps it only in memory; a web page can be
// reloaded by the phone at any time, so here it is saved (on this phone only) and picked up again when you reopen the exercise.
persist('onermTest', null, false);
// Info cards (Warm-up plan, Form, Safety) you've folded up; remembered between tests.
persist('onermFolded', []);

const LIST = 'onerm_list.json';
/** The 1 Rep Max effects play unless they're switched off (Settings, or the phone's reduced motion). */
const fxOn = () => DB.profile.xa !== false && !matchMedia('(prefers-reduced-motion: reduce)').matches;

// ---------- Prep, form and safety notes (a big file, so it's fetched the first time 1 Rep Max mode is opened) ----------
let notes = null, notesAsked = null;
const loadNotes = () => notesAsked ??= fetch('data/onerm_notes.json').then(r => r.ok ? r.json() : {}).catch(() => ({}))
  .then(n => { notes = n; if (top().s === 'test' && n[top().id] && !document.activeElement?.matches('input')) redraw(); });

// ---------- The list and the numbers a test starts from ----------
/** Exercises a max test makes sense for: ranked for you (★) and scored on a max weight, max reps or a hold. */
export const canTest = id => C.covers(id) && ['WEIGHT', 'BODYWEIGHT', 'TIMED'].includes(exercise(id)?.t);
/** Exercises you added to the list before doing them. */
const added = () => { const a = fileJson(LIST, []); return Array.isArray(a) ? a.filter(x => typeof x === 'string') : []; };
const add = id => added().includes(id) ? null : setFileJson(LIST, [...added(), id]);
restorer('onerm', d => add(d.exerciseId));

const setsOf = (w, id) => w.items.filter(i => i.ex === id).flatMap(i => i.sets);
const finished = () => DB.workouts.filter(w => w.end != null);
/** Rounds to a loadable weight: 5 lb or 2.5 kg. */
const loadable = lb => { const step = DB.profile.kg ? 2.5 : 5; return Units.fromShown(Math.round(Units.toShown(lb) / step) * step); };
/** Your best so far for the warm-up plan: your rank's number, or your best from any workout. */
const best = id => C.allRanks().get(id)?.value ?? (Math.max(0, ...finished().map(w => C.bestValue(id, setsOf(w, id)))) || null);
/** One set's own number: a grip squeeze is just its reading. */
const oneSet = (id, s, test) => !s.x || s.wu ? 0 : C.isFlat(id) ? s.w ?? 0 : C.bestValue(id, [s], test);
/** The logged set your current rank comes from (or your best set ever if you're not ranked), as a fresh, unticked set. */
function bestSet(id) {
  const sets = finished().flatMap(w => setsOf(w, id)).filter(s => s.x && !s.wu); if (!sets.length) return null;
  const v = s => oneSet(id, s, true), top1 = l => l.reduce((a, s) => a && v(a) >= v(s) ? a : s, null), target = C.allRanks().get(id)?.value;
  const s = (target != null && top1(sets.filter(x => Math.abs(v(x) - target) < .01))) || top1(sets), out = { x: false };
  for (const k of 'wrtd') if (s[k] != null) out[k] = s[k];
  return out;
}
const blankRow = id => C.isReps(id) || C.isTimed(id) ? { x: false } : { r: 1, x: false };
/** Starts a test with one set filled in from the set your rank comes from (add more as you go). Reopening the same exercise carries on. */
function begin(id) {
  const t = DB.onermTest;
  if (t?.id === id && t.rows.length) return;
  DB.onermTest = { id, startedAt: Date.now(), rows: [bestSet(id) ?? blankRow(id)] }; put('onermTest');
}
let saveTimer;
/** Ticks save at once, typing a moment later. */
function saveTest(now = true) { clearTimeout(saveTimer); if (now) put('onermTest'); else saveTimer = setTimeout(() => put('onermTest'), 300); }
function clearTest() { clearTimeout(saveTimer); DB.onermTest = null; shown = null; return put('onermTest'); }
const ticked = () => DB.onermTest?.rows.filter(s => s.x) ?? [];

// ---------- What to put in the weight box, and cable settings ----------
// The same name checks core.js uses for cable stacks (it keeps them to itself).
const ONE_SIDE = /one[- ]arm|single[- ]arm|one[- ]hand|single[- ]hand|alternat|concentration|one[- ]leg|single[- ]leg/;
const TWO_STACK = /crossover|cable fl|cross over|iron cross|overhead cable curl|rear delt fly/;
const HELD_2 = /pullover|goblet|halo|pirate ship|plie dumbbell squat|seated triceps press|single dumbbell|standing dumbbell triceps extension|two-arm dumbbell triceps extension|kettlebell overhead triceps|vertical swing|kettlebell swing|plate raise|plate twist|plate curl/;
const LEGS = ['quadriceps', 'hamstrings', 'glutes', 'calves', 'adductors', 'abductors', 'shins', 'hip flexors'];
/** A both-arm cable move you can do on one stack or with a handle on each of two stacks (not pulldowns, rows, crunches). */
const stackChoice = e => e.e === 'Cable' && !ONE_SIDE.test(e.n.toLowerCase()) && !/pulldown|row|crunch|pull through|shrug/.test(e.n.toLowerCase());
const usualStacks = e => TWO_STACK.test(e.n.toLowerCase()) ? 2 : 1;
/** What to put in the weight box for this exercise: one dumbbell / one arm, or the total. */
export function weightHint(e) {
  const n = e.n.toLowerCase(), oneSide = ONE_SIDE.test(n), held = HELD_2.test(n), legs = LEGS.includes(e.p?.[0]);
  const limb = legs ? 'leg' : 'arm', limbs = legs ? 'both legs together' : 'both arms together', q = e.e;
  if (e.t === 'BODYWEIGHT') return "No weight to log – reps only (you're lifting your body weight).";
  if (e.t === 'TIMED') return 'No weight to log – just the time.';
  if (e.t === 'CARDIO') return 'No weight to log – distance and time.';
  if (e.t === 'WEIGHT_TIME') return /sled|drag/.test(n) ? 'Log the weight loaded on the sled, plus how long you went.'
    : /farmer|suitcase|fat grip|bottoms-up|pinch carry/.test(n) ? 'Log the weight in one hand (one dumbbell, kettlebell or handle), plus how long you held or carried it.'
      : 'Log the total weight (bar or frame plus plates), plus how long you held or carried it.';
  if (n.includes('weighted vest')) return "Log only the vest's weight – not your body weight.";
  if (n.startsWith('weighted') && /pull|dip|chin/.test(n)) return 'Log only the extra weight you add (belt, vest or dumbbell) – not your body weight.';
  if (q === 'Barbell' || q === 'EZ Bar') return n.includes('smith') ? "Log the total plates on both sides (Smith bars vary; add the bar's weight if it's marked)."
    : oneSide ? `Log the total on the bar (bar + plates), even though you work one ${limb} at a time.`
      : 'Log the total weight: the bar plus all plates on both sides (an Olympic bar is 45 lb / 20 kg; EZ bars are often 15–25 lb).';
  if (q === 'Dumbbell') return held ? 'Log the weight of the one dumbbell you hold with both hands.'
    : oneSide ? (legs ? 'Log the weight of ONE dumbbell (the one you hold), even though you work one leg at a time.' : 'Log the weight of the one dumbbell in your working hand.')
      : 'Log the weight of ONE dumbbell, not both added together (two 30 lb dumbbells → 30).';
  if (q === 'Kettlebell') return held ? 'Log the weight of the one kettlebell you hold with both hands.' : /two|double/.test(n) ? 'Log the weight of ONE kettlebell, not both added together.' : 'Log the weight of the kettlebell.';
  if (q === 'Cable') return (oneSide ? `Log the stack weight on the one ${legs ? 'ankle strap or handle' : 'handle'} you're using (one ${limb}).`
    : stackChoice(e) && usualStacks(e) === 2 ? "Log the weight on ONE stack (each hand's stack), not both added together. Both handles on one stack? Pick 1 stack."
      : stackChoice(e) ? 'Log the stack weight (both hands on one handle or bar – the number the pin is in). A handle on each of two stacks? Log one stack\'s weight and pick 2 stacks.'
        : 'Log the stack weight (both hands on one handle or bar – the number the pin is in).') + " If the pulley isn't 1:1 (e.g. 2:1), tap Pulley to pick its ratio.";
  if (q === 'Machine') return oneSide ? `Log the weight for the one ${limb} you're working.`
    : /leverage|leg press|hack squat|t-bar|sled|plate/.test(n) ? `Log the total plates loaded on both sides (not counting the machine's own weight), ${limbs}.` : `Log the stack weight (${limbs} – the number the pin is in).`;
  if (q === 'Bands') return "Log the band's resistance if it's marked, otherwise leave the weight blank.";
  if (q === 'Medicine Ball' || q === 'Exercise Ball') return 'Log the weight of the ball.';
  return `Log the total weight you move (${limbs}).`;
}
const clamp = (v, hi) => Math.min(hi, Math.max(1, v));
/** Cable settings, saved per exercise: the pulley ratio (tap to change) and, for a both-arm move, 1 or 2 stacks. Ranks count them. */
function stackChip(e) {
  if (e.e !== 'Cable') return '';
  const p = DB.profile, r = clamp(p.pul?.[e.i] ?? 1, 4), n = clamp(p.stk?.[e.i] ?? usualStacks(e), 2);
  return `<div class="o-chips">${act('oPulley', `Pulley ${r}:1`, r !== 1 ? 'on' : '', `data-id="${esc(e.i)}"`)}${stackChoice(e) ? `<span>${[1, 2].map(k => act('oStacks', k === 1 ? '1 stack' : '2 stacks', n === k ? 'on' : '', `data-id="${esc(e.i)}" data-v="${k}"`)).join('')}</span>` : ''}</div>`;
}

// ---------- Typos: a set far above what you've done before asks first ----------
/** What's unusual about set [s] of [ex] ("405 lbs", "60 reps", or both), or null. [others]: your other ticked sets right now. */
export function sanity(ex, s, others = []) {
  if (s.wu) return null;
  const done = [...finished().flatMap(w => setsOf(w, ex.i)), ...others].filter(x => x.x && !x.wu), mx = a => a.length ? Math.max(...a) : null;
  const w = (ex.t === 'WEIGHT' || ex.t === 'WEIGHT_TIME' || ex.t === 'BODYWEIGHT') && s.w > 0 ? s.w : null, r = (ex.t === 'WEIGHT' || ex.t === 'BODYWEIGHT') && s.r > 0 ? s.r : null;
  const prevW = mx(done.map(x => x.w).filter(v => v > 0));
  // Reps are judged against your sets at this weight or lighter: lots of reps with a light weight is normal.
  const comparable = w == null ? done : done.filter(x => (x.w ?? 0) <= w), prevR = mx(comparable.map(x => x.r).filter(v => v > 0));
  const lighterThanEver = w != null && done.length > 0 && !comparable.some(x => x.r > 0);
  // With no history, a set in the top half percent of lifters is worth a second look.
  const elite = prevW == null && C.covers(ex.i) && (C.percentile(ex.i, oneSet(ex.i, { ...s, x: true }, false)) ?? 0) >= 99.5;
  const highW = w != null && (w > 1000 || (prevW != null && w > prevW * 1.5 && w - prevW >= 20) || (prevW == null && elite));
  const highR = r != null && (r > 300 || (prevR != null ? r > Math.max(prevR * 2, prevR + 15) : lighterThanEver ? false : r > (ex.t === 'BODYWEIGHT' ? 100 : 50) || elite));
  return highW && highR ? `${Units.weightU(w)} × ${r} reps` : highW ? Units.weightU(w) : highR ? `${r} reps` : null;
}
/** Asks about it; true = it counts. A tap outside is "No", the safe answer. */
const askSanity = what => sheet(`<div style="font-size:44px">⚠️</div><h2 class="red" style="font-size:22px">Unusually high</h2><p style="font-size:17px">${esc(what)} has been detected as unusually high. Are you sure?</p>
  <div class="row" style="width:100%"><button class="btn o-no" data-pick="">No</button><button class="btn" data-pick="y">Yes</button></div>
  <p class="sub small">If this is just for fun, make sure to untick the set after, as this ruins your badge progress and rankings.</p>`, 'up').then(Boolean);

// ---------- Rank changes while you test: rises pop up as you tick, falls wait until Finish Test ----------
let shown = null; // the ranks on show for the test in progress: {key, tier, overall}
function onShow() {
  const t = DB.onermTest;
  if (shown?.key !== t.startedAt) { const r = C.allRanks(), o = C.overall(r), mine = r.get(t.id); shown = { key: t.startedAt, tier: mine ? C.tierOf(mine.pct).i : -1, overall: o == null ? -1 : C.tierOf(o).i }; }
  return shown;
}
/** The test so far as a workout, so ticking a set changes ranks exactly like a workout does. */
const liveWorkout = t => ({ id: `onerm-${t.startedAt}`, name: '1RM test', start: t.startedAt, end: Date.now(), test: true, items: [{ ex: t.id, rest: 180, sets: t.rows.filter(s => s.x) }] });
/** The pop-ups owed for exercise [id] with [workouts] as your history. [final] = the test is saved, so falls show too. */
function rankPops(id, b, workouts, final) {
  const e = exercise(id), pops = []; if (!e || !C.covers(id)) return pops;
  const after = C.allRanks(workouts), a = after.get(id), o = C.overall(after);
  const check = (title, was, pct, up) => {
    const t = C.tierOf(pct).i;
    if (t > was && up) pops.push({ title, sub: up, tier: TIERS[t], pct, from: was < 0 ? null : TIERS[was] });
    else if (t < was && final) pops.push({ title, sub: 'Rank down', tier: TIERS[t], pct, from: TIERS[was], down: true });
    return Math.max(t, was);
  };
  if (a) b.tier = check(e.n, b.tier, a.pct, b.tier < 0 ? 'Ranked!' : 'Rank up!');
  if (o != null) b.overall = check('Overall rank', b.overall, o, b.overall < 0 ? '' : 'Your overall rank went up!');
  return pops;
}
async function showPops(pops) {
  for (const p of pops) await sheet(`<b class="${p.down ? 'red' : 'sub'}">${p.sub}</b>${badge(p.tier, 170)}<h2 style="color:${p.tier.color}">${p.tier.label}</h2>
    <p>${esc(p.title)}<br>${p.from ? `<b style="color:${p.from.color}">${p.from.label}</b> <b class="${p.down ? 'red' : 'green'}">→</b> <b style="color:${p.tier.color}">${p.tier.label}</b><br>` : ''}<span class="sub">${C.topLabel(p.pct)} of lifters</span></p><button class="btn go" data-pick="">${p.down ? 'OK' : 'Nice'}</button>`, 'up');
}

// ---------- The button on the Workout tab: darker and more serious than the others ----------
panel('workoutTab', 'onerm', 10, () => {
  if (!C.rankMode(DB.profile)) return '';
  const t = DB.onermTest, e = t && ticked().length ? exercise(t.id) : null;
  return `<button class="o-btn ${fxOn() ? 'hot' : ''}" data-a="oList"><span class="o-cup">🏆</span><span class="grow"><b>1 REP MAX MODE</b><span class="sub small">Test your true max for your most accurate rank</span></span><span class="o-chev">›</span></button>
    ${e ? act('oOpen', `<b>1 Rep Max test in progress</b><span class="sub small">${esc(e.n)} · not saved until you tap Finish</span>`, 'o-resume', `data-id="${esc(e.i)}"`) : ''}`;
});

// ---------- The list of exercises to test ----------
const SORTS = [['most', 'Most experience'], ['least', 'Least experience'], ['high', 'Highest rank'], ['low', 'Lowest rank'], ['mostTests', 'Most 1RM tested'], ['leastTests', 'Least 1RM tested']];
const view = { sort: 'most', tested: true, untested: true }; // kept while the app is open, as on Android
const times = (n, w) => `${w} ${n} time${n === 1 ? '' : 's'}`;
function listHtml(st) {
  const ranks = C.allRanks(), counts = {}, tests = {}, bump = (o, id) => { o[id] = (o[id] ?? 0) + 1; };
  for (const w of finished()) {
    new Set(w.items.map(i => i.ex)).forEach(id => bump(counts, id));
    if (w.test) new Set(w.items.filter(i => i.sets.some(s => s.x)).map(i => i.ex)).forEach(id => bump(tests, id));
  }
  const list = [...new Set([...Object.keys(counts), ...added()])].filter(canTest);
  const words = (st.q ?? '').toLowerCase().split(' ').filter(Boolean), name = id => exercise(id).n, n = id => counts[id] ?? 0, t = id => tests[id] ?? 0;
  // Exercises with no rank yet count as the very lowest rank.
  const pct = id => ranks.get(id)?.pct ?? -1;
  const key = { most: id => -n(id), least: n, high: id => -pct(id), low: pct, mostTests: id => -t(id), leastTests: t }[view.sort];
  const hit = list.filter(id => words.every(w => name(id).toLowerCase().includes(w)) && (t(id) > 0 ? view.tested : view.untested))
    .sort((a, b) => key(a) - key(b) || (name(a) < name(b) ? -1 : name(a) > name(b) ? 1 : 0));
  const going = DB.onermTest && ticked().length ? DB.onermTest.id : null;
  return `${words.length ? '' : `<p class="sub" style="font-size:14px">Pick an exercise to test your true one-rep max (or max reps for bodyweight moves). Your result sets your rank for it – later routines only change it if they beat it.</p>`}
    ${words.length && !hit.length ? `<p class="sub">No exercise in your list matches "${esc(st.q)}". Add it below if it's not here yet.</p>` : ''}
    ${hit.map(id => { const e = exercise(id), r = ranks.get(id), tier = r && C.tierOf(r.pct); return `<div class="o-row"><button class="grow" data-a="oOpen" data-id="${esc(id)}">${thumb(e, 48)}<span><span class="o-name">${starred(e)}</span>
      <span class="sub">${n(id) ? times(n(id), 'Completed') : 'Not completed yet'}</span>${t(id) ? `<span class="sub">${times(t(id), '1RM tested')}</span>` : ''}${going === id ? '<span class="o-gold">Test in progress</span>' : ''}</span>
      <span class="o-rank">${tier ? `${badge(tier, 34)}<span style="color:${tier.color}">${tier.label}</span>` : ''}</span></button>
      ${act('exercise', 'ⓘ', 'info', `data-id="${esc(id)}" aria-label="About this exercise"`)}${n(id) ? '' : act('oRemove', '✕', 'x', `data-id="${esc(id)}" aria-label="Remove from the list"`)}</div>`; }).join('')}
    ${list.length && !hit.length && !words.length ? '<p class="sub">No exercises match the filter.</p>' : ''}${list.length ? '' : '<p class="sub">No ranked exercises done yet. Add one below, or log a routine first.</p>'}
    ${act('oAdd', '+ Add an exercise', 'btn blue')}${st.msg ? `<p class="red small">${st.msg}</p>` : ''}`;
}
S.onerm = st => {
  loadNotes();
  const off = !view.tested + !view.untested;
  return `<div class="top"><button data-a="back" aria-label="Back">‹ Back</button><b>1 Rep Max</b>${act('oSearch', '🔍', '', 'aria-label="Search"')}</div>
    ${st.searching ? `<div class="o-search"><input type="search" id="oq" data-in="oQ" value="${esc(st.q)}" placeholder="Search your 1 Rep Max exercises" autocomplete="off" enterkeyhint="search" aria-label="Search your 1 Rep Max exercises">${act('oSearch', '✕', 'dots', 'aria-label="Close search"')}</div>` : ''}
    <div class="o-bar">${act('oSort', `Sort: ${SORTS.find(s => s[0] === view.sort)[1]} ▾`, 'btn')}${act('oFilter', `Filter${off ? ' (1 of 2)' : ''} ▾`, 'btn')}</div>
    <div class="scroll o-list" id="olist">${listHtml(st)}</div>`;
};
const filterHtml = () => `<p>Filter</p>${[['tested', '1 Rep Max tested'], ['untested', 'Not tested yet']].map(([k, l]) => `<button class="btn o-check" data-a="oFlip" data-k="${k}" aria-pressed="${view[k]}">${view[k] ? '☑' : '☐'}&nbsp; ${l}</button>`).join('')}<button class="btn go" data-pick="">Done</button>`;

// ---------- The test ----------
let cx = null; // the exercise on the test screen: what kind it is, your rank, your last test
function context(id) {
  const e = exercise(id), timed = C.isTimed(id), reps = C.isReps(id) || timed, rank = C.allRanks().get(id), last = C.sessions(id, DB.workouts.filter(w => w.test)).at(-1);
  const next = rank ? (Math.floor(rank.pct / 5) + 1) * 5 : 5;
  return { id, e, timed, reps, squeeze: C.isFlat(id), rank, last, prev: last?.sets ?? [], target: next < 100 ? next : null, fmt: v => reps ? C.formatRanked(id, v) : Units.estU(v) };
}
/** A card that folds up when you tap its title; open by default, and it stays the way you leave it. Lines are bullets; {plain} is a line without one. */
function section(title, color, lines) {
  const open = !DB.onermFolded.includes(title);
  return `<div class="card o-sec"><button data-a="oFold" data-t="${title}" aria-expanded="${open}"><i style="background:${color}"></i><b>${title}</b><span style="color:${color}">${open ? '▾' : '▸'}</span></button>${open ? lines.map(b => b.plain ? `<p class="sub small plain">${esc(b.plain)}</p>` : `<p>${esc(b)}</p>`).join('') : ''}</div>`;
}
/** Kept to the minimum that does the job: get warm, wake the muscles up, then a few ramp-up sets. */
function warmUp(c, n) {
  const b = best(c.id), out = ['2–3 minutes of easy movement to get warm (a brisk walk, bike or rower).'], easy = lo => Math.max(lo, Math.round(b * .35));
  const wake = n?.prep?.find(x => !/min\b|cardio|bike|rowing|row\b|walk|jog/i.test(x)); if (wake) out.push(wake);
  if (c.squeeze) out.push("Finger placement: wrap your whole hand around the handle, with the middle of your fingers (between the first and second knuckles) on the bar you squeeze and the base of your palm against the other side. Your second knuckles should bend to about a right angle. If only your fingertips reach, the handle is too wide; if your fingers curl right around, it's too narrow – move it a notch.",
    'One practice squeeze with each hand at about half effort.', 'Then 3 all-out squeezes with each hand, resting about a minute before using the same hand again.');
  else if (c.timed) out.push(b ? `One easy hold of about ${easy(5)} seconds, then rest 2–3 minutes.` : 'One easy hold of 10–20 seconds, then rest 2–3 minutes.', 'Then one all-out hold: good form only, stop the clock when your form breaks.');
  else if (c.reps) out.push(b ? `One easy set of about ${easy(1)} reps, then rest 2–3 minutes.` : 'One easy set of a few reps, well short of failure, then rest 2–3 minutes.', "Then one all-out set: strict reps only, stop at the first rep you can't do with good form.");
  else if (b && !DB.standards.get(c.id)?.ul) {
    out.push({ plain: `Based on your current best of about ${c.fmt(b)}:` }, ...[[.5, 5, 'warm-up'], [.7, 3, 'warm-up'], [.85, 1, 'warm-up'], [.95, 1, 'attempt 1'], [1, 1, 'attempt 2']].map(([f, k, l]) => `${Units.weightU(loadable(b * f))} × ${k}  (${l}, ${Math.round(f * 100)}%)`),
      `Optional attempt 3: about ${Units.weightU(loadable(b * 1.04))}, only if attempt 2 moved fast and clean.`, 'Rest 1–2 minutes between warm-ups and about 3 minutes before each heavy single.');
  } else out.push('No previous numbers yet: 5 easy reps, then 3 moderate, then singles in small jumps until the weight slows down a lot.', 'Rest about 3 minutes before each heavy single.');
  return section('Warm-up plan', 'var(--blue)', out);
}
const need = (c, s, i) => c.target == null ? 'max' : C.rankUpNeed(c.e, s, c.prev[i], c.target);
const cols = c => `style="grid-template-columns:.5fr ${c.reps ? '' : '1.4fr '}1.2fr 1fr 52px 36px"`;
function rowsHtml(c) {
  const box = (k, v, ph, i, label, mode) => `<input data-in="oSet" data-k="${k}" data-i="${i}" value="${v ?? ''}" placeholder="${ph ?? 0}" inputmode="${mode}" autocomplete="off" enterkeyhint="done" aria-label="${label}">`;
  return DB.onermTest.rows.map((s, i) => { const pv = c.prev[i]; return `<div class="o-set ${s.x ? 'done' : ''}" id="or${i}" ${cols(c)}><span class="sub">${i + 1}</span>
    ${c.reps ? '' : box('w', Units.weight(s.w), pv?.w != null ? Units.weight(pv.w) : 0, i, c.squeeze ? 'Squeeze' : 'Weight', 'decimal')}
    ${c.squeeze ? `<span class="sub">${i % 2 ? 'Left' : 'Right'}</span>` : c.timed ? box('t', s.t, pv?.t, i, 'Seconds', 'numeric') : box('r', s.r, pv?.r, i, 'Reps', 'numeric')}
    <span class="need" id="on${i}">${need(c, s, i)}</span><button class="tick" data-a="oTick" data-i="${i}" aria-pressed="${!!s.x}" aria-label="Set done">✓</button>${act('oDel', '✕', 'x', `data-i="${i}" aria-label="Remove set"`)}</div>`; }).join('');
}
S.test = st => {
  const e = exercise(st.id); if (!e) return gone();
  begin(st.id); loadNotes();
  const c = cx = context(st.id), n = notes?.[st.id], r = c.rank, tier = r && C.tierOf(r.pct), ex = `data-a="exercise" data-id="${esc(e.i)}"`;
  return `<div class="top o-top"><button data-a="oLeave" aria-label="Back">‹ Back</button><b>1RM: ${esc(e.n)}</b><span>${act('reference', dumbbell(26), '', 'aria-label="Reference Mode"')}${act('oFinish', 'Finish')}</span></div>
    <div class="scroll o-test"><div class="row" style="align-items:flex-start"><button ${ex}>${thumb(e, 64)}</button><div class="grow"><button ${ex} class="b" style="font-size:18px">${starred(e)}</button>
      <p class="sub small">${tier ? `Now: ${tier.label} (${C.topLabel(r.pct)}) · ${c.fmt(r.value)}` : 'Not ranked yet'}</p><p class="sub" style="font-size:12px">${weightHint(e)}</p>${stackChip(e)}</div></div>
    ${warmUp(c, n)}${n?.form?.length ? section('Form', 'var(--green)', n.form) : ''}
    ${section('Safety', 'var(--red)', [...(n?.safety ?? []), "Stop straight away for sharp or joint pain, dizziness, or if your form breaks down – a missed or ugly rep doesn't count.", "Don't test when you're injured, ill, or very tired. Leave a few days between max tests on the same lift."])}
    <h3 style="font-size:17px">${c.squeeze ? 'Your squeezes' : c.reps ? 'Your sets' : 'Your sets & attempts'}</h3>
    <p class="sub small">${c.squeeze ? 'Enter each reading and tick it. Your best squeeze with either hand counts.' : c.reps ? 'Tick a set when it\'s done. Your best set counts.' : 'Tick each set when it\'s done. The 1 Rep Max calculation is more accurate the higher the weight and the lower the max reps you can do with it.'}</p>
    <div><div class="o-set head" ${cols(c)}><span>SET</span>${c.reps ? '' : `<span>${c.squeeze ? `SQUEEZE (${Units.w})` : Units.w.toUpperCase()}</span>`}<span>${c.squeeze ? 'HAND' : c.timed ? 'SECONDS' : 'REPS'}</span><span>RANK UP</span><span></span><span></span></div>
    ${c.last ? `<p class="sub" style="font-size:12px;padding:4px 0">Greyed-out numbers: your last test (${Units.date(c.last.w.start)})</p>` : ''}<div id="osets">${rowsHtml(c)}</div></div>
    ${act('oAddSet', '+ Add set', 'btn blue')}<p class="red" id="oerr">${esc(st.error)}</p>
    ${act('oFinish', 'FINISH TEST', `o-finish ${ticked().length && fxOn() ? 'hot' : ''}`, 'id="ofin"')}</div>`;
};
/** Redraws the sets and the Finish button, leaving the cards above (and the scroll position) alone. */
function refreshSets() { $('#osets').innerHTML = rowsHtml(cx); $('#ofin').classList.toggle('hot', ticked().length > 0 && fxOn()); }

/** Saves the test as a one-exercise workout, then shows your rank (changed or not). Gives an error message, or null. */
async function finishTest() {
  const t = DB.onermTest, id = t.id, e = exercise(id), done = ticked();
  if (!e) return 'Exercise not found.';
  if (!done.length) return 'Tick at least one completed set first.';
  if (C.bestValue(id, done, true) <= 0) return C.isFlat(id) ? 'Enter your squeeze reading.' : C.isTimed(id) ? 'Enter how many seconds you held.' : C.isReps(id) ? 'Enter the reps you did.' : 'Enter the weight and reps you lifted.';
  const set = s => { const o = {}; for (const k of 'wrtd') if (s[k] != null) o[k] = s[k]; return { ...o, f: false, x: true }; };
  const w = { id: C.newId(), name: `1RM test: ${e.n}`, start: t.startedAt, end: Date.now(), ...(DB.profile.bw != null ? { bw: DB.profile.bw } : {}), test: true, items: [{ ex: id, rest: 180, note: '', sets: done.map(set) }] };
  const b = onShow();
  DB.workouts = [w, ...DB.workouts].sort((x, y) => y.start - x.start); DB.onermTest = null; shown = null; clearTimeout(saveTimer);
  await put('workouts', 'onermTest'); emit('finished', w);
  navigator.storage?.persist?.().catch(() => {});
  // Rank-ups already popped up as each set was ticked; any rank-downs show now, over the rank screen.
  owed = rankPops(id, b, DB.workouts, true);
  home('home', [S.rank ? 'rank' : 'testDone', { id, afterTest: true }]);
  return null;
}
let owed = [];
/** Your rank after a test, for when the full rank screen isn't there. */
S.testDone = st => {
  const e = exercise(st.id), r = C.allRanks().get(st.id); if (!e) return gone();
  const t = r && C.tierOf(r.pct), c = context(st.id);
  return `<div class="top o-top"><button data-a="back" aria-label="Back">‹ Back</button><b>${esc(e.n)}</b><span></span></div><div class="scroll center"><h3>${starred(e)}</h3>
    ${t ? `<div>${badge(t, 170)}</div><h2 style="color:${t.color}">${t.label}</h2><p class="sub">${C.topLabel(r.pct)} of lifters · ${c.fmt(r.value)}</p>` : '<p class="sub">Not ranked yet</p>'}${act('back', 'Done', 'btn go')}</div>`;
};

// ---------- Effects: the opening (drop in, fire from below, embers, a rattle) and the ✓ (slam and shockwave) ----------
const JOLT = k => [0, 1, -.7, .45, -.25, .1, 0].map(v => ({ transform: `translateY(${v * k}px)` }));
function entryFx(rows) {
  if (!fxOn()) return;
  const scr = $('#screen');
  scr.animate([{ transform: 'translateY(-100%)' }, { transform: 'none' }], { duration: 300, easing: 'cubic-bezier(.4,0,1,1)' });
  setTimeout(() => {
    buzz(40); scr.animate(JOLT(12), 360);
    const f = document.createElement('div'); f.className = 'o-fire';
    f.innerHTML = '<i></i>' + Array.from({ length: 26 }, () => `<b style="left:${Math.random() * 100}%;--d:${(Math.random() * .9).toFixed(2)}s;--t:${(1 + Math.random()).toFixed(2)}s;--s:${(3 + Math.random() * 4).toFixed(1)}px;--x:${(Math.random() * 60 - 30).toFixed(0)}px"></b>`).join('');
    document.body.append(f); setTimeout(() => f.remove(), 2200);
    // Each panel rattles on its own, settling like the end of an earthquake.
    $$(rows).slice(0, 14).forEach((el, n) => el.animate(Array.from({ length: 23 }, (_, k) => { const q = k / 22, a = (1 - q) ** 2; return { transform: `translate(${(Math.sin(q * 70 + n * 1.9) * 12 * a).toFixed(1)}px,${(Math.cos(q * 55 + n * 2.7) * 5 * a).toFixed(1)}px) rotate(${(Math.sin(q * 60 + n) * 1.6 * a).toFixed(2)}deg)` }; }), 1100));
  }, 300);
}
function tickFx(i) {
  buzz([30, 40, 30]);
  const row = $(`#or${i}`), t = row?.querySelector('.tick'); if (!t || !fxOn()) return;
  t.animate([{ transform: 'scale(1.7)' }, { transform: 'none' }], { duration: 140, easing: 'ease-in' });
  row.animate([{ boxShadow: 'inset 0 0 0 99px rgba(255,255,255,.5)' }, { boxShadow: 'inset 0 0 0 99px rgba(255,255,255,0)' }], 500);
  $('#screen').animate(JOLT(8), 360);
  const b = t.getBoundingClientRect(), ring = document.createElement('i'); ring.className = 'o-ring';
  ring.style.left = `${b.left + b.width / 2}px`; ring.style.top = `${b.top + b.height / 2}px`;
  document.body.append(ring); setTimeout(() => ring.remove(), 700);
}
// Going into 1 Rep Max or into a test plays the opening once (not when you come back to them).
on('rendered', st => {
  if ((st.s === 'onerm' || st.s === 'test') && !st.entered) { st.entered = true; entryFx(st.s === 'onerm' ? '.o-row' : '.o-test > *, .o-set'); }
  if (st.afterTest && owed.length) { const p = owed; owed = []; showPops(p); }
});

// ---------- Taps and typing ----------
const refreshList = () => { if (top().s === 'onerm') $('#olist').innerHTML = listHtml(top()); };
Object.assign(A, {
  oList: () => go('onerm'), oOpen: d => go('test', { id: d.id }),
  oSearch: () => { const st = top(); st.searching = !st.searching; if (!st.searching) st.q = ''; redraw(); $('#oq')?.focus(); },
  oSort: async () => { const k = await choose('', SORTS.map(([v, l]) => [v, `${v === view.sort ? '✓  ' : ''}${l}`])); if (k) { view.sort = k; redraw(); } },
  oFilter: () => sheet(filterHtml()),
  oFlip: d => { view[d.k] = !view[d.k]; $('#sheet .modal').innerHTML = filterHtml(); redraw(); },
  oRemove: async d => {
    const e = exercise(d.id); if (!e || !await confirm(`Remove ${e.n} from your 1 Rep Max list? It stays in the Recycle Bin for 30 days.`, 'Remove')) return;
    await trash('onerm', e.n, { exerciseId: e.i }); await setFileJson(LIST, added().filter(x => x !== e.i)); redraw();
  },
  oAdd: async () => {
    const st = top(), ids = await api.pickExercises?.({ title: 'Add to 1 Rep Max', multi: false, only: e => canTest(e.i) }), id = ids?.[0]; if (!id) return;
    st.msg = canTest(id) ? '' : `${esc(exercise(id)?.n)} can't be ranked for you, so there's nothing to test it against. Pick one with a <span class="star gold">★</span>.`;
    if (!st.msg) await add(id);
    if (top() === st) redraw();
  },
  oFold: d => { const f = DB.onermFolded, i = f.indexOf(d.t); if (i < 0) f.push(d.t); else f.splice(i, 1); put('onermFolded'); redraw(); },
  oPulley: d => { const pul = { ...DB.profile.pul }, r = clamp(pul[d.id] ?? 1, 4) % 4 + 1; if (r === 1) delete pul[d.id]; else pul[d.id] = r; setProfile({ pul }); emit('profile'); redraw(); },
  oStacks: d => { setProfile({ stk: { ...DB.profile.stk, [d.id]: Number(d.v) } }); emit('profile'); redraw(); },
  oAddSet: () => { const rows = DB.onermTest.rows, last = rows.at(-1); rows.push(last ? { ...last, x: false } : blankRow(cx.id)); saveTest(); refreshSets(); },
  oDel: d => { DB.onermTest.rows.splice(Number(d.i), 1); saveTest(); refreshSets(); },
  oTick: async d => {
    const t = DB.onermTest, i = Number(d.i), s = t.rows[i]; if (!s) return;
    s.x = !s.x; saveTest(); refreshSets(); top().error = ''; $('#oerr').textContent = '';
    if (!s.x) return;
    // A weight or rep count far above normal asks first; the rank waits for the answer.
    const odd = sanity(cx.e, s, t.rows.filter((x, j) => j !== i && x.x));
    if (odd && !await askSanity(odd)) { if (DB.onermTest === t && t.rows.includes(s)) { s.x = false; saveTest(); refreshSets(); } return; }
    if (DB.onermTest !== t) return;
    tickFx(t.rows.indexOf(s));
    showPops(rankPops(t.id, onShow(), [...DB.workouts, liveWorkout(t)], false));
  },
  oFinish: async () => { const st = top(), err = await finishTest(); if (err) { st.error = err; if ($('#oerr')) { $('#oerr').textContent = err; $('#oerr').scrollIntoView({ block: 'nearest' }); } } },
  // Leaving with a ticked set asks first (the test isn't saved until you finish it).
  oLeave: async () => {
    if (ticked().length && !await sheet(`<h3>Go back without saving?</h3><p>This test isn't saved yet – your completed sets will be lost. Tap Finish to save it. Are you sure you want to go back?</p><button class="btn red" data-pick="y">Go back</button><button class="btn" data-pick="">Keep testing</button>`)) return;
    await clearTest(); back();
  },
});
I.oQ = el => { top().q = el.value; refreshList(); };
I.oSet = el => {
  const s = DB.onermTest?.rows[el.dataset.i], k = el.dataset.k, v = el.value.trim().replace(',', '.'); if (!s) return;
  const n = k === 'w' ? Number(v) : /^\d+$/.test(v) ? Number(v) : NaN;
  if (v && Number.isFinite(n) && n >= 0) s[k] = k === 'w' ? Units.fromShown(n) : n; else delete s[k];
  saveTest(false);
  if (k === 'w') $(`#on${el.dataset.i}`).textContent = need(cx, s, Number(el.dataset.i));
};
on('restored', () => { shown = null; });

/** Straight into a test of one exercise (adds it to the list first), for buttons elsewhere such as Home's grip test. */
api.oneRmTest = id => { if (!canTest(id)) return false; add(id); go('test', { id }); return true; };
api.canTest = canTest;
api.weightHint = weightHint;
