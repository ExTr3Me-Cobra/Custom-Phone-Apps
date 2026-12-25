// Keeping your data safe. Two things:
//  1. Backup to a private GitHub repo: after every workout (and 2 minutes after other changes) the whole backup is saved to
//     users/<username>/backup.json in a repo you own. Every save is a new version there, so any earlier one can be brought back,
//     and a wiped or new phone gets everything back by entering the same three things again.
//  2. Copies on this phone: one a day for a week, and one before every import or restore, to undo a mistake.
// The access key is typed in on the phone and kept only in this browser. It is never in the site's code.
import * as C from '../core.js';
import { DB, Units } from '../core.js';
import * as Store from '../store.js';
import { A, S, act, api, applyBackup, confirm, embedded, esc, fullBackup, go, on, panel, persist, plural, put, redraw, setPic, sheet, state, toast, top, topBar, $ } from '../ui.js';

persist('sync', { repo: '', user: '', token: '', on: false, pics: true, sha: null, at: 0, count: 0, dirty: false, err: '', picsDone: {} }, false);
const cfg = () => DB.sync;
const ready = () => cfg().on && cfg().repo && cfg().user && cfg().token;
const save = patch => { Object.assign(DB.sync, patch); return Store.save({ sync: DB.sync }); };   // not put(): a status change isn't a change to your data
const hasData = () => DB.workouts.length || DB.routines.length || DB.custom.length;
const sampleLoaded = () => DB.workouts.some(w => w.id.startsWith('sample-'));
const path = () => `users/${cfg().user}/backup.json`;
const picPath = id => `users/${cfg().user}/pics/${encodeURIComponent(id)}.jpg`;

// ---------- Talking to GitHub ----------
class SyncError extends Error {}
async function gh(url, { method = 'GET', body, raw } = {}) {
  let r;
  try {
    r = await fetch(`https://api.github.com/repos/${cfg().repo}/${url}`, { method, cache: 'no-store', body: body && JSON.stringify(body),
      headers: { Authorization: `Bearer ${cfg().token}`, Accept: raw ? 'application/vnd.github.raw+json' : 'application/vnd.github+json', 'X-GitHub-Api-Version': '2022-11-28', ...(body ? { 'Content-Type': 'application/json' } : {}) } });
  } catch { throw new SyncError('No connection. It will try again when you are back online.'); }
  if (r.status === 401) throw new SyncError('GitHub refused the access key. It may have expired or been deleted: ask for a new one and enter it in Settings.');
  if (r.status === 403 || r.status === 429) throw new SyncError(r.headers.get('x-ratelimit-remaining') === '0' ? 'GitHub is busy. It will try again later.' : "The access key isn't allowed to do that. It needs Contents: Read and write on this repo.");
  return r;
}
const b64 = bytes => { let s = ''; for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode(...bytes.subarray(i, i + 0x8000)); return btoa(s); };
/** The backup's current version on GitHub ({sha}), or null if there isn't one yet. */
async function remoteInfo(p = path()) {
  const r = await gh(`contents/${p}`);
  if (r.status === 404) return null;
  if (!r.ok) throw new SyncError(`GitHub answered ${r.status}.`);
  return { sha: (await r.json()).sha };
}
async function download(ref) {
  const r = await gh(`contents/${path()}${ref ? `?ref=${ref}` : ''}`, { raw: true });
  if (r.status === 404) return null;
  if (!r.ok) throw new SyncError(`GitHub answered ${r.status}.`);
  return C.readBackup(await r.blob());
}
async function putFile(p, bytes, message, sha) {
  const r = await gh(`contents/${p}`, { method: 'PUT', body: { message, content: b64(bytes), ...(sha ? { sha } : {}) } });
  if (r.status === 409 || r.status === 422) return null;   // someone else's version is there: the caller looks again
  if (r.status === 404) throw new SyncError("GitHub can't find that repo with this access key. Check the repo name and that the key covers it.");
  if (!r.ok) throw new SyncError(`GitHub answered ${r.status}.`);
  return (await r.json()).content.sha;
}

