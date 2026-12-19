'use strict';
/* Video Grabber window. Talks to app.py through window.pywebview.api; app.py sends events to window.onBackend. */

const $ = (id) => document.getElementById(id);
const api = () => window.pywebview.api;
const state = { library: [], jobs: new Map(), filter: '' };

// Errors in this window go to the activity log too.
function logJs(level, msg) {
  try { const a = window.pywebview && window.pywebview.api; if (a && a.log_js) a.log_js(level, String(msg)).catch(() => {}); } catch (_) { /* ignore */ }
}
window.addEventListener('error', (ev) => logJs('error', `${ev.message} at ${ev.filename}:${ev.lineno}:${ev.colno}\n${ev.error && ev.error.stack || ''}`));
window.addEventListener('unhandledrejection', (ev) => logJs('error', 'Unhandled promise rejection: ' + (ev.reason && ev.reason.stack || ev.reason)));
for (const lvl of ['error', 'warn']) {
  const orig = console[lvl].bind(console);
  console[lvl] = (...a) => { orig(...a); logJs(lvl, a.map((x) => (x && x.stack) || (typeof x === 'object' ? JSON.stringify(x) : String(x))).join(' ')); };
}

// ------------------------------------------------------------ helpers
function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text != null) e.textContent = text;
  return e;
}
function icon(name, cls = 'ic') {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  s.setAttribute('class', cls);
  const u = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  u.setAttribute('href', '#i-' + name);
  s.appendChild(u);
  return s;
}
function iconButton(name, title, onClick, extra = '') {
  const b = el('button', 'icon ' + extra);
  b.type = 'button';
  b.title = title;
  b.setAttribute('aria-label', title);
  b.appendChild(icon(name));
  b.addEventListener('click', (ev) => { ev.stopPropagation(); onClick(ev); });
  return b;
}
function size(n) {
  if (!n) return '';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return (i < 2 ? Math.round(n) : n.toFixed(n < 10 ? 2 : 1)) + ' ' + u[i];
}
function clock(s) {
  if (!s) return '';
  s = Math.round(s);
  const h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, sec = String(s % 60).padStart(2, '0');
  return h ? `${h}:${String(m).padStart(2, '0')}:${sec}` : `${m}:${sec}`;
}
function niceDate(d) {
  if (!d) return '';
  const t = new Date(d.replace(' ', 'T'));
  if (isNaN(t)) return d;
  const today = new Date();
  const days = Math.round((new Date(today.toDateString()) - new Date(t.toDateString())) / 864e5);
  const time = t.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  if (days === 0) return 'Today ' + time;
  if (days === 1) return 'Yesterday ' + time;
  return t.toLocaleDateString([], { month: 'short', day: 'numeric', year: t.getFullYear() === today.getFullYear() ? undefined : 'numeric' });
}
let toastTimer;
function toast(msg, bad = false) {
  const t = $('toast');
  t.textContent = msg;
  t.className = 'toast' + (bad ? ' bad' : '');
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, bad ? 6000 : 3500);
}
async function call(name, ...args) {
  try {
    return await api()[name](...args);
  } catch (e) {
    logJs('warning', `api ${name} failed: ${e && e.message || e}`);
    toast(String(e && e.message || e).replace(/^.*?Error:\s*/, ''), true);
    return null;
  }
}

