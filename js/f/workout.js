// The Workout tab, routines (view and edit), the workout in progress, its summary, finished routines and the history lists.
// Ported from Workout.kt, Routines.kt, Sanity.kt, Warmup.kt, StackChip.kt, Cheers.kt, Chime.kt, Fields.kt and AllWorkouts.kt.
import * as C from '../core.js';
import { DB, Units, TIERS, exercise } from '../core.js';
import * as Body from '../bodymap.js';
import * as Rest from '../rest.js';
import { $, $$, A, S, act, api, back, badge, bodyMap, buzz, choose, clone, confirm, drawMaps, emit, esc, go, gone, home, on, panelsHtml, persist, platform, put, redraw, resetMaps, restorer, saveActive, setProfile, sheet, starred, stat, thumb, toast, top, topBar, trash, workoutStats } from '../ui.js';

// ---------- Shared pieces ----------
export const REST_CHOICES = [0, 15, 30, 45, 60, 75, 90, 105, 120, 150, 180, 210, 240, 300, 360, 420, 480, 600];
const FIELDS = { WEIGHT: ['w', 'r'], BODYWEIGHT: ['r'], TIMED: ['t'], CARDIO: ['d', 't'], WEIGHT_TIME: ['w', 't'] };
/** How wide the app makes each number column (SET is 0.9, PREVIOUS 2.2). */
const WIDTHS = { WEIGHT: [1.4, 1.2], BODYWEIGHT: [2.6], TIMED: [2.6], CARDIO: [1.4, 1.2], WEIGHT_TIME: [1.2, 1.4] };
const heads = t => ({ WEIGHT: [Units.w.toUpperCase(), 'REPS'], BODYWEIGHT: ['REPS'], TIMED: ['TIME'], CARDIO: [Units.dist.toUpperCase(), 'TIME'], WEIGHT_TIME: [Units.w.toUpperCase(), 'TIME'] })[t];
const grid = ws => `style="grid-template-columns:${ws.map(w => `minmax(0,${w}fr)`).join(' ')}"`;
const clamp = (v, lo, hi) => Math.min(hi, Math.max(lo, v));
/** Working-set number: warm-ups (W) aren't counted, so the first working set is 1. */
const setNo = (sets, n) => sets.slice(0, n + 1).filter(s => !s.wu).length;
const mark = (sets, n) => sets[n].wu ? 'W' : sets[n].f ? 'F' : String(setNo(sets, n));
const markCls = s => s.wu ? 'w' : s.f ? 'f' : '';
const nameOf = id => exercise(id)?.n ?? 'Missing exercise';
/** A copy of [o] without some of its keys. */
const without = (o, ...keys) => Object.fromEntries(Object.entries(o).filter(([k]) => !keys.includes(k)));
const fmtField = (k, v) => v == null ? '' : k === 'w' ? Units.weight(v) : k === 't' ? Units.time(v) : k === 'd' ? Units.distance(v) : String(v);
function readField(k, v) {
  v = v.trim(); if (!v) return null;
  if (k === 't') return Units.parseTime(v);
  const n = Number(v); if (!Number.isFinite(n) || n < 0) return null;
  return k === 'w' ? Units.fromShown(n) : k === 'd' ? Units.distFromShown(n) : Math.trunc(n);
}
/** Digits typed into a time box as m:ss or h:mm:ss (130 is 1:30, 12345 is 1:23:45). */
const timeText = digits => { if (!digits) return ''; const d = digits.padStart(3, '0'); return d.length <= 4 ? `${d.slice(0, -2)}:${d.slice(-2)}` : `${d.slice(0, -4)}:${d.slice(-4, -2)}:${d.slice(-2)}`; };
/** A number box in a set table. [cof]: tapping in empties it so you can type straight away (the old number comes back if you type nothing). */
const box = (k, s, i, n, ph, cof = false, extra = '') => `<input data-f="${k}" data-i="${i}" data-n="${n}" value="${fmtField(k, s[k])}" placeholder="${esc(ph)}" inputmode="${k === 'w' || k === 'd' ? 'decimal' : 'numeric'}" ${cof ? 'data-cof' : ''} ${extra} autocomplete="off" enterkeyhint="done" aria-label="${{ w: 'Weight', r: 'Reps', t: 'Time', d: 'Distance' }[k]}">`;

// Cable settings, saved per exercise as the app saves them (profile.pul and profile.stk; core.js ranks with the same two).
const ONE_SIDE = /one[- ]arm|single[- ]arm|one[- ]hand|single[- ]hand|alternat|concentration|one[- ]leg|single[- ]leg/;
/** A both-arm cable move you can do on one stack or with a handle on each of two. */
export const hasStackChoice = e => e.e === 'Cable' && !ONE_SIDE.test(e.n.toLowerCase()) && !/pulldown|row|crunch|pull through|shrug/.test(e.n.toLowerCase());
const usualStacks = e => /crossover|cable fl|cross over|iron cross|overhead cable curl|rear delt fly/.test(e.n.toLowerCase()) ? 2 : 1;
export const pulleyFor = e => clamp(DB.profile.pul?.[e.i] ?? 1, 1, 4);
export const stacksFor = e => DB.profile.stk?.[e.i] != null ? clamp(DB.profile.stk[e.i], 1, 2) : usualStacks(e);
/** The pulley ratio (tap to change, 1:1 to 4:1) and, where there's a choice, 1 or 2 stacks. */
export function stackChip(e) {
  if (e?.e !== 'Cable') return '';
  const r = pulleyFor(e), n = stacksFor(e), id = `data-id="${esc(e.i)}"`;
  return `<span class="wk-chip">${act('pulley', `<i>Pulley ${r}:1</i>`, r !== 1 ? 'on' : '', id)}${hasStackChoice(e) ? [1, 2].map(k => act('stacks', `<i>${k === 1 ? '1 stack' : '2 stacks'}</i>`, `s${k} ${n === k ? 'on' : ''}`, `${id} data-v="${k}"`)).join('') : ''}</span>`;
}

const exHead = (it, i, list, menu = true) => { const e = exercise(it.ex), id = `data-a="exercise" data-id="${esc(it.ex)}"`; return `<div class="exhead" ${list ? `data-drag="${list}:${i}"` : ''}><button ${id} aria-label="Exercise details">${thumb(e, 48)}</button><button class="name" ${id}>${starred(e)}${e?.custom ? '<br><span class="wk-custom">Custom</span>' : ''}</button>${menu ? act('itemMenu', '•••', 'dots', `data-i="${i}" aria-label="Exercise options"`) : ''}</div>`; };
const restLine = (it, i) => `<div class="row wk-rest">${i == null ? `<p class="restline grow">⏱&nbsp; Rest Timer: ${Units.rest(it.rest ?? 90)}</p>` : act('rest', `⏱&nbsp; Rest Timer: ${Units.rest(it.rest ?? 90)}`, 'restline grow', `data-i="${i}"`)}${i == null ? '' : stackChip(exercise(it.ex))}</div>`;
const header = (ws, names) => `<div class="cols" ${grid(ws)}>${names.map(h => `<span>${h}</span>`).join('')}</div>`;
const blankItem = ex => ({ ex, rest: DB.profile.rest ?? 90, note: '', sets: [0, 1, 2].map(() => ({ f: false, x: false })) });
const blankPlan = ex => ({ ex, rest: DB.profile.rest ?? 90, note: '', sets: [0, 1, 2].map(() => ({ f: false })) });

// ---------- Workout tab ----------
S.workout = () => topBar('Workout') + `<div class="scroll wk-tab">${panelsHtml('workoutTab', {})}<p class="sub">Quick Start</p>${act('freestyle', '+&nbsp; Start Empty Freestyle Routine', 'btn')}
  <div class="row"><span class="sub grow">Routines (${DB.routines.length})</span>${act('editRoutine', '+ New Routine', 'blue wk-new')}</div>
  ${DB.routines.length ? '' : '<p class="sub">Build your first routine: pick exercises, sets, failure sets and rest timers, then start it any time.</p>'}
  ${DB.routines.map((r, i) => `<div class="card wk-rt" data-a="routine" data-id="${esc(r.id)}" data-drag="routines:${i}" role="button" tabindex="0"><div class="row"><b class="grow">${esc(r.name?.trim() ? r.name : 'Routine')}</b>${act('routineMenu', '•••', 'dots', `data-id="${esc(r.id)}" aria-label="Routine options"`)}</div>
    <p class="sub wk-two">${esc(r.items.map(x => exercise(x.ex)?.n ?? '?').join(', '))}</p>${act('start', 'Start Routine', 'btn go', `data-id="${esc(r.id)}"`)}</div>`).join('')}
  ${DB.routines.length > 1 ? '<p class="sub wk-tip">Tip: hold a routine and drag to reorder.</p>' : ''}</div>`;

// ---------- A routine, read-only ----------
const planCells = (t, s) => {
  const w = s.w == null ? '-' : Units.weight(s.w), r = s.r ?? (s.f ? 'max' : '-'), tm = s.t == null ? '-' : Units.time(s.t), d = s.d == null ? '-' : Units.distance(s.d);
  return { WEIGHT: [w, r], BODYWEIGHT: [r], TIMED: [tm], CARDIO: [d, tm], WEIGHT_TIME: [w, tm] }[t];
};
S.routine = st => {
  const r = DB.routines.find(x => x.id === st.id); if (!r) return gone();
  const start = act('start', 'Start Routine', 'btn go', `data-id="${esc(r.id)}"`);
  return topBar('Routine', act('editRoutine', 'Edit', '', `data-id="${esc(r.id)}"`)) + `<div class="scroll flush" style="padding-bottom:32px"><h2 style="padding:16px">${esc(r.name?.trim() ? r.name : 'Routine')}</h2><div style="padding:0 16px 8px">${start}${api.aiRoutine?.(r) ?? ''}${api.aiPanel?.() ?? ''}</div>
    ${r.items.map(it => {
    const e = exercise(it.ex), ws = e && [.9, ...WIDTHS[e.t]];
    return exHead(it, 0, '', false) + (it.note?.trim() ? `<p class="sub" style="padding:2px 16px">${esc(it.note)}</p>` : '') + restLine(it)
      + (e ? header(ws, ['SET', ...heads(e.t)]) + it.sets.map((s, n) => `<div class="wk-view ${n % 2 ? 'alt' : ''}" ${grid(ws)}><b class="n ${markCls(s)}">${s.wu ? 'W' : s.f ? 'F' : n + 1}</b>${planCells(e.t, s).map(v => `<span>${v}</span>`).join('')}</div>`).join('') : '') + '<div style="height:12px"></div>';
  }).join('')}</div>`;
};

