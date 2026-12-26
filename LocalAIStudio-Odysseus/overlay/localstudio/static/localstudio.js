// Medusa AI Studio interface layer for Odysseus.
//  * hides features this build does not use
//  * Internet and Unfiltered switches and per-chat Personality & rules next to the chat box
//  * shows friendly model names on answers (the model is picked automatically)
//  * Claude-style artifacts: a card in the chat, a side panel with Preview / Code
import sessionModule from '/static/js/sessions.js';
// Same URL (query string included) as chat.js uses, so this is the same module instance.
import { COMMANDS, LEGACY_ALIASES } from '/static/js/slashCommands.js?v=20260921chatgptusage1';

import { initPhone } from '/lo/static/phone.js?v=2';
import { initRings } from './rings.js?v=1';
import { openViperVision } from './viper.js?v=10';
// Same URL (query string included) as the app's own files use, so this is the same module instance.
import themeModule from '/static/js/theme.js?v=20260911organsrain1';

import { openSnakeSettings, snakeSettings, setSnakeSetting, useSnakeSettings } from './snakes.js?v=8';
import { initTypingHelp, typingHelpOn, setTypingHelp } from './typing.js?v=3';

const HDR = { 'Content-Type': 'application/json', 'X-LocalStudio': '1' };
const ICON = {
  globe: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><path d="M2 12h20"/><path d="M12 2a15.3 15.3 0 0 1 4 10 15.3 15.3 0 0 1-4 10 15.3 15.3 0 0 1-4-10 15.3 15.3 0 0 1 4-10z"/></svg>',
  offline: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="12" r="10"/><path d="M4.9 4.9l14.2 14.2"/></svg>',
  persona: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><circle cx="12" cy="8" r="4"/><path d="M4 21v-1a6 6 0 0 1 6-6h4a6 6 0 0 1 6 6v1"/></svg>',
  box: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="3" width="18" height="18" rx="2"/><path d="M3 9h18"/><path d="M9 21V9"/></svg>',
  copy: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/></svg>',
  download: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><path d="M7 10l5 5 5-5"/><path d="M12 15V3"/></svg>',
  close: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M18 6 6 18M6 6l12 12"/></svg>',
  unlock: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 9.9-1"/></svg>',
  lock: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="3" y="11" width="18" height="11" rx="2"/><path d="M7 11V7a5 5 0 0 1 10 0v4"/></svg>',
  reload: '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M21 12a9 9 0 1 1-3-6.7L21 8"/><path d="M21 3v5h-5"/></svg>',
};

let state = { internet: false, unfiltered: false, unfiltered_installed: false, effort: 'low', labels: {} };

// No pop-up text bar: what used to flash at the bottom of the window is only logged.
function toast(msg) { try { console.info('Medusa:', msg); } catch (_) {} }

function currentSession() {
  try { return sessionModule.getCurrentSessionId?.() || ''; } catch (_) { return ''; }
}

// ------------------------------------------------------------------ hiding

// Slash commands for features this build does not have (email, notes, calendar, tasks,
// Cookbook, Compare, Deep Research, skills, shell, model setup, web search toggles...).
const REMOVED_COMMANDS = ['workspace', 'skills', 'reload-skills', 'rag', 'todo', 'event', 'setup', 'demo',
  'prompt', 'open', 'cookbook', 'email', 'notes', 'tasks', 'research', 'compare', 'mcp', 'model', 'models',
  'search', 'sh', 'note', 'ping', 'probe', 'gallery'];
const REMOVED_TOGGLES = ['web', 'bash', 'research', 'incognito'];
function pruneSlashCommands() {
  try {
    for (const k of Object.keys(COMMANDS)) {
      if (REMOVED_COMMANDS.includes(k) || k.startsWith('tour-')) delete COMMANDS[k];
    }
    // Chats are pinned, renamed and deleted only: no archive and no folders.
    for (const k of ['archive', 'unarchive', 'sort', 'folder', 'move']) delete (COMMANDS.chats?.subs || {})[k];
    const subs = COMMANDS.toggle?.subs || {};
    for (const k of REMOVED_TOGGLES) delete subs[k];
    for (const [k, v] of Object.entries(LEGACY_ALIASES)) {
      if (!COMMANDS[v.parent] || (v.parent === 'toggle' && REMOVED_TOGGLES.includes(v.sub))) delete LEGACY_ALIASES[k];
    }
  } catch (e) { console.warn('Medusa AI Studio: could not prune slash commands', e); }
}

// Shortcuts that would open removed features. The server clears them too; this covers
// anything loaded before that.
const REMOVED_KEYBINDS = ['open_calendar', 'open_compare', 'open_cookbook', 'open_research',
  'open_skills', 'open_notes', 'open_tasks', 'open_gallery', 'incognito'];
// "Nobody" mode (a chat that saves nothing) is gone. If it was left switched on, switch it off.
// ---- Demi Lab matches this window: report colours, font and snake settings when they change ----
// While Demi replies, the chat stays scrolled to the newest text, wherever it was scrolled to
// when the message was sent. Scrolling up yourself during a reply pauses that until the next one.
let following = false, followUntil = 0, followTimer = 0;
function chatScroller() {
  let e = document.getElementById('chat-history');
  for (; e && e !== document.body; e = e.parentElement) {
    const o = getComputedStyle(e).overflowY;
    if ((o === 'auto' || o === 'scroll') && e.scrollHeight > e.clientHeight + 1) return e;
  }
  return document.getElementById('chat-history');
}
function toBottom() {
  const sc = chatScroller();
  if (sc) sc.scrollTop = sc.scrollHeight;
}
function startFollowing() {
  following = true; followUntil = Date.now() + 4000; toBottom();
  if (followTimer) return;
  const btn = document.querySelector('.send-btn');
  let endedAt = 0;
  // The app sometimes moves the chat back up on its own while or just after a reply is written,
  // so the position is held at the bottom until shortly after the reply has ended.
  followTimer = setInterval(() => {
    const streaming = btn && btn.dataset.mode === 'streaming';
    if (following) toBottom();
    if (streaming || Date.now() < followUntil) { endedAt = 0; return; }
    if (!endedAt) endedAt = Date.now();
    if (!following || Date.now() - endedAt > 1500) { clearInterval(followTimer); followTimer = 0; following = false; }
  }, 100);
}
function followReplies() {
  const hist = document.getElementById('chat-history');
  if (!hist) return;
  new MutationObserver(() => { if (following) requestAnimationFrame(() => { if (following) toBottom(); }); })
    .observe(hist, { childList: true, subtree: true, characterData: true });
  // You scrolling up during a reply means "let me read": stop following for this reply.
  const pause = () => { following = false; };
  hist.addEventListener('wheel', (e) => { if (e.deltaY < 0) pause(); }, { passive: true });
  let ty = null;
  hist.addEventListener('touchstart', (e) => { ty = e.touches[0] ? e.touches[0].clientY : null; }, { passive: true });
  hist.addEventListener('touchmove', (e) => { const y = e.touches[0] ? e.touches[0].clientY : null; if (ty !== null && y !== null && y - ty > 12) pause(); }, { passive: true });
  window.addEventListener('keydown', (e) => { if (e.key === 'PageUp' || e.key === 'ArrowUp' || e.key === 'Home') pause(); }, true);
}

// The button in the message box is a Send button, and a Stop button while Demi is replying.
// It used to turn into a "+" that started a new chat whenever the box was empty in a chat.
const SEND_ICON = '<svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round"><path d="M12 19V5M5 12l7-7 7 7"/></svg>';
function sendButtonOnly() {
  const btn = document.querySelector('.send-btn');
  if (!btn) return;
  const fix = () => {
    if (btn.dataset.mode !== 'newchat') return;
    btn.dataset.mode = 'idle';
    btn.innerHTML = SEND_ICON;
    btn.title = 'Send message';
    btn.classList.remove('newchat-expanded');
  };
  new MutationObserver(fix).observe(btn, { attributes: true, attributeFilter: ['data-mode'], childList: true });
  fix();
}

