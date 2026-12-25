// Loadout on the web: screens and taps. Logic is in core.js.
import * as C from './core.js';
import { DB, Units, TIERS, exercise } from './core.js';
import * as Body from './bodymap.js';
import * as Rest from './rest.js';
import { load, save, onFail } from './store.js';

const $ = s => document.querySelector(s);
const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
const clone = o => JSON.parse(JSON.stringify(o));
const plural = (n, w) => `${n} ${w}${n === 1 ? '' : 's'}`;
let builtIn = [], thumbs = { cols: 1, rows: 1, names: [] }, thumbAt = new Map();

// ---------- Saving ----------
const put = (...keys) => save(Object.fromEntries(keys.map(k => [k, DB[k]])));
const setProfile = patch => { Object.assign(DB.profile, patch); put('profile'); };
let activeTimer;
/** The workout in progress: ticks save at once, typing a moment later. */
function saveActive(now = true) { clearTimeout(activeTimer); if (now) put('active'); else activeTimer = setTimeout(() => put('active'), 300); }

// ---------- Moving between screens ----------
const embedded = window.self !== window.top; // in a preview frame the phone's back button isn't ours
let stack = [{ s: 'home' }], onUnwound = null;
const top = () => stack.at(-1);
const keepScroll = () => { const el = $('.scroll'); if (el) top().y = el.scrollTop; };
function go(s, a = {}) { keepScroll(); stack.push({ s, ...a }); if (!embedded) history.pushState({ n: stack.length }, ''); render(); }
function back(n = 1, then) {
  n = Math.min(n, stack.length - 1);
  if (n <= 0) { then?.(); render(); return; }
  if (embedded) { stack.length -= n; then?.(); render(); } else { onUnwound = then ?? null; history.go(-n); }
}
/** Straight to a tab, then on to another screen if given. */
const home = (tab = 'home', next) => back(stack.length - 1, () => { stack = [{ s: tab }]; if (next) queueMicrotask(() => go(...next)); });
addEventListener('popstate', e => {
  closeSheet();
  stack.length = Math.max(1, Math.min(stack.length, e.state?.n ?? 1));
  const f = onUnwound; onUnwound = null; f?.(); render();
});

// ---------- Pieces ----------
const topBar = (title, right = '', left = stack.length > 1 ? '<button data-a="back" aria-label="Back">‹ Back</button>' : '<span></span>') =>
  `<div class="top">${left}<b>${esc(title)}</b>${right || '<span></span>'}</div>`;
const act = (a, label, cls = '', data = '') => `<button class="${cls}" data-a="${a}" ${data}>${label}</button>`;
const stat = (l, v, id = '') => `<div><span>${l}</span><b ${id && `id="${id}"`}>${esc(v)}</b></div>`;
function thumb(e, size = 60) {
  const i = e && !e.custom ? thumbAt.get(e.i.replace(/[^A-Za-z0-9_-]/g, '_')) : null;
  if (i == null) return `<span class="thumb none" style="--s:${size}px"></span>`;
  const x = i % thumbs.cols / (thumbs.cols - 1) * 100, y = Math.floor(i / thumbs.cols) / (thumbs.rows - 1) * 100;
  return `<span class="thumb" style="--s:${size}px;background-size:${thumbs.cols * 100}% ${thumbs.rows * 100}%;background-position:${x}% ${y}%"></span>`;
}
const starred = e => { if (!e) return 'Missing exercise'; const s = C.star(e.i); return esc(e.n) + (s ? `&nbsp;<span class="star ${s}">★</span>` : ''); };
const badge = (t, px) => `<img src="img/ranks/${t.badge}.webp" width="${px}" height="${px}" alt="">`;
const rankText = pct => { const t = C.tierOf(pct); return `<span style="color:${t.color};white-space:nowrap">${t.label} (${C.topLabel(pct)})</span>`; };
let maps = [];
const bodyMap = (levels, colors) => { maps.push([levels, colors]); return `<canvas class="body" data-map="${maps.length - 1}" role="img" aria-label="Body showing muscles worked"></canvas>`; };
const drawMaps = () => document.querySelectorAll('canvas[data-map]').forEach(c => { const m = maps[c.dataset.map]; if (m) Body.draw(c, m[0], m[1], DB.profile.male); });
const workoutStats = w => `<div class="card stats">${stat('Duration', Units.duration((w.end ?? w.start) - w.start))}${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', C.doneSets(w))}</div>`;

let toastTimer;
function toast(t, ms = 3500) { $('#toast').textContent = t; clearTimeout(toastTimer); toastTimer = setTimeout(() => { $('#toast').textContent = ''; }, ms); }
let sheetPick = null;
function closeSheet() { $('#sheet').innerHTML = ''; const f = sheetPick; sheetPick = null; f?.(null); }
/** A sheet from the bottom with choices [[value, label, class]]; gives the value picked, or null. */
function choose(text, options, cancel = 'Cancel') {
  closeSheet();
  return new Promise(ok => {
    sheetPick = ok;
    $('#sheet').innerHTML = `<div class="modal" role="dialog" aria-modal="true">${text ? `<p>${esc(text)}</p>` : ''}${options.map(([v, l, c = '']) => `<button class="btn ${c}" data-pick="${esc(v)}">${esc(l)}</button>`).join('')}<button class="btn sub" data-pick="">${cancel}</button></div>`;
  });
}
const confirm = (text, yes, cls = 'red') => choose(text, [['y', yes, cls]]).then(Boolean);

// ---------- Home ----------
let showGroups = false, showCal = false, calMonth = 0;
const REVERSED = [...TIERS].reverse();
function rankCard() {
  const p = DB.profile;
  if (!C.rankMode(p)) return '';
  const ranks = C.allRanks(), groups = C.groupRanks(ranks), all = C.overall(ranks);
  if (all == null) return `<div class="card"><h3>Your rank</h3><p class="sub small">${p.bw == null
    ? 'Add your body weight and age in Settings, then log an exercise marked ★ to see how you rank against other lifters.'
    : 'Log an exercise marked ★ to get ranked against other lifters your size, age and sex.'}</p>${p.bw == null ? act('tab', 'Open Settings', 'btn', 'data-v="settings" style="margin-top:10px"') : ''}</div>`;
  const t = C.tierOf(all), levels = {}, colors = {}, list = Object.entries(groups).sort((a, b) => b[1].pct - a[1].pct);
  const paint = (m, pct) => { levels[m] = Math.max(.01, pct / 100); colors[m] = C.tierOf(pct).color; };
  for (const [g, v] of list) if (g === C.GRIP) paint(C.HANDS, v.pct); else for (const m in C.GROUPS[g]) if (!(p.grip && m === C.HANDS)) paint(m, v.pct);
  return `<div class="card"><div class="row">${badge(t, 84)}<div><p class="sub small">Current overall rank</p><h2 style="color:${t.color}">${t.label}</h2><p>${C.topLabel(all)}</p><p class="sub small">Average of your ${plural(list.length, 'muscle group')}</p></div></div>
    ${bodyMap(levels, colors)}<div class="bar" style="background:linear-gradient(90deg,${TIERS.map(x => x.color)})"></div><div class="row small sub"><span class="grow">Wood</span><span>Legend</span></div>
    ${act('groups', showGroups ? 'Hide Muscle Group Rankings ▴' : 'Show Muscle Group Rankings ▾', 'blue', 'style="min-height:44px"')}
    ${showGroups ? list.map(([g, v]) => `<div class="group"><div class="row"><b class="grow">${C.titleCase(g)}</b>${badge(C.tierOf(v.pct), 24)}<b class="small">${rankText(v.pct)}</b></div>${v.top.map(r => `<button class="ex" style="border-color:${C.tierOf(r.pct).color}" data-a="exercise" data-id="${esc(r.ex.i)}"><span class="grow">${starred(r.ex)}</span>${rankText(r.pct)}</button>`).join('')}</div>`).join('')
      + `<h3 style="margin:14px 0 6px">Rank Guide</h3>${REVERSED.map(x => `<div class="row small" style="padding:2px 0">${badge(x, 26)}<span>${x.label} (Top ${100 - x.i * 5}%)</span></div>`).join('')}` : ''}</div>`;
}
function calendar() {
  const now = new Date(), m = new Date(now.getFullYear(), now.getMonth() + calMonth, 1), days = new Date(m.getFullYear(), m.getMonth() + 1, 0).getDate();
  const hit = new Set(DB.workouts.map(w => new Date(w.start).toDateString()));
  const cells = Array.from({ length: days }, (_, i) => { const d = new Date(m.getFullYear(), m.getMonth(), i + 1).toDateString(); return `<span class="${hit.has(d) ? 'hit' : d === now.toDateString() ? 'today' : ''}">${i + 1}</span>`; });
  return `<div class="row" style="margin-top:12px">${act('cal', '‹', 'dots', 'data-v="-1" aria-label="Previous month"')}<b class="grow center">${m.toLocaleDateString(undefined, { month: 'long', year: 'numeric' })}</b>${act('cal', '›', 'dots', 'data-v="1" aria-label="Next month"')}</div>
    <div class="cal">${[...'SMTWTFS'].map(d => `<span class="h">${d}</span>`).join('')}${'<span></span>'.repeat(m.getDay())}${cells.join('')}</div>`;
}
const workoutCard = w => `<button class="card" data-a="workout" data-id="${esc(w.id)}"><div class="row"><div class="grow"><h3>${esc(w.name)}</h3><p class="sub small">${Units.date(w.start)}</p></div><div style="width:82px">${bodyMap(C.muscleLoad(w))}</div></div>
  <div class="stats" style="margin:8px 0">${stat('Time', Units.duration((w.end ?? w.start) - w.start))}${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', C.doneSets(w))}</div>
  <p class="sub small">${w.items.slice(0, 4).map(i => `${i.sets.length} × ${esc(exercise(i.ex)?.n ?? '?')}`).join('<br>')}${w.items.length > 4 ? `<br>+ ${w.items.length - 4} more` : ''}</p></button>`;