// ---------- Routine editor ----------
/** The routine being edited (kept here while you pick exercises). */
let draft = null;
/** The set tables of the editor and of the workout in progress share their taps: this is the one on screen. */
const target = () => top().s === 'edit' ? draft : DB.active;
const noteBox = (it, i, cls) => `<div class="wk-notewrap"><textarea class="${cls}" rows="1" data-note="${i}" placeholder="Add notes here..." aria-label="Notes">${esc(it.note)}</textarea></div>`;
const addSetBtn = i => `<div style="padding:6px 16px 16px">${act('addSet', '+ Add Set', 'btn', `data-i="${i}"`)}</div>`;
function editItem(it, i) {
  const e = exercise(it.ex), h = exHead(it, i, 'edit') + noteBox(it, i, 'wk-notebox') + restLine(it, i);
  if (!e) return h;
  const ws = [.9, ...WIDTHS[e.t], .5], ph = { w: '-', d: '-', t: e.t === 'CARDIO' ? '-' : '0:30' }, at = n => `data-i="${i}" data-n="${n}"`;
  return h + header(ws, ['SET', ...heads(e.t), '']) + it.sets.map((s, n) => `<div class="set wk-plan ${n % 2 ? 'alt' : ''}" ${grid(ws)}>${act('setMenu', mark(it.sets, n), `n ${markCls(s)}`, `${at(n)} aria-label="Set type"`)}${FIELDS[e.t].map(k => box(k, s, i, n, ph[k] ?? (s.f ? 'max' : '-'))).join('')}${act('delSet', '✕', 'sub wk-x', `${at(n)} aria-label="Delete set"`)}</div>`).join('') + addSetBtn(i);
}
S.edit = st => {
  if (!draft) return gone();
  return topBar(draft.isNew ? 'New Routine' : 'Edit Routine', act('saveRoutine', 'Save')) + `<div class="scroll flush">${draft.items.length > 1 ? '<p class="sub wk-tip" style="padding:8px 16px 0">Tip: hold an exercise\'s name and drag to reorder.</p>' : ''}
    <label class="field" style="padding:16px"><span>Routine name</span><input id="rname" value="${esc(draft.name)}" maxlength="80" autocomplete="off" enterkeyhint="done"></label>${st.err ? `<p class="red" style="padding:0 16px 8px">${st.err}</p>` : ''}
    ${draft.items.map(editItem).join('')}<div style="padding:16px">${act('addExercises', '+ Add Exercise', 'btn go')}</div></div>`;
};

// ---------- Pop-ups that must be answered (typo check, warm-up check, rank changes) ----------
// They sit above everything, one at a time, and only their own buttons close them.
const pops = [];
let showing = null;
function popLayer() {
  let el = $('#wk-pop');
  if (!el) {
    el = document.body.appendChild(Object.assign(document.createElement('div'), { id: 'wk-pop' }));
    el.addEventListener('click', ev => {
      const t = ev.target.closest('[data-tog]');
      if (t) { t.classList.toggle('on'); t.setAttribute('aria-pressed', t.classList.contains('on')); const yes = $('#wk-pop [data-ans="y"]'); yes.disabled = !$('#wk-pop [data-tog].on'); return; }
      const b = ev.target.closest('[data-ans]'); if (!b || b.disabled || !showing) return;
      const p = showing, picked = $$('#wk-pop [data-tog].on').map(x => Number(x.dataset.tog));
      showing = null; el.innerHTML = ''; p.ok({ ans: b.dataset.ans, picked }); pump();
    });
  }
  return el;
}
function pump() { if (showing || !pops.length) return; showing = pops.shift(); popLayer().innerHTML = showing.html; showing.shown?.(); }
/** Shows [html] (its buttons carry data-ans) and gives the answer. [front]: a question, asked before any rank change waiting. [tag]: lets it be taken back. */
const pop = (html, { front = false, tag = '', shown } = {}) => new Promise(ok => {
  // A question goes on top of a rank change already on show, which comes back after it.
  if (front && showing && !showing.front) { pops.unshift(showing); showing = null; }
  pops[front ? 'unshift' : 'push']({ html, ok, tag, shown, front }); pump();
});
/** Takes back pop-ups that no longer apply (a set was un-ticked). */
function unpop(tag) {
  for (let i = pops.length - 1; i >= 0; i--) if (pops[i].tag === tag) pops.splice(i, 1);
  if (showing?.tag === tag) { showing = null; popLayer().innerHTML = ''; pump(); }
}

// ---------- Typo check: a number far above anything you've done asks first (Sanity.kt) ----------
/** What's unusual about set [s] ("405 lbs", "60 reps" or both), or null. [others]: your other ticked sets of it right now. */
export function sanity(e, s, others = []) {
  if (s.wu) return null;
  const done = [...DB.workouts.filter(w => w.end != null).flatMap(w => w.items.filter(i => i.ex === e.i).flatMap(i => i.sets)), ...others].filter(x => x.x && !x.wu);
  const usesW = e.t === 'WEIGHT' || e.t === 'WEIGHT_TIME' || (e.t === 'BODYWEIGHT' && (s.w ?? 0) > 0), usesR = e.t === 'WEIGHT' || e.t === 'BODYWEIGHT';
  const w = usesW && s.w > 0 ? s.w : null, r = usesR && s.r > 0 ? s.r : null;
  const most = (l, k) => l.reduce((m, x) => x[k] > 0 && (m == null || x[k] > m) ? x[k] : m, null);
  // Reps are judged against your sets at this weight or lighter: lots of reps with a light weight is normal.
  const prevW = most(done, 'w'), comparable = w == null ? done : done.filter(x => (x.w ?? 0) <= w), prevR = most(comparable, 'r');
  const lighterThanEver = w != null && done.length > 0 && !comparable.some(x => (x.r ?? 0) > 0);
  // With no history, a set in the top half percent of lifters is worth a second look.
  const elite = prevW == null && C.covers(e.i) && (C.percentile(e.i, C.bestValue(e.i, [{ ...s, x: true }])) ?? 0) >= 99.5;
  const highW = w != null && (w > 1000 || (prevW != null && w > prevW * 1.5 && w - prevW >= 20) || (prevW == null && elite));
  const highR = r != null && (r > 300 || (prevR != null ? r > Math.max(prevR * 2, prevR + 15) : lighterThanEver ? false : r > (e.t === 'BODYWEIGHT' ? 100 : 50) || elite));
  return highW && highR ? `${Units.weightU(w)} × ${r} reps` : highW ? Units.weightU(w) : highR ? `${r} reps` : null;
}
/** Asks about [what]; true lets the set count. Exported for 1 Rep Max mode. */
export const askSanity = async what => (await pop(`<div class="wk-ask"><span class="em">⚠️</span><h2 class="red">Unusually high</h2><p>${esc(what)} has been detected as unusually high. Are you sure?</p>
  <div class="row"><button class="no" data-ans="n">No</button><button class="yes" data-ans="y">Yes</button></div><p class="sub small">If this is just for fun, make sure to untick the set after, as this ruins your badge progress and rankings.</p></div>`, { front: true })).ans === 'y';

// ---------- Warm-up detector (Warmup.kt): easy sets at the start that aren't marked W ----------
const asked = new Set();
/** How hard a set is: its estimated max from weight and reps together (timed sets: just the weight). */
const effort = (e, s) => s.w == null ? 0 : e.t === 'WEIGHT' ? C.e1rm(s.w, s.r ?? 1) : s.w;
const topEffort = (e, sets) => sets.reduce((m, s) => s.x && !s.wu ? Math.max(m, effort(e, s)) : m, 0);
/** The question for item [i] of workout [w], once per exercise per routine: {sets: [index], working}, or null. */
function warmupQuestion(w, i, e) {
  if (!(e.t === 'WEIGHT' || e.t === 'WEIGHT_TIME') || C.isFlat(e.i)) return null;
  const it = w.items[i], key = `${w.id}:${i}:${e.i}`;
  if (!it || asked.has(key)) return null;
  asked.add(key);
  // Your usual working effort: the top set of the last regular routine with it (never a 1 Rep Max test).
  const last = DB.workouts.filter(o => o.end != null && !o.test && o.id !== w.eo).sort((a, b) => b.start - a.start).find(o => o.items.some(x => x.ex === e.i));
  const working = Math.max(last ? topEffort(e, last.items.filter(x => x.ex === e.i).flatMap(x => x.sets)) : 0, topEffort(e, it.sets));
  const sets = [];
  // Warm-ups come first: the first set that isn't easy ends the search (later light sets are drop sets).
  if (working > 0) for (const [j, s] of it.sets.entries()) { if (s.wu || !s.x) continue; if ((s.w ?? 0) > 0 && effort(e, s) <= working * .4) sets.push(j); else break; }
  return sets.length ? { sets, working } : null;
}
async function askWarmup(w, i, e, q) {
  const it = w.items[i], one = q.sets.length === 1, usual = e.t === 'WEIGHT' ? `an estimated max of ${Units.estU(q.working)}` : Units.weightU(q.working);
  const r = await pop(`<div class="wk-ask"><span class="em">🔥</span><h2 style="color:var(--orange)">Warm-up detected?</h2><p class="blue">${esc(e.n)}</p>
    <p>${one ? 'This set is' : 'These sets are'} much easier than your working sets (${usual}). ${one ? 'Was it a warm-up?' : 'Were they warm-ups?'} Warm-up sets don't count toward your ranks, records or volume.</p>
    ${q.sets.map(n => `<button class="tog on" data-tog="${n}" aria-pressed="true"><i></i>Set ${setNo(it.sets, n)}:&nbsp; ${Units.set(e.t, it.sets[n])}</button>`).join('')}
    <button class="warm" data-ans="y">${one ? 'Yes, make it a warm-up' : 'Yes, make them warm-ups'}</button><button class="yes" data-ans="n">${one ? "No, it's a working set" : "No, they're working sets"}</button></div>`, { front: true });
  if (r.ans !== 'y' || DB.active !== w || w.items[i] !== it || it.ex !== e.i) return;
  for (const n of r.picked) if (it.sets[n]) { it.sets[n].wu = true; it.sets[n].f = false; }
  ranksUndone(w, e.i); saveActive();
  if (top().s === 'active') refreshEx(e.i);
}