// ------------------------------------------------------------ downloads
function renderJob(job) {
  let card = document.querySelector(`.job[data-id="${job.id}"]`);
  if (!card) {
    card = el('div', 'card job');
    card.dataset.id = job.id;
    const th = el('div', 'thumb');
    th.appendChild(icon('film', ''));
    const body = el('div', 'body');
    body.append(el('div', 'title'), el('div', 'bar'), el('div', 'meta'));
    body.querySelector('.bar').appendChild(el('i'));
    const acts = el('div', 'acts');
    card.append(th, body, acts);
    $('jobs').appendChild(card);
  }
  const st = job.status === 'downloading' && !job.percent ? 'starting' : job.status;
  card.className = 'card job ' + st;
  card.querySelector('.title').textContent = job.title || job.url;
  card.querySelector('.title').title = job.url;

  const th = card.querySelector('.thumb');
  if (job.thumb_url && th.dataset.src !== job.thumb_url) {
    th.dataset.src = job.thumb_url;
    const img = new Image();
    img.onload = () => { th.replaceChildren(img); };
    img.referrerPolicy = 'no-referrer';
    img.src = job.thumb_url;
  }

  card.querySelector('.bar').hidden = job.status === 'error';
  card.querySelector('.bar > i').style.width = (job.percent || 0).toFixed(1) + '%';
  const meta = card.querySelector('.meta');
  meta.replaceChildren();
  if (job.status === 'error') {
    meta.textContent = job.error || 'Something went wrong.';
  } else {
    meta.append(el('span', '', job.detail || ''));
    if (job.status === 'downloading' && job.percent) meta.append(el('b', '', Math.floor(job.percent) + '%'));
  }

  const acts = card.querySelector('.acts');
  const want = job.status === 'error' ? 'error' : 'run';
  if (acts.dataset.kind !== want) {
    acts.dataset.kind = want;
    acts.replaceChildren();
    if (want === 'error') {
      const r = el('button', 'btn-s');
      r.type = 'button';
      r.append(icon('retry'), 'Retry');
      r.onclick = () => call('retry', job.id);
      acts.append(r, iconButton('x', 'Dismiss', () => call('cancel', job.id)));
    } else {
      acts.append(iconButton('x', 'Cancel download', () => call('cancel', job.id)));
    }
  }
}
function removeJob(id) {
  state.jobs.delete(id);
  const c = document.querySelector(`.job[data-id="${id}"]`);
  if (c) c.remove();
}

async function grab(text) {
  text = (text || '').trim();
  if (!text) { $('url').focus(); return; }
  const n = await call('download', text, $('quality').value);
  if (n) {
    $('url').value = '';
    if (n > 1) toast(`Added ${n} links`);
  }
}

// ------------------------------------------------------------ library
function matches(e) {
  if (!state.filter) return true;
  const hay = [e.title, e.uploader, e.site, e.name, e.folder].join(' ').toLowerCase();
  return state.filter.split(/\s+/).every((w) => hay.includes(w));
}
function renderLibrary() {
  const box = $('library');
  const shown = state.library.filter(matches);
  box.replaceChildren(...shown.map(libCard));
  const n = state.library.length;
  $('count').textContent = n ? String(n) : '';
  $('empty').hidden = n > 0;
  $('nomatch').hidden = !(n > 0 && shown.length === 0);
}
function libCard(e) {
  const card = el('div', 'card lib' + (e.exists ? '' : ' missing'));
  card.dataset.id = e.id;
  const th = el('div', 'thumb');
  if (e.thumb) { const img = new Image(); img.src = e.thumb; img.alt = ''; th.appendChild(img); }
  else th.appendChild(icon('film', ''));
  if (e.duration) th.appendChild(el('span', 'dur', clock(e.duration)));
  th.title = 'Play';
  th.onclick = () => play(e);

  const body = el('div', 'body');
  const t = el('div', 'title', e.title);
  t.title = e.title;
  const bits = [e.uploader || e.site, size(e.size), niceDate(e.added)].filter(Boolean);
  const where = el('div', 'where', e.exists ? e.folder : 'File not found — it was moved, renamed or deleted');
  where.title = e.exists ? e.folder + '\\' + e.name : '';
  body.append(t, el('div', 'meta', bits.join('  ·  ')), where);

  const acts = el('div', 'acts');
  if (e.exists) {
    acts.append(iconButton('play', 'Play', () => play(e), 'play'),
                iconButton('folder', 'Show in folder', () => call('show', e.id)));
  } else {
    const b = el('button', 'btn-s');
    b.type = 'button';
    b.append(icon('locate'), 'Locate…');
    b.onclick = (ev) => { ev.stopPropagation(); locate(e); };
    acts.append(b);
  }
  acts.append(iconButton('more', 'More', (ev) => openMenu(e, ev.currentTarget)));
  card.append(th, body, acts);
  card.addEventListener('contextmenu', (ev) => { ev.preventDefault(); openMenu(e, null, ev.clientX, ev.clientY); });
  card.addEventListener('dblclick', () => play(e));
  return card;
}
function upsert(entry, top = false) {
  const i = state.library.findIndex((x) => x.id === entry.id);
  if (i >= 0) state.library.splice(i, 1);
  // a re-download of the same file replaces the old entry
  state.library = state.library.filter((x) => x.path !== entry.path);
  if (top || i < 0) state.library.unshift(entry); else state.library.splice(i, 0, entry);
  renderLibrary();
}
function find(id) { return state.library.find((x) => x.id === id); }