const S = {};
S.home = () => {
  const r = DB.profile.range, midnight = new Date().setHours(0, 0, 0, 0), since = r === 'all' ? -Infinity : r === 'today' ? midnight : Date.now() - 7 * 864e5;
  const shown = DB.workouts.filter(w => w.start >= since);
  return topBar('Home') + `<div class="scroll">${rankCard()}<div class="card"><div class="row" style="margin-bottom:12px"><div class="seg">${[['today', 'Today'], ['week', 'This week'], ['all', 'All time']].map(([v, l]) => act('range', l, r === v ? 'on' : '', `data-v="${v}"`)).join('')}</div><span class="grow"></span>${act('calendar', `📅 ${showCal ? '▴' : '▾'}`, 'dots', 'aria-label="Calendar"')}</div>
    <div class="stats">${stat('Routines', shown.length)}${stat('Time', Units.duration(shown.reduce((s, w) => s + (w.end - w.start), 0)))}${stat('Volume', Units.volume(shown.reduce((s, w) => s + C.volume(w), 0)))}</div>${showCal ? calendar() : ''}</div>
    ${act('library', `Exercises (${listed().length})`, 'btn')}
    ${DB.workouts.length ? `<h3 style="margin-top:6px">Completed Routines (${DB.workouts.length})</h3>${DB.workouts.slice(0, 5).map(workoutCard).join('')}${DB.workouts.length > 5 ? act('history', 'See All Routines', 'btn') : ''}`
    : `<div class="card"><h3>Welcome to Loadout</h3><p class="sub" style="margin:6px 0 12px">Build a routine on the Workout tab, start it, and log your sets. To look around first, load sample data; it comes off in one tap.</p>${act('tab', 'Go to Workout', 'btn go', 'data-v="workout"')}<div style="height:8px"></div>${act('sample', 'Load sample data', 'btn')}${act('import', 'Import a Loadout backup', 'btn', 'style="margin-top:8px"')}</div>`}</div>`;
};
S.history = st => topBar('All Routines') + `<div class="scroll">${DB.workouts.slice(0, st.n ?? 20).map(workoutCard).join('')}${DB.workouts.length > (st.n ?? 20) ? act('more', 'Show more', 'btn') : ''}</div>`;

// ---------- Workout tab and routines ----------
S.workout = () => topBar('Workout') + `<div class="scroll"><p class="sub">Quick Start</p>${act('freestyle', '+ Start Empty Freestyle Routine', 'btn')}
  <div class="row"><span class="sub grow">Routines (${DB.routines.length})</span>${act('editRoutine', '+ New Routine', 'blue', 'style="min-height:44px"')}</div>
  ${DB.routines.length ? '' : '<p class="sub">Build your first routine: pick exercises, sets and rest timers, then start it any time.</p>'}
  ${DB.routines.map(r => `<div class="card" style="padding-top:8px"><div class="row"><button class="grow b" style="font-size:18px;min-height:44px" data-a="routine" data-id="${esc(r.id)}">${esc(r.name || 'Routine')}</button>${act('routineMenu', '•••', 'dots', `data-id="${esc(r.id)}" aria-label="Routine options"`)}</div>
    <p class="sub small" style="margin-bottom:12px">${esc(r.items.map(i => exercise(i.ex)?.n ?? '?').join(', '))}</p>${act('start', 'Start Routine', 'btn go', `data-id="${esc(r.id)}"`)}</div>`).join('')}</div>`;

const planCells = (t, s) => {
  const w = s.w == null ? '-' : Units.weight(s.w), r = s.r ?? (s.f ? 'max' : '-'), tm = s.t == null ? '-' : Units.time(s.t), d = s.d == null ? '-' : Units.distance(s.d);
  return { WEIGHT: [w, r], BODYWEIGHT: [r], TIMED: [tm], CARDIO: [d, tm], WEIGHT_TIME: [w, tm] }[t];
};
const numbers = sets => { let n = 0; return sets.map(s => s.wu ? 'W' : (n++, s.f ? 'F' : n)); };
S.routine = st => {
  const r = DB.routines.find(x => x.id === st.id); if (!r) return gone();
  return topBar('Routine', act('editRoutine', 'Edit', '', `data-id="${esc(r.id)}"`)) + `<div class="scroll flush" style="padding-bottom:32px"><div style="padding:16px"><h2 style="margin-bottom:12px">${esc(r.name)}</h2>${act('start', 'Start Routine', 'btn go', `data-id="${esc(r.id)}"`)}</div>
    ${r.items.map(i => { const e = exercise(i.ex), n = numbers(i.sets); return `<button class="exhead" data-a="exercise" data-id="${esc(i.ex)}">${thumb(e, 48)}<span class="name">${starred(e)}</span></button>${i.note ? `<p class="sub" style="padding:0 16px">${esc(i.note)}</p>` : ''}<p class="restline">Rest Timer: ${Units.rest(i.rest ?? 90)}</p>
      ${e ? `<div class="cols" style="grid-template-columns:1fr 1.4fr 1.4fr"><span>SET</span>${heads(e.t).map(h => `<span>${h}</span>`).join('')}</div><div>${i.sets.map((s, k) => `<div class="plan"><b class="n ${s.wu ? 'w' : s.f ? 'f' : ''}">${n[k]}</b>${planCells(e.t, s).map(v => `<span>${v}</span>`).join('')}</div>`).join('')}</div>` : ''}`; }).join('')}</div>`;
};
const heads = t => ({ WEIGHT: [Units.w.toUpperCase(), 'REPS'], BODYWEIGHT: ['REPS'], TIMED: ['TIME'], CARDIO: [Units.dist.toUpperCase(), 'TIME'], WEIGHT_TIME: [Units.w.toUpperCase(), 'TIME'] })[t];
const KEYS = { WEIGHT: ['w', 'r'], BODYWEIGHT: ['r'], TIMED: ['t'], CARDIO: ['d', 't'], WEIGHT_TIME: ['w', 't'] };