// ---------- Rank changes while you lift (Ranks.onSetDone / onSetUndone) ----------
let track = null;
/** Starts tracking a workout: what's on show is your rank before it. */
function tracking(w) {
  if (track?.id === w.id) return track;
  const before = C.allRanks(DB.workouts.filter(x => x.id !== w.id)), shown = new Map([...before].map(([id, r]) => [id, C.tierOf(r.pct).i])), o = C.overall(before), ot = o == null ? -1 : C.tierOf(o).i;
  return (track = { id: w.id, shown, start: new Map(shown), overall: ot, startOverall: ot });
}
/** Your ranks as if this workout ended now with only its ticked sets. */
const liveRanks = w => C.allRanks([...DB.workouts.filter(x => x.id !== w.id), { ...w, end: Date.now(), items: w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length) }]);
const lastSetDone = (w, id) => w.items.findLast(i => i.ex === id)?.sets.at(-1)?.x === true;
const OVERALL = 'Overall rank';
function celebrate(c) {
  const t = TIERS[c.tier], from = c.from >= 0 ? TIERS[c.from] : null, all = c.title === OVERALL;
  const head = all ? (c.down ? 'OVERALL RANK DOWN' : 'OVERALL RANK UP!') : c.sub.toUpperCase();
  pop(`<div class="wk-cel ${c.down ? 'down' : 'up'} ${all ? 'all' : ''}"><b class="t">${head}</b><span class="arrow">${c.down ? '▼' : '▲'}</span><div class="bd">${from ? `<span class="old">${badge(from, 190)}</span>` : ''}<span class="new">${badge(t, 190)}</span></div>
    <h2 style="color:${t.color}">${t.label}</h2><p class="big">${C.topLabel(c.pct)}</p><p class="sub">${all ? 'Your overall rank across all your lifts' : esc(c.title)}</p>
    ${c.down && !all ? '<p class="sub small">Your best set from your latest routine is now lower than your old record.</p>' : ''}<button class="cont" data-ans="ok">Continue</button></div>`,
    { tag: c.title, shown: () => buzz(c.down ? [400] : all ? [60, 40, 60, 40, 60, 40, 60, 40, 500] : [40, 60, 40, 60, 250]) });
}
/** After a set is ticked: a rank going up or down shows straight away. */
function ranksDone(w, id) {
  const t = tracking(w), ex = exercise(id);
  if (!ex || !C.covers(id)) return;
  // A lower rank only shows once the exercise's last set is ticked (your top set usually comes last and would put it straight back).
  const after = liveRanks(w), last = lastSetDone(w, id), a = after.get(id);
  if (a) {
    const was = t.shown.get(id) ?? -1, now = C.tierOf(a.pct).i;
    if (now >= was || last) {
      if (now > was) celebrate({ title: ex.n, sub: was < 0 ? 'Ranked!' : 'Rank up!', tier: now, pct: a.pct, from: was });
      else if (now < was) celebrate({ title: ex.n, sub: 'Rank down', tier: now, pct: a.pct, down: true, from: was });
      t.shown.set(id, now);
    }
  }
  const o = C.overall(after); if (o == null) return;
  const ot = C.tierOf(o).i;
  if (t.overall >= 0 && ot > t.overall) celebrate({ title: OVERALL, sub: 'Your overall rank went up!', tier: ot, pct: o, from: -1 });
  else if (t.overall >= 0 && ot < t.overall) { if (!last) return; celebrate({ title: OVERALL, sub: 'Rank down', tier: ot, pct: o, down: true, from: t.overall }); }
  t.overall = ot;
}
/** After a set is un-ticked: whatever that set changed is quietly put back (ticking it again shows the change again). */
function ranksUndone(w, id) {
  if (track?.id !== w.id) return;
  const t = track, after = liveRanks(w), last = lastSetDone(w, id), was = t.shown.get(id) ?? -1, a = after.get(id), now = a ? C.tierOf(a.pct).i : -1;
  // Until the last set is ticked the rank on show falls back to where it was before this workout, never below.
  const tier = now < was && !last ? Math.max(now, Math.min(was, t.start.get(id) ?? -1)) : now;
  if (tier !== was) { unpop(nameOf(id)); if (tier >= 0) t.shown.set(id, tier); else t.shown.delete(id); }
  const o = C.overall(after), lo = o == null ? -1 : C.tierOf(o).i, ot = lo < t.overall && !last ? Math.max(lo, Math.min(t.overall, t.startOverall)) : lo;
  if (ot !== t.overall) { unpop(OVERALL); t.overall = ot; }
}

// ---------- The level-up chime for a hold that passes last time's (Chime.kt): a rising bell run landing on a high C ----------
let audio;
/** Phones only allow sound that starts from a tap, so this runs on the taps that may lead to a chime. */
function unlockSound() {
  const AC = window.AudioContext || window.webkitAudioContext;
  if (AC && !audio) audio = new AC();
  if (audio && audio.state !== 'running') audio.resume().catch(() => {});
  Rest.unlock();
}
function bell() {
  buzz([60, 60, 60, 60, 180]);
  if (!audio || audio.state !== 'running') return;
  const t0 = audio.currentTime + .03;
  for (const [f, at, len, amp] of [[783.99, 0, .3, .55], [1046.5, .08, .3, .6], [1318.51, .16, .3, .65], [1567.98, .24, .35, .7], [2093, .34, .75, .8]])
    for (const [mul, part] of [[1, 1], [2, .35], [3.01, .12]]) {
      // A bell: the note plus softer overtones, a quick fade-in and a ringing fade-out that ends at zero (no click).
      const o = audio.createOscillator(), g = audio.createGain(), env = Float32Array.from({ length: 48 }, (_, i) => { const t = i / 47 * len; return amp * part * .3 * Math.min(1, t / .005) * Math.exp(-t * 5.5) * Math.min(1, (len - t) / .02); });
      o.frequency.value = f * mul; o.connect(g).connect(audio.destination);
      g.gain.value = 0; g.gain.setValueCurveAtTime(env, t0 + at, len);
      o.start(t0 + at); o.stop(t0 + at + len + .01);
    }
}

// ---------- Stopwatches in timed sets ----------
// "item:set" -> when it started. Kept here so scrolling away or opening another screen doesn't stop them.
const timers = {}, targets = {}, chimed = new Set();
const clearWatches = () => { for (const k in timers) { delete timers[k]; delete targets[k]; } chimed.clear(); };
/** Sets moved or went: stopwatches follow their own set. [to](item, set) gives its new place, or null if it's gone. */
function moveTimers(to) {
  const old = Object.keys(timers).map(k => [k, timers[k], targets[k], chimed.has(k)]);
  clearWatches();
  for (const [k, t, goal, rang] of old) { const p = to(...k.split(':').map(Number)); if (!p) continue; const nk = p.join(':'); timers[nk] = t; targets[nk] = goal; if (rang) chimed.add(nk); }
}