async function play(e) {
  const r = await call('play', e.id);
  if (r && r.error) toast(r.error, true);
}
async function locate(e) {
  const r = await call('locate', e.id);
  if (r && r.ok) upsert(r.entry);
}

// ------------------------------------------------------------ the ⋯ menu
function openMenu(e, anchor, x, y) {
  const m = $('menu');
  m.replaceChildren();
  const item = (ic, label, fn, cls = '') => {
    const b = el('button', cls);
    b.type = 'button';
    b.setAttribute('role', 'menuitem');
    b.append(icon(ic), label);
    b.onclick = () => { closeMenu(); fn(); };
    m.appendChild(b);
  };
  if (e.exists) {
    item('play', 'Play', () => play(e));
    item('folder', 'Show in folder', () => call('show', e.id));
    m.appendChild(el('hr'));
    item('edit', 'Rename…', () => renameDialog(e));
    item('image', 'Change thumbnail…', () => changeThumb(e));
    item('move', 'Move to another folder…', () => move(e));
  } else {
    item('locate', 'Locate file…', () => locate(e));
    item('edit', 'Rename…', () => renameDialog(e));
    item('image', 'Change thumbnail…', () => changeThumb(e));
  }
  if (e.url) item('link', 'Open original page', () => call('open_link', e.id));
  m.appendChild(el('hr'));
  item('remove', 'Remove from library', () => remove(e, false));
  if (e.exists) item('trash', 'Delete file…', () => deleteDialog(e), 'danger');

  placeMenu(m, anchor, x, y);
  document.querySelectorAll('.card.sel').forEach((c) => c.classList.remove('sel'));
  const card = document.querySelector(`.lib[data-id="${e.id}"]`);
  if (card) card.classList.add('sel');
  m.querySelector('button').focus();
}
function placeMenu(m, anchor, x, y) {
  m.hidden = false;
  const r = anchor ? anchor.getBoundingClientRect() : { left: x, right: x, top: y, bottom: y };
  const w = m.offsetWidth, h = m.offsetHeight;
  let left = anchor ? r.right - w : r.left, top = r.bottom + 4;
  if (top + h > innerHeight - 8) top = Math.max(8, (anchor ? r.top : r.top) - h - 4);
  left = Math.min(Math.max(8, left), innerWidth - w - 8);
  m.style.left = left + 'px';
  m.style.top = top + 'px';
}
function closeMenu() {
  $('menu').hidden = true;
  document.querySelectorAll('.card.sel').forEach((c) => c.classList.remove('sel'));
}
document.addEventListener('mousedown', (ev) => { if (!$('menu').hidden && !$('menu').contains(ev.target)) closeMenu(); });
window.addEventListener('blur', closeMenu);
window.addEventListener('resize', closeMenu);
$('menu').addEventListener('keydown', (ev) => {
  const items = [...$('menu').querySelectorAll('button')];
  const i = items.indexOf(document.activeElement);
  if (ev.key === 'ArrowDown') { ev.preventDefault(); items[(i + 1) % items.length].focus(); }
  if (ev.key === 'ArrowUp') { ev.preventDefault(); items[(i - 1 + items.length) % items.length].focus(); }
});