// The routine being edited and the workout in progress share these set tables.
let draft = null;
const target = () => top().s === 'edit' ? draft : DB.active;
const fmtField = (k, v) => v == null ? '' : k === 'w' ? Units.weight(v) : k === 't' ? Units.time(v) : k === 'd' ? Units.distance(v) : String(v);
function readField(k, v) {
  v = v.trim().replace(',', '.'); if (!v) return null;
  if (k === 't') return Units.parseTime(v);
  const n = Number(v); if (!Number.isFinite(n) || n < 0) return null;
  return k === 'w' ? Units.fromShown(n) : k === 'd' ? Units.distFromShown(n) : Math.trunc(n);
}
const field = (k, s, i, n, ph) => `<input data-f="${k}" data-i="${i}" data-n="${n}" value="${fmtField(k, s[k])}" placeholder="${esc(ph)}" inputmode="${k === 't' ? 'text' : k === 'r' ? 'numeric' : 'decimal'}" autocomplete="off" enterkeyhint="done" aria-label="${{ w: 'Weight', r: 'Reps', t: 'Time', d: 'Distance' }[k]}">`;
const exHead = (it, i) => `<div class="exhead"><button data-a="exercise" data-id="${esc(it.ex)}">${thumb(exercise(it.ex), 48)}</button><button class="name" data-a="exercise" data-id="${esc(it.ex)}">${starred(exercise(it.ex))}</button>${act('itemMenu', '•••', 'dots', `data-i="${i}" aria-label="Exercise options"`)}</div>
  <textarea rows="1" data-note="${i}" placeholder="Add notes here..." aria-label="Notes">${esc(it.note)}</textarea>${act('rest', `Rest Timer: ${Units.rest(it.rest ?? 90)}`, 'restline', `data-i="${i}"`)}`;
const setBtn = (s, i, n, label) => act('setMenu', label, `n ${s.wu ? 'w' : s.f ? 'f' : ''}`, `data-i="${i}" data-n="${n}" aria-label="Set ${label} options"`);

S.edit = () => topBar(draft.isNew ? 'New Routine' : 'Edit Routine', act('saveRoutine', 'Save')) + `<div class="scroll flush"><label class="field" style="padding:16px"><span>Routine name</span><input id="rname" value="${esc(draft.name)}" maxlength="80" autocomplete="off"></label>
  ${draft.items.map((it, i) => { const e = exercise(it.ex); if (!e) return exHead(it, i); const k = KEYS[e.t], cols = `style="grid-template-columns:.7fr repeat(${k.length},1.4fr)"`, nums = numbers(it.sets); return exHead(it, i) + `<div class="cols" ${cols}><span>SET</span>${heads(e.t).map(h => `<span>${h}</span>`).join('')}</div>${it.sets.map((s, n) => `<div class="set" ${cols}>${setBtn(s, i, n, nums[n])}${k.map(x => field(x, s, i, n, s.f && x === 'r' ? 'max' : '-')).join('')}</div>`).join('')}<div style="padding:6px 16px 20px">${act('addSet', '+ Add Set', 'btn', `data-i="${i}"`)}</div>`; }).join('')}
  <div style="padding:8px 16px">${act('addExercises', '+ Add Exercise', 'btn go')}</div></div>`;

// ---------- The workout in progress ----------
const timers = {}, chimed = new Set();
let base = null; // your ranks and bests before this workout
function baseline() {
  const w = DB.active;
  if (base?.id !== w.id) { const ranks = C.allRanks(); base = { id: w.id, ranks, shown: new Map([...ranks].map(([k, r]) => [k, C.tierOf(r.pct).i])), overall: C.overall(ranks), prev: {} }; }
  return base;
}
const previous = id => baseline().prev[id] ??= C.previous(id, DB.active.id);
function activeItem(it, i) {
  const e = exercise(it.ex); if (!e) return exHead(it, i);
  const prev = previous(e.i), k = KEYS[e.t], ranked = e.t !== 'CARDIO' && C.covers(e.i), nums = numbers(it.sets);
  const tier = baseline().shown.get(e.i) ?? -1, need = (Math.max(tier, 0) + 1) * 5;
  const cols = `style="grid-template-columns:.75fr 1.35fr ${k.map(() => k.length === 1 ? '2.2fr' : '1.25fr').join(' ')} ${ranked ? '.85fr ' : ''}.8fr"`;
  return exHead(it, i) + `<div class="cols" ${cols}><span>SET</span><span>PREVIOUS</span>${heads(e.t).map(h => `<span>${h}</span>`).join('')}${ranked ? '<span>RANK UP</span>' : ''}<span>✓</span></div>` + it.sets.map((s, n) => {
    const p = prev[n] ?? prev.at(-1), tk = `${i}:${n}`;
    return `<div class="set ${s.x ? 'done' : ''}" ${cols}>${setBtn(s, i, n, nums[n])}<button class="prev" data-a="usePrev" data-i="${i}" data-n="${n}" ${p ? '' : 'disabled'}>${p ? Units.set(e.t, p) : '-'}</button>
      ${k.map(x => { const f = field(x, s, i, n, p?.[x] != null ? fmtField(x, p[x]) : x === 't' ? '0:30' : s.f && x === 'r' ? 'max' : '0'); return x === 't' && e.t !== 'CARDIO' ? `<span class="timebox">${f}<button data-a="watch" data-i="${i}" data-n="${n}" class="${timers[tk] ? 'run' : ''}" aria-label="${timers[tk] ? 'Stop' : 'Start'} stopwatch">${timers[tk] ? '■' : '▶'}</button></span>` : f; }).join('')}
      ${ranked ? `<span class="need" data-need="${tk}">${need < 100 ? C.rankUpNeed(e, s, p, need) : 'max'}</span>` : ''}<button class="tick" data-a="tick" data-i="${i}" data-n="${n}" aria-pressed="${!!s.x}" aria-label="Set done">✓</button></div>`;
  }).join('') + `<div style="padding:6px 16px 22px">${act('addSet', '+ Add Set', 'btn', `data-i="${i}"`)}</div>`;
}
const activeStats = () => { const w = DB.active, done = w.items.flatMap(i => i.sets).filter(s => s.x); return `${stat(w.pz ? 'Paused' : 'Duration', Units.time(C.activeMs(w) / 1000), 'clock')}${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', done.length)}${stat('Reps', done.reduce((a, s) => a + (s.r ?? 0), 0))}`; };
S.active = () => {
  const w = DB.active; if (!w) return gone();
  return topBar(w.name, act('finish', 'Finish')) + `<div class="row" style="padding:8px 16px;border-bottom:1px solid var(--card2)"><div class="stats grow" id="astats">${activeStats()}</div>${act('pause', w.pz ? '▶' : '❚❚', 'dots blue', `aria-label="${w.pz ? 'Resume' : 'Pause'}"`)}<button data-a="bigMap" style="width:62px" aria-label="Muscles worked" id="amap">${bodyMap(C.muscleLoad(w))}</button></div>
    <div class="scroll flush">${w.items.map((it, i) => `<section id="it${i}">${activeItem(it, i)}</section>`).join('')}<div style="padding:8px 16px;display:grid;gap:10px">${act('addExercises', '+ Add Exercise', 'btn go')}${act('finish', 'Finish Routine', 'btn ok')}${act('discard', 'Discard Routine', 'btn red')}</div></div>`;
};
/** Redraws one exercise and the totals, leaving the rest (and the scroll position) alone. */
function refreshItem(i) {
  $(`#it${i}`).innerHTML = activeItem(DB.active.items[i], i);
  refreshStats();
}
function refreshStats() { $('#astats').innerHTML = activeStats(); maps = []; $('#amap').innerHTML = bodyMap(C.muscleLoad(DB.active)); drawMaps(); }

function startWorkout(r, ids = []) {
  if (DB.active) return go('active');
  DB.active = {
    id: C.newId(), ...(r ? { routine: r.id } : {}), name: r?.name || 'Routine', start: Date.now(), ...(DB.profile.bw != null ? { bw: DB.profile.bw } : {}), lt: Date.now(), idle: 0,
    items: r ? r.items.map(i => {
      const prev = C.previous(i.ex);
      return { ex: i.ex, rest: i.rest ?? 90, note: i.note ?? '', sets: i.sets.map((p, n) => { const q = prev[n] ?? prev.at(-1) ?? {}, s = { f: !!p.f, x: false }; if (p.wu) s.wu = true; for (const k of 'wrtd') { const v = q[k] ?? p[k]; if (v != null) s[k] = v; } return s; }) };
    }) : ids.map(ex => blankItem(ex)),
  };
  Rest.unlock(); Rest.stop(); saveActive(); go('active');
}
const blankItem = ex => ({ ex, rest: DB.profile.rest ?? 90, note: '', sets: [0, 1, 2].map(() => ({ f: false, x: false })) });

