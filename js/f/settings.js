// The Settings tab (Profile.kt): about you, app lock, units, rest alert, accent colour, ranks, this phone, backups and sample data.
import * as C from '../core.js';
import { DB, Units, exercise } from '../core.js';
import * as Rest from '../rest.js';
import { A, Ch, I, S, act, applyBackup, buzz, confirm, embedded, emit, esc, fullBackup, on, panelsHtml, platform, plural, put, redraw, render, setPlatform, setProfile, sheet, standalone, toast, topBar, $ } from '../ui.js';
import { lockDisable, lockEnable, lockOn, lockUnavailable } from './lock.js';

// ---------- Pieces shared with the welcome ----------
const json = v => esc(JSON.stringify(v));
/** A choice chip (Android's FilterChip) that sets one profile value. */
export const chip = (k, v, label, on) => `<button class="chip ${on ? 'on' : ''}" data-a="setP" data-k="${k}" data-v="${json(v)}" aria-pressed="${on}">${label}</button>`;
/** A row with a switch on the right that flips one profile value between [onV] and [offV]. */
export const toggle = (k, on, title, desc = '', onV = true, offV = false) => `<button class="swrow" data-a="setP" data-k="${k}" data-v="${json(on ? offV : onV)}" role="switch" aria-checked="${on}"><span class="grow">${title}${desc ? `<span class="sub small">${desc}</span>` : ''}</span><i class="sw ${on ? 'on' : ''}"></i></button>`;
const forSex = (s, m, f) => (DB.profile.male ? s[m] : f in s ? s[f] : s[m]);
const stds = () => [...DB.standards.values()].filter(s => s[DB.profile.male ? 'm' : 'f']);
const STAR = { gold: '<span class="star gold">★</span>', blue: '<span class="star blue">★</span>', ai: '<span class="star ai">★</span>' };
/** Off / Accurate only / All on / All on + AI, in Settings and the welcome. The website keeps its own choice (webRank) apart from the Android app's. */
export function rankChoice() {
  const all = stds(), ai = all.filter(s => forSex(s, 'ai', 'aif')).length, exact = all.filter(s => !forSex(s, 'ai', 'aif') && !forSex(s, 'a', 'af')).length;
  return `<div class="opts">${[
    ['off', 'Off', 'No ranks, badges, stars or rank-up pop-ups anywhere.'],
    ['accurate', 'Accurate only', `Only exercises with their own published research, where the data closely fits your body weight, age and sex, are ranked (gold ${STAR.gold}). On the website that is ${plural(exact, 'exercise')} at most.`],
    ['all', 'All on', `Also ranks estimates: exercises worked out from a similar researched lift, bodyweight moves, and data that doesn't fit you exactly (blue ${STAR.blue}).`],
    ['ai', 'All on + AI (Recommended)', `Also ranks ${ai} more exercises as rough estimates from AI-generated databases (purple ${STAR.ai}). Technically the least accurate of the three colored stars.`],
  ].map(([k, l, d]) => { const sel = (DB.profile.webRank ?? 'all') === k; return `<button class="opt ${sel ? 'on' : ''}" data-a="setP" data-k="webRank" data-v="${json(k)}" role="radio" aria-checked="${sel}"><i class="radio"></i><span class="grow"><b>${l}</b><span class="sub small">${d}</span></span></button>`; }).join('')}</div>`;
}
export const STAR_KEY = `<p class="sub small">${STAR.gold} Ranked from published research on that exercise, fitting your biometrics<br>${STAR.blue} Ranked from an estimate: worked out from a similar researched lift, a strength model, or data that doesn't fully fit your biometrics<br>${STAR.ai} Ranked from a rough estimate from AI-generated databases</p>`;
/** The body weight, age and height boxes. [how] = 'ch' (Settings: checked when you leave the box) or 'in' (welcome: saved as you type). */
export function youBoxes(how, optional = '') {
  const p = DB.profile, box = (id, label, v, mode) => `<label class="field"><span>${label}</span><input id="p-${id}" data-${how}="you" inputmode="${mode}" value="${esc(v ?? '')}" autocomplete="off"></label>`;
  return `<div class="two">${box('bw', `Body weight (${Units.w})`, Units.weight(p.bw), 'decimal')}${box('age', 'Age', p.age, 'numeric')}</div>
    <div class="two">${box('ft', `Height ft${optional}`, p.h == null ? '' : Math.floor(p.h / 12), 'numeric')}${box('in', 'in', p.h == null ? '' : p.h % 12, 'numeric')}</div>`;
}
/** Saves what's typed in one of the About you boxes. Gives false (and saves nothing) for a body weight or age that can't be right, when [strict]. */
export function saveYou(el, strict) {
  const p = DB.profile, k = el.id.slice(2), t = el.value.trim().replace(',', '.'), n = t === '' || !Number.isFinite(Number(t)) ? null : Number(t);
  if (k === 'ft' || k === 'in') {
    const ft = parseInt($('#p-ft').value, 10), inch = parseInt($('#p-in').value, 10);
    if (Number.isFinite(ft) && ft >= 0 && ft < 9) p.h = ft * 12 + (Number.isFinite(inch) && inch >= 0 && inch < 12 ? inch : 0); else delete p.h;
  } else {
    const v = k === 'bw' && n != null ? Units.fromShown(n) : k === 'age' && n != null ? Math.trunc(n) : n;
    if (strict && v != null && !(k === 'bw' ? v >= 50 && v <= 700 : v >= 10 && v <= 110)) return false;
    if (v == null) delete p[k]; else p[k] = v;
    delete p.sampleBody;
  }
  put('profile'); emit('profile', k); return true;
}

