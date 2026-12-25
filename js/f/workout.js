// The Workout tab, routines, the workout in progress, and its summary.
import * as C from '../core.js';
import { DB, Units, TIERS, exercise } from '../core.js';
import * as Body from '../bodymap.js';
import * as Rest from '../rest.js';
import { $, A, BIN_DAYS, S, act, api, back, badge, bodyMap, buzz, choose, clone, confirm, drawMaps, emit, esc, go, gone, home, on, panelsHtml, plural, put, redraw, resetMaps, saveActive, sheet, starred, stat, thumb, toast, top, topBar, trash, workoutStats } from '../ui.js';

// ---------- Workout tab and routines ----------
S.workout = () => topBar('Workout') + `<div class="scroll"><p class="sub">Quick Start</p>${act('freestyle', '+ Start Empty Freestyle Routine', 'btn')}${panelsHtml('workoutTab', {})}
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
function refreshStats() { $('#astats').innerHTML = activeStats(); resetMaps(); $('#amap').innerHTML = bodyMap(C.muscleLoad(DB.active)); drawMaps(); }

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
    buzz([30, 60, 30]);
    if (it.rest > 0) Rest.start(it.rest, true); else Rest.stop();
    checkRanks(e, false);
  }
  saveActive(); refreshItem(i); emit('ticked', i, n);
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
  DB.active = null; clearWatches(); Rest.stop();
  await put('workouts', 'active'); emit('finished', kept);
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
    ${c.compared ? changeList('What improved', c.up, 'Nothing beat last time today. It happens. Next time.') + changeList('What got worse', c.down, 'Nothing dropped since last time.') : ''}${rankChanges(w)}${panelsHtml('summary', st)}${act('back', 'Done', 'btn go')}</div>`;
};
S.detail = st => {
  const w = DB.workouts.find(x => x.id === st.id); if (!w) return gone();
  return topBar('Routine', act('workoutMenu', '•••', '', `data-id="${esc(w.id)}" aria-label="Options"`)) + `<div class="scroll"><div><h2>${esc(w.name)}</h2><p class="sub">${Units.date(w.start)}</p></div>${workoutStats(w)}${heatCard(w)}
    ${w.items.map(i => { const e = exercise(i.ex), n = numbers(i.sets); return `<div><button class="row" data-a="exercise" data-id="${esc(i.ex)}" style="width:100%;margin-bottom:6px">${thumb(e, 44)}<span class="blue" style="font-size:17px">${starred(e)}</span></button>${i.note ? `<p class="sub small">${esc(i.note)}</p>` : ''}${i.sets.map((s, k) => `<div class="row" style="padding:7px 8px;${k % 2 ? 'background:var(--card)' : ''}"><b class="n ${s.wu ? 'w' : s.f ? 'f' : ''}" style="width:28px">${n[k]}</b>${e ? Units.set(e.t, s) : ''}</div>`).join('')}</div>`; }).join('')}</div>`;
};
S.history = st => topBar('All Routines') + `<div class="scroll">${DB.workouts.slice(0, st.n ?? 20).map(api.workoutCard).join('')}${DB.workouts.length > (st.n ?? 20) ? act('more', 'Show more', 'btn') : ''}</div>`;
Object.assign(A, { history: () => go('history'), more: () => { top().n = (top().n ?? 20) + 20; redraw(); } });
api.startWorkout = startWorkout;
on('profile', () => { base = null; });
on('beat', now => {
  const w = DB.active; if (!w) return;
  for (const k in timers) {
    const [i, n] = k.split(':'), sec = Math.floor((now - timers[k]) / 1000), box = top().s === 'active' && $(`input[data-f="t"][data-i="${i}"][data-n="${n}"]`);
    if (box) box.value = Units.time(sec);
    const it = w.items[i], prev = it && previous(it.ex), best = (prev?.[n] ?? prev?.at(-1))?.t;
    if (best && sec > best && !chimed.has(k)) { chimed.add(k); Rest.chime(); }
  }
});
const changed = () => { if (top().s === 'active') saveActive(); redraw(); };
Object.assign(A, {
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
    if (v === 'del') { if (!await confirm(`Delete "${r.name}"? It goes to the Recycle Bin for ${BIN_DAYS} days. Workouts you've logged stay.`, 'Delete')) return; DB.routines.splice(i, 1); trash('routine', r.name, r); }
    if (v) { put('routines'); redraw(); }
  },
  workoutMenu: async d => {
    const w = DB.workouts.find(x => x.id === d.id), v = await choose(w.name, [['save', 'Save as routine'], ['del', 'Delete from history', 'red']]);
    if (v === 'save') { const r = { id: C.newId(), name: w.name, items: w.items.map(i => ({ ex: i.ex, rest: i.rest, note: '', sets: i.sets.map(({ x, ...s }) => s) })) }; DB.routines.push(r); put('routines'); go('routine', { id: r.id }); }
    if (v === 'del' && await confirm(`Delete this workout from your history? It goes to the Recycle Bin for ${BIN_DAYS} days.`, 'Delete')) { DB.workouts = DB.workouts.filter(x => x !== w); trash('workout', `${w.name}, ${Units.date(w.start)}`, w); await put('workouts'); back(); }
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
  bigMap: () => sheet(`<h3>Muscles worked</h3><div class="card black">${bodyMap(C.muscleLoad(DB.active))}</div>${C.doneSets(DB.active) ? '' : '<p class="sub small center">Tick off a set to see the muscles you\'ve worked.</p>'}<button class="btn" data-pick="">Close</button>`),
  finish, discard: async () => { if (!await confirm("Throw away this routine? What you ticked won't be saved.", 'Discard')) return; DB.active = null; clearWatches(); Rest.stop(); saveActive(); home('workout'); },
});
document.addEventListener('focusin', e => { if (e.target.matches('.set input')) setTimeout(() => e.target.select?.(), 0); });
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
});
// Any touch counts as activity for the workout's time. Saved at most every 10 seconds.
for (const t of ['pointerdown', 'scroll', 'input']) document.addEventListener(t, () => { const w = DB.active, now = Date.now(); if (w && now - (w.lt || w.start) >= 10e3) { C.settle(w, now); saveActive(false); } }, { capture: true, passive: true });