let lastLook = '';
// On a phone the snakes follow the PC's window (same size, speed, tongue and so on) instead of
// this browser's own saved settings, and the phone does not report a look of its own.
let onPhone = false;
async function followPcSnakes() {
  try {
    const r = await fetch('/lo/api/look', { cache: 'no-store' });
    if (!r.ok) return;
    const j = await r.json();
    onPhone = !!j.phone;
    if (!onPhone || !j.snakes || !Object.keys(j.snakes).length) return;
    const mine = snakeSettings();
    useSnakeSettings({ ...j.snakes, on: mine.on, hideLeaves: mine.hideLeaves });
  } catch (_) {}
}
// The same look in Medusa's own window and in a browser tab on this PC. Each browser keeps its
// look for itself, so the few look settings are shared through Medusa: a change made in one is
// sent there, and the other picks it up when it is opened or looked at again.
const SEEN_KEY = 'ls-shared-look-seen';
let lookNames = [], lookSent = '';
const IS_EDGE = /Edg\//.test(navigator.userAgent);
function lookNow() {
  const keys = {};
  for (const k of lookNames) { const v = localStorage.getItem(k); if (typeof v === 'string') keys[k] = v; }
  return keys;
}
async function sendSharedLook() {
  const keys = lookNow(), text = JSON.stringify(keys);
  if (text === lookSent) return;
  // Until Medusa's own window has shared its look once, a browser tab does not put its look in its place.
  if (!IS_EDGE && !(parseInt(localStorage.getItem(SEEN_KEY) || '0', 10) > 0)) {
    try { const j = await (await fetch('/lo/api/shared-look', { cache: 'no-store' })).json(); if (!j.v) return; } catch (_) { return; }
  }
  lookSent = text;
  try {
    const j = await (await fetch('/lo/api/shared-look', { method: 'POST', headers: HDR, body: JSON.stringify({ keys }) })).json();
    if (j && j.v) localStorage.setItem(SEEN_KEY, String(j.v));
  } catch (_) { lookSent = ''; }
}
async function takeSharedLook() {
  if (document.hidden) return;
  try {
    if (JSON.stringify(lookNow()) !== lookSent) return;          // a change of this window's own is on its way
    const j = await (await fetch('/lo/api/shared-look', { cache: 'no-store' })).json();
    const seen = parseInt(localStorage.getItem(SEEN_KEY) || '0', 10) || 0;
    if (!j.v || j.v <= seen) return;
    const btn = document.querySelector('.send-btn');
    if (btn && btn.dataset.mode === 'streaming') return;        // not in the middle of a reply
    for (const k of lookNames) { if (typeof j.keys[k] === 'string') localStorage.setItem(k, j.keys[k]); else localStorage.removeItem(k); }
    localStorage.setItem(SEEN_KEY, String(j.v));
    location.reload();
  } catch (_) {}
}
function sharedLook() {
  const start = window.__lsSharedLook;
  if (!start || !start.names.length || onPhone) return;
  lookNames = start.names;
  lookSent = JSON.stringify(lookNow());
  // Nothing shared yet: Medusa's own window (Edge) is the one whose look counts.
  if (!start.v && IS_EDGE) { lookSent = ''; sendSharedLook(); }
  setInterval(sendSharedLook, 2000);
  window.addEventListener('focus', takeSharedLook);
  document.addEventListener('visibilitychange', takeSharedLook);
}

function shareLook() {
  if (onPhone) return;
  try {
    const cs = getComputedStyle(document.documentElement), vars = {};
    for (const n of ['--bg', '--fg', '--panel', '--border', '--red', '--bg-effect-color', '--accent', '--model-name-color']) {
      const v = cs.getPropertyValue(n).trim(); if (v) vars[n] = v;
    }
    const look = JSON.stringify({ vars, font: getComputedStyle(document.body).fontFamily || '', snakes: { ...snakeSettings(), on: document.body.classList.contains('bg-pattern-snakes'), hideLeaves: true } });
    if (look === lastLook) return;
    lastLook = look;
    fetch('/lo/api/look', { method: 'POST', headers: HDR, body: look }).catch(() => { lastLook = ''; });
  } catch (_) {}
}

// ---- Diagnostic log: what this window saw (script errors, failed requests, clicks) -------------
const diagQueue = [];
let diagTimer = null;
function diagNote(kind, text) {
  try {
    diagQueue.push({ kind, text: String(text).slice(0, 6000) });
    if (diagQueue.length > 200) diagQueue.splice(0, diagQueue.length - 200);
    if (!diagTimer) diagTimer = setTimeout(flushDiag, 1500);
  } catch (_) {}
}
function flushDiag() {
  clearTimeout(diagTimer); diagTimer = null;
  if (!diagQueue.length) return;
  const entries = diagQueue.splice(0, 60);
  try { fetch('/lo/api/diag/client', { method: 'POST', headers: HDR, body: JSON.stringify({ entries }), keepalive: true }).catch(() => {}); } catch (_) {}
}
async function copyText(text) {
  try { await navigator.clipboard.writeText(text); return; } catch (_) {}
  const ta = document.createElement('textarea');
  ta.value = text; ta.style.cssText = 'position:fixed;left:-9999px;top:0';
  document.body.appendChild(ta); ta.select();
  const ok = document.execCommand('copy'); ta.remove();
  if (!ok) throw new Error('clipboard refused');
}
function watchForDiagnostics() {
  const say = (x) => { try { return x instanceof Error ? (x.stack || x.message) : typeof x === 'string' ? x : JSON.stringify(x); } catch (_) { return String(x); } };
  window.addEventListener('error', (e) => diagNote('error', (e.message || 'error') + ' at ' + (e.filename || '?') + ':' + e.lineno + ' ' + say(e.error || '')));
  window.addEventListener('unhandledrejection', (e) => diagNote('error', 'unhandled: ' + say(e.reason)));
  for (const level of ['error', 'warn']) {
    const real = console[level].bind(console);
    console[level] = (...args) => { diagNote(level, args.map(say).join(' ')); real(...args); };
  }
  const realFetch = window.fetch.bind(window);
  window.fetch = async (input, init) => {
    const url = typeof input === 'string' ? input : (input && input.url) || '';
    const t0 = performance.now();
    try {
      const r = await realFetch(input, init);
      if (!r.ok && !url.includes('/lo/api/diag')) diagNote('request', (init && init.method || 'GET') + ' ' + url + ' -> ' + r.status + ' in ' + Math.round(performance.now() - t0) + ' ms');
      return r;
    } catch (err) {
      if (!url.includes('/lo/api/diag')) diagNote('request', (init && init.method || 'GET') + ' ' + url + ' FAILED after ' + Math.round(performance.now() - t0) + ' ms: ' + say(err));
      throw err;
    }
  };
  document.addEventListener('click', (e) => {
    const b = e.target.closest && e.target.closest('button, a, [role="button"], .settings-nav-item');
    if (b) diagNote('click', (b.id ? '#' + b.id + ' ' : '') + (b.title || b.getAttribute('aria-label') || b.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 80));
  }, true);
  // Anything the chat shows as a failure (timeouts, "Agent stopped", engine errors).
  const hist = document.getElementById('chat-history');
  if (hist) new MutationObserver((muts) => {
    for (const m of muts) for (const n of m.addedNodes) {
      const t = n.nodeType === 1 ? n.textContent || '' : '';
      if (t && /Agent stopped|request failed|No reply after|timed out|went wrong|stopped answering/i.test(t)) diagNote('shown-failure', t.trim().slice(0, 600));
    }
  }).observe(hist, { childList: true, subtree: true });
  window.addEventListener('pagehide', flushDiag);
  diagNote('note', 'window opened ' + innerWidth + 'x' + innerHeight + ' ' + navigator.userAgent);
}