function tick(i, n) {
  const w = DB.active, it = w.items[i], s = it.sets[n], e = exercise(it.ex);
  Rest.unlock();
  if (s.x) { s.x = false; checkRanks(e, true); }
  else {
    if (timers[`${i}:${n}`]) stopWatch(i, n);
    // Empty boxes take the greyed-out numbers (last time's).
    const prev = previous(it.ex), p = prev[n] ?? prev.at(-1);
    for (const k of KEYS[e.t]) if (s[k] == null && p?.[k] != null) s[k] = p[k];
    if (KEYS[e.t].every(k => s[k] == null)) return toast('Enter what you did first.');
    s.x = true;
    if (w.pz) resume();
    navigator.vibrate?.([30, 60, 30]);
    if (it.rest > 0) Rest.start(it.rest, true); else Rest.stop();
    checkRanks(e, false);
  }
  saveActive(); refreshItem(i);
}
/** Live rank-ups: your rank as if the workout ended now. Un-ticking quietly takes a rise back. */
function checkRanks(e, undo) {
  if (!C.covers(e.i)) return;
  const w = DB.active, b = baseline(), start = b.ranks.get(e.i);
  const live = { ...w, end: Date.now(), items: w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length) };
  const now = C.allRanks([...DB.workouts, live]).get(e.i), was = b.shown.get(e.i) ?? -1, first = start ? C.tierOf(start.pct).i : -1;
  const t = now ? Math.max(C.tierOf(now.pct).i, first) : first;
  if (t < 0) b.shown.delete(e.i); else b.shown.set(e.i, t);
  if (undo || t <= was) return;
  const tier = TIERS[t];
  $('#sheet').innerHTML = `<div class="modal up" role="dialog" aria-modal="true"><b class="sub">${was < 0 ? 'Ranked!' : 'Rank up!'}</b>${badge(tier, 170)}<h2 style="color:${tier.color}">${tier.label}</h2><p>${esc(e.n)}<br><span class="sub">${C.topLabel(now.pct)} of lifters</span></p><button class="btn go" data-pick="">Nice</button></div>`;
}
function resume() { const w = DB.active, now = Date.now(); w.idle = (w.idle ?? 0) + now - w.pz; w.pz = 0; w.lt = now; }
function stopWatch(i, n) { const k = `${i}:${n}`; DB.active.items[i].sets[n].t = Math.floor((Date.now() - timers[k]) / 1000); delete timers[k]; chimed.delete(k); }
const clearWatches = () => { for (const k in timers) delete timers[k]; chimed.clear(); };

async function finish() {
  const w = DB.active, left = w.items.reduce((s, i) => s + i.sets.filter(x => !x.x).length, 0);
  if (!C.doneSets(w)) return toast('Tick off at least one set first, or discard the routine.');
  if (!await confirm(left ? `Finish the routine? ${plural(left, 'set')} not ticked off won't be saved.` : 'Finish the routine and save it?', 'Finish', 'ok')) return;
  const { lt, idle, pz, ...kept } = w;
  kept.end = w.start + Math.round(C.activeMs(w));
  kept.items = w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length);
  DB.workouts = [kept, ...DB.workouts].sort((a, b) => b.start - a.start);
  DB.active = null; clearTimeout(activeTimer); clearWatches(); Rest.stop();
  await put('workouts', 'active');
  navigator.storage?.persist?.().catch(() => {});
  home('home', ['summary', { id: kept.id }]);
}

// ---------- After the workout ----------
function rankChanges(w) {
  const before = C.allRanks(DB.workouts.filter(x => x.id !== w.id && x.start < w.start)), after = C.allRanks(DB.workouts.filter(x => x.id === w.id || x.start < w.start));
  const rows = [], o1 = C.overall(before), o2 = C.overall(after), line = (name, a, b) => { if (!a || a.i !== b.i) rows.push(`<div class="card row" style="padding:12px">${badge(b, 44)}<div><b>${name}</b><p>${a ? `<b style="color:${a.color}">${a.label}</b> <b class="${b.i > a.i ? 'green' : 'red'}">→</b> ` : 'New: '}<b style="color:${b.color}">${b.label}</b></p></div></div>`); };
  if (o1 != null && o2 != null) line('Overall rank', C.tierOf(o1), C.tierOf(o2));
  for (const id of new Set(w.items.map(i => i.ex))) { const b = after.get(id), a = before.get(id); if (b) line(starred(b.ex), a && C.tierOf(a.pct), C.tierOf(b.pct)); }
  return rows.length ? `<h3>Rank changes</h3>${rows.join('')}` : '';
}
const changeList = (title, list, empty) => `<h3>${title}</h3>${list.length ? '' : `<p class="sub">${empty}</p>`}${[...Map.groupBy ? Map.groupBy(list, c => c.ex) : list.reduce((m, c) => m.set(c.ex, [...(m.get(c.ex) ?? []), c]), new Map())].map(([e, cs]) => `<div class="card" style="padding:12px"><b class="blue">${esc(e.n)}</b>${cs.map(c => `<p>${c.label}: ${c.was} <b class="${title.includes('improved') ? 'green' : 'red'}">→</b> ${c.now}</p>`).join('')}</div>`).join('')}`;
const heatCard = w => `<div class="card"><b>Muscles worked</b><div class="card black">${bodyMap(C.muscleLoad(w))}</div><div class="row small sub"><span>Not worked</span><div class="bar grow" style="margin:0;background:linear-gradient(90deg,${[0, .12, .35, .65, 1].map(v => `${Body.heat(v)} ${v * 100}%`)})"></div><span>Hardest</span></div></div>`;
S.summary = st => {
  const w = DB.workouts.find(x => x.id === st.id); if (!w) return gone();
  const c = C.changes(w);
  return topBar('Summary', act('back', 'Done'), '<span></span>') + `<div class="scroll"><h2>Nice work.</h2><p class="sub">${esc(w.name)} · ${Units.date(w.start)}</p>${workoutStats(w)}${heatCard(w)}
    ${c.compared ? changeList('What improved', c.up, 'Nothing beat last time today. It happens. Next time.') + changeList('What got worse', c.down, 'Nothing dropped since last time.') : ''}${rankChanges(w)}${act('back', 'Done', 'btn go')}</div>`;
};
S.detail = st => {
  const w = DB.workouts.find(x => x.id === st.id); if (!w) return gone();
  return topBar('Routine', act('workoutMenu', '•••', '', `data-id="${esc(w.id)}" aria-label="Options"`)) + `<div class="scroll"><div><h2>${esc(w.name)}</h2><p class="sub">${Units.date(w.start)}</p></div>${workoutStats(w)}${heatCard(w)}
    ${w.items.map(i => { const e = exercise(i.ex), n = numbers(i.sets); return `<div><button class="row" data-a="exercise" data-id="${esc(i.ex)}" style="width:100%;margin-bottom:6px">${thumb(e, 44)}<span class="blue" style="font-size:17px">${starred(e)}</span></button>${i.note ? `<p class="sub small">${esc(i.note)}</p>` : ''}${i.sets.map((s, k) => `<div class="row" style="padding:7px 8px;${k % 2 ? 'background:var(--card)' : ''}"><b class="n ${s.wu ? 'w' : s.f ? 'f' : ''}" style="width:28px">${n[k]}</b>${e ? Units.set(e.t, s) : ''}</div>`).join('')}</div>`; }).join('')}</div>`;
};
function gone() { queueMicrotask(() => back()); return topBar(''); }