// ---------- Backing up ----------
let running = null, again = false, timer;
/** Why a backup shouldn't go ahead by itself, or ''. These protect a good backup from a wiped or broken phone. */
function blocked() {
  if (sampleLoaded()) return 'sample';
  if (!hasData() && (cfg().count > 0 || cfg().sha)) return 'empty';
  if (cfg().count >= 4 && DB.workouts.length < cfg().count / 2) return 'shrunk';
  return '';
}
/** Backs up now. [force]: you confirmed it's fine that this phone has far less than the backup. Gives true when it's saved. */
export function syncNow(force = false) {
  if (!ready()) return Promise.resolve(false);
  if (running) { again = true; return running; }
  running = (async () => {
    try {
      const why = blocked();
      if (why === 'sample') { await save({ err: 'Backup is paused while sample data is loaded. Remove it in Settings.' }); return false; }
      if (why && !(force && why === 'shrunk')) { await save({ err: why }); return false; }
      if (!hasData() && !cfg().sha) { if (await remoteInfo()) { await save({ err: 'empty' }); return false; } await save({ dirty: false, err: '' }); return true; }
      const send = () => putFile(path(), new TextEncoder().encode(JSON.stringify(fullBackup())), `${cfg().user}: ${plural(DB.workouts.length, 'workout')}, ${new Date().toISOString().slice(0, 16).replace('T', ' ')}`, cfg().sha);
      let sha = await send();
      if (!sha) {
        // The version on GitHub isn't the one this phone last saved (another phone, or a fresh setup): add what it has that this phone lacks, so nothing is lost, then save.
        const info = await remoteInfo(), there = info && await download();
        if (there) await applyBackup({ ...there, merge: true });
        await save({ sha: info?.sha ?? null });
        sha = await send();
        if (!sha) throw new SyncError('GitHub was changing at the same moment. It will try again.');
      }
      await save({ sha, at: Date.now(), count: DB.workouts.length, dirty: again, err: '' });
      if (cfg().pics) await syncPics();
      return true;
    } catch (e) {
      await save({ err: e instanceof SyncError ? e.message : `Backup failed: ${e.message}` }); return false;
    } finally { running = null; refresh(); if (again) { again = false; schedule(5e3); } }
  })();
  return running;
}
/** Your own pictures (exercise photos, Reference Mode photos): new and changed ones go up, deleted ones come off. */
async function syncPics() {
  const done = cfg().picsDone, ids = [...state.pics.keys()].filter(id => !id.startsWith('bin:'));
  for (const id of ids) {
    const blob = await Store.get(`pic:${id}`); if (!blob || done[id]?.size === blob.size) continue;
    const bytes = new Uint8Array(await blob.arrayBuffer()), sha = await putFile(picPath(id), bytes, `${cfg().user}: picture`, done[id]?.sha ?? (await remoteInfo(picPath(id)))?.sha);
    if (sha) { done[id] = { size: blob.size, sha }; await save({}); }
  }
  for (const id of Object.keys(done).filter(id => !ids.includes(id))) {
    const r = await gh(`contents/${picPath(id)}`, { method: 'DELETE', body: { message: `${cfg().user}: picture removed`, sha: done[id].sha } });
    if (r.ok || r.status === 404 || r.status === 409 || r.status === 422) { delete done[id]; await save({}); }
  }
}
let due = 0;
/** Backs up in [ms], unless one is already due sooner (a later small change must not push back the save after a workout). */
function schedule(ms) { const at = Date.now() + ms; if (due && due <= at) return; clearTimeout(timer); due = at; timer = setTimeout(() => { due = 0; syncNow(); }, ms); }
on('saved', keys => {
  if (!keys.some(k => !['active', 'device', 'sync'].includes(k))) return;
  if (!cfg().dirty) save({ dirty: true });
  if (ready()) schedule(120e3);   // a burst of edits becomes one save
});
on('finished', () => { if (ready()) schedule(1500); });
addEventListener('online', () => { if (ready() && cfg().dirty) schedule(2e3); });
document.addEventListener('visibilitychange', () => { if (document.hidden && ready() && cfg().dirty && !running) syncNow(); });
api.sync = syncNow;

