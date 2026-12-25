// The shared kit every screen is built from: saving, moving between screens, common pieces, pop-ups, and the registries
// that feature files (js/f/*.js) add their screens and taps to. Nothing here draws a whole screen.
//
// HOW A FEATURE FILE PLUGS IN
//   S.name = st => html            a screen; open it with go('name', {…}); st is its entry on the stack (keep view state on it)
//   A.name = (data, el, ev) => {}  a tap on any element with data-a="name"; data = el.dataset
//   I.name = (el, ev) => {}        typing in an element with data-in="name";  Ch.name = the same for data-ch (change)
//   panel(screen, key, order, st => html)   adds a section to a shared screen: 'home', 'workoutTab', 'settings', 'exercise' (st.id), 'summary' (st.id), 'detail' (st.id)
//   persist(key, default, backedUp)         a saved value kept in DB[key]; save with put(key)
//   on(event, fn) / emit(event, …)          events: 'boot' (data loaded), 'beat' (4 times a second, now), 'rendered' (st), 'saved' (keys),
//                                           'finished' (workout just saved), 'ticked' (item index, set index), 'profile' (settings changed), 'beforeRestore', 'restored' (backup loaded), 'binGone' (bin item deleted for good)
//   api.name = fn                           functions features offer each other (see API at the bottom of this comment)
//   trash(kind, label, data) + restorer(kind, fn)   the Recycle Bin: deleted things wait 30 days
//
// API (set by the feature that owns it; call as api.x(…), and check it exists if the owner might be missing):
//   api.startWorkout(routine | null, exerciseIds, extra)   workout.js   starts (or reopens) the workout in progress
//   api.pickExercises({title, multi, confirm}) -> Promise<ids | null>   library.js
//   api.workoutCard(workout) -> html                        home.js     a finished workout as a card
//   api.sync()                                              sync.js     back up to the private repo now
import * as C from './core.js';
import { DB, Units } from './core.js';
import * as Body from './bodymap.js';
import * as Rest from './rest.js';
import * as Store from './store.js';

export const $ = s => document.querySelector(s);
export const $$ = s => [...document.querySelectorAll(s)];
export const esc = s => String(s ?? '').replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[c]);
export const clone = o => JSON.parse(JSON.stringify(o));
export const plural = (n, w) => `${n} ${w}${n === 1 ? '' : 's'}`;
/** Loaded once at the start. */
export const state = { builtIn: [], thumbs: { cols: 1, rows: 1, names: [] }, thumbAt: new Map(), pics: new Map() };

// ---------- Registries ----------
export const S = {}, A = {}, I = {}, Ch = {}, api = {};
const subs = {}, panels = {};
export const on = (name, f) => { (subs[name] ??= []).push(f); };
export const emit = (name, ...a) => (subs[name] ?? []).map(f => { try { return f(...a); } catch (e) { console.error(e); return null; } });
export function panel(screen, key, order, fn) { (panels[screen] ??= []).push({ key, order, fn }); panels[screen].sort((a, b) => a.order - b.order); }
export const panelsHtml = (screen, st) => (panels[screen] ?? []).map(p => { try { return p.fn(st) ?? ''; } catch (e) { console.error(e); return ''; } }).join('');