// Snakes are one of the theme's backgrounds: Theme > Customize > Background > Snakes.
function snakesInTheme() {
  const sel = document.getElementById('theme-bg-pattern-select');
  if (!sel) return;
  if (!sel.querySelector('option[value="snakes"]')) sel.insertAdjacentHTML('beforeend', '<option value="snakes">Snakes</option>');
  // Carry over the old "Show snakes" switch once.
  if (snakeSettings().on) {
    setSnakeSetting('on', false);
    if (sel.value !== 'snakes') { sel.value = 'snakes'; sel.dispatchEvent(new Event('change', { bubbles: true })); }
  }
  let btn = document.getElementById('ls-snake-settings-btn');
  if (!btn) {
    btn = document.createElement('button');
    btn.type = 'button'; btn.id = 'ls-snake-settings-btn'; btn.className = 'theme-fd-select';
    btn.textContent = 'Snake settings…';
    btn.title = 'How many, size, speed, wiggle, fading, tongue and colour';
    btn.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); openSnakeSettings(); });
    sel.closest('.theme-fd-row')?.after(btn);
  }
  const show = () => {
    // The theme only clears the backgrounds it knows, so leaving Snakes is cleared here.
    const cl = document.body.classList;
    if (cl.contains('bg-pattern-snakes') && ([...cl].some((c) => c.startsWith('bg-pattern-') && c !== 'bg-pattern-snakes') || sel.value !== 'snakes')) cl.remove('bg-pattern-snakes');
    const on = document.body.classList.contains('bg-pattern-snakes');
    btn.style.display = on ? '' : 'none';
    // The leaf sliders (amount, size, speed) do nothing for snakes: they have their own window.
    for (const id of ['theme-bg-intensity-group', 'theme-bg-size-group', 'theme-bg-speed-group']) {
      const g = document.getElementById(id); if (g && on) g.style.display = 'none';
    }
  };
  show();
  sel.addEventListener('change', () => setTimeout(show, 0));
  new MutationObserver(show).observe(document.body, { attributes: true, attributeFilter: ['class'] });
}

// Settings closes completely with its X or a click anywhere outside it (it has no minimize).
function settingsClosesOutside() {
  document.addEventListener('mousedown', (e) => {
    const modal = document.getElementById('settings-modal');
    if (!modal || modal.classList.contains('hidden')) return;
    const box = modal.querySelector('.settings-modal-content, .modal-content') || modal;
    const t = e.target;
    if (!(t instanceof Element) || box.contains(t)) return;
    // Another window, menu or pop-up opened from Settings is not "outside".
    if (t !== modal && t.closest('.modal, [role="dialog"], [role="menu"], [role="listbox"], .dropdown-menu, .context-menu, #ls-snakes-panel')) return;
    modal.querySelector('.close-btn')?.click();
  }, true);
}

// Appearance switches that were removed: make sure none is left switched on from before.
function clearRemovedAppearance() {
  try {
    const vis = JSON.parse(localStorage.getItem('odysseus-ui-visibility') || '{}') || {};
    if (vis['text-emojis']) { vis['text-emojis'] = false; localStorage.setItem('odysseus-ui-visibility', JSON.stringify(vis)); }
    document.body.classList.remove('text-emojis');
    if (localStorage.getItem('odysseus-sensitive-blur') === 'on') {
      localStorage.setItem('odysseus-sensitive-blur', 'off');
      window.dispatchEvent(new CustomEvent('odysseus-sensitive-blur-change', { detail: { enabled: false, on: false } }));
    }
  } catch (_) {}
}

function removeNobodyMode() {
  try { localStorage.removeItem('odysseus-incognito'); sessionStorage.removeItem('ody-incognito-sessions'); } catch (_) {}
  const chk = document.getElementById('incognito-toggle');
  if (chk && chk.checked) { chk.checked = false; chk.dispatchEvent(new Event('change', { bubbles: true })); }
  document.getElementById('incognito-btn')?.remove();
  document.getElementById('incognito-indicator')?.remove();
  document.body.classList.remove('incognito', 'incognito-mode');
}

function clearRemovedKeybinds() {
  // No keyboard shortcuts in Medusa, apart from Escape (stop a reply, close a window).
  const kb = window._odysseusKeybinds;
  if (kb) Object.keys(kb).forEach((k) => { if (k !== 'cancel') kb[k] = ''; });
  document.querySelectorAll('.shortcut-row').forEach((row) => {
    if (REMOVED_KEYBINDS.includes(row.dataset.action)) row.classList.add('ls-hidden-row');
  });
}

// Viper Vision: the screen is in viper.js (layouts and menus only so far; its tools come later).
// ------------------------------------------------------------------ theme undo
// Theme > Customize gets an Undo button. Every change made in the Theme window (a colour, a
// slider, the background effect, picking another theme, Reset to Default) is one step back.
const THEME_KEY = 'odysseus-theme';
const themeUndo = { stack: [], current: null, lastPushAt: 0, lastControl: null, busy: false };
function themeNow() { try { return localStorage.getItem(THEME_KEY) || ''; } catch (_) { return ''; } }
function refreshThemeUndoBtn() {
  const b = document.getElementById('ls-theme-undo');
  if (b) { b.disabled = themeUndo.stack.length === 0; b.textContent = themeUndo.stack.length ? 'Undo (' + themeUndo.stack.length + ')' : 'Undo'; }
}
function noteThemeChange(control) {
  if (themeUndo.busy) return;
  const now = themeNow();
  if (themeUndo.current === null) { themeUndo.current = now; return; }
  if (now === themeUndo.current) return;
  // Dragging one slider or colour picker is a single step, not one per pixel.
  const t = Date.now();
  const sameDrag = control && control === themeUndo.lastControl && t - themeUndo.lastPushAt < 1200;
  if (!sameDrag) { themeUndo.stack.push(themeUndo.current); if (themeUndo.stack.length > 50) themeUndo.stack.shift(); }
  themeUndo.lastControl = control || null; themeUndo.lastPushAt = t;
  themeUndo.current = now;
  refreshThemeUndoBtn();
}
function undoThemeChange() {
  if (!themeUndo.stack.length) return;
  const prev = themeUndo.stack.pop();
  themeUndo.busy = true;
  try {
    let obj = null;
    try { obj = prev ? JSON.parse(prev) : null; } catch (_) { obj = null; }
    if (obj && obj.colors) {
      themeModule.save(obj.name, obj.colors, obj);
      themeModule.applyColors(obj.colors);
      themeModule.applyFontDensity(obj.font, obj.density);
      themeModule.applyBgEffectColor(obj.bgEffectColor || '');
      themeModule.applyBgEffectIntensity(obj.bgEffectIntensity);
      themeModule.applyBgEffectSize(obj.bgEffectSize);
      themeModule.applyBgEffectSpeed(obj.bgEffectSpeed);
      themeModule.applyFrostedGlass(!!obj.frosted);
      themeModule.applyBgPattern(obj.bgPattern || 'none');
    } else {
      try { localStorage.removeItem(THEME_KEY); } catch (_) {}
    }
    themeModule.initThemeUI();   // puts the pickers and sliders back to match
  } catch (e) { console.warn('Theme undo failed:', e); }
  themeUndo.current = themeNow();
  themeUndo.lastControl = null;
  themeUndo.busy = false;
  ensureThemeUndoBtn();
  refreshThemeUndoBtn();
}
function ensureThemeUndoBtn() {
  const reset = document.getElementById('theme-reset-btn');
  if (!reset || document.getElementById('ls-theme-undo')) return;
  const b = document.createElement('button');
  b.type = 'button'; b.id = 'ls-theme-undo'; b.title = 'Take back the last change you made here';
  b.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); undoThemeChange(); });
  reset.before(b);
  refreshThemeUndoBtn();
}
function watchThemeChanges() {
  themeUndo.current = themeNow();
  const onAct = (e) => {
    if (!e.target.closest || !e.target.closest('#theme-popup') || e.target.closest('#ls-theme-undo')) return;
    const c = e.target.closest('input, select, button, [data-theme], .theme-card, .theme-swatch') || e.target;
    setTimeout(() => noteThemeChange(c), 120);
    setTimeout(() => noteThemeChange(c), 600);
  };
  ['input', 'change', 'click'].forEach((t) => document.addEventListener(t, onAct, true));
}