/** Puts the backup (the latest, or an earlier version [ref]) on this phone in place of what's here, with your pictures. */
async function restore(ref) {
  const b = await download(ref);
  if (!b) throw new SyncError('There is no backup under that username yet.');
  await applyBackup({ ...b, merge: false });
  const info = ref ? null : await remoteInfo();
  clearTimeout(timer); due = 0;   // putting it in place counts as a change, but there's nothing new to send
  await save({ sha: ref ? cfg().sha : info?.sha ?? null, at: ref ? cfg().at : Date.now(), count: DB.workouts.length, dirty: !!ref, err: '' });
  if (cfg().pics && !ref) {
    const r = await gh(`contents/users/${cfg().user}/pics`), done = {};
    for (const f of r.ok ? await r.json() : []) {
      if (!f.name.endsWith('.jpg')) continue;
      const pic = await gh(`contents/${f.path.split('/').map(encodeURIComponent).join('/')}`, { raw: true }); if (!pic.ok) continue;
      const blob = await pic.blob(), id = decodeURIComponent(f.name.slice(0, -4));
      await setPic(id, new Blob([blob], { type: 'image/jpeg' })); done[id] = { size: blob.size, sha: f.sha };
    }
    await save({ picsDone: done, dirty: false });
  }
  return b;
}

// ---------- Copies on this phone ----------
const SNAP = 'snap:', day = (t = Date.now()) => new Date(t).toLocaleDateString('en-CA');
/** Keeps a copy now. Daily ones are named by date (the newest 7 stay); ones made before an import or restore by the minute (newest 3). */
async function snapshot(before = false) {
  if (!hasData() || sampleLoaded()) return;
  const key = SNAP + (before ? `before ${new Date().toISOString().slice(0, 16)}` : day());
  await Store.save({ [key]: JSON.stringify(fullBackup()) });
  const keys = await Store.keysWith(SNAP), old = k => k.startsWith(SNAP + 'before');
  await Store.del([...keys.filter(k => !old(k)).sort().slice(0, -7), ...keys.filter(old).sort().slice(0, -3)]);
}
on('beforeRestore', () => snapshot(true));
on('boot', async () => {
  if (!(await Store.keysWith(SNAP + day())).length) await snapshot();
  if (ready() && (cfg().dirty || Date.now() - cfg().at > 864e5)) schedule(4e3);
  if (!embedded) navigator.storage?.persist?.().catch(() => {});
});
S.snaps = st => {
  if (!st.list) { loadSnaps(st); return topBar('Copies on this phone') + '<div class="scroll"><p class="sub">Loading…</p></div>'; }
  return topBar('Copies on this phone') + `<div class="scroll"><p class="sub small">Loadout keeps a copy of your data on this phone once a day for a week, and one before every import or restore. They undo a mistake. They don't survive clearing website data or losing the phone: that's what the private repo backup is for.</p>
    ${st.list.length ? '' : '<p class="sub">No copies yet. The first one is made the day after you start logging.</p>'}
    ${st.list.map(s => `<div class="card row"><div class="grow"><b>${esc(s.name)}</b><p class="sub small">${plural(s.workouts, 'workout')} · ${plural(s.routines, 'routine')}</p></div>${act('snapRestore', 'Restore', 'btn', `data-k="${esc(s.key)}" style="width:auto;padding:8px 16px"`)}</div>`).join('')}</div>`;
};
async function loadSnaps(st) {
  const list = [];
  for (const key of (await Store.keysWith(SNAP)).sort().reverse()) {
    try { const o = JSON.parse(await Store.get(key)), k = key.slice(SNAP.length); list.push({ key, workouts: o.workouts.length, routines: o.routines.length, name: k.startsWith('before') ? `Before a restore, ${Units.date(new Date(k.slice(7) + 'Z').getTime())}` : Units.date(new Date(k + 'T12:00').getTime()) }); } catch { /* a damaged copy is left out */ }
  }
  st.list = list; if (top() === st) redraw();
}