// ---------- Saving ----------
/** Every saved value: key -> { def, backup }. The first six are the Android app's own files. */
const KEYS = {};
/** Registers a value saved on this phone as DB[key]. [backup] = it goes into backups (in the "web" part, which the Android app ignores). */
export function persist(key, def, backup = true) { KEYS[key] = { def, backup }; if (DB[key] === undefined) DB[key] = clone(def); }
for (const [k, d] of [['routines', []], ['workouts', []], ['active', null], ['profile', {}], ['custom', []], ['edited', []]]) KEYS[k] = { def: d, backup: false };
persist('files', {});            // the Android app's extra files, as text: hevy_map.json, onerm_list.json, own_photos.json
persist('bin', []);              // Recycle Bin: [{id, kind, label, at, data}]
persist('device', { platform: null }, false); // about this phone only: never backed up or restored
export const put = (...keys) => { const p = Store.save(Object.fromEntries(keys.map(k => [k, DB[k]]))); emit('saved', keys); return p; };
export const setProfile = patch => { Object.assign(DB.profile, patch); return put('profile'); };
let activeTimer;
/** The workout in progress: ticks save at once, typing a moment later. */
export function saveActive(now = true) { clearTimeout(activeTimer); if (now || !DB.active) put('active'); else activeTimer = setTimeout(() => put('active'), 300); }
export async function loadAll() {
  const keys = Object.keys(KEYS);
  (await Store.load(keys)).forEach((v, i) => { if (v != null) DB[keys[i]] = v; });
  DB.profile = { ...C.DEFAULT_PROFILE, ...DB.profile };
  for (const k of await Store.keysWith('pic:')) state.pics.set(k.slice(4), URL.createObjectURL(await Store.get(k)));
  reindex();
}
/** Rebuilds the exercise list after built-in edits or your own exercises change. */
export const reindex = () => C.setExercises(state.builtIn, DB.edited, DB.custom);
/** An Android extra file (kept as text, as the app keeps it), parsed. */
export const fileJson = (name, def) => { try { return JSON.parse(DB.files[name] ?? 'x'); } catch { return def; } };
export const setFileJson = (name, v) => { DB.files[name] = JSON.stringify(v); return put('files'); };

/** Everything, as the Android app's backup.json plus a "web" part for what only the website has. */
export const fullBackup = () => ({ ...C.backup(), files: DB.files, web: Object.fromEntries(Object.keys(KEYS).filter(k => KEYS[k].backup && k !== 'files').map(k => [k, DB[k]])), savedAt: Date.now() });
/** Puts a backup read by C.readBackup in place (or adds it, for a "merge" backup). */
export async function applyBackup(b) {
  await Promise.all(emit('beforeRestore'));   // a copy of what's here is kept first (sync.js)
  if (b.merge) {
    const add = (have, more, k) => [...have, ...more.filter(x => !have.some(h => h[k] === x[k]))];
    DB.workouts = add(DB.workouts, b.workouts, 'id'); DB.routines = add(DB.routines, b.routines, 'id'); DB.custom = add(DB.custom, b.custom, 'i');
  } else {
    DB.workouts = b.workouts; DB.routines = b.routines; DB.custom = b.custom; DB.edited = b.edited;
    // Someone who has been through the welcome on this phone isn't sent back to it by an older backup.
    if (b.profile) DB.profile = { ...C.DEFAULT_PROFILE, ...b.profile, ...(DB.profile.onb ? { onb: true } : {}) };
    DB.files = b.files ?? {};
    for (const k in KEYS) if (KEYS[k].backup && k !== 'files') DB[k] = b.web && k in b.web ? b.web[k] : clone(KEYS[k].def);
  }
  DB.workouts.sort((x, y) => y.start - x.start); reindex();
  await put(...Object.keys(KEYS).filter(k => k !== 'active' && k !== 'device'));
  emit('restored'); emit('profile');
}

// ---------- Recycle Bin ----------
export const BIN_DAYS = 30;
const restorers = {};
/** How to put a kind of thing back: fn(data, binItem). Return a sentence if it can't be put back (it then stays in the bin). */
export const restorer = (kind, fn) => { restorers[kind] = fn; };
/** Deleted things wait in the bin. kind: 'routine' | 'workout' | 'exercise' | 'edit' | 'picture' | anything with a restorer. */
export function trash(kind, label, data) { DB.bin.unshift({ id: C.newId(), kind, label, at: Date.now(), data }); return put('bin'); }
export async function restoreFromBin(id) {
  const i = DB.bin.findIndex(x => x.id === id), it = DB.bin[i];
  if (!it || !restorers[it.kind]) return false;
  const msg = await restorers[it.kind](it.data, it);
  if (typeof msg === 'string') return msg;   // couldn't: the reason, and it stays in the bin
  DB.bin.splice(DB.bin.indexOf(it), 1); await put('bin'); return true;
}
/** Gone for good. Features that keep something beside the bin entry (a picture) clean up on 'binGone' (item). */
export function binForget(ids) {
  for (const it of DB.bin.filter(x => ids.includes(x.id))) emit('binGone', it);
  DB.bin = DB.bin.filter(x => !ids.includes(x.id)); return put('bin');
}
restorer('routine', r => { if (!DB.routines.some(x => x.id === r.id)) DB.routines.push(r); return put('routines'); });
restorer('workout', w => { if (!DB.workouts.some(x => x.id === w.id)) DB.workouts = [...DB.workouts, w].sort((a, b) => b.start - a.start); return put('workouts'); });