// ---------- The workout in progress ----------
// Worked out once per full draw of the screen: last time's sets and your best before today, per exercise.
const memo = new Map();
const remember = (k, f) => { if (!memo.has(k)) memo.set(k, f()); return memo.get(k); };
const prevSets = id => remember(`p:${id}`, () => C.previous(id));
const prevSet = (id, n) => { const p = prevSets(id); return p[n] ?? p.at(-1); };
/** The ticked set that set a new best (👑): ranked exercises use the number they're ranked on, others their natural best. */
function crownAt(e, it, ranked) {
  const val = s => !s.x || s.wu ? 0 : ranked ? C.bestValue(e.i, [s]) : e.t === 'WEIGHT' ? C.e1rm(s.w, s.r) : e.t === 'BODYWEIGHT' ? s.r ?? 0 : e.t === 'TIMED' ? s.t ?? 0 : e.t === 'CARDIO' ? s.d ?? 0 : (s.t ?? 0) <= 0 ? 0 : (s.w ?? 0) * 1e5 + s.t;
  let best = remember(`b:${e.i}:${ranked}`, () => DB.workouts.filter(o => o.id !== DB.active.id && o.end != null).flatMap(o => o.items.filter(x => x.ex === e.i).flatMap(x => x.sets)).reduce((m, s) => Math.max(m, val(s)), 0)), at = -1;
  it.sets.forEach((s, n) => { const v = val(s); if (v > best) { best = v; at = n; } });
  return at;
}
/** The percentile the next rank up starts at for this exercise, or 100 at the top rank. */
const nextRank = id => (Math.max(tracking(DB.active).shown.get(id) ?? -1, 0) + 1) * 5;
const needText = (e, s, p) => { const goal = nextRank(e.i); return goal < 100 ? C.rankUpNeed(e, s, p, goal) : 'max'; };
function setFields(e, s, i, n, p) {
  const ph = (k, def) => p?.[k] != null ? fmtField(k, p[k]) : def, tk = `${i}:${n}`, run = timers[tk];
  const reps = () => box('r', s, i, n, ph('r', s.f ? 'max' : '0'), true);
  // A running stopwatch counts up inside the time box.
  const watch = () => `<span class="timebox">${box('t', run ? { t: Math.floor((Date.now() - run) / 1000) } : s, i, n, ph('t', '0:30'), false, run ? 'readonly class="run"' : '')}<button data-a="watch" data-i="${i}" data-n="${n}" class="${run ? 'run' : ''}" aria-label="${run ? 'Stop' : 'Start'} stopwatch">${run ? '■' : '▶'}</button></span>`;
  switch (e.t) {
    case 'BODYWEIGHT': return reps();
    case 'WEIGHT': return box('w', s, i, n, ph('w', '0'), true) + reps();
    case 'TIMED': return watch();
    case 'WEIGHT_TIME': return box('w', s, i, n, ph('w', '0')) + watch();
    default: return box('d', s, i, n, ph('d', '0')) + box('t', s, i, n, ph('t', '0:00'));
  }
}
function activeItem(it, i) {
  const e = exercise(it.ex), h = exHead(it, i, 'active') + noteBox(it, i, 'wk-note') + restLine(it, i);
  if (!e) return h;
  const ranked = C.covers(e.i), rankCol = ranked && e.t !== 'CARDIO', crown = crownAt(e, it, ranked), at = n => `data-i="${i}" data-n="${n}"`;
  // With the Rank up column, Previous gives up a little room so everything stays on one line.
  const ws = [.9, rankCol ? 1.8 : 2.2, ...WIDTHS[e.t], ...(rankCol ? [1.1] : []), .8];
  let hand = 0;
  return h + header(ws, ['SET', 'PREVIOUS', ...heads(e.t), ...(rankCol ? ['RANK UP'] : []), '✓']) + it.sets.map((s, n) => {
    const p = prevSet(e.i, n);
    // Grip dynamometer: squeezes take turns, right then left (warm-ups don't count).
    const side = C.isFlat(e.i) && !s.wu ? `<i class="hand">${hand++ % 2 ? 'L' : 'R'}</i>` : '';
    return `<div class="set ${s.x ? 'done' : ''}" ${grid(ws)}><span class="wk-n">${act('setMenu', mark(it.sets, n), `n ${markCls(s)}`, `${at(n)} aria-label="Set type"`)}${side}${n === crown ? '<i class="crown">👑</i>' : ''}</span>
      <button class="prev" data-a="usePrev" ${at(n)} ${p ? '' : 'disabled'}>${p ? Units.set(e.t, p) : '-'}</button>${setFields(e, s, i, n, p)}
      ${rankCol ? `<span class="need" data-need="${i}:${n}">${needText(e, s, p)}</span>` : ''}<button class="tick" data-a="tick" ${at(n)} aria-pressed="${!!s.x}" aria-label="Set done">✓</button></div>`;
  }).join('') + addSetBtn(i);
}
const PAUSE = '<svg viewBox="0 0 22 22" width="22" height="22" aria-hidden="true"><rect x="3" y="2" width="6" height="18" rx="2"/><rect x="13" y="2" width="6" height="18" rx="2"/></svg>';
const PLAY = '<svg viewBox="0 0 22 22" width="22" height="22" aria-hidden="true"><path d="M4.4 1.8 20.2 11 4.4 20.2z"/></svg>';
function activeStats() {
  const w = DB.active, done = w.items.flatMap(i => i.sets).filter(s => s.x);
  return `<button class="wk-dur ${w.pz ? 'pz' : ''}" data-a="duration" aria-label="Change the duration"><span>${w.pz ? 'Paused' : 'Duration'}</span><b id="clock">${Units.time(C.activeMs(w) / 1000)}</b></button>${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', done.length)}${stat('Reps', done.reduce((a, s) => a + (s.r ?? 0), 0))}`;
}
S.active = () => {
  const w = DB.active; if (!w) return gone();
  memo.clear();
  // The app's bar: pause, calculator, reference weights, Discard, Finish. Android's own back button leaves the workout running; an iPhone has none, so it gets one here.
  return `<div class="top wk-bar">${platform() === 'android' ? '' : '<button data-a="back" aria-label="Back">‹</button>'}${act('pause', w.pz ? PLAY : PAUSE, w.pz ? 'pz' : '', `aria-label="${w.pz ? 'Carry on' : 'Pause'}"`)}${panelsHtml('activeBar', {})}${act('discard', 'Discard', 'pill red')}${act('finish', 'Finish', 'pill')}</div>
    <div class="row wk-stats"><div class="stats grow" id="astats">${activeStats()}</div><button data-a="bigMap" class="wk-map" aria-label="Muscles worked" id="amap">${bodyMap(C.muscleLoad(w))}</button></div>
    <div class="scroll flush">${w.items.map((it, i) => `<section id="it${i}">${activeItem(it, i)}</section>`).join('')}<div style="padding:8px 16px;display:grid;gap:12px">${act('addExercises', '+ Add Exercise', 'btn go')}${act('finish', 'Finish Routine', 'btn ok')}${act('discard', 'Discard Routine', 'btn red')}</div></div>`;
};
/** Redraws one exercise and the totals, leaving the rest (and the scroll position) alone. */
function refreshItem(i) {
  const el = top().s === 'active' && $(`#it${i}`); if (!el) return;
  el.innerHTML = activeItem(DB.active.items[i], i); fitNotes(); refreshStats();
}
const refreshEx = id => DB.active?.items.forEach((it, i) => { if (it.ex === id) refreshItem(i); });
function refreshStats() { if (!$('#astats')) return; $('#astats').innerHTML = activeStats(); resetMaps(); $('#amap').innerHTML = bodyMap(C.muscleLoad(DB.active)); drawMaps(); }
/** Notes grow with what's typed (not every phone's browser does that by itself). */
const fitNotes = () => $$('textarea[data-note]').forEach(t => { t.style.height = 'auto'; t.style.height = `${t.scrollHeight}px`; });
on('rendered', fitNotes);

/** Starts a workout from a routine, or freestyle from the exercises picked (3 empty sets each). One already going is just reopened. */
function startWorkout(r, ids = [], extra = {}) {
  if (DB.active) return A.active();
  const now = Date.now();
  DB.active = {
    id: C.newId(), ...(r ? { routine: r.id } : {}), name: r?.name || 'Routine', start: now, ...(DB.profile.bw != null ? { bw: DB.profile.bw } : {}), lt: now, idle: 0,
    // Each set starts with what you did in that set last time (as shown under Previous); the routine's own numbers are only used where there's no previous set.
    items: r ? r.items.map(i => {
      const prev = C.previous(i.ex);
      return { ex: i.ex, rest: i.rest ?? 90, note: i.note ?? '', sets: i.sets.map((p, n) => { const q = prev[n] ?? prev.at(-1) ?? {}, s = { f: !!p.f, x: false }; if (p.wu) s.wu = true; for (const k of 'wrtd') { const v = q[k] ?? p[k]; if (v != null) s[k] = v; } return s; }) };
    }) : ids.map(blankItem),
    ...extra,
  };
  unlockSound(); Rest.stop(); clearWatches(); saveActive(); A.active();
}
api.startWorkout = startWorkout;
// A backup put in place of your history: ranks before this workout are worked out again.
on('restored', () => { track = null; });

const resume = () => { const w = DB.active, now = Date.now(); if (!w.pz) return; w.idle = (w.idle ?? 0) + now - w.pz; delete w.pz; w.lt = now; };
/** Sets Duration to [ms] (it carries on from there, or stays paused). Longer than it's been: the workout started earlier. */
function setDuration(ms) {
  const w = DB.active, now = Date.now(); C.settle(w, now);
  const ref = w.pz || now, idle = ref - w.start - Math.max(0, ms);
  if (idle >= 0) w.idle = idle; else { w.start = ref - Math.max(0, ms); w.idle = 0; }
}
const stopRest = () => Rest.stop();
const startRest = sec => { if (sec > 0) Rest.start(sec, DB.profile.restSound !== 'none'); else stopRest(); };

async function tick(i, n) {
  const w = DB.active, it = w.items[i], s = it.sets[n], e = exercise(it.ex); if (!e) return;
  unlockSound();
  if (s.x) { s.x = false; ranksUndone(w, e.i); saveActive(); refreshEx(e.i); emit('ticked', i, n); return; }
  if (timers[`${i}:${n}`]) stopWatch(i, n);
  // Empty boxes take the greyed-out numbers (last time's).
  const p = prevSet(e.i, n);
  for (const k of 'wrtd') if (s[k] == null && p?.[k] != null) s[k] = p[k];
  s.x = true;
  // Paused and you finished a set: you forgot to unpause, so it carries on.
  resume();
  buzz([25, 70, 25]);
  startRest(it.rest);
  // A weight or rep count far above normal asks first; ranks and badges wait for the answer.
  const odd = sanity(e, s, w.items.filter(x => x.ex === e.i).flatMap(x => x.sets).filter(x => x !== s && x.x));
  saveActive(); refreshEx(e.i);
  if (DB.profile.xa !== false) $(`.tick[data-i="${i}"][data-n="${n}"]`)?.classList.add('ring');
  if (odd && !await askSanity(odd)) {
    if (DB.active === w && it.sets.includes(s)) { s.x = false; stopRest(); saveActive(); refreshEx(e.i); }
    return;
  }
  if (DB.active !== w || !s.x) return;
  const was = tracking(w).shown.get(e.i);
  ranksDone(w, e.i); emit('ticked', w.items.indexOf(it), it.sets.indexOf(s));
  // The Rank up column moves on when the rank on show does.
  if (odd || track.shown.get(e.i) !== was) refreshEx(e.i);
  if (it.sets.at(-1)?.x) { const q = warmupQuestion(w, w.items.indexOf(it), e); if (q) askWarmup(w, w.items.indexOf(it), e, q); }
}
function stopWatch(i, n) {
  const k = `${i}:${n}`, s = DB.active.items[i].sets[n], sec = Math.floor((Date.now() - timers[k]) / 1000);
  delete timers[k]; delete targets[k];
  // A different time on a ticked set means it's a different set now.
  if (s.x && sec !== s.t) { s.x = false; ranksUndone(DB.active, DB.active.items[i].ex); }
  s.t = sec;
}