// ---------- Exercise list ----------
const EQUIPMENT = ['Barbell', 'Dumbbell', 'Cable', 'Machine', 'Kettlebell', 'Bodyweight', 'EZ Bar', 'Bands', 'Medicine Ball', 'Exercise Ball', 'Foam Roll', 'Other'];
const listed = () => [...DB.exercises.values()].filter(e => !e.x);
const exRow = (e, st) => `<div class="exrow ${st.sel?.includes(e.i) ? 'on' : ''}"><button class="grow" data-a="${st.pick ? 'pick' : 'exercise'}" data-id="${esc(e.i)}">${thumb(e)}<span><span style="font-size:17px">${starred(e)}</span><br><span class="sub small">${C.titleCase(e.p?.[0] ?? 'Other')} · ${esc(e.e)}</span></span></button>${st.pick ? act('exercise', 'Info', 'info', `data-id="${esc(e.i)}"`) : ''}</div>`;
function listHtml(st) {
  const words = (st.q ?? '').toLowerCase().split(' ').filter(Boolean);
  const hit = listed().filter(e => (!st.eq || e.e === st.eq) && (!st.mu || C.shownGroup(e) === st.mu) && words.every(w => e.n.toLowerCase().includes(w) || e.p?.some(m => m.includes(w)) || e.e.toLowerCase().includes(w) || Object.entries(C.muscles(e)).some(([m, v]) => v >= .7 && m.toLowerCase().includes(w))))
    .sort((a, b) => a.n.toLowerCase() < b.n.toLowerCase() ? -1 : 1);
  const plain = !words.length && !st.eq && !st.mu, recent = plain ? [...new Set(DB.workouts.flatMap(w => w.items.map(i => i.ex)))].slice(0, 8).map(exercise).filter(Boolean) : [];
  return `${recent.length ? `<h4>Recent Exercises</h4>${recent.map(e => exRow(e, st)).join('')}` : ''}<h4>${plain ? `All Exercises (${hit.length})` : `${hit.length} found`}</h4>${hit.map(e => exRow(e, st)).join('')}`;
}
const pickLabel = st => st.confirm ? `${st.confirm} (${st.sel.length})` : `Add ${plural(st.sel.length, 'exercise')}`;
S.library = st => {
  const opt = (l, v, all) => `<option value="">${all}</option>${l.map(x => `<option value="${x}" ${x === v ? 'selected' : ''}>${C.titleCase(x)}</option>`).join('')}`;
  return topBar(st.title ?? 'Exercises') + `<div class="filters"><input type="search" id="q" placeholder="Search exercise" value="${esc(st.q)}" autocomplete="off" aria-label="Search exercise" enterkeyhint="search"><select id="eq" class="${st.eq ? 'on' : ''}" aria-label="Equipment">${opt(EQUIPMENT, st.eq, 'All Equipment')}</select><select id="mu" class="${st.mu ? 'on' : ''}" aria-label="Muscle">${opt([...Object.keys(C.GROUPS), C.GRIP].sort(), st.mu, 'All Muscles')}</select></div>
    <div class="scroll list" id="list">${listHtml(st)}</div>${st.multi ? `<div style="padding:10px 16px calc(var(--bot) + 10px)" id="pickbar" ${st.sel.length ? '' : 'hidden'}>${act('pickDone', pickLabel(st), 'btn go')}</div>` : ''}`;
};

// ---------- One exercise ----------
const RANGES = [['1M', 1], ['3M', 3], ['1Y', 12], ['All', 0]];
function chart(st, e) {
  const keys = C.metricsFor(e.t), key = st.metric ?? keys[0], m = C.METRICS[key], months = st.months ?? 3;
  const since = months ? new Date(new Date().setMonth(new Date().getMonth() - months)).setHours(0, 0, 0, 0) : -Infinity;
  const all = C.sessions(e.i).map(s => [s.w.start, m.of(s.sets)]).filter(p => p[1] > 0), pts = all.filter(p => p[0] >= since);
  const seg = (list, on, a) => `<div class="seg wide" style="margin-top:8px">${list.map(([l, v]) => act(a, l, v === on ? 'on' : '', `data-v="${v}"`)).join('')}</div>`;
  if (!all.length) return '<p class="sub">No data yet. Log this exercise to see your progress.</p>';
  let g = '<p class="sub" style="padding:40px 0;text-align:center">Nothing logged in this time.</p>';
  if (pts.length) {
    const at = Math.min(st.at ?? pts.length - 1, pts.length - 1), W = Math.min(innerWidth, 640) - 64, H = 200, L = 44, vs = pts.map(p => p[1]), lo0 = Math.min(...vs), hi0 = Math.max(...vs), pad = (hi0 - lo0 || Math.max(1, hi0 * .2)) * .15, lo = lo0 - pad, hi = hi0 + pad;
    const x = i => pts.length === 1 ? L + (W - L) / 2 : L + (W - L - 8) * i / (pts.length - 1), y = v => 176 - (v - lo) / (hi - lo) * 166, isW = ['E1RM', 'MAX_WEIGHT', 'VOLUME'].includes(key), axis = v => isW ? Math.round(Units.toShown(v)) : key === 'TIME' ? Units.time(v) : Math.round((key === 'DISTANCE' ? Units.distShown(v) : v) * 10) / 10;
    g = `<h2>${m.show(pts[at][1])}</h2><p class="sub small">${Units.date(pts[at][0])}</p><svg class="chart" viewBox="0 0 ${W} ${H}" data-a="chart" data-n="${pts.length}">${[0, 1, 2, 3].map(k => { const v = lo + (hi - lo) * k / 3; return `<line x1="${L}" x2="${W}" y1="${y(v)}" y2="${y(v)}" stroke="#2c2c2e"/><text x="0" y="${y(v) + 4}">${axis(Math.max(0, v))}</text>`; }).join('')}
      <text x="${L}" y="197">${Units.shortDate(pts[0][0])}</text>${pts.length > 1 ? `<text x="${W}" y="197" text-anchor="end">${Units.shortDate(pts.at(-1)[0])}</text>` : ''}<polyline fill="none" stroke="#2d8cff" stroke-width="3" stroke-linejoin="round" points="${pts.map((p, i) => `${x(i)},${y(p[1])}`).join(' ')}"/>${pts.map((p, i) => `<circle cx="${x(i)}" cy="${y(p[1])}" r="${i === at ? 6 : 4}" fill="${i === at ? '#fff' : '#2d8cff'}"/>`).join('')}</svg>`;
  }
  return g + (keys.length > 1 ? seg(keys.map(k => [C.METRICS[k].label.replace('Est. 1-rep max', 'Est. 1RM'), k]), key, 'metric') : '') + seg(RANGES, months, 'months');
}
S.exercise = st => {
  const e = exercise(st.id); if (!e) return gone();
  const lv = C.covers(e.i) ? C.levels(e.i) : null, r = lv && C.allRanks().get(e.i), f = lv && C.fit(e.i), ses = C.sessions(e.i).reverse();
  const pic = e.custom ? '' : `<img class="hero" src="pictures/${encodeURIComponent(e.i.replace(/[^A-Za-z0-9_-]/g, '_'))}.jpg" alt="" data-hero>`;
  const ms = Object.entries(C.muscles(e)).sort((a, b) => b[1] - a[1]);
  return topBar('Exercise') + `<div class="scroll">${pic}<div><h2>${starred(e)}</h2><p class="sub">${esc(e.e)} · ${C.titleCase(e.p?.[0] ?? 'Other')}</p></div>
    <div class="card"><h3 style="margin-bottom:8px">Progress</h3><div id="chart">${chart(st, e)}</div></div>
    ${lv ? `<div class="card"><h3>Your rank</h3>${r ? `<div class="row" style="margin:8px 0">${badge(C.tierOf(r.pct), 64)}<div><b>${rankText(r.pct)}</b><p class="sub small">From ${C.formatRanked(e.i, r.value)}</p></div></div>` : '<p class="sub small" style="margin:6px 0">Log this exercise to get ranked.</p>'}
      <div class="levels">${C.LEVEL_NAMES.map((n, i) => `<div><span>${n} <span class="sub small">stronger than ${[5, 20, 50, 80, 95][i]}%</span></span><b>${C.formatRanked(e.i, lv[i])}</b></div>`).join('')}</div><p class="sub small" style="margin-top:6px">${C.isReps(e.i) ? 'Reps' : C.isTimed(e.i) ? 'Seconds held' : 'Estimated 1-rep max'} for lifters of your sex${C.isFlat(e.i) ? '' : ', body weight and age'}.${f.problems.length ? ' Blue ★: an estimate.' : ''}</p></div>` : ''}
    <div class="card"><h3>Muscles</h3><div class="card black">${bodyMap(C.muscles(e))}</div><p class="sub small">${ms.slice(0, 6).map(([m, v]) => `${esc(C.titleCase(m))} ${Math.round(v * 100)}%`).join(' · ')}</p></div>
    ${e.h?.length ? `<div class="card"><h3>Proper form</h3><ol>${e.h.map(x => `<li>${esc(x)}</li>`).join('')}</ol></div>` : ''}
    ${ses.length ? `<div class="card"><h3>History</h3>${ses.slice(0, 10).map(s => `<button data-a="workout" data-id="${esc(s.w.id)}" style="display:block;width:100%;padding:10px 0;border-top:1px solid var(--card2)"><span class="sub small">${Units.date(s.w.start)}</span><br>${s.sets.map(x => Units.set(e.t, x)).join(', ')}</button>`).join('')}</div>` : ''}</div>`;
};