// ------------------------------------------------------------------ rename from the title
// Click the chat's title at the top to rename it: the title fades to a ghost inside a text box,
// typing replaces it, Enter saves, clicking away (or Esc) cancels.
function startTitleEdit() {
  const meta = document.getElementById('current-meta');
  const sid = sessionModule.getCurrentSessionId && sessionModule.getCurrentSessionId();
  if (!meta || !sid || document.getElementById('ls-title-input')) return;
  const sess = (sessionModule.getSessions() || []).find((x) => x.id === sid);
  if (!sess) return;
  const old = sess.name || meta.textContent || '';
  const input = document.createElement('input');
  input.type = 'text'; input.id = 'ls-title-input'; input.maxLength = 120;
  input.placeholder = old; input.setAttribute('aria-label', 'Chat name');
  input.style.width = Math.max(180, Math.min(520, meta.getBoundingClientRect().width + 40)) + 'px';
  meta.classList.add('ls-title-editing');
  meta.after(input);
  input.focus();
  let done = false;
  const finish = () => { if (done) return; done = true; input.remove(); meta.classList.remove('ls-title-editing'); };
  input.addEventListener('input', () => { if (!input.value) input.classList.add('ls-title-cleared'); });
  input.addEventListener('blur', finish);
  input.addEventListener('click', (e) => e.stopPropagation());
  input.addEventListener('keydown', async (e) => {
    e.stopPropagation();
    if (e.key === 'Escape') { e.preventDefault(); finish(); return; }
    if (e.key !== 'Enter') return;
    e.preventDefault();
    const name = input.value.trim();
    if (!name || name === old) { finish(); return; }
    try {
      const fd = new FormData(); fd.append('name', name);
      const r = await fetch('/api/session/' + encodeURIComponent(sid), { method: 'PATCH', body: fd });
      if (!r.ok) throw new Error('HTTP ' + r.status);
      sess.name = name;
      meta.textContent = name;
      sessionModule.renderSessionList();
    } catch (err) { toast('Could not rename the chat'); }
    finish();
  });
}
function watchTitleClicks() {
  document.addEventListener('click', (e) => {
    if (!e.target.closest || !e.target.closest('#current-meta')) return;
    e.preventDefault(); e.stopPropagation();
    startTitleEdit();
  }, true);
}