/** Ends the workout: keeps the ticked sets, saves it, and gives its id (null if nothing was ticked). */
function finishNow() {
  const w = DB.active, ms = Math.round(C.activeMs(w));
  stopRest(); clearWatches();
  const eo = w.eo, kept = without(w, 'lt', 'idle', 'pz', 'eo');
  // The saved duration is your active time, as Duration showed it: pauses and long idle stretches left out.
  kept.end = w.start + ms;
  kept.items = w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length);
  DB.active = null; track = null;
  if (!kept.items.length) { put('active'); return null; }
  if (eo) {
    // An edit: same id and start date as the original, with the (possibly changed) duration.
    kept.id = eo; kept.start = DB.workouts.find(x => x.id === eo)?.start ?? kept.start; kept.end = kept.start + ms;
  }
  DB.workouts = [kept, ...DB.workouts.filter(x => x.id !== kept.id)].sort((a, b) => b.start - a.start);
  put('workouts', 'active'); emit('finished', kept, { edited: !!eo });
  navigator.storage?.persist?.().catch(() => {});
  return kept.id;
}
async function finish() {
  const w = DB.active, left = w.items.reduce((s, i) => s + i.sets.filter(x => !x.x).length, 0);
  if (!await confirm(left ? `Finish the routine? ${left} set${left === 1 ? '' : 's'} not ticked off won't be saved.` : 'Finish the routine and save it?', 'Finish', 'ok') || DB.active !== w) return;
  // Exercises whose last set wasn't ticked get their warm-up check now, before the routine is saved.
  for (const [i, it] of w.items.entries()) { const e = exercise(it.ex), q = e && warmupQuestion(w, i, e); if (q) await askWarmup(w, i, e, q); }
  if (DB.active !== w) return;
  const editing = !!w.eo, id = finishNow();
  home('home', id ? [editing ? 'detail' : 'summary', { id }] : undefined);
}
async function discard() {
  const w = DB.active;
  if (!await confirm(w.eo ? "Stop editing? Your changes won't be saved; the routine stays as it was."
    : "Throw away this routine? It won't be saved, but if you ticked any sets it waits in the Recycle Bin (Settings) for 30 days.", 'Discard') || DB.active !== w) return;
  // Kept in the Recycle Bin if any set was ticked (not for an edit: the original is still saved).
  if (!w.eo && C.doneSets(w)) trash('discarded', w.name?.trim() ? w.name : 'Routine', w);
  DB.active = null; track = null; clearWatches(); stopRest(); saveActive(); home('workout');
}
// A discarded routine comes back as a finished one with the sets you'd ticked, ending when it was discarded.
restorer('discarded', w => {
  const kept = without(w, 'lt', 'idle', 'pz', 'eo');
  kept.end = w.end ?? DB.bin.find(x => x.data === w)?.at ?? Date.now();
  kept.items = w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length);
  if (kept.items.length && !DB.workouts.some(x => x.id === kept.id)) DB.workouts = [...DB.workouts, kept].sort((a, b) => b.start - a.start);
  return put('workouts');
});

const busy = () => { if (DB.active) toast('Finish or discard the routine in progress first.'); return !!DB.active; };
/** Opens a finished workout for editing: its timer starts paused at the saved duration; Finish saves over the original (same date), Discard leaves it untouched. */
function editDone(done) {
  if (busy()) return;
  const now = Date.now(), dur = Math.max(0, (done.end ?? done.start) - done.start), w = without(clone(done), 'end');
  DB.active = { ...w, id: C.newId(), eo: done.id, start: now - dur, pz: now, lt: now, idle: 0 };
  clearWatches(); saveActive(); go('active');
}
/** Picks a finished workout back up (within 24 hours): the timer carries on from its saved duration; the time since it ended isn't counted. */
function resumeDone(done) {
  if (busy() || done.end == null) return;
  const now = Date.now(), w = without(clone(done), 'end');
  DB.active = { ...w, id: C.newId(), eo: done.id, lt: now, idle: now - done.end };
  unlockSound(); clearWatches(); saveActive(); go('active');
}

// ---------- After the workout ----------
// The summary's heading: one of 100 lines, never one of the last 30 you saw (remembered on this phone).
const CHEERS = [
  'Built different. 💪', 'Gravity just filed a complaint. 📝', 'The weights are scared of you now. 😤', 'That was a war crime against iron. ⚔️',
  "Somebody call the gym, it's been robbed. 🚨", 'Main character energy. 🎬', 'The barbell asked for your autograph. ✍️',
  "You didn't lift. You negotiated with gravity and won. 🤝", 'Too strong. Leave some gains for the rest of us. 🏋️', 'Your muscles just sent a thank-you card. 💌',
  'Certified unit. 🦍', "That's not a routine, that's a highlight reel. 🎥", 'Hall of fame session. 🏆', 'Iron: 0. You: everything. 🔥', "Mirror's gonna need a minute. 🪞",
  'Absolute menace behaviour. 😈', 'Greek statues are taking notes. 🏛️', "Today's forecast: 100% gains. ⛈️", 'Someone check on the dumbbells. 🩹',
  'Your future self just high-fived you. ✋', 'Pain is temporary. Being this strong is forever. 🗿', 'Even your rest days are jealous. 😏',
  'The plates stacked themselves out of respect. 🫡', 'Built like a vending machine. 🥤', 'You are now 3% more terrifying. 📈', "Your couch misses you. Don't go back. 🛋️",
  'Achievement unlocked: stairs are now a threat. 🪜', "Tomorrow's walk will be… interesting. 🚶", "Protein shake? You've earned a protein lake. 🥛",
  'Sit down carefully. Very carefully. 🪑', 'Your legs will remember this. Forever. 🦵', 'Another session, zero excuses. 📋', "That's one way to scare a sofa. 😱",
  'Soreness loading… ⏳', "Congrats, you're now legally a gym regular. 📜", "Your muscles said 'why' and you said 'because'. 🤷", 'Sweat is just your fat crying. 💧',
  'Doors will now open with suspicious ease. 🚪', 'Your shirt sleeves are filing for more space. 👕', "Snack o'clock: officially earned. 🍫",
  'You lifted, the weights lowered their expectations. ⬇️', 'New PR: personal reluctance overcome. ✅', 'Hydrate or diedrate. 🚰',
  'Shake it off. Literally, your arms are shaking. 🫨', 'Dinner is now a reward, not a meal. 🍝', 'Stretch. Please. Your hamstrings are begging. 🧘',
  'Quietly becoming a problem. 🤫', 'Lift heavy, nap heavier. 😴', 'Arms like this need a permit. 🪪', 'Showered in sweat and glory. 🚿', 'Went in human, came out upgraded. 🤖',
  'The gym called. It wants you back tomorrow. ☎️', 'Your playlist did half the work. You did the rest. 🎧', 'Another brick in the wall of muscle. 🧱',
  "That's how legends are forged. 🔨", 'Clocked in. Crushed it. Clocked out. ⏱️', 'Done and dusted. Mostly dusted with chalk. 🤍', 'Bones: reinforced. Spirit: unbreakable. 🦴',
  "The pump is real and it's spectacular. 🎈", 'Routine complete. Ego: also complete. 👑', 'Another day, another chance to be terrifying. 🌅',
  'Somewhere a treadmill is crying. 😢', "You're the reason the gym needs new plates. 🍽️", 'Fueled by caffeine and spite. ☕', 'Locked in. 🔒', 'Let him cook. 🍳',
  'Aura +1000. ✨', 'Sigma session. 🗿', 'W routine. 🏅', 'Absolutely goated. 🐐', 'Mogged the weights. 😎', "It's giving… strength. 💅", 'No cap, that was elite. 🧢',
  'Not an NPC. Main character arc. 🎮', 'That session was bussin. 🔥', 'Lowkey highkey a beast. 🐺', 'Rizz: unchanged. Strength: up. 📈', 'Six seven? More like six-pack. 🤌',
  "Even Ohio couldn't stop you. 🌽", 'Aura farming complete. 🌾', 'Built different, fr fr. 💯', 'Gains? Understood the assignment. 📚', 'Slay. Just slay. 💥',
  'Big W. Huge W. Massive W. 🏆', 'Cooked the weights, not yourself. 👨‍🍳', 'Ate and left no crumbs. 🍽️', "That's the GOAT behaviour. 🐐", 'Delulu? No, the gains are real. 💭',
  'Main quest progressed. 🗺️', 'Skill issue? Not today. 🎯', "Bro's on a different level. 🆙", 'Respectfully: beast mode. 🦁', 'Real ones lift. You lifted. 🤝',
  'Certified gym rat. 🐀', 'Plot twist: you got stronger. 🎭', "Rent free in the weights' heads. 🧠", 'Unbothered. Moisturised. Stronger. 🧴', "That's a core memory now. 🧠",
  'Peak performance unlocked. 🏔️', "The grind don't stop. ⚙️",
];
persist('cheers', [], false);
function cheer() {
  const pool = CHEERS.map((_, i) => i).filter(i => !DB.cheers.includes(i)), i = (pool.length ? pool : CHEERS.map((_, k) => k))[Math.floor(Math.random() * (pool.length || CHEERS.length))];
  DB.cheers = [...DB.cheers, i].slice(-30); put('cheers');
  return CHEERS[i];
}
const FEELS = ['Not rated', 'Felt awful', 'Felt bad', 'Felt okay', 'Felt good', 'Felt great'];
/** How you felt about a workout: 1 to 5 stars (tap the same star again to clear). */
const feelPanel = (w, editable) => { const r = clamp(w.feel ?? 0, 0, 5); return `<div class="card wk-feel"><p class="sub small">How did you feel?</p><div class="row">${[1, 2, 3, 4, 5].map(n => `<button class="${n <= r ? 'on' : ''}" ${editable ? `data-a="feel" data-id="${esc(w.id)}" data-v="${n}"` : 'disabled'} aria-label="${n} star${n === 1 ? '' : 's'}">★</button>`).join('')}<span class="${r ? '' : 'sub'}">${FEELS[r]}</span></div></div>`; };
const heatCard = w => `<div class="card wk-heat"><b>Muscles worked</b>${bodyMap(C.muscleLoad(w))}<div class="row small sub"><span>Not worked</span>${[0, 1, 2, 3, 4, 5, 6, 7, 8].map(i => `<i style="background:${Body.heat(i / 8)}"></i>`).join('')}<span>Hardest</span></div></div>`;
/** Each muscle group's share of the workout, in whole percent adding up to 100: every ticked set shares 1 point between the exercise's muscles by how hard each works. */
export function groupShares(w) {
  const sum = {}, total = o => Object.values(o).reduce((a, v) => a + v, 0);
  for (const it of w.items) {
    const n = it.sets.filter(s => s.x).length, e = exercise(it.ex), m = e && C.muscles(e), all = m ? total(m) : 0;
    if (!n || !(all > 0)) continue;
    for (const [k, v] of Object.entries(m)) { const g = DB.profile.grip !== false && k === C.HANDS ? C.GRIP : C.muscleGroup(k); sum[g] = (sum[g] ?? 0) + n * v / all; }
  }
  const all = total(sum); if (!(all > 0)) return [];
  const list = Object.entries(sum).sort((a, b) => b[1] - a[1]), raw = list.map(x => x[1] / all * 100), shares = raw.map(Math.floor);
  // Largest remainders get the leftover points, so it adds up to exactly 100.
  raw.map((_, i) => i).sort((a, b) => (raw[b] - shares[b]) - (raw[a] - shares[a])).slice(0, 100 - shares.reduce((a, v) => a + v, 0)).forEach(i => shares[i]++);
  return list.map(([g], i) => [g, shares[i]]).filter(x => x[1] >= 1);
}
function groupCard(w) {
  const shares = groupShares(w); if (!shares.length) return '';
  const most = Math.max(1, shares[0][1]);
  return `<div class="card wk-groups"><h3>Muscles worked</h3>${shares.map(([g, pct]) => `<div class="row"><span class="grow">${esc(C.titleCase(g))}</span><span class="track"><i style="width:${pct / most * 100}%;background:${Body.heat(pct / most)}"></i></span><b>${pct}%</b></div>`).join('')}<p class="sub small">Each muscle group's share of this routine's sets.</p></div>`;
}
/**
 * Compared with the last time you did each exercise (1 Rep Max tests never count as "last time"), using only the best
 * single set each time, warm-ups left out. Exercises done for the first time aren't shown.
 */