// ---------- This phone ----------
/** 'ios' | 'android' | null (not chosen yet). Chosen in the first pop-up; changed in Settings. */
export const platform = () => DB.device.platform;
export const isIOS = () => DB.device.platform === 'ios';
/** Opened from the Home Screen icon (not a browser tab). */
export const standalone = () => matchMedia('(display-mode: standalone)').matches || navigator.standalone === true;
export const embedded = window.self !== window.top; // in a preview frame the phone's back button isn't ours
export function setPlatform(p) { DB.device.platform = p; document.body.dataset.os = p ?? ''; return put('device'); }
/** Buzz, where the phone can (Android; iPhones can't from a website). Respects Settings → vibration. */
export const buzz = pattern => { if (DB.profile.restVibrate !== false) navigator.vibrate?.(pattern); };

// ---------- Your own pictures ----------
/** Your picture for an exercise (or any id), as an address for <img>, or null. */
export const picUrl = id => state.pics.get(id) ?? null;
/** Saves (or with null, removes) your picture for an id. */
export async function setPic(id, blob) {
  const old = state.pics.get(id); if (old) URL.revokeObjectURL(old);
  if (blob) { state.pics.set(id, URL.createObjectURL(blob)); await Store.save({ [`pic:${id}`]: blob }); } else { state.pics.delete(id); await Store.del([`pic:${id}`]); }
  emit('saved', ['pics']);
}
export const picBlob = id => Store.get(`pic:${id}`);
/** Asks for a photo (camera or library; the phone offers both) and shrinks it to [max] pixels. Gives a JPEG Blob, or null. */
export function pickPhoto(max = 1024, camera = false) {
  return new Promise(ok => {
    const f = document.createElement('input'); f.type = 'file'; f.accept = 'image/*'; if (camera) f.capture = 'environment';
    f.oncancel = () => ok(null);
    f.onchange = async () => {
      try {
        const img = await createImageBitmap(f.files[0], { imageOrientation: 'from-image' }), k = Math.min(1, max / Math.max(img.width, img.height));
        const c = document.createElement('canvas'); c.width = Math.round(img.width * k); c.height = Math.round(img.height * k);
        c.getContext('2d').drawImage(img, 0, 0, c.width, c.height);
        c.toBlob(b => ok(b), 'image/jpeg', .85);
      } catch { toast("That picture couldn't be read."); ok(null); }
    };
    f.click();
  });
}

// ---------- Moving between screens ----------
let stack = [{ s: 'home' }], onUnwound = null;
export const top = () => stack.at(-1);
export const depth = () => stack.length;
const keepScroll = () => { const el = $('.scroll'); if (el) top().y = el.scrollTop; };
export function go(s, a = {}) { keepScroll(); stack.push({ s, ...a }); if (!embedded) history.pushState({ n: stack.length }, ''); render(); }
export function back(n = 1, then) {
  n = Math.min(n, stack.length - 1);
  if (n <= 0) { then?.(); render(); return; }
  if (embedded) { stack.length -= n; then?.(); render(); } else { onUnwound = then ?? null; ours = true; history.go(-n); }
}
/** Straight to a tab, then on to another screen if given: home('home', ['summary', {id}]). */
export const home = (tab = 'home', next) => back(stack.length - 1, () => { stack = [{ s: tab }]; if (next) queueMicrotask(() => go(...next)); });
let ours = false;
addEventListener('popstate', e => {
  const mine = ours, open = $('#sheet').childElementCount > 0; ours = false;
  closeSheet();
  // The phone's own back button with a pop-up open only closes the pop-up, as on Android: the screen under it stays.
  if (!mine && open && (e.state?.n ?? 1) < stack.length) { history.pushState({ n: stack.length }, ''); return; }
  stack.length = Math.max(1, Math.min(stack.length, e.state?.n ?? 1));
  const f = onUnwound; onUnwound = null; f?.(); render();
});
/** For a screen whose thing no longer exists: goes back. */
export function gone() { queueMicrotask(() => back()); return topBar(''); }

