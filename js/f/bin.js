// The Recycle Bin (RecycleBin.kt): everything you delete waits here for 30 days before it's gone for good.
import { DB, Units } from '../core.js';
import { A, S, BIN_DAYS, act, binForget, confirm, esc, on, put, redraw, restoreFromBin, restorer, setPic, toast, topBar } from '../ui.js';

const DAY = 864e5;
const KINDS = {
  routine: ['📋', 'Saved routine'], workout: ['🏋', 'Logged routine'], discarded: ['🏋', 'Discarded routine in progress'], exercise: ['💪', 'Your exercise'],
  edit: ['✏️', 'Your changes to an exercise'], edits: ['✏️', 'Your changes to an exercise'], picture: ['🖼', 'Exercise picture'], onerm: ['🏆', '1 Rep Max list entry'], reference: ['🏷', 'Reference Mode item'],
};
const daysLeft = it => Math.max(0, BIN_DAYS - Math.floor((Date.now() - it.at) / DAY));
/** Throws away anything that's been here 30 days or more. Runs when the app starts and when you open the bin. */
function purge() { const old = DB.bin.filter(it => it.at < Date.now() - BIN_DAYS * DAY).map(it => it.id); if (old.length) binForget(old); }
on('boot', purge);
// A deleted exercise's or picture's photo waits beside the bin (data.key): it goes when the entry does.
on('binGone', it => { if (it.data?.key) setPic(it.data.key, null); });

// A discarded routine in progress comes back as a finished workout with the sets you'd ticked.
restorer('discarded', (w, item) => {
  const kept = { ...w, end: w.end ?? item.at, items: w.items.map(i => ({ ...i, sets: i.sets.filter(s => s.x) })).filter(i => i.sets.length) };
  for (const k of ['lt', 'idle', 'pz', 'eo']) delete kept[k];
  if (!kept.items.length) return "That routine had no completed sets, so there's nothing to save.";
  if (!DB.workouts.some(x => x.id === kept.id)) DB.workouts = [...DB.workouts, kept].sort((a, b) => b.start - a.start);
  return put('workouts').then(() => true);
});

S.bin = () => {
  purge();
  return topBar('Recycle Bin', DB.bin.length ? act('binEmpty', 'Empty') : '') + `<div class="scroll"><p class="sub small">Anything you delete waits here for ${BIN_DAYS} days, then it's deleted for good. Tap Restore to put it back.</p>
    ${DB.bin.length ? '' : '<p class="sub" style="margin-top:20px">The Recycle Bin is empty.</p>'}
    ${DB.bin.map(it => { const [icon, label] = KINDS[it.kind] ?? ['🗑', it.kind], d = daysLeft(it); return `<div class="card binrow"><span class="binicon">${icon}</span><div class="grow"><b>${esc(it.label)}</b><p class="sub small">${esc(label)}</p>
      <p class="sub small">Deleted ${Units.date(it.at)} · gone in ${d} day${d === 1 ? '' : 's'}</p>${act('binDelete', 'Delete now', 'red small binnow', `data-id="${it.id}"`)}</div>${act('binRestore', 'Restore', 'btn binback', `data-id="${it.id}"`)}</div>`; }).join('')}</div>`;
};
Object.assign(A, {
  binRestore: async d => { let r; try { r = await restoreFromBin(d.id); } catch { return redraw(); }   // the feature said why, and it stays in the bin
    if (r === true) toast('Restored.'); else toast(typeof r === 'string' ? r : "Couldn't restore it.", 5000); redraw(); },
  binDelete: async d => { const it = DB.bin.find(x => x.id === d.id); if (it && await confirm(`Delete "${it.label}" for good? This can't be undone.`, 'Delete')) { await binForget([it.id]); redraw(); } },
  binEmpty: async () => { if (await confirm("Delete everything in the Recycle Bin for good? This can't be undone.", 'Delete everything')) { await binForget(DB.bin.map(x => x.id)); redraw(); } },
});