async function changeThumb(e) {
  const r = await call('set_thumbnail', e.id);
  if (r && r.ok) {
    upsert(r.entry);
    toast(r.note || 'Thumbnail changed. Windows Explorer shows it too.', !!r.note);
  } else if (r && r.error) toast(r.error, true);
}
async function move(e) {
  const r = await call('move', e.id);
  if (r && r.ok) { upsert(r.entry); toast('Moved to ' + r.entry.folder); }
  else if (r && r.error) toast(r.error, true);
}
async function remove(e, deleteFile) {
  const r = await call('remove', e.id, deleteFile);
  if (r && r.ok) {
    state.library = state.library.filter((x) => x.id !== e.id);
    renderLibrary();
    toast(deleteFile ? 'Sent to the Recycle Bin.' : 'Removed from the library. The file is still in its folder.');
    return true;
  }
  if (r && r.error) return r.error;
  return false;
}

// ------------------------------------------------------------ dialogs
let modalSubmit = null;
function dialog({ title, text = '', value = null, ok, danger = false, submit }) {
  $('modalTitle').textContent = title;
  $('modalText').textContent = text;
  $('modalText').hidden = !text;
  $('modalInput').hidden = value === null;
  $('modalInput').value = value || '';
  $('modalError').textContent = '';
  $('modalOk').textContent = ok;
  $('modalOk').className = 'primary' + (danger ? ' danger' : '');
  $('modalOk').disabled = false;
  modalSubmit = submit;
  $('modal').hidden = false;
  if (value !== null) { $('modalInput').focus(); $('modalInput').select(); } else $('modalOk').focus();
}
function closeDialog() { $('modal').hidden = true; modalSubmit = null; }
$('modalCancel').onclick = closeDialog;
$('modal').addEventListener('mousedown', (ev) => { if (ev.target === $('modal')) closeDialog(); });
$('modalBox').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  if (!modalSubmit) return;
  $('modalOk').disabled = true;
  const err = await modalSubmit($('modalInput').value);
  $('modalOk').disabled = false;
  if (err) $('modalError').textContent = err; else closeDialog();
});
function renameDialog(e) {
  dialog({
    title: 'Rename', text: 'This changes the file name in Windows too.', value: e.title, ok: 'Rename',
    submit: async (v) => {
      if (!v.trim()) return 'Type a name.';
      const r = await call('rename', e.id, v);
      if (!r) return 'Couldn\'t rename it.';
      if (!r.ok) return r.error || null;
      upsert(r.entry);
      return null;
    },
  });
}
function deleteDialog(e) {
  dialog({
    title: 'Delete this file?', text: `"${e.name}" goes to the Recycle Bin and leaves the library.`,
    ok: 'Delete', danger: true,
    submit: async () => { const r = await remove(e, true); return r === true ? null : (r || 'Couldn\'t delete it.'); },
  });
}

// ------------------------------------------------------------ top bar
$('grab').addEventListener('submit', (ev) => { ev.preventDefault(); grab($('url').value); });
$('paste').onclick = async () => {
  let text = await call('clipboard');
  if (!text) { try { text = await navigator.clipboard.readText(); } catch (_) { text = ''; } }
  text = (text || '').trim();
  if (!text) { toast('The clipboard is empty.'); return; }
  $('url').value = text;
  grab(text);
};
$('changeFolder').onclick = async () => { const f = await call('choose_folder'); if (f) setFolder(f); };
$('openFolder').onclick = () => call('open_download_folder');
$('quality').addEventListener('change', () => call('set_quality', $('quality').value));