// ---------- Pieces ----------
export const topBar = (title, right = '', left = stack.length > 1 ? '<button data-a="back" aria-label="Back">‹ Back</button>' : '<span></span>') =>
  `<div class="top">${left}<b>${esc(title)}</b>${right || '<span></span>'}</div>`;
export const act = (a, label, cls = '', data = '') => `<button class="${cls}" data-a="${a}" ${data}>${label}</button>`;
export const stat = (l, v, id = '') => `<div><span>${l}</span><b ${id && `id="${id}"`}>${esc(v)}</b></div>`;
/** An exercise's small picture: yours if you set one, else the built-in one. */
export function thumb(e, size = 60) {
  const own = e && picUrl(e.i);
  if (own) return `<img class="thumb" style="--s:${size}px;object-fit:cover" src="${own}" alt="">`;
  const i = e && !e.custom ? state.thumbAt.get(e.i.replace(/[^A-Za-z0-9_-]/g, '_')) : null, t = state.thumbs;
  if (i == null) return `<span class="thumb none" style="--s:${size}px"></span>`;
  const x = i % t.cols / (t.cols - 1) * 100, y = Math.floor(i / t.cols) / (t.rows - 1) * 100;
  return `<span class="thumb" style="--s:${size}px;background-size:${t.cols * 100}% ${t.rows * 100}%;background-position:${x}% ${y}%"></span>`;
}
/** The address of an exercise's big picture: yours, else the built-in file (which may be missing: handle onerror). */
export const bigPic = e => picUrl(e.i) ?? (e.custom ? null : `pictures/${encodeURIComponent(e.i.replace(/[^A-Za-z0-9_-]/g, '_'))}.jpg`);
/** An exercise's name with its ★ (gold accurate, blue estimate, purple AI). Already escaped. */
export const starred = e => { if (!e) return 'Missing exercise'; const s = C.star(e.i); return esc(e.n) + (s ? `&nbsp;<span class="star ${s}">★</span>` : ''); };
/** A rank tier's badge picture. */
export const badge = (t, px) => `<img src="img/ranks/${t.badge}.webp" width="${px}" height="${px}" alt="">`;
export const rankText = pct => { const t = C.tierOf(pct); return `<span style="color:${t.color};white-space:nowrap">${t.label} (${C.topLabel(pct)})</span>`; };
let maps = [];
/** The body heatmap. levels: muscle -> 0..1; colors (optional): muscle -> colour. Drawn after the screen is. */
export const bodyMap = (levels, colors) => { maps.push([levels, colors]); return `<canvas class="body" data-map="${maps.length - 1}" role="img" aria-label="Body showing muscles worked"></canvas>`; };
export const drawMaps = () => $$('canvas[data-map]').forEach(c => { const m = maps[c.dataset.map]; if (m) Body.draw(c, m[0], m[1], DB.profile.male); });
/** Call before rebuilding part of a screen that has body maps, then drawMaps() after. */
export const resetMaps = () => { maps = []; };
export const workoutStats = w => `<div class="card stats">${stat('Duration', Units.duration((w.end ?? w.start) - w.start))}${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', C.doneSets(w))}</div>`;
/** Exercises that show in lists (not hidden). */
export const listed = () => [...DB.exercises.values()].filter(e => !e.x);