export function changes(w) {
  const up = [], down = []; let compared = false;
  if (w.test) return { up, down, compared };
  const before = DB.workouts.filter(o => o.id !== w.id && o.start < w.start && !o.test && o.end != null).sort((a, b) => b.start - a.start);
  const working = (o, id) => o.items.filter(i => i.ex === id).flatMap(i => i.sets).filter(s => s.x && !s.wu), best = f => l => l.reduce((m, s) => Math.max(m, f(s)), 0);
  const wt = best(s => s.w ?? 0), secs = best(s => s.t ?? 0);
  for (const id of new Set(w.items.map(i => i.ex))) {
    const ex = exercise(id), now = ex ? working(w, id) : [];
    if (!now.length) continue;
    const last = before.map(o => working(o, id)).find(l => l.length); if (!last) continue;
    compared = true;
    const cmp = (label, f, show) => { const a = f(last), b = f(now); if (a > 0 && b > 0 && Math.abs(a - b) >= .005) (b > a ? up : down).push({ name: ex.n, label, was: show(a), now: show(b), up: b > a }); };
    switch (ex.t) {
      case 'WEIGHT': cmp('Heaviest weight', wt, Units.weightU); cmp('Est. 1-rep max', best(s => C.e1rm(s.w, s.r)), Units.estU); break;
      case 'BODYWEIGHT': cmp('Most reps', best(s => s.r ?? 0), v => `${Math.trunc(v)} reps`); break;
      case 'TIMED': cmp('Longest hold', secs, Units.time); break;
      case 'WEIGHT_TIME': cmp('Heaviest weight', wt, Units.weightU); cmp('Longest time', secs, Units.time); break;
      default: cmp('Furthest', best(s => s.d ?? 0), v => `${Units.distance(v)} ${Units.dist}`);
    }
  }
  return { up, down, compared };
}
function changePanel(title, lines, empty) {
  const by = new Map(); for (const c of lines) by.set(c.name, [...(by.get(c.name) ?? []), c]);
  return `<h3 class="wk-h">${title}</h3>${lines.length ? '' : `<p class="sub">${empty}</p>`}${[...by].map(([name, cs]) => `<div class="card wk-chg"><b class="blue">${esc(name)}</b>${cs.map(c => `<p>${c.label}: ${c.was} <b class="${c.up ? 'green' : 'red'}">→</b> ${c.now}</p>`).join('')}</div>`).join('')}`;
}
/** Only ranks this workout changed: "old → new" (green arrow up, red down), or "New" for a first rank. */
function rankChanges(w) {
  const ranked = [...new Set(w.items.map(i => i.ex))].filter(id => C.covers(id));
  if (!ranked.length) return '';
  if (DB.profile.bw == null) return `<h3 class="wk-h">Your ranks</h3><p class="sub">Add your body weight (and age) in Settings to see how you rank against other lifters.</p>${act('tab', 'Open Profile', 'btn', 'data-v="settings"')}`;
  const before = C.allRanks(DB.workouts.filter(x => x.id !== w.id && x.start < w.start)), after = C.allRanks(DB.workouts.filter(x => x.id === w.id || x.start < w.start));
  const tier = o => o == null ? null : C.tierOf(o), ob = tier(C.overall(before)), oa = tier(C.overall(after)), rows = [];
  const row = (name, a, b) => rows.push(`<div class="card row wk-chg">${badge(b, 44)}<div class="grow">${name}<p>${a ? `<b style="color:${a.color}">${a.label}</b><b class="${b.i > a.i ? 'green' : 'red'}">&nbsp; → &nbsp;</b>` : 'New: '}<b style="color:${b.color}">${b.label}</b></p></div></div>`);
  if (oa && ob && oa.i !== ob.i) row('<b>Overall rank</b>', ob, oa);
  for (const id of ranked) { const a = after.get(id), b = before.get(id); if (a && !(b && C.tierOf(b.pct).i === C.tierOf(a.pct).i)) row(`<span class="blue">${starred(a.ex)}</span>`, b && C.tierOf(b.pct), C.tierOf(a.pct)); }
  return rows.length ? `<h3 class="wk-h">Rank changes</h3>${rows.join('')}` : '';
}
const shareBtn = id => S.shareWorkout ? act('go', 'Share', '', `data-s="shareWorkout" data-id="${esc(id)}"`) : '';
S.summary = st => {
  const w = DB.workouts.find(x => x.id === st.id); if (!w) return gone();
  const c = changes(w); st.cheer ??= cheer();
  return topBar('Summary', act('back', 'Done'), shareBtn(w.id) || '<span></span>') + `<div class="scroll wk-sum"><h2>${esc(st.cheer)}</h2><p class="sub">${esc(w.name)} · ${Units.date(w.start)}</p>${feelPanel(w, true)}${workoutStats(w)}${heatCard(w)}${groupCard(w)}
    ${c.compared ? changePanel('What improved', c.up, 'Nothing beat last time today – it happens. Next time.') + changePanel('What got worse', c.down, 'Nothing dropped since last time. 👌') : ''}${rankChanges(w)}${panelsHtml('summary', st)}${act('back', 'Done', 'btn go')}<div style="height:12px"></div></div>`;
};

// ---------- A finished routine ----------
S.detail = st => {
  const w = DB.workouts.find(x => x.id === st.id); if (!w) return gone();
  return topBar('Routine', `<span class="row" style="gap:0">${shareBtn(w.id)}${act('workoutMenu', '•••', '', `data-id="${esc(w.id)}" aria-label="Options"`)}</span>`) + `<div class="scroll"><div><h2>${esc(w.name)}</h2><p class="sub">${Units.date(w.start)}</p></div>${feelPanel(w, false)}${workoutStats(w)}${heatCard(w)}${panelsHtml('detail', st)}
    ${w.items.map(i => { const e = exercise(i.ex); return `<div><button class="row" data-a="exercise" data-id="${esc(i.ex)}" style="width:100%;padding:8px 0">${thumb(e, 44)}<span class="blue" style="font-size:17px">${starred(e)}</span></button>${i.sets.map((s, k) => `<div class="row wk-done ${k % 2 ? 'alt' : ''}"><b class="n ${markCls(s)}">${mark(i.sets, k)}</b>${e ? Units.set(e.t, s) : ''}</div>`).join('')}</div>`; }).join('')}<div style="height:18px"></div></div>`;
};

// ---------- All Routines, and one exercise's history: 10 to a page, with sort and filter ----------
const PER_PAGE = 10, SORTS = [['new', 'Newest'], ['old', 'Oldest'], ['most', 'Most volume'], ['least', 'Least volume']], KINDS = [['tests', '1 Rep Max tests'], ['rt', 'Routines'], ['fs', 'Freestyle']];
const fallbackCard = w => `<button class="card" data-a="workout" data-id="${esc(w.id)}"><b>${esc(w.name)}</b><p class="sub small">${Units.date(w.start)}</p></button>`;
function pages(st, title, workouts, volume, card) {
  st.sort ??= 'new'; st.off ??= []; st.page ??= 0;
  // A workout counts as a routine if it was started from one, or (imported ones) it has a routine's name.
  const names = new Set(DB.routines.map(r => r.name.trim().toLowerCase())), kind = w => w.test ? 'tests' : w.routine != null || names.has(w.name.trim().toLowerCase()) ? 'rt' : 'fs';
  const shown = workouts.filter(w => !st.off.includes(kind(w))), vol = new Map(st.sort === 'most' || st.sort === 'least' ? shown.map(w => [w, volume(w)]) : []);
  shown.sort({ new: (a, b) => b.start - a.start, old: (a, b) => a.start - b.start, most: (a, b) => vol.get(b) - vol.get(a), least: (a, b) => vol.get(a) - vol.get(b) }[st.sort]);
  const count = Math.max(1, Math.ceil(shown.length / PER_PAGE)), at = clamp(st.page, 0, count - 1);
  return topBar(title) + `<div class="row wk-sort">${act('histSort', `Sort: ${SORTS.find(x => x[0] === st.sort)[1]} ▾`, 'btn')}${act('histFilter', `Filter${st.off.length ? ` (${3 - st.off.length} of 3)` : ''} ▾`, 'btn')}</div><p class="sub small" style="padding:0 16px 4px">${shown.length} routine${shown.length === 1 ? '' : 's'}</p>
    <div class="scroll" style="padding-top:8px">${shown.length ? '' : `<p class="sub">${workouts.length ? 'No routines match the filter.' : 'No routines yet.'}</p>`}${shown.slice(at * PER_PAGE, (at + 1) * PER_PAGE).map(card).join('')}
    ${count > 1 ? `<div class="row wk-pages"><button data-a="histPage" data-v="${at - 1}" ${at > 0 ? '' : 'disabled'}>‹ Prev</button><span class="sub grow center">Page ${at + 1} of ${count}</span><button data-a="histPage" data-v="${at + 1}" ${at < count - 1 ? '' : 'disabled'}>Next ›</button></div>` : ''}</div>`;
}
S.history = st => pages(st, 'All Routines', DB.workouts.filter(w => w.end != null), C.volume, w => (api.workoutCard ?? fallbackCard)(w));
/** One workout's sets of an exercise: tap to open the whole workout. */
const sessionCard = (e, s) => `<button class="card wk-ses" data-a="workout" data-id="${esc(s.w.id)}"><span class="row"><b class="grow">${Units.date(s.w.start)}</b><span class="sub small">${s.w.test ? '1 Rep Max test' : esc(s.w.name)}</span></span>${s.sets.map((x, i) => `<span class="${x.wu ? 'w' : x.f ? 'f' : 'sub'}">${mark(s.sets, i)}&nbsp; &nbsp;${Units.set(e.t, x)}</span>`).join('')}</button>`;
S.exhistory = st => {
  const e = exercise(st.id); if (!e) return gone();
  const by = new Map(C.sessions(e.i).map(s => [s.w, s]));
  return pages(st, `History: ${e.n}`, [...by.keys()], w => by.get(w).sets.reduce((a, s) => a + (s.w ?? 0) * (s.r ?? 0), 0), w => sessionCard(e, by.get(w)));
};