// ------------------------------------------------------------ themes
const THEMES = [
  ['midnight', 'Midnight', '#3b82f6'],
  ['dark', 'Dark', '#2a2a2a'],
  ['forest', 'Forest (animated)', '#7cb871'],
  ['violet', 'Violet', '#8b5cf6'],
  ['light', 'Light', '#e6ebf0'],
];
function applyTheme(name) {
  if (!THEMES.some((t) => t[0] === name)) name = 'midnight';
  document.documentElement.dataset.theme = name;
  try { localStorage.setItem('theme', name); } catch (_) { /* not needed */ }
  petals(name === 'forest');
}
$('themeBtn').addEventListener('click', (ev) => {
  ev.stopPropagation();
  const m = $('menu');
  if (!m.hidden) { closeMenu(); return; }
  m.replaceChildren();
  const now = document.documentElement.dataset.theme;
  for (const [key, label, color] of THEMES) {
    const b = el('button');
    b.type = 'button';
    b.setAttribute('role', 'menuitemradio');
    b.setAttribute('aria-checked', String(key === now));
    const sw = el('span', 'swatch');
    sw.style.background = color;
    b.append(sw, label);
    if (key === now) b.appendChild(icon('check', 'ic check'));
    b.onclick = () => { closeMenu(); applyTheme(key); call('set_theme', key); };
    m.appendChild(b);
  }
  placeMenu(m, $('themeBtn'));
  m.querySelector('[aria-checked="true"]').focus();
});

// Forest: soft petals drifting down behind the window's contents.
const petalState = { on: false, raf: 0, list: [], w: 0, h: 0, last: 0 };
function petals(on) {
  const c = $('petals');
  petalState.on = on;
  c.hidden = !on;
  cancelAnimationFrame(petalState.raf);
  if (!on) return;
  const ctx = c.getContext('2d');
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
  // Same look as Medusa's Forest: 30 petals, 3-8px, falling 0.3-0.9px a frame with a gentle sideways sway.
  const make = (anyY) => ({
    x: Math.random() * petalState.w, y: anyY ? Math.random() * petalState.h : -10 - Math.random() * 40,
    s: 3 + Math.random() * 5, rot: Math.random() * Math.PI * 2, spin: (Math.random() - 0.5) * 0.03,
    fall: 0.3 + Math.random() * 0.6, sway: Math.random() * Math.PI * 2, swaySpeed: 0.008 + Math.random() * 0.012,
    swayBy: 0.3 + Math.random() * 0.8,
  });
  const size = () => {
    const d = Math.min(devicePixelRatio || 1, 2);
    petalState.w = innerWidth; petalState.h = innerHeight;
    c.width = petalState.w * d; c.height = petalState.h * d;
    ctx.setTransform(d, 0, 0, d, 0, 0);
    if (!petalState.list.length) petalState.list = Array.from({ length: 30 }, () => make(true));
  };
  size();
  window.onresize = () => { if (petalState.on) { size(); if (still) frame(0); } };
  const frame = (t) => {
    const k = petalState.last ? Math.min(3, (t - petalState.last) / 16.7) : 1;
    petalState.last = t;
    ctx.clearRect(0, 0, petalState.w, petalState.h);
    ctx.fillStyle = '#a8d5a2';
    for (const p of petalState.list) {
      if (!still) {
        p.y += p.fall * k; p.rot += p.spin * k; p.sway += p.swaySpeed * k;
        p.x += Math.sin(p.sway) * p.swayBy * k;
        if (p.y > petalState.h + 15) Object.assign(p, make(false));
      }
      ctx.save();
      ctx.translate(p.x, p.y);
      ctx.rotate(p.rot);
      ctx.globalAlpha = 0.2;
      ctx.beginPath(); ctx.ellipse(-p.s * 0.2, 0, p.s * 0.6, p.s * 0.3, 0.3, 0, Math.PI * 2); ctx.fill();
      ctx.globalAlpha = 0.15;
      ctx.beginPath(); ctx.ellipse(p.s * 0.2, 0, p.s * 0.6, p.s * 0.3, -0.3, 0, Math.PI * 2); ctx.fill();
      ctx.restore();
    }
    if (!still && petalState.on) petalState.raf = requestAnimationFrame(frame);
  };
  petalState.last = 0;
  if (still) frame(0); else petalState.raf = requestAnimationFrame(frame);
}
try { applyTheme(localStorage.getItem('theme') || 'midnight'); } catch (_) { applyTheme('midnight'); }