// ---------- Settings ----------
let storage = '';
S.settings = () => {
  const p = DB.profile, sel = (id, label, opts, v) => `<label class="field"><span>${label}</span><select id="${id}">${opts.map(([k, l]) => `<option value="${k}" ${String(k) === String(v ?? '') ? 'selected' : ''}>${l}</option>`).join('')}</select></label>`;
  const sample = DB.workouts.some(w => w.id.startsWith('sample-'));
  return topBar('Settings') + `<div class="scroll"><div class="card" style="display:grid;gap:12px"><h3>You</h3>${sel('p-male', 'Sex (for ranks)', [[true, 'Man'], [false, 'Woman']], p.male)}
      <label class="field"><span>Body weight (${Units.w})</span><input id="p-bw" inputmode="decimal" value="${Units.weight(p.bw)}" autocomplete="off"></label><label class="field"><span>Age</span><input id="p-age" inputmode="numeric" value="${esc(p.age)}" autocomplete="off"></label>
      ${sel('p-bf', 'Body fat', [['', 'Not set (no adjustment)'], ...C.BODY_FAT[p.male ? 'm' : 'f'].map((l, i) => [i + 1, l])], p.bf)}</div>
    <div class="card" style="display:grid;gap:12px"><h3>App</h3>${sel('p-kg', 'Units', [[false, 'Pounds and miles'], [true, 'Kilograms and kilometers']], p.kg)}${sel('p-rest', 'Rest timer for new exercises', [0, 30, 45, 60, 90, 120, 150, 180, 240, 300].map(s => [s, Units.rest(s)]), p.rest)}
      ${sel('p-webRank', 'Ranks', [['all', 'All on (★ gold and blue estimates)'], ['ai', 'All on + rough AI estimates'], ['accurate', 'Accurate only (11 exercises)'], ['off', 'Off']], p.webRank)}</div>
    <div class="card" style="display:grid;gap:10px"><h3>Your data</h3><p class="sub small">Everything is kept in this browser on this phone and is never uploaded. Clearing website data erases it, so save a backup now and then. ${storage}</p>
      ${act('export', 'Save a backup', 'btn go')}${act('import', 'Import a Loadout backup (.zip or .json)', 'btn')}${sample ? act('unsample', 'Remove sample data', 'btn red') : act('sample', 'Load sample data', 'btn')}</div>
    <p class="sub small center">Loadout web proof of concept. Ranks use the V1 standards, so they can differ from the Android app's.</p></div>`;
};
async function checkStorage() {
  const kept = await navigator.storage?.persisted?.().catch(() => false);
  storage = embedded ? 'This is a preview, so treat anything you log here as temporary.' : kept ? 'This phone has agreed not to clear it on its own.' : 'For the safest storage, add Loadout to your Home Screen and open it from there.';
}
async function exportBackup() {
  const name = `loadout-backup-${new Date().toLocaleDateString('en-CA')}.json`, file = new File([JSON.stringify(C.backup())], name, { type: 'application/json' });
  if (embedded) return toast("Saving a file isn't possible in this preview. It works on the hosted site.", 5000);
  if (navigator.canShare?.({ files: [file] }) && matchMedia('(pointer: coarse)').matches) { try { await navigator.share({ files: [file] }); return; } catch (e) { if (e.name === 'AbortError') return; } }
  const a = document.createElement('a'); a.href = URL.createObjectURL(file); a.download = name; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 60e3);
}
function importBackup() {
  const f = document.createElement('input'); f.type = 'file'; f.accept = '.zip,.json,application/zip,application/json';
  f.onchange = async () => {
    if (!f.files[0]) return;
    try {
      const b = await C.readBackup(f.files[0]);
      if (DB.active && !b.merge) return toast('Finish or discard the routine in progress first.');
      const what = `${plural(b.workouts.length, 'workout')} and ${plural(b.routines.length, 'routine')}`;
      if (!await confirm(b.merge ? `Add ${what} to what's here?` : `Import ${what}? This replaces the workouts, routines and settings in this browser. The file and your Android app aren't changed.`, 'Import', 'go')) return;
      if (b.merge) { const add = (have, more, k) => [...have, ...more.filter(x => !have.some(h => h[k] === x[k]))]; DB.workouts = add(DB.workouts, b.workouts, 'id'); DB.routines = add(DB.routines, b.routines, 'id'); DB.custom = add(DB.custom, b.custom, 'i'); }
      else { DB.workouts = b.workouts; DB.routines = b.routines; DB.custom = b.custom; DB.edited = b.edited; if (b.profile) DB.profile = { ...C.DEFAULT_PROFILE, ...b.profile }; }
      DB.workouts.sort((x, y) => y.start - x.start); C.setExercises(builtIn, DB.edited, DB.custom);
      await put('workouts', 'routines', 'custom', 'edited', 'profile'); render(); toast(`Imported ${what}.`);
    } catch (e) { toast(e.message, 6000); }
  };
  f.click();
}
function loadSample() {
  const P = { Push: [['Barbell_Bench_Press_-_Medium_Grip', 155, 8], ['Seated_Dumbbell_Press', 45, 9], ['Triceps_Pushdown', 50, 12]], Pull: [['Barbell_Deadlift', 245, 5], ['Wide-Grip_Lat_Pulldown', 120, 10], ['Barbell_Curl', 65, 10]], Legs: [['Barbell_Squat', 205, 6], ['Leg_Extensions', 110, 12], ['Standing_Calf_Raises', 140, 12]] };
  const names = Object.keys(P), out = [];
  for (const n of names) P[n] = P[n].filter(x => exercise(x[0]));
  for (let k = 0; k < 27; k++) {
    const name = names[k % 3], start = new Date(Date.now() - (27 - k) * 3.3 * 864e5).setHours(17, 40, 0, 0), gain = 1 + Math.floor(k / 3) * .017;
    out.push({ id: `sample-${k}`, routine: `sample-r${k % 3}`, name, start, end: start + (48 + k * 7 % 16) * 60e3, bw: DB.profile.bw ?? 180, items: P[name].map(([ex, w, r], j) => ({ ex, rest: 90, note: '', sets: [0, 1, 2].map(s => ({ w: Math.round(w * gain / 5) * 5, r: r - (s === 2 ? 1 + (k + j) % 2 : 0) + (k + s) % 2, f: false, x: true })) })) });
  }
  if (DB.profile.bw == null) setProfile({ bw: 180, age: DB.profile.age ?? 30, sampleBody: true });
  DB.workouts = [...out, ...DB.workouts].sort((a, b) => b.start - a.start);
  DB.routines = [...DB.routines, ...names.map((name, i) => ({ id: `sample-r${i}`, name, items: P[name].map(([ex, w, r]) => ({ ex, rest: 90, note: '', sets: [0, 1, 2].map(() => ({ w, r, f: false })) })) }))];
  put('workouts', 'routines', 'profile'); render(); toast('Sample data loaded. Remove it any time in Settings.');
}
function removeSample() {
  const real = x => !x.id.startsWith('sample-');
  DB.workouts = DB.workouts.filter(real); DB.routines = DB.routines.filter(real);
  if (DB.profile.sampleBody) { delete DB.profile.bw; delete DB.profile.age; delete DB.profile.sampleBody; }
  put('workouts', 'routines', 'profile'); render(); toast('Sample data removed.');
}