// ---------- Pop-ups ----------
let toastTimer;
export function toast(t, ms = 3500) { $('#toast').textContent = t; clearTimeout(toastTimer); toastTimer = setTimeout(() => { $('#toast').textContent = ''; }, ms); }
let sheetPick = null;
export function closeSheet() { $('#sheet').innerHTML = ''; const f = sheetPick; sheetPick = null; f?.(null); }
/** A pop-up with your own html inside. Any element with data-pick="value" closes it; gives that value ('' and a tap outside give null). cls 'up' = centred card. */
export function sheet(html, cls = '') {
  closeSheet();
  return new Promise(ok => { sheetPick = ok; $('#sheet').innerHTML = `<div class="modal ${cls}" role="dialog" aria-modal="true">${html}</div>`; drawMaps(); });
}
/** A sheet from the bottom with choices [[value, label, class]]; gives the value picked, or null. */
export const choose = (text, options, cancel = 'Cancel') => sheet(`${text ? `<p>${esc(text)}</p>` : ''}${options.map(([v, l, c = '']) => `<button class="btn ${c}" data-pick="${esc(v)}">${esc(l)}</button>`).join('')}<button class="btn sub" data-pick="">${cancel}</button>`);
export const confirm = (text, yes, cls = 'red') => choose(text, [['y', yes, cls]]).then(Boolean);
/** Asks for a line of text; gives it trimmed, or null if cancelled. */
export async function ask(text, { value = '', placeholder = '', inputmode = 'text', ok = 'OK', type = 'text' } = {}) {
  const p = sheet(`<p>${esc(text)}</p><input id="askbox" type="${type}" value="${esc(value)}" placeholder="${esc(placeholder)}" inputmode="${inputmode}" autocomplete="off"><button class="btn go" data-pick="y">${esc(ok)}</button><button class="btn sub" data-pick="">Cancel</button>`);
  const box = $('#askbox'); let v = value; box.oninput = () => { v = box.value; }; setTimeout(() => box.focus(), 50);
  return await p ? v.trim() : null;
}
/** Covers the whole app with something that can't be dismissed (welcome, lock). uncover() removes it. */
export const cover = html => { $('#cover').innerHTML = html; drawMaps(); };
export const uncover = () => { $('#cover').innerHTML = ''; };