// ---------- Screens ----------
const ago = t => { const m = Math.round((Date.now() - t) / 60e3); return m < 1 ? 'just now' : m < 60 ? `${m} min ago` : m < 1440 ? `${plural(Math.round(m / 60), 'hour')} ago` : `${plural(Math.round(m / 1440), 'day')} ago`; };
const problem = () => cfg().err === 'empty' ? 'This phone has no data, but your backup does. Nothing was overwritten.'
  : cfg().err === 'shrunk' ? `This phone has ${plural(DB.workouts.length, 'workout')}, far fewer than the ${cfg().count} in your backup, so the backup was left alone.` : cfg().err;
/** One line on how the backup is doing: [text, 'ok' | 'warn' | 'off']. */
function status() {
  if (!ready()) return ['Not set up. Your data is only on this phone.', 'off'];
  if (cfg().err) return [problem(), 'warn'];
  if (running) return ['Backing up…', 'ok'];
  if (!cfg().at) return ['Not backed up yet.', 'warn'];
  return [`Backed up ${ago(cfg().at)}${cfg().dirty ? ' (changes waiting)' : ''}`, cfg().dirty && Date.now() - cfg().at > 2 * 864e5 ? 'warn' : 'ok'];
}
const fixButtons = () => cfg().err === 'empty' ? act('syncRestore', 'Restore my backup to this phone', 'btn go')
  : cfg().err === 'shrunk' ? act('syncRestore', 'Restore my backup to this phone', 'btn go') + act('syncForce', 'Back up this phone anyway', 'btn')
  : cfg().err && ready() ? act('syncNow', 'Try again', 'btn') : '';
/** Redraws the status wherever it's showing. */
function refresh() { if (['home', 'settings'].includes(top().s) && !$('#sheet').innerHTML && !$('#cover').innerHTML) redraw(); }

panel('home', 'sync', 95, () => {
  const [text, kind] = status();
  if (kind === 'off') return hasData() && !sampleLoaded() && !DB.device.syncNag ? `<div class="card syncnote"><p><b>Your workouts are only on this phone.</b> Clearing website data or losing the phone would erase them.</p><div class="row">${act('syncSetup', 'Set up backup', 'btn go')}${act('syncLater', 'Not now', 'btn')}</div></div>` : '';
  return kind === 'warn' ? `<div class="card syncnote warn"><p><b>Backup needs a look.</b> ${esc(text)}</p>${fixButtons()}</div>` : `<p class="sub small center">☁ ${esc(text)}</p>`;
});
panel('settings', 'sync', 10, () => {
  const [text, kind] = status(), on_ = ready();
  return `<div class="card" style="display:grid;gap:10px"><h3>Backup to your private repo</h3>
    <p class="sub small">Saves everything to a private GitHub repo after each workout. Every save is kept as a version, so nothing can be lost by clearing or losing this phone.</p>
    <p class="${kind === 'warn' ? 'orange' : kind === 'ok' ? 'green' : 'sub'}">${esc(text)}</p>
    ${on_ ? `<p class="sub small">Repo ${esc(cfg().repo)} · username ${esc(cfg().user)}</p>${fixButtons()}${cfg().err ? '' : act('syncNow', 'Back up now', 'btn go')}
      ${act('syncVersions', 'Bring back an earlier version', 'btn')}${act('syncPics', cfg().pics ? 'Your pictures are backed up too: turn off' : 'Back up your pictures too: turn on', 'btn')}${act('syncSetup', 'Change repo, username or access key', 'btn')}${act('syncOff', 'Turn off backup', 'btn red')}`
      : act('syncSetup', 'Set up backup', 'btn go')}
    ${act('go', 'Copies on this phone', 'btn', 'data-s="snaps"')}</div>`;
});