// ---------- Taps ----------
/** After a change to the set tables on screen: save (the workout in progress saves itself; a routine waits for Save) and redraw. */
const changed = () => { if (top().s === 'active') saveActive(); redraw(); };
const openEditor = id => { const r = DB.routines.find(x => x.id === id); draft = r ? clone(r) : { id: C.newId(), name: '', items: [], isNew: true }; go('edit'); };
const moved = (list, from, to) => { list.splice(to, 0, list.splice(from, 1)[0]); };
/** Moves an exercise of the workout in progress; running stopwatches move with their sets. */
function moveActive(from, to) {
  moveTimers((i, n) => [i === from ? to : from < to && i > from && i <= to ? i - 1 : from > to && i >= to && i < from ? i + 1 : i, n]);
  moved(DB.active.items, from, to);
}
/** The W / F / normal menu on a set number. Gives 'wu', 'f', 'n', 'del' or null. */
const setTypeMenu = s => sheet(`<button class="btn wk-type" data-pick="wu"><b class="n w">W</b>Warm-up set${s.wu ? '<i>✓</i>' : ''}</button><button class="btn wk-type" data-pick="f"><b class="n f">F</b>Failure set${s.f ? '<i>✓</i>' : ''}</button>
  ${s.wu || s.f ? '<button class="btn" data-pick="n">Normal set</button>' : ''}<button class="btn red b" data-pick="del">Delete set</button><button class="btn sub" data-pick="">Cancel</button>`);
function deleteSet(i, n) {
  const t = target(), it = t.items[i], [s] = it.sets.splice(n, 1);
  if (t !== DB.active) return;
  moveTimers((a, b) => a !== i ? [a, b] : b === n ? null : [a, b > n ? b - 1 : b]);
  if (s.x) ranksUndone(t, it.ex);
}
/** The duration as hours, minutes and seconds to change. */
async function durationDialog() {
  const total = Math.floor(C.activeMs(DB.active) / 1000), v = { h: Math.floor(total / 3600), m: Math.floor(total / 60) % 60, s: total % 60 };
  const p = sheet(`<h3>Duration</h3><div class="row wk-hms">${[['h', 'hours'], ['m', 'minutes'], ['s', 'seconds']].map(([k, l], i) => `${i ? '<b>:</b>' : ''}<label><input data-hms="${k}" value="${v[k]}" inputmode="numeric" maxlength="3" autocomplete="off" aria-label="${l}"><span class="sub small">${l}</span></label>`).join('')}</div><button class="btn go" data-pick="y">Set</button><button class="btn sub" data-pick="">Cancel</button>`, 'up');
  $$('[data-hms]').forEach(el => { el.oninput = () => { el.value = el.value.replace(/\D/g, '').slice(0, 3); v[el.dataset.hms] = Number(el.value); }; });
  if (!await p || !DB.active) return;
  setDuration((v.h * 3600 + v.m * 60 + v.s) * 1000); saveActive(); redraw();
}
function filterSheet() {
  const st = top();
  $('#wk-filter').innerHTML = KINDS.map(([k, l]) => `<button class="btn wk-check ${st.off.includes(k) ? '' : 'on'}" data-a="histKind" data-v="${k}" aria-pressed="${!st.off.includes(k)}"><i></i>${l}</button>`).join('');
}
Object.assign(A, {
  start: d => startWorkout(DB.routines.find(r => r.id === d.id)),
  // Pick the exercises first; the workout (and its timer) starts when you tap Start.
  freestyle: () => DB.active ? A.active() : go('library', { title: 'Choose exercises', pick: true, multi: true, sel: [], confirm: 'Start routine', done: ids => startWorkout(null, ids) }),
  editRoutine: d => openEditor(d.id),
  saveRoutine: () => {
    const st = top();
    st.err = !draft.name.trim() ? 'Give the routine a name.' : !draft.items.length ? 'Add at least one exercise.' : '';
    if (st.err) return redraw();
    const r = without(draft, 'isNew'), i = DB.routines.findIndex(x => x.id === r.id);
    if (i < 0) DB.routines.push(r); else DB.routines[i] = r;
    draft = null; put('routines'); back();
  },
  routineMenu: async d => {
    const i = DB.routines.findIndex(r => r.id === d.id), r = DB.routines[i]; if (!r) return;
    // Move up and down are here as well as hold-and-drag, which a browser can't always offer.
    const v = await choose(r.name, [['edit', 'Edit'], ['copy', 'Duplicate'], ...(i ? [['up', 'Move up']] : []), ...(i < DB.routines.length - 1 ? [['down', 'Move down']] : []), ['del', 'Delete', 'red']]);
    if (!v) return;
    if (v === 'edit') return openEditor(r.id);
    if (v === 'copy') DB.routines.push({ ...clone(r), id: C.newId(), name: `${r.name} (copy)` });
    if (v === 'up' || v === 'down') moved(DB.routines, i, i + (v === 'up' ? -1 : 1));
    if (v === 'del') {
      if (!await confirm(`Delete "${r.name}"? Your logged routines stay. It goes to the Recycle Bin (Settings) for 30 days.`, 'Delete')) return;
      DB.routines = DB.routines.filter(x => x !== r); trash('routine', r.name, r);
    }
    put('routines'); redraw();
  },
  workoutMenu: async d => {
    const w = DB.workouts.find(x => x.id === d.id); if (!w) return;
    // Resume: only within a day of finishing it.
    const v = await choose('', [['save', 'Save as routine'], ...(w.end != null && Date.now() - w.end < 24 * 3600e3 ? [['resume', 'Resume routine']] : []), ['edit', 'Edit routine'], ['del', 'Delete routine', 'red']]);
    if (v === 'save') { const r = { id: C.newId(), name: w.name, items: w.items.map(i => ({ ex: i.ex, rest: i.rest ?? 90, note: '', sets: i.sets.map(s => without(s, 'x')) })) }; DB.routines.push(r); put('routines'); go('routine', { id: r.id }); }
    if (v === 'resume') resumeDone(w);
    if (v === 'edit') editDone(w);
    if (v === 'del' && await confirm('Delete this routine from your history? It goes to the Recycle Bin (Settings) for 30 days.', 'Delete')) {
      DB.workouts = DB.workouts.filter(x => x !== w); trash('workout', w.name?.trim() ? w.name : 'Routine', w); put('workouts'); back();
    }
  },
  feel: d => { const w = DB.workouts.find(x => x.id === d.id), n = Number(d.v); if (!w) return; if (w.feel === n) delete w.feel; else w.feel = n; put('workouts'); redraw(); },
  itemMenu: async d => {
    const t = target(), i = Number(d.i), it = t.items[i], live = t === DB.active;
    const v = await choose(nameOf(it.ex), [...(i ? [['up', 'Move up']] : []), ...(i < t.items.length - 1 ? [['down', 'Move down']] : []), ['swap', 'Replace exercise'], ['del', live ? 'Remove exercise' : 'Remove', 'red']]);
    if (!v || t.items[i] !== it) return;
    if (v === 'swap') return go('library', { title: 'Replace Exercise', pick: true, sel: [], done: ([id]) => {
      // A different exercise: its stopwatches stop.
      if (id && live) moveTimers((a, b) => a === t.items.indexOf(it) ? null : [a, b]);
      if (id) it.ex = id;
      changed();
    } });
    if (v === 'del') { t.items.splice(i, 1); if (live) moveTimers((a, b) => a === i ? null : [a > i ? a - 1 : a, b]); }
    else if (live) moveActive(i, i + (v === 'up' ? -1 : 1));
    else moved(t.items, i, i + (v === 'up' ? -1 : 1));
    changed();
  },
  setMenu: async d => {
    const t = target(), i = Number(d.i), it = t.items[i], s = it.sets[d.n], v = await setTypeMenu(s);
    if (!v || !it.sets.includes(s)) return;
    if (v === 'del') deleteSet(i, it.sets.indexOf(s));
    else {
      // Tapping the type a set already has takes it off again.
      const wu = v === 'wu' && !s.wu; s.f = v === 'f' && !s.f; if (wu) s.wu = true; else delete s.wu;
      // A set that's already ticked changes what counts for ranks.
      if (t === DB.active && s.x) { if (wu) ranksUndone(t, it.ex); else ranksDone(t, it.ex); }
    }
    changed();
  },
  delSet: d => { deleteSet(Number(d.i), Number(d.n)); changed(); },
  addSet: d => { const live = top().s === 'active', it = target().items[d.i], last = it.sets.at(-1); it.sets.push(last ? { ...last, ...(live ? { x: false } : {}) } : live ? { f: false, x: false } : { f: false }); changed(); },
  addExercises: () => { const t = target(), live = t === DB.active; go('library', { title: 'Add Exercises', pick: true, multi: true, sel: [], done: ids => { t.items.push(...ids.map(live ? blankItem : blankPlan)); changed(); } }); },
  rest: async d => {
    const it = target().items[d.i], v = await sheet(`<h3>Rest Timer</h3><div class="wk-restlist">${REST_CHOICES.map(s => `<button class="${s === (it.rest ?? 90) ? 'blue b' : ''}" data-pick="${s}">${Units.rest(s)}</button>`).join('')}</div><button class="btn sub" data-pick="">Close</button>`);
    if (v) { it.rest = Number(v); changed(); }
  },
  pulley: d => { const e = exercise(d.id), pul = { ...DB.profile.pul }, r = pulleyFor(e) % 4 + 1; if (r === 1) delete pul[e.i]; else pul[e.i] = r; setProfile({ pul }); emit('profile'); redraw(); },   // also the chip on exercise pages (library.js)
  stacks: d => { setProfile({ stk: { ...DB.profile.stk, [d.id]: Number(d.v) } }); emit('profile'); redraw(); },
  // Previous: tap to copy it in.
  usePrev: d => { const it = DB.active.items[d.i], s = it.sets[d.n], p = prevSet(it.ex, Number(d.n)); if (!p) return; for (const k of 'wrtd') if (p[k] != null) s[k] = p[k]; else delete s[k]; saveActive(); refreshItem(Number(d.i)); },
  tick: d => tick(Number(d.i), Number(d.n)),
  watch: d => {
    const k = `${d.i}:${d.n}`, it = DB.active.items[d.i]; unlockSound();
    if (timers[k]) stopWatch(Number(d.i), Number(d.n));
    else { chimed.delete(k); targets[k] = prevSet(it.ex, Number(d.n))?.t ?? 0; timers[k] = Date.now(); }
    saveActive(); refreshEx(it.ex);
  },
  pause: () => { const w = DB.active; if (w.pz) resume(); else { C.settle(w); w.pz = Date.now(); } changed(); },
  duration: durationDialog,
  // A bigger map in the middle of the screen (tap anywhere to close).
  bigMap: () => sheet(`<button class="wk-bigmap" data-pick="" aria-label="Close">${bodyMap(C.muscleLoad(DB.active))}${C.doneSets(DB.active) ? '' : '<span class="sub small">Tick off a set to see the muscles you\'ve worked</span>'}</button>`, 'up'),
  finish, discard,
  history: () => go('history'),
  histSort: async () => { const st = top(), v = await choose('', SORTS.map(([k, l]) => [k, `${k === st.sort ? '✓  ' : ''}${l}`])); if (v) { st.sort = v; st.page = 0; st.y = 0; redraw(); $('.scroll').scrollTop = 0; } },
  // Ticking a box keeps the list open so you can change several.
  histFilter: () => { sheet('<div id="wk-filter" style="display:grid;gap:10px"></div><button class="btn sub" data-pick="">Close</button>'); filterSheet(); },
  histKind: d => { const st = top(); st.off = st.off.includes(d.v) ? st.off.filter(k => k !== d.v) : [...st.off, d.v]; st.page = 0; filterSheet(); redraw(); $('.scroll').scrollTop = 0; },
  histPage: d => { top().page = Number(d.v); redraw(); $('.scroll').scrollTop = 0; },
});