// ---------- Drawing ----------
const ICON = { home: 'M12 3 2 12h3v8h5v-6h4v6h5v-8h3z', workout: 'M2 10h2V7h3v10H4v-3H2zm18 0h2v4h-2v3h-3V7h3zM8 11h8v2H8z', settings: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8zm0 2c-4 0-8 2-8 5v1h16v-1c0-3-4-5-8-5z' };
/** Screens that show the rest timer bar at the bottom while a rest is running. */
export const REST_SCREENS = new Set(['active']);
function dock() {
  const s = top().s, tab = stack.length === 1;
  let h = '';
  if (REST_SCREENS.has(s) && Rest.rest.endsAt) h = `<div class="restbar"><i id="rbar"></i><div class="row">${act('rest-15', '-15', 'btn')}<b id="rleft"></b>${act('rest+15', '+15', 'btn')}${act('restSkip', 'Skip', 'btn go')}</div></div>`;
  else if (DB.active && !REST_SCREENS.has(s)) h = `<button class="resume ${tab ? '' : 'last'}" data-a="active"><span class="grow"><b class="blue">${DB.active.test ? '1 Rep Max Test' : 'Routine'} in Progress</b><br><span class="sub small">${esc(DB.active.name)}</span></span><b id="dclock"></b><span class="blue">›</span></button>`;
  if (tab) h += `<nav class="tabs">${[['home', 'Home'], ['workout', 'Workout'], ['settings', 'Settings']].map(([k, l]) => act('tab', `<svg viewBox="0 0 24 24" aria-hidden="true"><path d="${ICON[k]}"/></svg>${l}`, k === s ? 'on' : '', `data-v="${k}"`)).join('')}</nav>`;
  $('#dock').innerHTML = h; beat();
}
export function render() {
  const st = top(); maps = [];
  $('#screen').innerHTML = (S[st.s] ?? gone)(st);
  drawMaps(); dock();
  const el = $('.scroll'); if (el && st.y) el.scrollTop = st.y;
  wake(); emit('rendered', st);
}
/** Redraws in place, keeping the scroll position. */
export const redraw = () => { keepScroll(); render(); };

function beat() {
  const now = Date.now(), w = DB.active, r = Rest.rest;
  if (r.endsAt && now >= r.endsAt) {
    const late = now - r.endsAt; Rest.finished();
    if (late < 3000) buzz([400, 200, 400, 200, 600]);
    toast(late < 3000 ? 'Rest over. Time for your next set.' : `Your rest ended ${Units.time(late / 1000)} ago, while the phone was locked or in another app.`, 6000);
  }
  if ($('#rleft')) { $('#rleft').textContent = Units.time(Math.ceil((r.endsAt - now) / 1000)); $('#rbar').style.width = `${Math.min(100, (r.endsAt - now) / r.total / 10)}%`; }
  if (w) { const t = Units.time(C.activeMs(w, now) / 1000); for (const id of ['#clock', '#dclock']) if ($(id)) $(id).textContent = t; }
  emit('beat', now);
}
/** Keeps the screen on during a workout, so the rest timer can sound. */
let lock = null;
async function wake() {
  const want = !!DB.active && REST_SCREENS.has(top().s) && document.visibilityState === 'visible';
  try {
    if (want && !lock) { lock = await navigator.wakeLock?.request('screen') ?? null; lock?.addEventListener('release', () => { lock = null; }); }
    else if (!want && lock) { const l = lock; lock = null; await l.release(); }
  } catch { lock = null; }
}

// ---------- Taps and typing ----------
Object.assign(A, {
  back: () => back(), tab: d => { if (stack.length > 1) home(d.v); else { stack = [{ s: d.v }]; render(); } },
  go: d => go(d.s, d.id ? { id: d.id } : {}),   // <button data-a="go" data-s="screen" data-id="…">
  workout: d => go('detail', { id: d.id }), exercise: d => go('exercise', { id: d.id }), routine: d => go('routine', { id: d.id }), active: () => go(DB.active?.test && S.test ? 'test' : 'active'),
  'rest-15': () => Rest.add(-15, DB.profile.restSound !== 'none'), 'rest+15': () => Rest.add(15, DB.profile.restSound !== 'none'), restSkip: () => Rest.stop(),
});
document.addEventListener('click', ev => {
  const pick = ev.target.closest('[data-pick]');
  if (pick || ev.target.id === 'sheet') { const f = sheetPick; sheetPick = null; $('#sheet').innerHTML = ''; f?.(pick?.dataset.pick || null); return; }
  const el = ev.target.closest('[data-a]'); if (el) A[el.dataset.a]?.(el.dataset, el, ev);
});
document.addEventListener('input', ev => { const k = ev.target.dataset?.in; if (k) I[k]?.(ev.target, ev); });
document.addEventListener('change', ev => { const k = ev.target.dataset?.ch; if (k) Ch[k]?.(ev.target, ev); });
document.addEventListener('keydown', e => { if (e.key === 'Escape') closeSheet(); if (e.key === 'Enter' && e.target.matches('input')) e.target.blur(); });
document.addEventListener('visibilitychange', () => { if (document.hidden) { if (DB.active) saveActive(); } else beat(); wake(); });
addEventListener('resize', () => drawMaps());

/** Called once by app.js after the data files are fetched. */
export async function start() {
  const lost = () => toast("Couldn't save. This browser may be in private mode or out of space.", 8000);
  Store.onFail(lost);
  try { await loadAll(); } catch (e) { console.error(e); lost(); reindex(); }
  document.body.dataset.os = DB.device.platform ?? '';
  if (!embedded) history.replaceState({ n: 1 }, '');
  Rest.setup(dock);
  await Promise.all(emit('boot'));
  render(); setInterval(beat, 250);
}
