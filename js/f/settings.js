// Settings, backups and sample data.
import * as C from '../core.js';
import { DB, Units, exercise } from '../core.js';
import { A, Ch, S, act, applyBackup, confirm, embedded, emit, esc, fullBackup, on, panelsHtml, plural, put, redraw, render, setProfile, toast, topBar } from '../ui.js';

// ---------- Settings ----------
let storage = '';
S.settings = () => {
  const p = DB.profile, sel = (id, label, opts, v) => `<label class="field"><span>${label}</span><select id="${id}" data-ch="profile">${opts.map(([k, l]) => `<option value="${k}" ${String(k) === String(v ?? '') ? 'selected' : ''}>${l}</option>`).join('')}</select></label>`;
  const sample = DB.workouts.some(w => w.id.startsWith('sample-'));
  return topBar('Settings') + `<div class="scroll"><div class="card" style="display:grid;gap:12px"><h3>You</h3>${sel('p-male', 'Sex (for ranks)', [[true, 'Man'], [false, 'Woman']], p.male)}
      <label class="field"><span>Body weight (${Units.w})</span><input id="p-bw" data-ch="profile" inputmode="decimal" value="${Units.weight(p.bw)}" autocomplete="off"></label><label class="field"><span>Age</span><input id="p-age" data-ch="profile" inputmode="numeric" value="${esc(p.age)}" autocomplete="off"></label>
      ${sel('p-bf', 'Body fat', [['', 'Not set (no adjustment)'], ...C.BODY_FAT[p.male ? 'm' : 'f'].map((l, i) => [i + 1, l])], p.bf)}</div>
    <div class="card" style="display:grid;gap:12px"><h3>App</h3>${sel('p-kg', 'Units', [[false, 'Pounds and miles'], [true, 'Kilograms and kilometers']], p.kg)}${sel('p-rest', 'Rest timer for new exercises', [0, 30, 45, 60, 90, 120, 150, 180, 240, 300].map(s => [s, Units.rest(s)]), p.rest)}
      ${sel('p-webRank', 'Ranks', [['all', 'All on (★ gold and blue estimates)'], ['ai', 'All on + rough AI estimates'], ['accurate', 'Accurate only (11 exercises)'], ['off', 'Off']], p.webRank)}</div>
    <div class="card" style="display:grid;gap:10px"><h3>Your data</h3><p class="sub small">Everything is kept in this browser on this phone and is never uploaded. Clearing website data erases it, so save a backup now and then. ${storage}</p>
      ${act('export', 'Save a backup', 'btn go')}${act('import', 'Import a Loadout backup (.zip or .json)', 'btn')}${sample ? act('unsample', 'Remove sample data', 'btn red') : act('sample', 'Load sample data', 'btn')}</div>
    ${panelsHtml('settings', {})}<p class="sub small center">Loadout web proof of concept. Ranks use the V1 standards, so they can differ from the Android app's.</p></div>`;
};
async function checkStorage() {
  const kept = await navigator.storage?.persisted?.().catch(() => false);
  storage = embedded ? 'This is a preview, so treat anything you log here as temporary.' : kept ? 'This phone has agreed not to clear it on its own.' : 'For the safest storage, add Loadout to your Home Screen and open it from there.';
}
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

on('boot', checkStorage);
Object.assign(A, {
  sample: loadSample, unsample: async () => { if (DB.active) return toast('Finish or discard the routine in progress first.'); if (await confirm('Remove the sample workouts and routines? Anything you logged yourself stays.', 'Remove')) removeSample(); },
  export: exportBackup, import: importBackup,
});
Ch.profile = el => {
  const k = el.id.slice(2), value = el.value, n = value.trim() === '' ? null : Number(value.replace(',', '.'));
  if (k === 'male' || k === 'kg') setProfile({ [k]: value === 'true' });
  else if (k === 'webRank') setProfile({ webRank: value });
  else {
    const lb = k === 'bw' && n != null ? Units.fromShown(n) : n, ok = { bw: v => v >= 50 && v <= 700, age: v => Number.isInteger(v) && v >= 10 && v <= 110 }[k];
    if (lb != null && ok && !ok(lb)) { toast(k === 'bw' ? 'That body weight looks off, so it wasn\'t saved.' : 'That age looks off, so it wasn\'t saved.'); return redraw(); }
    if (lb == null) delete DB.profile[k]; else DB.profile[k] = lb;
    if (k === 'bw' || k === 'age') delete DB.profile.sampleBody;
    put('profile');
  }
  emit('profile'); if (k === 'male' || k === 'kg') redraw();
};