function setFolder(f) { $('openFolder').textContent = f; $('openFolder').title = 'Open ' + f; }
$('filter').addEventListener('input', () => { state.filter = $('filter').value.trim().toLowerCase(); renderLibrary(); });

// ------------------------------------------------------------ activity log
async function loadLog() {
  const r = await call('recent_log');
  const pre = $('logText');
  pre.textContent = '';
  const frag = document.createDocumentFragment();
  for (const line of ((r && r.text) || '(empty)').split('\n')) {
    const cls = / (ERROR|CRITICAL) /.test(line) ? 'e' : / WARNING /.test(line) ? 'w' : '';
    const s = el('span', cls);
    s.textContent = line + '\n';
    frag.appendChild(s);
  }
  pre.appendChild(frag);
  pre.scrollTop = pre.scrollHeight;
}
function closeLog() { $('logModal').hidden = true; }
$('logBtn').addEventListener('click', () => { $('logModal').hidden = false; loadLog(); });
$('logClose').onclick = closeLog;
$('logRefresh').onclick = loadLog;
$('logFolder').onclick = () => call('open_log_folder');
$('logClear').onclick = async () => { await call('clear_log'); loadLog(); toast('Log cleared'); };
$('logExport').onclick = async () => {
  const r = await call('export_log');
  if (r && r.ok) toast('Saved ' + String(r.path || 'the log').split(/[\\/]/).pop());
};
$('logModal').addEventListener('mousedown', (ev) => { if (ev.target === $('logModal')) closeLog(); });

document.addEventListener('keydown', (ev) => {
  if (ev.key === 'Escape') {
    if (!$('logModal').hidden) closeLog();
    else if (!$('modal').hidden) closeDialog();
    else if (!$('menu').hidden) closeMenu();
  }
  // Ctrl+V anywhere outside a text box pastes the link and starts it
  if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === 'v' && !/INPUT|TEXTAREA/.test(document.activeElement.tagName) && $('modal').hidden) {
    ev.preventDefault();
    $('paste').click();
  }
  if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === 'f' && $('modal').hidden) {
    ev.preventDefault();
    $('filter').focus();
  }
});

// drag a link from a browser onto the window
let dragDepth = 0;
const isLink = (ev) => [...ev.dataTransfer.types].some((t) => t === 'text/uri-list' || t === 'text/plain');
document.addEventListener('dragenter', (ev) => { if (isLink(ev)) { dragDepth++; $('drop').hidden = false; } });
document.addEventListener('dragleave', () => { if (--dragDepth <= 0) { dragDepth = 0; $('drop').hidden = true; } });
document.addEventListener('dragover', (ev) => { if (isLink(ev)) ev.preventDefault(); });
document.addEventListener('drop', (ev) => {
  ev.preventDefault();
  dragDepth = 0;
  $('drop').hidden = true;
  const t = ev.dataTransfer.getData('text/uri-list') || ev.dataTransfer.getData('text/plain');
  if (t) grab(t.split('\n').filter((l) => !l.startsWith('#')).join(' '));
});

// ------------------------------------------------------------ backend events
window.onBackend = (ev) => {
  if (ev.type === 'job') { state.jobs.set(ev.job.id, ev.job); renderJob(ev.job); }
  else if (ev.type === 'job_done') removeJob(ev.id);
  else if (ev.type === 'added') upsert(ev.entry, true);
};

async function start() {
  const s = await call('state');
  if (!s) return;
  setFolder(s.folder);
  if (s.theme && s.theme !== document.documentElement.dataset.theme) applyTheme(s.theme);
  if (s.quality) $('quality').value = s.quality;
  state.library = s.library;
  renderLibrary();
  for (const j of s.jobs) { state.jobs.set(j.id, j); renderJob(j); }
  $('url').focus();
}
if (window.pywebview && window.pywebview.api && window.pywebview.api.state) start();
else window.addEventListener('pywebviewready', start, { once: true });