/** The setup form (a pop-up, so it also works on top of the welcome). */
async function setup() {
  const c = cfg();
  const ok = await sheet(`<h3>Backup to your private repo</h3><p class="sub small">Enter the three things you were given. If you were sent them as one line, paste it into the first box.</p>
    <label class="field"><span>Repo (owner/name)</span><input id="sy-repo" value="${esc(c.repo)}" placeholder="owner/loadout-data" autocomplete="off" autocapitalize="none" spellcheck="false"></label>
    <label class="field"><span>Your username (picks your folder)</span><input id="sy-user" value="${esc(c.user)}" placeholder="e.g. mike" autocomplete="off" autocapitalize="none" spellcheck="false"></label>
    <label class="field"><span>Access key</span><input id="sy-token" type="password" value="${esc(c.token)}" placeholder="github_pat_…" autocomplete="off" autocapitalize="none" spellcheck="false"></label>
    <p class="sub small">The key is kept only in this browser on this phone. Whoever owns the repo can see what's backed up there.</p>
    <button class="btn go" data-a="syncConnect">Connect</button><button class="btn sub" data-pick="">Cancel</button><p class="orange small" id="sy-msg" role="alert"></p>`);
  return ok;
}
async function connect() {
  const msg = t => { $('#sy-msg').textContent = t; };
  let [repo, user, token] = ['#sy-repo', '#sy-user', '#sy-token'].map(s => $(s).value.trim());
  const parts = repo.split(/[\s,|]+/).filter(Boolean);
  if (parts.length === 3) [repo, user, token] = parts;   // pasted as one line
  repo = repo.replace(/^https?:\/\/github\.com\//, '').replace(/\.git$/, '').replace(/\/$/, ''); user = user.toLowerCase();
  if (!/^[\w.-]+\/[\w.-]+$/.test(repo)) return msg('The repo looks like owner/name, for example sam/loadout-data.');
  if (!/^[a-z0-9][a-z0-9_-]{0,29}$/.test(user)) return msg('The username can use letters, numbers, - and _ (up to 30).');
  if (token.length < 20) return msg("That access key looks too short.");
  msg('Checking…');
  const old = { ...cfg() }, same = old.repo === repo && old.user === user;
  Object.assign(DB.sync, { repo, user, token, on: true, err: '', ...(same ? {} : { sha: null, at: 0, count: 0, picsDone: {} }) });
  try {
    const r = await gh('');
    if (r.status === 404) throw new SyncError("GitHub can't find that repo with this access key. Check the repo name and that the key covers it.");
    if (!r.ok) throw new SyncError(`GitHub answered ${r.status}.`);
    if ((await r.json()).private !== true) throw new SyncError('That repo is public, so anyone could read your data. Make it private on GitHub, then try again.');
    const there = await remoteInfo();
    await save({});
    $('#sheet').innerHTML = '';
    if (there && !hasData()) return doRestore(`Found a backup for "${user}". Put it on this phone?`);
    if (there && cfg().sha !== there.sha) {
      const v = await sheet(`<h3>There's already a backup for "${esc(user)}"</h3><p>What should happen?</p><button class="btn go" data-pick="merge">Keep both: add the backup's workouts to this phone</button><button class="btn" data-pick="restore">Replace this phone with the backup</button><button class="btn sub" data-pick="">Decide later (backup stays off)</button>`);
      if (v === 'restore') return doRestore();
      if (!v) { await save({ on: false }); return refresh(); }
    }
    toast('Connected. Backing up…'); const done = await syncNow(); toast(done ? 'Backed up.' : problem(), 5000);
  } catch (e) {
    Object.assign(DB.sync, old); await save({});
    if ($('#sy-msg')) msg(e instanceof SyncError ? e.message : `Couldn't connect: ${e.message}`); else toast(e.message, 6000);
  }
}
async function doRestore(question = 'Replace what is on this phone with your backup? A copy of what is here now is kept under Copies on this phone.') {
  if (DB.active) return toast('Finish or discard the routine in progress first.');
  if (!await confirm(question, 'Restore', 'go')) return refresh();
  toast('Restoring…', 60e3);
  try { const b = await restore(); toast(`Restored ${plural(b.workouts.length, 'workout')} and ${plural(b.routines.length, 'routine')}.`, 5000); }
  catch (e) { await save({ err: e.message }); toast(e.message, 6000); }
  refresh();
}
S.syncVersions = st => {
  if (!st.list) {
    gh(`commits?path=${encodeURIComponent(path())}&per_page=30`).then(r => r.ok ? r.json() : Promise.reject(new SyncError(`GitHub answered ${r.status}.`)))
      .then(l => { st.list = l.map(c => ({ sha: c.sha, at: new Date(c.commit.committer.date).getTime(), note: c.commit.message.split('\n')[0] })); }, e => { st.list = []; st.err = e.message; }).then(() => { if (top() === st) redraw(); });
    return topBar('Earlier versions') + '<div class="scroll"><p class="sub">Loading…</p></div>';
  }
  return topBar('Earlier versions') + `<div class="scroll"><p class="sub small">Every backup is kept. Pick one to put it on this phone in place of what's here. A copy of what's here now is kept first.</p>${st.err ? `<p class="orange">${esc(st.err)}</p>` : ''}
    ${st.list.map(v => `<button class="card" data-a="syncVersion" data-id="${esc(v.sha)}"><b>${Units.date(v.at)}, ${new Date(v.at).toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' })}</b><p class="sub small">${esc(v.note)}</p></button>`).join('')}</div>`;
};
Object.assign(A, {
  syncSetup: setup, syncConnect: connect,
  syncNow: async () => { toast('Backing up…'); const ok = await syncNow(); toast(ok ? 'Backed up.' : problem(), 5000); },
  syncForce: async () => { if (await confirm('Save this phone as the newest backup? Earlier versions stay available under "Bring back an earlier version".', 'Back up anyway', 'go')) { const ok = await syncNow(true); toast(ok ? 'Backed up.' : problem(), 5000); } },
  syncRestore: () => doRestore(),
  syncLater: () => { DB.device.syncNag = true; put('device'); redraw(); },
  syncPics: async () => { await save({ pics: !cfg().pics }); redraw(); if (cfg().pics) syncNow(); },
  syncOff: async () => { if (await confirm('Turn off backup on this phone? What is already in the repo stays there.', 'Turn off')) { await save({ on: false, token: '', err: '' }); redraw(); } },
  syncVersions: () => go('syncVersions'),
  syncVersion: async d => {
    if (DB.active) return toast('Finish or discard the routine in progress first.');
    if (!await confirm('Put this version on this phone in place of what is here?', 'Restore this version', 'go')) return;
    try { const b = await restore(d.id); toast(`Restored ${plural(b.workouts.length, 'workout')}. It becomes the newest backup at the next save.`, 6000); } catch (e) { toast(e.message, 6000); }
  },
  snapRestore: async d => {
    if (DB.active) return toast('Finish or discard the routine in progress first.');
    if (!await confirm('Put this copy back in place of what is here now?', 'Restore', 'go')) return;
    try { await applyBackup({ ...await C.readBackup(new Blob([await Store.get(d.k)])), merge: false }); toast('Restored.'); top().list = null; redraw(); } catch (e) { toast(e.message, 6000); }
  },
});