// ---------- Typing ----------
let noteTimer;
document.addEventListener('input', ev => {
  const el = ev.target, d = el.dataset;
  if (d.f) {
    const t = target(), it = t?.items[d.i], s = it?.sets[d.n]; if (!s) return;
    // A duration: type digits only and the colons appear as you go. Other boxes take digits and a decimal point.
    const clean = d.f === 't' ? timeText(el.value.replace(/\D/g, '').replace(/^0+/, '').slice(0, 6)) : el.value.replace(',', '.').replace(/[^\d.:]/g, '').slice(0, 8);
    if (clean !== el.value) el.value = clean;
    el.dataset.typed = '1';
    const v = readField(d.f, clean), live = t === DB.active, e = exercise(it.ex);
    // A new number on a ticked set means it's a different set now: it's unticked (tick it again when it's done), without losing the keyboard.
    const undo = live && s.x && v != null && v !== s[d.f];
    if (v == null) delete s[d.f]; else s[d.f] = v;
    if (d.f === 'r' && e?.t === 'BODYWEIGHT') delete s.w;
    if (!live) return;
    const row = el.closest('.set');
    if (undo) { s.x = false; row.classList.remove('done'); row.querySelector('.tick').setAttribute('aria-pressed', 'false'); row.querySelector('.crown')?.remove(); ranksUndone(t, it.ex); refreshStats(); }
    const need = row.querySelector('.need'); if (need && e) need.textContent = needText(e, s, prevSet(e.i, Number(d.n)));
    saveActive(false);
  } else if (d.note != null) {
    const t = target(), it = t?.items[d.note]; if (!it) return;
    it.note = el.value; fitNotes();
    if (t !== DB.active) return;
    saveActive(false);
    // Notes are kept with the routine, so they're there next time.
    const r = DB.routines.find(x => x.id === t.routine), same = r?.items.filter(x => x.ex === it.ex) ?? [];
    for (const x of same) x.note = el.value;
    if (same.length) { clearTimeout(noteTimer); noteTimer = setTimeout(() => put('routines'), 400); }
  } else if (el.id === 'rname' && draft) draft.name = el.value;
});
// Tapping into a weight or reps box of the workout empties it so you can type straight away; leave it empty and the old number comes back.
document.addEventListener('focusin', ev => { const el = ev.target; if (el.dataset?.cof == null || el.readOnly) return; el.dataset.before = el.value; delete el.dataset.typed; el.value = ''; });
document.addEventListener('focusout', ev => { const el = ev.target; if (el.dataset?.before == null) return; if (!el.value && !el.dataset.typed) el.value = el.dataset.before; delete el.dataset.before; });
// A tap outside the boxes puts the keyboard away (iPhones don't always).
document.addEventListener('click', ev => { const f = document.activeElement; if (f?.matches?.('.set input, textarea[data-note]') && !ev.target.closest('input, textarea')) f.blur(); });
// Any touch counts as activity for the workout's time: idle time beyond 5 minutes isn't counted. Saved at most every 10 seconds.
for (const t of ['pointerdown', 'scroll', 'input']) document.addEventListener(t, () => { const w = DB.active, now = Date.now(); if (w && now - (w.lt || w.start) >= 10e3) { C.settle(w, now); saveActive(false); } }, { capture: true, passive: true });

on('beat', now => {
  const w = DB.active; if (!w) return;
  for (const k in timers) {
    const [i, n] = k.split(':'), sec = Math.max(0, Math.floor((now - timers[k]) / 1000)), el = top().s === 'active' && $(`input[data-f="t"][data-i="${i}"][data-n="${n}"]`);
    if (el) el.value = Units.time(sec);
    // Passing last time's hold plays the level-up chime, once per set.
    if (targets[k] > 0 && sec > targets[k] && !chimed.has(k)) { chimed.add(k); bell(); }
  }
});

// ---------- Hold, then drag, to reorder: routines, a routine's exercises, the workout's exercises ----------
// While you move one, the list shrinks to just names; the held one follows your finger.
const HOLD_MS = { routines: 500, edit: 500, active: 2000 }, ROW = 56;
let hold = null, drag = null, noClickUntil = 0;
const dragList = k => k === 'routines' ? DB.routines : (k === 'edit' ? draft : DB.active)?.items;
const dragTo = () => clamp(Math.floor((drag.y - drag.top) / ROW), 0, drag.n - 1);
function paintDrag() {
  const order = [...Array(drag.n).keys()]; moved(order, drag.i, dragTo());
  order.forEach((idx, pos) => { drag.el.children[idx].style.transform = `translateY(${idx === drag.i ? clamp(drag.y - ROW / 2, 0, drag.h - ROW) : drag.top + pos * ROW}px)`; });
}
function startDrag() {
  const h = hold, sc = $('.scroll'), list = dragList(h.list); if (!sc || !list?.[h.i]) return cancelHold();
  const box = sc.getBoundingClientRect(), y = h.y - box.top, n = list.length, el = document.body.appendChild(document.createElement('div'));
  el.className = 'wk-drag'; el.style.cssText = `top:${box.top}px;left:${box.left}px;width:${box.width}px;height:${box.height}px`;
  el.innerHTML = list.map((x, k) => `<div class="${k === h.i ? 'held' : ''}"><span>≡</span><b>${esc(h.list === 'routines' ? (x.name?.trim() ? x.name : 'Routine') : nameOf(x.ex))}</b></div>`).join('');
  // The held row starts under your finger. In a workout the short list never hangs past either end of the screen,
  // and near the top or bottom it scrolls (faster the closer you are to the edge).
  const under = y - ROW * h.i - ROW / 2, live = h.list === 'active';
  drag = { ...h, el, n, y, h: box.height, top: live ? clamp(under, Math.min(0, box.height - ROW * n), 0) : Math.max(0, under) };
  if (live) drag.scroll = setInterval(() => { const edge = ROW * 1.2, v = drag.y < edge ? (edge - drag.y) / edge * 18 : drag.y > drag.h - edge ? -(drag.y - (drag.h - edge)) / edge * 18 : 0; if (v) { drag.top = clamp(drag.top + v, Math.min(0, drag.h - ROW * drag.n), 0); paintDrag(); } }, 16);
  hold = null; buzz(30); paintDrag();
}
function cancelHold() { if (hold) { clearTimeout(hold.timer); hold.src.removeEventListener('touchmove', onHoldMove); hold = null; } }
function endDrag(apply) {
  const d = drag, to = dragTo(); drag = null;
  clearInterval(d.scroll); d.el.remove(); d.src.removeEventListener('touchmove', onHoldMove); noClickUntil = Date.now() + 400;
  if (!apply || to === d.i || dragList(d.list)?.length !== d.n) return;
  if (d.list === 'active') { moveActive(d.i, to); saveActive(); } else moved(dragList(d.list), d.i, to);
  if (d.list === 'routines') put('routines');
  redraw();
}
/** On the held element only, so ordinary scrolling elsewhere never waits on it. A steady hold may wobble a little before it counts as a scroll. */
function onHoldMove(ev) {
  const t = ev.touches[0];
  if (drag) { ev.preventDefault(); drag.y = t.clientY - drag.el.getBoundingClientRect().top; paintDrag(); }
  else if (hold && Math.hypot(t.clientX - hold.x, t.clientY - hold.y) > 10) cancelHold();
}
document.addEventListener('touchstart', ev => {
  cancelHold();
  const src = ev.target.closest?.('[data-drag]'); if (!src || drag || ev.touches.length !== 1) return;
  const [list, i] = src.dataset.drag.split(':'), t = ev.touches[0];
  hold = { list, i: Number(i), x: t.clientX, y: t.clientY, src, timer: setTimeout(startDrag, HOLD_MS[list]) };
  src.addEventListener('touchmove', onHoldMove, { passive: false });
}, { passive: true });
for (const t of ['touchend', 'touchcancel']) document.addEventListener(t, () => { cancelHold(); if (drag) endDrag(t === 'touchend'); });
// Letting go of a hold mustn't also count as a tap on what was under the finger; and a long press mustn't open the browser's own menu.
document.addEventListener('click', ev => { if (Date.now() < noClickUntil) { ev.stopPropagation(); ev.preventDefault(); } }, true);
document.addEventListener('contextmenu', ev => { if (ev.target.closest?.('[data-drag]')) ev.preventDefault(); });