// ---------- The accent colour: only the hue moves, as on Android ----------
const BLUE = 0x2d8cff, SAT = 210 / 255;
const hueColor = h => { const f = n => { const k = (n + h / 60) % 6; return Math.round(255 * (1 - SAT * Math.max(0, Math.min(k, 4 - k, 1)))); }; return f(5) << 16 | f(3) << 8 | f(1); };
const hueOf = rgb => { const r = rgb >> 16 & 255, g = rgb >> 8 & 255, b = rgb & 255, hi = Math.max(r, g, b), d = hi - Math.min(r, g, b); return !d ? 0 : (60 * (hi === r ? (g - b) / d % 6 : hi === g ? (b - r) / d + 2 : (r - g) / d + 4) + 360) % 360; };
const hex = rgb => `#${rgb.toString(16).padStart(6, '0')}`;
/** The saved accent (Android keeps it as a signed ARGB number) as 0xRRGGBB. */
const accent = () => Number.isFinite(DB.profile.acc) ? DB.profile.acc & 0xffffff : BLUE;
const paint = rgb => { const s = document.documentElement.style; if (rgb === BLUE) s.removeProperty('--blue'); else s.setProperty('--blue', hex(rgb)); };
export const applyAccent = () => paint(accent());

// ---------- Settings ----------
const REST_CHOICES = [0, 15, 30, 45, 60, 75, 90, 105, 120, 150, 180, 210, 240, 300, 360, 420, 480, 600];
let storage = '', build = '', installEvent = null, lockMsg = '';
const sel = (id, opts, v, label = '') => `<label class="field">${label && `<span>${label}</span>`}<select id="${id}" data-ch="pick">${opts.map(([k, l]) => `<option value="${k}" ${String(k) === String(v ?? '') ? 'selected' : ''}>${l}</option>`).join('')}</select></label>`;
/** Getting Loadout onto the Home Screen, for this kind of phone (also used by the welcome). */
export function installBlock() {
  if (embedded) return '';
  if (standalone()) return '<p class="green small">✓ Opened from your Home Screen.</p>';
  return platform() === 'ios' ? `<p class="sub small">Not on your Home Screen yet. Safari and the Home Screen app keep separate data, so add the icon before you log anything, and always open Loadout from it.</p>${act('a2hs', 'Add to Home Screen: show me how', 'btn')}`
    : `<p class="sub small">Install Loadout so it opens full screen from your Home screen, like an app.</p>${act('install', 'Install Loadout', 'btn go')}`;
}
S.settings = () => {
  const p = DB.profile, ios = platform() === 'ios', sample = DB.workouts.some(w => w.id.startsWith('sample-')), bf = C.BODY_FAT[p.male ? 'm' : 'f'], acc = accent(), sound = p.restSound !== 'none';
  const no = lockUnavailable();
  return topBar('Settings') + `<div class="scroll settings">
    <div class="card"><h3>About you</h3><p class="sub small">Used to rank your exercises against established data from other people with very similar biometrics.</p>
      ${youBoxes('ch')}<div class="chips">${chip('male', true, 'Male', p.male)}${chip('male', false, 'Female', !p.male)}</div>
      <p class="sub small">Disclaimer: Height doesn't factor into the ranking system.</p>
      <b>Body fat</b>${S.bodyFat ? act('go', `${p.bf ? `Body fat ${bf[p.bf - 1]}` : 'Not set (no adjustment)'}  ▾`, 'btn', 'data-s="bodyFat"') : sel('p-bf', [['', 'Not set (no adjustment)'], ...bf.map((l, i) => [i + 1, `Body fat ${l}`])], p.bf)}</div>
    ${embedded ? '' : `<div class="card"><button class="swrow" data-a="appLock" role="switch" aria-checked="${lockOn()}" ${no && !lockOn() ? 'aria-disabled="true"' : ''}><span class="grow"><b>App lock</b><span class="sub small">Ask for your ${ios ? 'Face ID, Touch ID' : 'fingerprint, face'} or phone passcode when you open Loadout, to keep your data private. It keeps casual eyes out only: the data on this phone isn't encrypted. Your phone saves a passkey named Loadout for this; if that passkey is ever lost, the lock screen lets you turn the lock off after a 10 minute wait.</span></span><i class="sw ${lockOn() ? 'on' : ''}"></i></button>
      ${lockMsg || (no && !lockOn()) ? `<p class="red small">${esc(lockMsg || no)}</p>` : ''}</div>`}
    <div class="card"><b>Units</b><div class="chips">${chip('kg', false, 'Pounds (lbs) · miles', !p.kg)}${chip('kg', true, 'Kilograms · km', !!p.kg)}</div>
      <b>Default rest timer for new exercises</b>${sel('p-rest', REST_CHOICES.map(s => [s, Units.rest(s)]), p.rest)}
      <b>Rest timer alert</b>${toggle('restSound', sound, '🔔  Sound', '', '', 'none')}${ios ? '' : toggle('restVibrate', p.restVibrate !== false, 'Vibrate')}
      ${act('testAlert', 'Test the alert', 'btn blue')}
      <p class="sub small">${ios ? "It plays at your media volume, so check the ring switch and volume. An iPhone can't vibrate from a website, and the alert can't sound while the phone is locked, so Loadout keeps the screen awake during a workout instead."
        : "It plays at your media volume. It can't sound while the phone is locked, so Loadout keeps the screen awake during a workout."}</p></div>
    <div class="card"><h3>App accent colour</h3><input type="range" class="hue" id="p-acc" min="0" max="360" step="1" value="${Math.round(hueOf(acc))}" data-in="accent" data-ch="accent" aria-label="App accent colour">
      <b class="blue" style="font-weight:500;font-size:17px">This is example text</b>${acc === BLUE ? '' : act('accentReset', 'Reset to the default blue', 'sub small', 'style="min-height:44px"')}</div>
    <div class="card"><h3>Animations</h3>${toggle('xa', p.xa !== false, 'Extra animations', p.xa !== false ? '1 Rep Max fire effects and the ring when you finish a set.' : 'Off: no 1 Rep Max effects or set ring.')}</div>
    <div class="card"><h3>Ranks</h3>${rankChoice()}${STAR_KEY}
      ${toggle('grip', p.grip !== false, 'Separate Grip rank', p.grip !== false ? 'Grip is its own muscle group on the Home screen and colors your hands: ranked from the Grip Dynamometer Test and finger-flexor exercises (hangs, carries, holds, pinches, grippers, finger curls), which count for Grip instead of Forearms.'
        : 'Off: no Grip rank – grip exercises and the dynamometer count for Forearms, which colors your forearms and hands.')}</div>
    <div class="card"><h3>This phone</h3><div class="chips">${act('os', 'iPhone', `chip ${ios ? 'on' : ''}`, `data-v="ios" aria-pressed="${ios}"`)}${act('os', 'Android', `chip ${ios ? '' : 'on'}`, `data-v="android" aria-pressed="${!ios}"`)}</div>
      <p class="sub small">Loadout is set up for ${ios ? 'an iPhone' : 'an Android phone'}.</p>${installBlock()}</div>
    <div class="card"><h3>Your data</h3><p class="sub small">Everything is kept in this phone's browser and is never uploaded. Clearing website data erases it, so save a backup now and then. ${storage}</p>
      ${act('export', 'Save backup now', 'btn go')}${act('import', 'Restore from a backup (.zip or .json)', 'btn')}${sample ? act('unsample', 'Remove sample data', 'btn red') : act('sample', 'Load sample data', 'btn')}</div>
    ${panelsHtml('settings', {})}
    ${S.bin ? `<div class="card"><h3>Recycle Bin</h3><p class="sub small">Deleted routines (saved and logged), exercises and pictures wait here for 30 days, so you can put them back.</p>${act('go', `🗑  Recycle Bin${DB.bin.length ? ` (${DB.bin.length})` : ''}`, 'btn', 'data-s="bin"')}</div>` : ''}
    ${A.hevyImport ? `<div class="card"><h3>Import from the Hevy app</h3>${act('hevyImport', 'Import Hevy App data (.csv)', 'btn')}</div>` : ''}
    <p class="sub small center">Loadout for the web${build && ` · build ${build}`}<br>Ranks here use the V1 standards, so they can differ from the Android app's.</p></div>`;
};
async function checkStorage() {
  const kept = await navigator.storage?.persisted?.().catch(() => false);
  storage = embedded ? 'This is a preview, so treat anything you log here as temporary.' : kept ? 'This phone has agreed not to clear it on its own.' : 'For the safest storage, add Loadout to your Home Screen and open it from there.';
}
/** Asks the phone not to clear Loadout's data by itself when it runs low on space (it may say no; nothing is shown either way). */
export const keepStorage = () => navigator.storage?.persist?.().then(checkStorage).catch(() => {});
/** The offline copy's version (the name the service worker keeps it under), so you can tell whether a phone has picked up an update. */
const checkBuild = async () => { try { build = (await caches.keys()).map(k => /^loadout-([0-9a-f]{8})/.exec(k)?.[1]).find(Boolean) ?? ''; } catch { build = ''; } };
async function exportBackup() {
  const name = `loadout-backup-${new Date().toLocaleDateString('en-CA')}.json`, file = new File([JSON.stringify(fullBackup())], name, { type: 'application/json' });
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
      await applyBackup(b); render(); toast(`Imported ${what}.`);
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


// Chrome on Android offers its install box through this event; keep it for the Install button.
addEventListener('beforeinstallprompt', e => { e.preventDefault(); installEvent = e; });
addEventListener('appinstalled', () => { installEvent = null; toast('Loadout is installed. Open it from your Home screen.'); });
async function install() {
  if (!installEvent) return sheet(`<h3>Install Loadout</h3><p>In Chrome, tap the <b>⋮</b> menu at the top right, then <b>Add to Home screen</b> (or <b>Install app</b>), then <b>Install</b>.</p><p class="sub small">In another browser, look for the same thing in its menu.</p><button class="btn" data-pick="">Close</button>`);
  const e = installEvent; installEvent = null; e.prompt(); await e.userChoice.catch(() => {}); redraw();
}
/** The rest-over alert, as it happens after a set: the beeps, the buzz and the message, a second from now. */
function testAlert() {
  if (Rest.rest.endsAt) return toast('A rest is running. Try this when it ends.');
  Rest.unlock(); Rest.start(1, DB.profile.restSound !== 'none');
}

on('boot', () => { applyAccent(); checkBuild(); return checkStorage(); });
on('restored', applyAccent);
const SETTABLE = new Set(['male', 'kg', 'webRank', 'grip', 'xa', 'restVibrate', 'restSound', 'bf']);
Object.assign(A, {
  sample: loadSample, unsample: async () => { if (DB.active) return toast('Finish or discard the routine in progress first.'); if (await confirm('Remove the sample workouts and routines? Anything you logged yourself stays.', 'Remove')) removeSample(); },
  export: exportBackup, import: importBackup, install, testAlert,
  setP: d => { if (!SETTABLE.has(d.k)) return; const v = JSON.parse(d.v); if (v == null) delete DB.profile[d.k]; else DB.profile[d.k] = v; put('profile'); emit('profile', d.k); redraw(); if (d.k === 'restVibrate' && v) buzz(200); },
  os: async d => { await setPlatform(d.v); redraw(); },
  accentReset: () => { setProfile({ acc: (0xff000000 | BLUE) | 0 }); applyAccent(); redraw(); },
  appLock: async () => {
    lockMsg = await (lockOn() ? lockDisable() : lockEnable()) ?? '';
    if (!lockMsg) toast(lockOn() ? 'App lock is on.' : 'App lock is off.');
    redraw();
  },
});
// Dragging the bar recolours the whole app straight away; letting go saves it.
I.accent = el => paint(hueColor(Number(el.value)));
Ch.accent = el => { setProfile({ acc: (0xff000000 | hueColor(Number(el.value))) | 0 }); redraw(); };
Ch.you = el => { if (!saveYou(el, true)) { toast(el.id === 'p-bw' ? "That body weight looks off, so it wasn't saved." : "That age looks off, so it wasn't saved."); redraw(); } };
Ch.pick = el => {
  const k = el.id.slice(2), v = el.value === '' ? null : Number(el.value);
  if (v == null) delete DB.profile[k]; else DB.profile[k] = v;
  put('profile'); emit('profile', k);
};