function hideUnused() {
  ensureThemeUndoBtn();
  // Side menu in the order New Chat, Search, tools, then the chat list (Pinned / Recents), always open.
  const chatsSec = document.getElementById('sessions-section');
  const toolsSec = document.getElementById('tools-section');
  if (chatsSec && toolsSec) {
    if (toolsSec.nextElementSibling !== chatsSec) toolsSec.after(chatsSec);
    if (chatsSec.classList.contains('collapsed')) chatsSec.classList.remove('collapsed');
    if (toolsSec.classList.contains('collapsed')) toolsSec.classList.remove('collapsed');
  }
  document.querySelectorAll('.section-title, .section-header-flex span').forEach((el) => {
    const t = (el.textContent || '').trim();
    if (/^(Email|Notes|Tasks|Calendar)$/i.test(t)) el.closest('.section')?.classList.add('ls-hidden-section');
  });
  clearRemovedKeybinds();
  document.querySelectorAll('.vis-label').forEach((l) => {
    const t = l.firstChild;
    if (t && t.nodeType === 3 && t.textContent.trim() === 'Odysseus') t.textContent = 'Medusa AI Studio ';
  });
  const meta = document.getElementById('current-meta');
  if (meta && meta.textContent === 'Odysseus Chat') meta.textContent = 'Medusa AI Studio';
  const titleEl = document.querySelector('title');
  if (titleEl && !/Medusa AI Studio/.test(titleEl.textContent)) titleEl.textContent = 'Medusa AI Studio';
  // Theme lives in Settings now: a "Theme" entry in the Settings list opens the Theme window.
  const appearanceTab = document.querySelector('.settings-nav-item[data-settings-tab="appearance"]');
  if (appearanceTab && !document.getElementById('ls-settings-theme')) {
    const themeTab = document.createElement('button');
    themeTab.type = 'button';
    themeTab.id = 'ls-settings-theme';
    themeTab.className = 'settings-nav-item';
    themeTab.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="12" cy="12" r="9"/><path d="M12 3a4.5 4.5 0 0 0 0 9 4.5 4.5 0 0 1 0 9"/></svg><span>Theme</span>';
    themeTab.addEventListener('click', (e) => {
      e.preventDefault(); e.stopPropagation();
      document.querySelector('.modal:not(.hidden) .settings-nav-item')?.closest('.modal')?.querySelector('.close-btn')?.click();
      setTimeout(() => document.getElementById('tool-theme-btn')?.click(), 60);
    });
    appearanceTab.after(themeTab);
  }
  const themeNav = document.getElementById('ls-settings-theme');
  if (themeNav && !document.getElementById('ls-settings-typing')) {
    // Typing help in the message box: auto-capitals and spelling fixes, on or off.
    const typeTab = document.createElement('button');
    typeTab.type = 'button';
    typeTab.id = 'ls-settings-typing';
    typeTab.className = 'settings-nav-item';
    const label = () => { typeTab.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="M4 7V5h16v2M9 19h6M12 5v14"/></svg> Auto-correct: ' + (typingHelpOn() ? 'On' : 'Off'); };
    typeTab.title = 'Capitalise the first letter of sentences and fix common misspellings as you type in the message box';
    label();
    typeTab.addEventListener('click', (e) => { e.preventDefault(); e.stopPropagation(); setTypingHelp(!typingHelpOn()); label(); });
    themeNav.after(typeTab);
    // Diagnostic log: one click copies it to the clipboard and empties it.
    const diagTab = document.createElement('button');
    diagTab.type = 'button';
    diagTab.id = 'ls-settings-diag';
    diagTab.className = 'settings-nav-item';
    const diagIcon = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><rect x="8" y="3" width="8" height="4" rx="1"/><path d="M8 5H6a2 2 0 0 0-2 2v12a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V7a2 2 0 0 0-2-2h-2M8 12h8M8 16h5"/></svg> ';
    const diagLabel = (t) => { diagTab.innerHTML = diagIcon + t; };
    diagTab.title = 'Copies the detailed troubleshooting log to the clipboard, then empties it. The log stays on this PC until you paste it somewhere. It includes your recent messages and file names.';
    diagLabel('Copy diagnostic log');
    diagTab.addEventListener('click', async (e) => {
      e.preventDefault(); e.stopPropagation();
      diagLabel('Copying...');
      try {
        flushDiag();
        const r = await fetch('/lo/api/diag/copy', { method: 'POST', headers: HDR, body: JSON.stringify({ clear: false }) });
        const d = await r.json();
        await copyText(d.text);
        await fetch('/lo/api/diag/copy', { method: 'POST', headers: HDR, body: JSON.stringify({ clear: true }) });   // emptied only once the copy worked
        diagLabel('Copied (' + Math.max(1, Math.round(d.characters / 1000)) + 'k characters), log cleared');
      } catch (err) {
        diagLabel('Copy failed, log kept');
        diagNote('error', 'diagnostic copy failed: ' + err);
      }
      setTimeout(() => diagLabel('Copy diagnostic log'), 6000);
    });
    typeTab.after(diagTab);
  }
  // Settings used to open on the hidden "Add Models" page. Open on Appearance instead.
  const activeTab = document.querySelector('.settings-nav-item.active');
  if (activeTab && appearanceTab && appearanceTab.getBoundingClientRect().width > 0
      && activeTab.getBoundingClientRect().width === 0) appearanceTab.click();
  document.querySelectorAll('.settings-sidebar-content > *:not(.settings-nav-item)').forEach((el) => {
    if (!el.querySelector('.settings-nav-item')) el.classList.add('ls-hidden-row');
  });
  // Gallery is gone. In its place: Viper Vision, a page that is still to be built.
  const galleryItem = document.getElementById('tool-gallery-btn');
  if (galleryItem && !document.getElementById('ls-viper-btn')) {
    const viper = document.createElement('div');
    viper.className = 'list-item';
    viper.id = 'ls-viper-btn';
    viper.title = 'Viper Vision';
    // A framed picture (two mountains and a sun), drawn in the menu's icon colour like its neighbours.
    viper.innerHTML = '<svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round" style="flex-shrink:0;opacity:0.6;" aria-hidden="true"><rect x="3" y="3" width="18" height="18" rx="4"/><circle cx="15.8" cy="8.4" r="1.9" fill="currentColor" stroke="none"/><path d="M5.2 18.8V15l4-5.2 1.9 2.3 1-.9 2.1 3 1.9-2.4 2.7 3.4v3.6z" fill="currentColor" stroke="none"/></svg><span class="grow">Viper Vision</span>';
    viper.addEventListener('click', openViperVision);
    galleryItem.after(viper);
  }
  document.querySelectorAll('.vis-label').forEach((l) => {
    if ((l.firstChild?.textContent || '').trim() === 'Gallery') (l.closest('.vis-row') || l).classList.add('ls-hidden-row');
  });
  // Rows for things this build does not have.
  document.querySelectorAll('.vis-label').forEach((l) => {
    if ((l.firstChild?.textContent || '').trim() === 'Theme') (l.closest('.vis-row, .admin-toggle-row, label, li') || l).classList.add('ls-hidden-row');
  });
  document.querySelectorAll('#doclib-modal button, #doclib-modal [role="tab"]').forEach((t) => {
    if ((t.textContent || '').trim() === 'Research') t.classList.add('ls-hidden-row');
  });
  // A few built-in messages still label the assistant with the old name.
  document.querySelectorAll('.role').forEach((r) => {
    if (r.textContent === 'Odysseus') r.textContent = 'Demi';
  });
}

// ------------------------------------------------------------------ Medusa branding

const BRAND_ICON = '/lo/static/brand/medusa-small.svg';
const BRAND_TOUCH = '/lo/static/brand/tile-192.png';

// The theme code repaints the favicon in the accent colour on every theme
// change; put the Medusa icon back each time.
function pinBrandIcon() {
  const icon = document.querySelector("link[rel='icon']");
  if (icon && !icon.href.endsWith(BRAND_ICON)) { icon.type = 'image/svg+xml'; icon.href = BRAND_ICON; }
  const apple = document.querySelector("link[rel='apple-touch-icon']");
  if (apple && !apple.href.endsWith(BRAND_TOUCH)) apple.href = BRAND_TOUCH;
}

// The logo is white on dark themes and near-black on light ones.
function setBrandInk() {
  const bg = getComputedStyle(document.body).backgroundColor || '';
  const m = bg.match(/[\d.]+/g);
  if (!m || m.length < 3) return;
  const lum = (0.2126 * m[0] + 0.7152 * m[1] + 0.0722 * m[2]) / 255;
  document.documentElement.style.setProperty('--ms-ink', lum > 0.55 ? '#111114' : '#fafafa');
}

function watchBrand() {
  pinBrandIcon();
  setBrandInk();
  new MutationObserver(pinBrandIcon).observe(document.head, { subtree: true, childList: true, attributes: true, attributeFilter: ['href'] });
  new MutationObserver(() => requestAnimationFrame(setBrandInk))
    .observe(document.documentElement, { attributes: true, attributeFilter: ['class', 'data-theme'] });
  setInterval(setBrandInk, 2000);
  // The composer resets its hint text on resize; keep it addressed to Demi.
  const ta = document.getElementById('message');
  const fixHint = () => {
    const ph = ta.getAttribute('placeholder') || '';
    if (ph.includes('Odysseus')) ta.setAttribute('placeholder', ph.replace('Odysseus', 'Demi'));
  };
  if (ta) {
    fixHint();
    new MutationObserver(fixHint).observe(ta, { attributes: true, attributeFilter: ['placeholder'] });
  }
}

// ------------------------------------------------------------------ composer buttons

function renderInternetBtn(btn) {
  btn.classList.toggle('ls-on', !!state.internet);
  btn.innerHTML = (state.internet ? ICON.globe : ICON.offline) +
    `<span>${state.internet ? 'Internet on' : 'Offline'}</span>`;
  btn.title = state.internet
    ? 'Internet is ON: the assistant may ask a separate web helper short, general questions. Your files, memory and chats never go to it. Click to go offline.'
    : 'Offline: the assistant cannot reach the internet at all. Click to allow web lookups.';
  btn.setAttribute('aria-pressed', state.internet ? 'true' : 'false');
}

async function setInternet(on, btn) {
  try {
    const r = await fetch('/lo/api/internet', { method: 'POST', headers: HDR, body: JSON.stringify({ on }) });
    if (!r.ok) throw new Error(r.status);
    state.internet = !!(await r.json()).internet;
    renderInternetBtn(btn);
    toast(state.internet ? 'Internet on: web lookups go through the isolated helper' : 'Offline: no internet access');
  } catch (e) { toast('Could not change the Internet setting'); }
}

function renderUnfilteredBtn(btn) {
  if (!btn) { renderUnderBar(); return; }
  const on = !!state.unfiltered;
  btn.classList.toggle('ls-unf-on', on);
  btn.classList.toggle('ls-unf-missing', !state.unfiltered_installed);
  btn.innerHTML = (on ? ICON.unlock : ICON.lock) + `<span>${on ? 'Unfiltered' : 'Filtered'}</span>`;
  btn.title = !state.unfiltered_installed
    ? 'Unfiltered model not installed. Run INSTALL.bat again and say Yes to the optional Unfiltered model (about 22 GB).'
    : on
      ? 'Unfiltered is ON: text chats use the uncensored build of the chat model. Pictures still use Gemma, and the web helper always uses the normal model. Click to go back to the normal model.'
      : 'Filtered: text chats use the normal chat model. Click to switch text chats to the uncensored build.';
  btn.setAttribute('aria-pressed', on ? 'true' : 'false');
}

async function setUnfiltered(on, btn) {
  try {
    const r = await fetch('/lo/api/unfiltered', { method: 'POST', headers: HDR, body: JSON.stringify({ on }) });
    if (r.status === 409) {
      state.unfiltered_installed = false; renderUnfilteredBtn(btn);
      toast('The Unfiltered model is not installed. Run INSTALL.bat again to add it.');
      return;
    }
    if (!r.ok) throw new Error(r.status);
    const j = await r.json();
    state.unfiltered = !!j.unfiltered; state.unfiltered_installed = !!j.unfiltered_installed;
    try { Object.assign(state.labels, (await (await fetch('/lo/api/state')).json()).labels || {}); } catch (_) {}
    renderUnfilteredBtn(btn);
    toast(state.unfiltered ? 'Unfiltered on: text chats use the uncensored model' : 'Filtered: back to the normal chat model');
  } catch (e) { toast('Could not change the Unfiltered setting'); }
}

// A persona chosen on the home screen, before the chat exists. It is saved to the chat the moment
// the first message is sent (see the request hook below), and dropped if another chat is opened.
let pendingPersona = null, pendingSeenAt = 0;
async function openPersona() {
  const sid = currentSession();
  let cur = { personality: '', rules: '' };
  if (sid) { try { cur = await (await fetch(`/lo/api/persona/${encodeURIComponent(sid)}`)).json(); } catch (_) {} }
  else if (pendingPersona) cur = pendingPersona;
  const back = document.createElement('div');
  back.className = 'ls-modal-back';
  back.innerHTML = `<div class="ls-modal" role="dialog" aria-modal="true" aria-label="Personality and rules for this chat">
    <h3>Personality &amp; rules for this chat</h3>
    <p class="ls-sub">Only this chat uses these. Leave both empty to go back to the normal assistant.</p>
    <label for="ls-pers">Personality</label>
    <textarea id="ls-pers" placeholder="e.g. A patient teacher who explains things simply and uses examples."></textarea>
    <label for="ls-rules">Hard rules (always followed)</label>
    <textarea id="ls-rules" placeholder="e.g. Answer in under 100 words. Never use bullet points. Always reply in Spanish."></textarea>
    <div class="ls-row"><button class="ls-btn" data-x="clear">Clear</button><button class="ls-btn" data-x="cancel">Cancel</button><button class="ls-btn ls-primary" data-x="save">Save</button></div>
  </div>`;
  document.body.appendChild(back);
  const pers = back.querySelector('#ls-pers'), rules = back.querySelector('#ls-rules');
  pers.value = cur.personality || ''; rules.value = cur.rules || '';
  pers.focus();
  const close = () => back.remove();
  back.addEventListener('click', async (e) => {
    const x = e.target.closest('[data-x]')?.dataset.x;
    if (e.target === back || x === 'cancel') return close();
    if (x === 'clear') { pers.value = ''; rules.value = ''; return; }
    if (x === 'save' && !sid) {
      const p = { personality: pers.value.trim(), rules: rules.value.trim() };
      pendingPersona = (p.personality || p.rules) ? p : null; pendingSeenAt = 0;
      close(); refreshPersonaBtn(true); return;
    }
    if (x === 'save') {
      try {
        const r = await fetch(`/lo/api/persona/${encodeURIComponent(sid)}`, { method: 'POST', headers: HDR,
          body: JSON.stringify({ personality: pers.value, rules: rules.value }) });
        if (!r.ok) throw new Error(r.status);
        close(); refreshPersonaBtn(true); toast('Saved for this chat');
      } catch (_) { toast('Could not save'); }
    }
  });
  back.addEventListener('keydown', (e) => { if (e.key === 'Escape') close(); });
}

let personaSid = null;
async function refreshPersonaBtn(force) {
  const btn = document.getElementById('ls-persona-btn');
  const sid = currentSession();
  if (pendingPersona && sid) {
    // A chat appeared while a persona was waiting. The first message normally claims it within a
    // moment; if nothing does, an existing chat was opened instead, so the waiting persona is dropped.
    if (!pendingSeenAt) pendingSeenAt = Date.now();
    else if (Date.now() - pendingSeenAt > 3000) { pendingPersona = null; pendingSeenAt = 0; force = true; }
  }
  if (!btn || (!force && sid === personaSid && !(pendingPersona && !sid))) return;
  personaSid = sid;
  let set = !sid && !!pendingPersona;
  if (sid) {
    try { const p = await (await fetch(`/lo/api/persona/${encodeURIComponent(sid)}`)).json(); set = !!(p.personality || p.rules); } catch (_) {}
  }
  btn.classList.toggle('ls-persona-set', set);
  btn.querySelector('span').textContent = set ? 'Persona set' : 'Persona';
}

// The message box, laid out like a plain chat app: [+] text [send] in the box; under it the
// Internet switch and Persona on the left, and the model, effort and usage on the right.
const EFFORT_NAMES = { off: 'Off', low: 'Low', medium: 'Medium', high: 'High' };
const EFFORT_HELP = {
  off: 'No thinking: the quickest replies',
  low: 'A little thinking: the default',
  medium: 'More thinking: slower, better on hard questions',
  high: 'Deep thinking: slowest',
};
function modelChoices() {
  const main = (state.models && state.models.main) || 'Qwen3.6 35B-A3B';
  return [
    { id: 'main', name: main, note: 'Demi: the normal chat model' },
    { id: 'unfiltered', name: state.unfiltered_label || (main + ' Unfiltered'), note: state.unfiltered_installed ? 'Demi without the built-in refusals' : 'Not installed: run INSTALL.bat again to add it (about 22 GB)', disabled: !state.unfiltered_installed },
  ];
}
function renderUnderBar() {
  const m = document.getElementById('ls-model-btn');
  if (m) {
    const cur = modelChoices()[state.unfiltered ? 1 : 0];
    m.querySelector('span').textContent = cur.name;
    m.title = 'Model for text chats: ' + cur.name + '. Click to change. Pictures are always read by ' + ((state.models && state.models.vision) || 'the picture model') + '.';
    m.classList.toggle('ls-unf-on', !!state.unfiltered);
  }
  const e = document.getElementById('ls-effort-btn');
  if (e) {
    const lvl = EFFORT_NAMES[state.effort] ? state.effort : 'low';
    e.querySelector('span').textContent = EFFORT_NAMES[lvl];
    e.title = 'Effort: ' + EFFORT_HELP[lvl] + '. Click to change.';
  }
}
function closeUnderMenu() { document.getElementById('ls-under-menu')?.remove(); }
function openUnderMenu(btn, items, onPick) {
  const was = document.getElementById('ls-under-menu');
  if (was) { const same = was._for === btn; was.remove(); if (same) return; }
  const menu = document.createElement('div');
  menu.id = 'ls-under-menu'; menu._for = btn; menu.setAttribute('role', 'menu');
  items.forEach((it) => {
    const row = document.createElement('button');
    row.type = 'button'; row.className = 'ls-um-item' + (it.current ? ' ls-um-current' : ''); row.disabled = !!it.disabled;
    row.setAttribute('role', 'menuitemradio'); row.setAttribute('aria-checked', it.current ? 'true' : 'false');
    row.innerHTML = '<span class="ls-um-text"><span class="ls-um-name"></span><span class="ls-um-note"></span></span><span class="ls-um-tick">' + (it.current ? '&#10003;' : '') + '</span>';
    row.querySelector('.ls-um-name').textContent = it.name;
    row.querySelector('.ls-um-note').textContent = it.note || '';
    row.addEventListener('click', (e) => { e.stopPropagation(); closeUnderMenu(); onPick(it); });
    menu.appendChild(row);
  });
  document.body.appendChild(menu);
  const r = btn.getBoundingClientRect(), mr = menu.getBoundingClientRect();
  menu.style.left = Math.max(8, Math.min(window.innerWidth - mr.width - 8, r.right - mr.width)) + 'px';
  const above = r.top - mr.height - 6;
  menu.style.top = (above > 8 ? above : r.bottom + 6) + 'px';
}
async function setEffort(level) {
  try {
    const r = await fetch('/lo/api/effort', { method: 'POST', headers: HDR, body: JSON.stringify({ effort: level }) });
    if (!r.ok) throw new Error(r.status);
    state.effort = (await r.json()).effort;
    renderUnderBar();
  } catch (e) { toast('Could not change the effort setting'); }
}
function addComposerButtons() {
  const bar = document.querySelector('.chat-input-bar');
  const plus = document.getElementById('overflow-plus-btn');
  if (!bar || !plus) return;
  // [+] and the send button sit in the same row as the text.
  const top = bar.querySelector('.chat-input-top'), wrap = plus.closest('.overflow-wrapper') || plus;
  const right = bar.querySelector('.chat-input-right');
  if (top && wrap.parentNode !== top) top.prepend(wrap);
  if (top && right && right.parentNode !== top) top.append(right);
  if (!plus.dataset.lsPlus) {
    plus.dataset.lsPlus = '1';
    plus.title = 'Add pictures, documents or files'; plus.setAttribute('aria-label', plus.title);
    plus.querySelector('svg')?.remove();
    plus.insertAdjacentHTML('afterbegin', '<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" aria-hidden="true"><path d="M12 5v14M5 12h14"/></svg>');
  }
  let under = document.getElementById('ls-under-bar');
  if (!under) {
    under = document.createElement('div');
    under.id = 'ls-under-bar';
    under.innerHTML = '<div class="ls-under-left"></div><div class="ls-under-right"></div>';
    bar.appendChild(under);
    const left = under.firstChild, rightSide = under.lastChild;
    const net = document.createElement('button');
    net.type = 'button'; net.id = 'ls-internet-btn'; net.className = 'ls-btn';
    net.addEventListener('click', () => setInternet(!state.internet, net));
    renderInternetBtn(net);
    const per = document.createElement('button');
    per.type = 'button'; per.id = 'ls-persona-btn'; per.className = 'ls-btn';
    per.title = 'Personality and hard rules for this chat';
    per.innerHTML = ICON.persona + '<span>Persona</span>';
    per.addEventListener('click', openPersona);
    left.append(net, per);
    const model = document.createElement('button');
    model.type = 'button'; model.id = 'ls-model-btn'; model.className = 'ls-under-btn';
    model.innerHTML = '<span></span>';
    model.addEventListener('click', (e) => {
      e.stopPropagation();
      openUnderMenu(model, modelChoices().map((c, i) => ({ ...c, current: (i === 1) === !!state.unfiltered })), async (it) => {
        await setUnfiltered(it.id === 'unfiltered', null); renderUnderBar();
      });
    });
    const eff = document.createElement('button');
    eff.type = 'button'; eff.id = 'ls-effort-btn'; eff.className = 'ls-under-btn ls-under-dim';
    eff.innerHTML = '<span></span>';
    eff.addEventListener('click', (e) => {
      e.stopPropagation();
      openUnderMenu(eff, Object.keys(EFFORT_NAMES).map((k) => ({ id: k, name: EFFORT_NAMES[k], note: EFFORT_HELP[k], current: (state.effort || 'low') === k })), (it) => setEffort(it.id));
    });
    rightSide.append(model, eff);
    document.addEventListener('click', closeUnderMenu);
    document.addEventListener('keydown', (e) => { if (e.key === 'Escape') closeUnderMenu(); });
    window.addEventListener('resize', closeUnderMenu);
    refreshPersonaBtn(true);
  }
  // The usage ring (how full the chat's memory window is) lives at the far right, under the box.
  const pill = document.getElementById('chat-context-pill');
  const rightSide = under.querySelector('.ls-under-right');
  if (pill && rightSide && pill.parentNode !== rightSide) rightSide.append(pill);
  renderUnderBar();
}

// ------------------------------------------------------------------ model names

function friendlyModelNames(rootEl) {
  const labels = state.labels || {};
  const ids = Object.keys(labels);
  if (!ids.length) return;
  const walker = document.createTreeWalker(rootEl, NodeFilter.SHOW_TEXT);
  const hits = [];
  for (let n = walker.nextNode(); n; n = walker.nextNode()) {
    const v = n.nodeValue.trim();
    if (ids.includes(v)) hits.push(n);
  }
  hits.forEach((n) => { n.nodeValue = n.nodeValue.replace(n.nodeValue.trim(), labels[n.nodeValue.trim()]); });
  // Friendly names for our helper tools in the step list.
  const TOOL_NAMES = { 'mcp__lsfiles__create_file': 'Created a file', 'mcp__lsweb__ask_web': 'Asked the web helper' };
  const w2 = document.createTreeWalker(rootEl, NodeFilter.SHOW_TEXT);
  for (let n = w2.nextNode(); n; n = w2.nextNode()) {
    const v = n.nodeValue.trim().toLowerCase();
    if (TOOL_NAMES[v]) n.nodeValue = n.nodeValue.replace(n.nodeValue.trim(), TOOL_NAMES[v]);
  }
}

// ------------------------------------------------------------------ artifacts

const KINDS = { html: 'Web page', react: 'React app', jsx: 'React app', svg: 'Image (SVG)', mermaid: 'Diagram', markdown: 'Document', md: 'Document' };
const EXT = { html: 'html', react: 'jsx', jsx: 'jsx', svg: 'svg', mermaid: 'mmd', markdown: 'md', md: 'md' };
let lastStreamAt = 0;
const autoOpened = new Set();

const _fetch = window.fetch.bind(window);
window.fetch = function (input, init) {
  let chat = false;
  try { chat = String(input && input.url || input).includes('/api/chat_stream'); } catch (_) {}
  if (chat) lastStreamAt = Date.now();
  if (chat) { try { startFollowing(); } catch (_) {} }
  if (chat && pendingPersona) {
    // First message of a chat whose persona was chosen on the home screen: save the persona to
    // this chat first, so even the first reply follows it.
    const p = pendingPersona; pendingPersona = null; pendingSeenAt = 0;
    let sid = '';
    try { sid = String((init && init.body && init.body.get && (init.body.get('session') || init.body.get('session_id'))) || currentSession() || ''); } catch (_) {}
    if (sid) {
      return _fetch(`/lo/api/persona/${encodeURIComponent(sid)}`, { method: 'POST', headers: HDR, body: JSON.stringify(p) })
        .catch(() => {}).then(() => { try { refreshPersonaBtn(true); } catch (_) {} return _fetch(input, init); });
    }
  }
  return _fetch(input, init);
};

// True when a chat reply was streamed in this tab in the last 10 minutes, so
// old artifacts are not popped open just because a saved chat was opened.
function recentlyStreamed() {
  return Date.now() - lastStreamAt < 10 * 60 * 1000;
}
try {
  // Sees every chat request, however the app calls fetch (and even when the
  // browser's own resource list is already full).
  new PerformanceObserver((list) => {
    for (const e of list.getEntries()) {
      if (e.name.includes('/api/chat_stream')) lastStreamAt = Math.max(lastStreamAt, performance.timeOrigin + e.startTime);
    }
  }).observe({ type: 'resource', buffered: true });
} catch (_) {}

function parseArtifact(codeEl) {
  const lang = (codeEl.getAttribute('data-lang') || codeEl.className.replace(/.*language-/, '')).toLowerCase();
  let m = lang.match(/^artifact-([a-z]+)/);
  let text = codeEl.textContent || '';
  if (!m) {
    // The model sometimes labels a finished page or picture as plain "html" / "svg". A whole
    // document (or one that starts with the artifact's "title:" line) still opens in the panel.
    const body = text.replace(/^\s*title:[^\n]*\n/i, '').trimStart();
    const titled = /^\s*title:\s*\S/i.test(text);
    if (lang === 'html' && (/^<!doctype html|^<html[\s>]/i.test(body))) m = [lang, 'html'];
    else if ((lang === 'svg' || lang === 'xml') && /^(<\?xml[^>]*>\s*)?<svg[\s>]/i.test(body) && (titled || lang === 'svg')) m = [lang, 'svg'];
    else return null;
  }
  let title = 'Untitled';
  const first = text.match(/^\s*title:\s*(.+)\n?/i);
  if (first) { title = first[1].trim().slice(0, 120); text = text.slice(first[0].length); }
  return { kind: m[1], title, code: text };
}

function downloadText(name, text, mime) {
  const a = document.createElement('a');
  a.href = URL.createObjectURL(new Blob([text], { type: mime || 'text/plain' }));
  a.download = name; document.body.appendChild(a); a.click();
  setTimeout(() => { URL.revokeObjectURL(a.href); a.remove(); }, 1000);
}

function fileName(art) {
  return (art.title.replace(/[^\w\- ]+/g, '').trim().replace(/\s+/g, '_') || 'artifact') + '.' + (EXT[art.kind] || 'txt');
}

let panel = null;
function openPanel(art) {
  if (!panel) {
    panel = document.createElement('aside');
    panel.className = 'ls-panel';
    panel.innerHTML = `<div class="ls-panel-head">
        <div class="ls-panel-title"></div>
        <div class="ls-tabs"><button data-tab="preview" class="ls-active">Preview</button><button data-tab="code">Code</button></div>
        <button class="ls-icon-btn" data-act="reload" title="Reload">${ICON.reload}</button>
        <button class="ls-icon-btn" data-act="copy" title="Copy code">${ICON.copy}</button>
        <button class="ls-icon-btn" data-act="download" title="Download">${ICON.download}</button>
        <button class="ls-icon-btn" data-act="close" title="Close">${ICON.close}</button>
      </div><div class="ls-panel-body"></div>`;
    document.body.appendChild(panel);
    panel.addEventListener('click', (e) => {
      const tab = e.target.closest('[data-tab]')?.dataset.tab;
      const act = e.target.closest('[data-act]')?.dataset.act;
      const a = panel._art;
      if (tab) showTab(tab);
      if (act === 'close') { panel.remove(); panel = null; document.body.classList.remove('ls-panel-open'); }
      if (act === 'reload') showTab('preview');
      if (act === 'copy' && a) navigator.clipboard?.writeText(a.code).then(() => toast('Copied'), () => toast('Copy failed'));
      if (act === 'download' && a) downloadText(fileName(a), a.code, a.kind === 'html' ? 'text/html' : 'text/plain');
    });
  }
  panel._art = art;
  panel.querySelector('.ls-panel-title').textContent = art.title;
  document.body.classList.add('ls-panel-open');
  showTab('preview');
}

function showTab(tab) {
  const a = panel._art, body = panel.querySelector('.ls-panel-body');
  panel.querySelectorAll('[data-tab]').forEach((b) => b.classList.toggle('ls-active', b.dataset.tab === tab));
  body.innerHTML = '';
  if (tab === 'code') {
    const pre = document.createElement('pre'); pre.textContent = a.code; body.appendChild(pre); return;
  }
  const frame = document.createElement('iframe');
  // Scripts only: no same-origin, so the artifact cannot reach the app or your data.
  frame.setAttribute('sandbox', 'allow-scripts allow-modals');
  frame.setAttribute('referrerpolicy', 'no-referrer');
  frame.title = a.title;
  const onMsg = (ev) => {
    if (ev.source !== frame.contentWindow || !ev.data || ev.data.type !== 'ls-frame-ready') return;
    window.removeEventListener('message', onMsg);
    frame.contentWindow.postMessage({ type: 'ls-artifact', kind: a.kind, code: a.code }, '*');
  };
  window.addEventListener('message', onMsg);
  frame.src = '/lo/frame';
  body.appendChild(frame);
}

function processArtifacts(rootEl) {
  rootEl.querySelectorAll('pre > code[class*="language-artifact-"], pre > code[data-lang^="artifact-"], pre > code.language-html, pre > code[data-lang="html"], pre > code.language-svg, pre > code[data-lang="svg"], pre > code.language-xml, pre > code[data-lang="xml"]').forEach((code) => {
    const pre = code.parentElement;
    const art = parseArtifact(code);
    if (!art) return;
    let card = pre.previousElementSibling;
    if (!card || !card.classList.contains('ls-art-card')) {
      card = document.createElement('div');
      card.className = 'ls-art-card';
      card.innerHTML = `<div class="ls-art-icon">${ICON.box}</div><div class="ls-art-meta"><div class="ls-art-title"></div><div class="ls-art-kind"></div></div>
        <button class="ls-icon-btn" data-act="dl" title="Download">${ICON.download}</button>`;
      pre.parentNode.insertBefore(card, pre);
      card.addEventListener('click', (e) => {
        const a = card._art;
        if (e.target.closest('[data-act="dl"]')) { e.stopPropagation(); downloadText(fileName(a), a.code); return; }
        openPanel(a);
      });
    }
    pre.style.display = 'none';
    card._art = art;
    card.querySelector('.ls-art-title').textContent = art.title;
    card.querySelector('.ls-art-kind').textContent = (KINDS[art.kind] || art.kind) + ' · click to open';
    if (panel && panel._art && panel._art.title === art.title && panel._art.code !== art.code) panel._art = art;

    // Open new artifacts automatically, once their code has stopped changing.
    const msg = card.closest('.msg-ai');
    const all = [...document.querySelectorAll('.msg-ai')];
    const isLast = msg && all[all.length - 1] === msg;
    const key = art.title + '|' + (all.indexOf(msg));
    if (isLast && !autoOpened.has(key) && card._sched !== art.code) {
      clearTimeout(card._t);
      const snapshot = art.code;
      card._sched = snapshot;
      let tries = 0;
      const check = () => {
        if (!document.body.contains(card) || autoOpened.has(key) || card._art.code !== snapshot) return;
        if (recentlyStreamed()) { autoOpened.add(key); openPanel(card._art); return; }
        if (++tries < 20) card._t = setTimeout(check, 1000);
      };
      card._t = setTimeout(check, 1500);
    }
  });
}

// ------------------------------------------------------------------ boot

let pending = false;
function onMutations() {
  if (pending) return;
  pending = true;
  requestAnimationFrame(() => {
    pending = false;
    hideUnused();
    addComposerButtons();
    const hist = document.querySelector('.chat-history') || document.body;
    processArtifacts(hist);
    hist.querySelectorAll('a[href*="/lo/exports/"]:not(.ls-file-link)').forEach((a) => {
      a.classList.add('ls-file-link');
      a.setAttribute('download', '');
      a.removeAttribute('target');
      a.insertAdjacentHTML('afterbegin', ICON.download);
    });
    friendlyModelNames(hist);
    refreshPersonaBtn(false);
  });
}

// Sending a message also counts as "a reply is on its way".
document.addEventListener('keydown', (e) => {
  if (e.key === 'Enter' && !e.shiftKey && e.target && e.target.id === 'message') lastStreamAt = Date.now();
}, true);
document.addEventListener('click', (e) => { if (e.target.closest?.('.send-btn')) lastStreamAt = Date.now(); }, true);

async function boot() {
  pruneSlashCommands();
  try {
    const s = await (await fetch('/lo/api/state')).json();
    state = { ...state, ...s };
  } catch (_) {}
  watchBrand();
  try { initTypingHelp(document.getElementById('message')); } catch (e) { console.warn('Medusa AI Studio: typing help failed to start', e); }
  try { setTimeout(shareLook, 2500); setInterval(shareLook, 3000); } catch (_) {}
  try { watchForDiagnostics(); } catch (e) { console.warn('Medusa AI Studio: diagnostics failed to start', e); }
  try { snakesInTheme(); } catch (e) { console.warn('Medusa AI Studio: snakes background failed to start', e); }
  try { initRings(); } catch (e) { console.warn('Medusa AI Studio: usage rings failed to start', e); }
  followPcSnakes().then(() => { try { sharedLook(); } catch (_) {} });
  try { sendButtonOnly(); } catch (e) { console.warn('Medusa AI Studio: send button fix failed', e); }
  try { followReplies(); } catch (e) { console.warn('Medusa AI Studio: reply following failed', e); }
  document.addEventListener('visibilitychange', () => { if (!document.hidden) followPcSnakes(); });
  // "This window is still open": keeps the phone keeper from stopping Medusa under an open window.
  setInterval(() => { fetch('/lo/api/alive', { cache: 'no-store' }).catch(() => {}); }, 45000);
  try { clearRemovedAppearance(); } catch (_) {}
  try { settingsClosesOutside(); } catch (_) {}
  try { removeNobodyMode(); } catch (e) { console.warn('Medusa AI Studio: could not remove Nobody mode', e); }
  try { watchTitleClicks(); } catch (e) { console.warn('Medusa AI Studio: title rename failed to start', e); }
  try { watchThemeChanges(); } catch (e) { console.warn('Medusa AI Studio: theme undo failed to start', e); }
  try { initPhone(); } catch (e) { console.warn('Medusa AI Studio: phone hooks failed', e); }
  new MutationObserver(onMutations).observe(document.body, { childList: true, subtree: true, characterData: true });
  onMutations();
  setInterval(() => refreshPersonaBtn(false), 1500);
}

// The narrow strip of icons down the left edge is gone: closing the side menu now leaves only the
// menu button. Everything the strip offered is in the side menu itself. The app's own code keeps
// trying to show the strip, so it is pinned hidden here, before that code starts.
function removeIconStrip() {
  try { if (localStorage.getItem('odysseus-sidebar-mode') === 'mini') localStorage.setItem('odysseus-sidebar-mode', 'off'); } catch (_) {}
  document.documentElement.classList.remove('ody-sidebar-mini');
  const rail = document.getElementById('icon-rail');
  if (!rail || rail.dataset.lsPinned) return;
  rail.dataset.lsPinned = '1';
  const list = rail.classList;
  list.add('rail-hidden');
  list.remove('mobile-mini');
  const remove = list.remove.bind(list), toggle = list.toggle.bind(list), add = list.add.bind(list);
  list.remove = (...names) => remove(...names.filter((n) => n !== 'rail-hidden'));
  list.add = (...names) => add(...names.filter((n) => n !== 'mobile-mini'));
  list.toggle = (name, force) => (name === 'rail-hidden' ? true : name === 'mobile-mini' ? false : toggle(name, force));
}
removeIconStrip();

if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
else boot();