// ---------- Drawing ----------
const ICON = { home: 'M12 3 2 12h3v8h5v-6h4v6h5v-8h3z', workout: 'M2 10h2V7h3v10H4v-3H2zm18 0h2v4h-2v3h-3V7h3zM8 11h8v2H8z', settings: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zm0 2c-4 0-8 2-8 5v1h16v-1c0-3-4-5-8-5z' };
function dock() {
  const s = top().s, tab = stack.length === 1;
  let h = '';
  if (s === 'active' && Rest.rest.endsAt) h = `<div class="restbar"><i id="rbar"></i><div class="row">${act('rest-15', '-15', 'btn')}<b id="rleft"></b>${act('rest+15', '+15', 'btn')}${act('restSkip', 'Skip', 'btn go')}</div></div>`;
  else if (DB.active && s !== 'active') h = `<button class="resume ${tab ? '' : 'last'}" data-a="active"><span class="grow"><b class="blue">Routine in Progress</b><br><span class="sub small">${esc(DB.active.name)}</span></span><b id="dclock"></b><span class="blue">›</span></button>`;
  if (tab) h += `<nav class="tabs">${[['home', 'Home'], ['workout', 'Workout'], ['settings', 'Settings']].map(([k, l]) => act('tab', `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${ICON[k]}"/></svg>${l}`, k === s ? 'on' : '', `data-v="${k}"`)).join('')}</nav>`;
  $('#dock').innerHTML = h; beat();
}
function render() {
  const st = top(); maps = [];
  $('#screen').innerHTML = S[st.s](st);
  drawMaps(); dock(); document.querySelectorAll('[data-hero]').forEach(i => { i.onerror = () => i.remove(); });
  const el = $('.scroll'); if (el && st.y) el.scrollTop = st.y;
  wake();
}
/** Redraws in place, keeping the scroll position. */
const redraw = () => { keepScroll(); render(); };

function beat() {
  const now = Date.now(), w = DB.active, r = Rest.rest;
  if (r.endsAt && now >= r.endsAt) {
    const late = now - r.endsAt; Rest.finished();
    if (late < 3000) navigator.vibrate?.([400, 200, 400, 200, 600]);
    toast(late < 3000 ? 'Rest over. Time for your next set.' : `Your rest ended ${Units.time(late / 1000)} ago, while the phone was locked or in another app.`, 6000);
  }
  if ($('#rleft')) { $('#rleft').textContent = Units.time(Math.ceil((r.endsAt - now) / 1000)); $('#rbar').style.width = `${Math.min(100, (r.endsAt - now) / r.total / 10)}%`; }
  if (!w) return;
  const t = Units.time(C.activeMs(w, now) / 1000);
  for (const id of ['#clock', '#dclock']) if ($(id)) $(id).textContent = t;
  for (const k in timers) {
    const [i, n] = k.split(':'), sec = Math.floor((now - timers[k]) / 1000), box = top().s === 'active' && $(`input[data-f="t"][data-i="${i}"][data-n="${n}"]`);
    if (box) box.value = Units.time(sec);
    const it = w.items[i], prev = it && previous(it.ex), best = (prev?.[n] ?? prev?.at(-1))?.t;
    if (best && sec > best && !chimed.has(k)) { chimed.add(k); Rest.chime(); }
  }
}
/** Keeps the screen on during a workout, so the rest timer can sound. */
let lock = null;
async function wake() {
  const want = !!DB.active && top().s === 'active' && document.visibilityState === 'visible';
  try {
    if (want && !lock) { lock = await navigator.wakeLock?.request('screen') ?? null; lock?.addEventListener('release', () => { lock = null; }); }
    else if (!want && lock) { const l = lock; lock = null; await l.release(); }
  } catch { lock = null; }
}

// ---------- Taps ----------
const changed = () => { if (top().s === 'active') saveActive(); redraw(); };
const A = {
  back: () => back(), tab: d => { if (stack.length > 1) home(d.v); else { stack = [{ s: d.v }]; render(); } },
  range: d => { setProfile({ range: d.v }); redraw(); }, groups: () => { showGroups = !showGroups; redraw(); }, calendar: () => { showCal = !showCal; redraw(); }, cal: d => { calMonth += Number(d.v); redraw(); },
  library: () => go('library'), history: () => go('history'), more: () => { top().n = (top().n ?? 20) + 20; redraw(); },
  workout: d => go('detail', { id: d.id }), exercise: d => go('exercise', { id: d.id }), routine: d => go('routine', { id: d.id }), active: () => go('active'),
  sample: loadSample, unsample: async () => { if (DB.active) return toast('Finish or discard the routine in progress first.'); if (await confirm('Remove the sample workouts and routines? Anything you logged yourself stays.', 'Remove')) removeSample(); }, export: exportBackup, import: importBackup,
  start: d => startWorkout(DB.routines.find(r => r.id === d.id)),
  freestyle: () => DB.active ? go('active') : go('library', { title: 'Choose exercises', pick: true, multi: true, sel: [], confirm: 'Start routine', done: ids => startWorkout(null, ids) }),
  editRoutine: d => { const r = DB.routines.find(x => x.id === d.id); draft = r ? clone(r) : { id: C.newId(), name: '', items: [], isNew: true }; go('edit'); },
  saveRoutine: () => {
    if (!draft.name.trim()) return toast('Give the routine a name.'); if (!draft.items.length) return toast('Add at least one exercise.');
    const { isNew, ...r } = draft, i = DB.routines.findIndex(x => x.id === r.id);
    if (i < 0) DB.routines.push(r); else DB.routines[i] = r;
    put('routines'); back();
  },
  routineMenu: async d => {
    const i = DB.routines.findIndex(r => r.id === d.id), r = DB.routines[i], v = await choose(r.name, [['edit', 'Edit'], ['copy', 'Duplicate'], ...(i ? [['up', 'Move up']] : []), ...(i < DB.routines.length - 1 ? [['down', 'Move down']] : []), ['del', 'Delete', 'red']]);
    if (v === 'edit') return A.editRoutine(d);
    if (v === 'copy') DB.routines.push({ ...clone(r), id: C.newId(), name: `${r.name} (copy)` });
    if (v === 'up' || v === 'down') { DB.routines.splice(i, 1); DB.routines.splice(i + (v === 'up' ? -1 : 1), 0, r); }
    if (v === 'del') { if (!await confirm(`Delete "${r.name}"? Workouts you've logged stay.`, 'Delete')) return; DB.routines.splice(i, 1); }
    if (v) { put('routines'); redraw(); }
  },
  workoutMenu: async d => {
    const w = DB.workouts.find(x => x.id === d.id), v = await choose(w.name, [['save', 'Save as routine'], ['del', 'Delete from history', 'red']]);
    if (v === 'save') { const r = { id: C.newId(), name: w.name, items: w.items.map(i => ({ ex: i.ex, rest: i.rest, note: '', sets: i.sets.map(({ x, ...s }) => s) })) }; DB.routines.push(r); put('routines'); go('routine', { id: r.id }); }
    if (v === 'del' && await confirm("Delete this workout from your history? This can't be undone.", 'Delete')) { DB.workouts = DB.workouts.filter(x => x !== w); await put('workouts'); back(); }
  },
  itemMenu: async d => {
    const t = target(), i = Number(d.i), n = t.items.length, it = t.items[i];
    const v = await choose(exercise(it.ex)?.n, [...(i ? [['up', 'Move up']] : []), ...(i < n - 1 ? [['down', 'Move down']] : []), ['swap', 'Replace exercise'], ['del', 'Remove exercise', 'red']]);
    if (!v) return;
    if (v === 'swap') return go('library', { title: 'Replace Exercise', pick: true, sel: [], done: ([id]) => { clearWatches(); it.ex = id; if (t === DB.active) { for (const s of it.sets) s.x = false; } changed(); } });
    if (v === 'del' && it.sets.some(s => s.x) && !await confirm('Remove this exercise and the sets you ticked?', 'Remove')) return;
    clearWatches(); t.items.splice(i, 1); if (v !== 'del') t.items.splice(i + (v === 'up' ? -1 : 1), 0, it);
    changed();
  },
  setMenu: async d => {
    const t = target(), it = t.items[d.i], s = it.sets[d.n], v = await choose('', [...(s.wu ? [] : [['wu', 'W  Warm-up set']]), ...(s.f ? [] : [['f', 'F  Failure set']]), ...(s.wu || s.f ? [['n', 'Normal set']] : []), ['del', 'Delete set', 'red']]);
    if (!v) return;
    if (v === 'del') { clearWatches(); it.sets.splice(d.n, 1); } else { s.f = v === 'f'; if (v === 'wu') s.wu = true; else delete s.wu; }
    changed();
  },
  addSet: d => { const it = target().items[d.i], last = it.sets.at(-1); it.sets.push(last ? { ...last, ...(top().s === 'active' ? { x: false } : {}) } : { f: false, x: false }); changed(); },
  addExercises: () => { const t = target(); go('library', { title: 'Add Exercises', pick: true, multi: true, sel: [], done: ids => { t.items.push(...ids.map(blankItem)); changed(); } }); },
  rest: async d => { const it = target().items[d.i], v = await choose('Rest after each set', [0, 30, 45, 60, 90, 120, 150, 180, 240, 300].map(s => [String(s), Units.rest(s), s === it.rest ? 'go' : ''])); if (v) { it.rest = Number(v); changed(); } },
  usePrev: d => { const it = DB.active.items[d.i], s = it.sets[d.n], prev = previous(it.ex), p = prev[d.n] ?? prev.at(-1); if (s.x) return; for (const k of 'wrtd') if (p[k] != null) s[k] = p[k]; saveActive(); refreshItem(Number(d.i)); },
  tick: d => tick(Number(d.i), Number(d.n)),
  watch: d => { const k = `${d.i}:${d.n}`; Rest.unlock(); if (timers[k]) stopWatch(d.i, d.n); else { timers[k] = Date.now(); DB.active.items[d.i].sets[d.n].x = false; } saveActive(); refreshItem(Number(d.i)); },
  pause: () => { const w = DB.active; if (w.pz) resume(); else { C.settle(w); w.pz = Date.now(); } changed(); },
  bigMap: () => { $('#sheet').innerHTML = `<div class="modal" role="dialog" aria-modal="true"><h3>Muscles worked</h3><div class="card black">${bodyMap(C.muscleLoad(DB.active))}</div>${C.doneSets(DB.active) ? '' : '<p class="sub small center">Tick off a set to see the muscles you\'ve worked.</p>'}<button class="btn" data-pick="">Close</button></div>`; drawMaps(); },
  finish, discard: async () => { if (!await confirm("Throw away this routine? What you ticked won't be saved.", 'Discard')) return; DB.active = null; clearWatches(); Rest.stop(); saveActive(); home('workout'); },
  'rest-15': () => Rest.add(-15, true), 'rest+15': () => Rest.add(15, true), restSkip: () => Rest.stop(),
  pick: (d, el) => {
    const st = top();
    if (!st.multi) return back(1, () => queueMicrotask(() => st.done([d.id])));
    const i = st.sel.indexOf(d.id); if (i < 0) st.sel.push(d.id); else st.sel.splice(i, 1);
    document.querySelectorAll('[data-a="pick"]').forEach(b => b.dataset.id === d.id && b.parentElement.classList.toggle('on', i < 0));
    $('#pickbar').hidden = !st.sel.length; $('#pickbar button').textContent = pickLabel(st);
  },
  pickDone: () => { const st = top(); back(1, () => queueMicrotask(() => st.done(st.sel))); },
  metric: d => { Object.assign(top(), { metric: d.v, at: undefined }); drawChart(); }, months: d => { Object.assign(top(), { months: Number(d.v), at: undefined }); drawChart(); },
  chart: (d, el, ev) => { const b = el.getBoundingClientRect(), n = Number(d.n); top().at = n < 2 ? 0 : Math.min(n - 1, Math.max(0, Math.round((ev.clientX - b.left - 44) / (b.width - 52) * (n - 1)))); drawChart(); },
};
const drawChart = () => { $('#chart').innerHTML = chart(top(), exercise(top().id)); };

document.addEventListener('click', ev => {
  const pick = ev.target.closest('[data-pick]');
  if (pick || ev.target.id === 'sheet') { const f = sheetPick; sheetPick = null; $('#sheet').innerHTML = ''; f?.(pick?.dataset.pick || null); return; }
  const el = ev.target.closest('[data-a]'); if (el) A[el.dataset.a]?.(el.dataset, el, ev);
});
document.addEventListener('keydown', e => { if (e.key === 'Escape') closeSheet(); if (e.key === 'Enter' && e.target.matches('input')) e.target.blur(); });
document.addEventListener('focusin', e => { if (e.target.matches('.set input')) setTimeout(() => e.target.select?.(), 0); });
let searchTimer;
document.addEventListener('input', ev => {
  const el = ev.target, d = el.dataset;
  if (d.f) {
    const s = target().items[d.i].sets[d.n], v = readField(d.f, el.value), was = s.x;
    if (v == null) delete s[d.f]; else { if (was && v !== s[d.f]) s.x = false; s[d.f] = v; }
    if (top().s !== 'active') return;
    if (d.f === 't') delete timers[`${d.i}:${d.n}`];
    // A new number on a ticked set means it's a different set now: it's unticked, without losing the keyboard.
    if (was && !s.x) { el.closest('.set').classList.remove('done'); checkRanks(exercise(DB.active.items[d.i].ex), true); refreshStats(); }
    const need = $(`[data-need="${d.i}:${d.n}"]`);
    if (need) { const e = exercise(DB.active.items[d.i].ex), prev = previous(e.i), goal = (Math.max(baseline().shown.get(e.i) ?? -1, 0) + 1) * 5; need.textContent = goal < 100 ? C.rankUpNeed(e, s, prev[d.n] ?? prev.at(-1), goal) : 'max'; }
    saveActive(false);
  } else if (d.note) {
    const t = target(), it = t.items[d.note]; it.note = el.value;
    if (top().s === 'active') { saveActive(false); const r = DB.routines.find(x => x.id === t.routine)?.items.find(x => x.ex === it.ex); if (r) { r.note = el.value; put('routines'); } }
  } else if (el.id === 'rname') draft.name = el.value;
  else if (el.id === 'q') { top().q = el.value; clearTimeout(searchTimer); searchTimer = setTimeout(() => { if (top().s === 'library') { $('#list').innerHTML = listHtml(top()); $('#list').scrollTop = 0; } }, 120); }
});
document.addEventListener('change', ev => {
  const { id, value } = ev.target;
  if (id === 'eq' || id === 'mu') { top()[id] = value; ev.target.classList.toggle('on', !!value); $('#list').innerHTML = listHtml(top()); $('#list').scrollTop = 0; }
  if (!id.startsWith('p-')) return;
  const k = id.slice(2), n = value.trim() === '' ? null : Number(value.replace(',', '.'));
  if (k === 'male' || k === 'kg') setProfile({ [k]: value === 'true' });
  else if (k === 'webRank') setProfile({ webRank: value });
  else {
    const lb = k === 'bw' && n != null ? Units.fromShown(n) : n, ok = { bw: v => v >= 50 && v <= 700, age: v => Number.isInteger(v) && v >= 10 && v <= 110 }[k];
    if (lb != null && ok && !ok(lb)) { toast(k === 'bw' ? 'That body weight looks off, so it wasn\'t saved.' : 'That age looks off, so it wasn\'t saved.'); return redraw(); }
    if (lb == null) delete DB.profile[k]; else DB.profile[k] = lb;
    if (k === 'bw' || k === 'age') delete DB.profile.sampleBody;
    put('profile');
  }
  base = null; if (k === 'male' || k === 'kg') redraw();
});
// Any touch counts as activity for the workout's time. Saved at most every 10 seconds.
for (const t of ['pointerdown', 'scroll', 'input']) document.addEventListener(t, () => { const w = DB.active, now = Date.now(); if (w && now - (w.lt || w.start) >= 10e3) { C.settle(w, now); saveActive(false); } }, { capture: true, passive: true });
document.addEventListener('visibilitychange', () => { if (document.hidden) { if (DB.active) saveActive(); } else beat(); wake(); });
addEventListener('resize', () => drawMaps());

// ---------- Start ----------
async function boot() {
  const json = f => fetch(f).then(r => { if (!r.ok) throw new Error(f); return r.json(); });
  const [ex, st, body, th] = await Promise.all(['data/exercises.json', 'data/standards.json', 'data/body.json', 'data/thumbs.json'].map(json));
  builtIn = ex; thumbs = th; thumbAt = new Map(th.names.map((n, i) => [n, i])); DB.standards = new Map(st.map(s => [s.i, s]));
  await Body.init(body);
  const lost = () => toast("Couldn't save. This browser may be in private mode or out of space.", 8000);
  onFail(lost);
  const keys = ['routines', 'workouts', 'active', 'profile', 'custom', 'edited'];
  try { (await load(keys)).forEach((v, i) => { if (v != null) DB[keys[i]] = v; }); } catch { lost(); }
  DB.profile = { ...C.DEFAULT_PROFILE, ...DB.profile };
  C.setExercises(builtIn, DB.edited, DB.custom);
  if (!embedded) history.replaceState({ n: 1 }, '');
  Rest.setup(dock); await checkStorage(); render(); setInterval(beat, 250);
  if (!embedded && 'serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
}
boot().catch(e => { console.error(e); $('#screen').innerHTML = '<p class="boot">Loadout couldn\'t load. Check your connection and reopen it.</p>'; });
