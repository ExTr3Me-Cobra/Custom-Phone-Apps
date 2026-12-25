// Backup to a private repo (against a pretend GitHub), the copies on the phone, the Recycle Bin and the Hevy import.
// Run: python3 -m http.server 8123 &  then  PORT=8123 node tools/test/sync.js
const { chromium, devices } = require('playwright'); const assert = require('assert');
const URL_ = `http://localhost:${process.env.PORT || 8123}/`;
const repo = { private: true, files: new Map(), commits: [], puts: 0, token: 'github_pat_goodgoodgoodgoodgood' };
let n = 0;
/** A pretend GitHub with one repo, sam/loadout-data. */
async function github(route) {
  const req = route.request(), u = new URL(req.url()), m = u.pathname.match(/^\/repos\/sam\/loadout-data\/?(.*)$/), json = (status, body) => route.fulfill({ status, contentType: 'application/json', headers: { 'access-control-allow-origin': '*' }, body: JSON.stringify(body) });
  if (req.method() === 'OPTIONS') return route.fulfill({ status: 204, headers: { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': '*' } });
  if (req.headers().authorization !== `Bearer ${repo.token}`) return json(401, {});
  if (!m) return json(404, {});
  const [kind, ...rest] = m[1].split('/'), path = decodeURIComponent(rest.join('/'));
  if (!m[1]) return json(200, { private: repo.private });
  if (kind === 'commits') return json(200, repo.commits.filter(c => c.path === u.searchParams.get('path')).reverse().map(c => ({ sha: c.sha, commit: { message: c.message, committer: { date: c.date } } })));
  if (kind !== 'contents') return json(404, {});
  const f = repo.files.get(path);
  if (req.method() === 'GET') {
    const ref = u.searchParams.get('ref'), old = ref && repo.commits.find(c => c.sha === ref);
    const dir = [...repo.files].filter(([p]) => p.startsWith(path + '/'));
    if (!f && dir.length) return json(200, dir.map(([p, v]) => ({ name: p.split('/').pop(), path: p, sha: v.sha })));
    if (!f) return json(404, {});
    if ((req.headers().accept || '').includes('raw')) return route.fulfill({ status: 200, headers: { 'access-control-allow-origin': '*' }, body: old ? old.body : f.body });
    return json(200, { sha: f.sha });
  }
  if (req.method() === 'PUT') {
    const b = JSON.parse(req.postData());
    if (f && b.sha !== f.sha) return json(b.sha ? 409 : 422, {});
    const sha = `sha${++n}`, body = Buffer.from(b.content, 'base64'); repo.files.set(path, { sha, body }); repo.puts++;
    repo.commits.push({ sha: `c${n}`, path, message: b.message, date: new Date().toISOString(), body });
    return json(f ? 200 : 201, { content: { sha } });
  }
  if (req.method() === 'DELETE') { repo.files.delete(path); return json(200, {}); }
  return json(405, {});
}
(async () => {
  const br = await chromium.launch(), errs = [];
  const phone = async () => {
    const ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 }); await ctx.route('https://api.github.com/**', github);
    const p = await ctx.newPage(); p.setDefaultTimeout(5000);
    p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && !/401|404|409|422/.test(m.text()) && errs.push(m.text()));
    // Before the page's own code: this phone has already been through the welcome.
    await p.addInitScript(() => { if (!localStorage.t) { localStorage.t = 1; const r = indexedDB.open('loadout', 1); r.onupgradeneeded = () => r.result.createObjectStore('kv'); r.onsuccess = () => { const t = r.result.transaction('kv', 'readwrite'); t.objectStore('kv').put({ platform: 'ios', syncNag: false }, 'device'); t.objectStore('kv').put({ onboarded: true, bw: 185, age: 30, male: true }, 'profile'); }; } });
    await p.goto(URL_); await p.waitForSelector('.tabs'); await p.reload(); await p.waitForSelector('.tabs');
    return { p, ctx, tap: s => p.locator(s).first().tap(), text: () => p.locator('#screen').innerText(), toast: () => p.locator('#toast').innerText() };
  };
  const fill = async (a, r, u, t) => { await a.p.locator('#sy-repo').fill(r); await a.p.locator('#sy-user').fill(u); await a.p.locator('#sy-token').fill(t); await a.tap('[data-a=syncConnect]'); };
  const setup = async a => { await a.tap('[data-v=settings]'); await a.tap('[data-a=syncSetup]'); };
  const upload = () => JSON.parse(repo.files.get('users/mike/backup.json').body.toString());

  // Phone A: import an Android backup, connect, and the backup goes up.
  const a = await phone();
  await a.tap('[data-v=settings]');
  let [fc] = await Promise.all([a.p.waitForEvent('filechooser'), a.tap('[data-a=import]')]); await fc.setFiles(__dirname + '/fixtures/android-backup.zip'); await a.tap('[data-pick=y]'); await a.p.waitForTimeout(300);
  await a.tap('[data-a=syncSetup]');
  await fill(a, 'sam/loadout-data', 'Mike', 'github_pat_wrongwrongwrongwrong'); await a.p.waitForFunction(() => /refused the access key/.test(document.querySelector('#sy-msg')?.textContent));
  repo.private = false; await fill(a, 'sam/loadout-data', 'Mike', repo.token); await a.p.waitForFunction(() => /public/.test(document.querySelector('#sy-msg')?.textContent)); repo.private = true;
  await fill(a, 'sam/loadout-data', 'Mike', repo.token);
  await a.p.waitForFunction(() => /Backed up\./.test(document.querySelector('#toast').textContent));
  assert.equal(upload().workouts.length, 1); assert.equal(upload().app, 'Loadout'); assert(!JSON.stringify(upload()).includes('github_pat'), 'the key must never be in the backup');
  assert((await a.text()).includes('Backed up just now'));

  // A finished workout is backed up by itself.
  await a.tap('[data-v=workout]'); await a.tap('[data-a=start]'); await a.p.waitForSelector('#it0'); await a.tap('[data-a=tick]'); await a.p.waitForTimeout(300);
  if (await a.p.locator('#sheet [data-pick]').count()) await a.tap('#sheet [data-pick]');
  for (let i = 0; i < 6 && await a.p.locator('#sheet [data-pick]').count() === 0; i++) { await a.tap('.top [data-a=finish]').catch(() => {}); await a.p.waitForTimeout(200); }
  await a.tap('[data-pick=y]');
  const before = repo.puts; await a.p.waitForTimeout(3500); assert(repo.puts > before, 'no backup after a workout'); assert.equal(upload().workouts.length, 2);

  // Phone B (new or wiped): the same three things bring everything back.
  const b = await phone(); await setup(b); await fill(b, 'sam/loadout-data mike ' + repo.token, '', '');
  await b.p.waitForSelector('[data-pick=y]'); assert((await b.p.locator('#sheet').innerText()).includes('Found a backup')); await b.tap('[data-pick=y]');
  await b.p.waitForFunction(() => /Restored 2 workouts/.test(document.querySelector('#toast').textContent));
  await b.tap('[data-v=home]'); assert((await b.text()).includes('Test <b>Push</b>'));

  // A phone that lost its data never overwrites the backup: it offers to restore instead.
  await b.p.evaluate(() => new Promise(ok => { const r = indexedDB.open('loadout', 1); r.onsuccess = () => { const t = r.result.transaction('kv', 'readwrite'); for (const k of ['workouts', 'routines', 'custom']) t.objectStore('kv').put([], k); t.oncomplete = ok; }; }));
  await b.p.reload(); await b.p.waitForSelector('.tabs'); const puts = repo.puts;
  await b.tap('[data-v=settings]'); await b.tap('[data-a=syncNow]'); await b.p.waitForTimeout(600);
  assert.equal(repo.puts, puts, 'an empty phone overwrote the backup'); assert((await b.text()).includes('This phone has no data, but your backup does'));
  await b.tap('[data-a=syncRestore]'); await b.tap('[data-pick=y]'); await b.p.waitForFunction(() => /Restored 2 workouts/.test(document.querySelector('#toast').textContent));

  // Earlier versions, and copies on the phone.
  await b.tap('[data-a=syncVersions]'); await b.p.waitForSelector('[data-a=syncVersion]'); assert((await b.p.locator('[data-a=syncVersion]').count()) >= 2);
  await b.p.locator('[data-a=syncVersion]').last().tap(); await b.tap('[data-pick=y]'); await b.p.waitForFunction(() => /Restored 1 workout\./.test(document.querySelector('#toast').textContent));
  await b.tap('[data-a=back]'); await b.tap('[data-s=snaps]'); await b.p.waitForSelector('[data-a=snapRestore]'); assert((await b.text()).includes('Before a restore'));

  // Recycle Bin: a deleted routine comes back.
  await a.tap('.top [data-a=back]').catch(() => {}); await a.tap('[data-v=workout]'); await a.tap('[data-a=routineMenu]'); await a.tap('[data-pick=del]'); await a.tap('[data-pick=y]');
  await a.p.waitForTimeout(200); assert.equal(await a.p.locator('[data-a=routineMenu]').count(), 0);
  await a.p.evaluate(() => document.querySelector('[data-a=tab][data-v=home]').click()); await a.p.evaluate(async () => { const { go } = await import('./js/ui.js'); go('bin'); });
  await a.p.waitForSelector('[data-a=binRestore]'); assert((await a.text()).includes('Saved routine')); await a.tap('[data-a=binRestore]'); await a.p.waitForTimeout(200);
  assert((await a.text()).includes('The Recycle Bin is empty')); await a.tap('[data-a=back]'); await a.tap('[data-v=workout]'); assert.equal(await a.p.locator('[data-a=routineMenu]').count(), 1);

  // Hevy import: match, skip, make one of your own, and a routine from a name done twice.
  await a.p.evaluate(async () => { const { A } = await import('./js/ui.js'); window.hevy = A.hevyImport; });
  [fc] = await Promise.all([a.p.waitForEvent('filechooser'), a.p.evaluate(() => window.hevy())]); await fc.setFiles(__dirname + '/fixtures/hevy.csv');
  await a.p.waitForSelector('[data-a=hevyAsk]'); await a.tap('[data-a=hevyGo]'); assert((await a.toast()).includes('still to go'));
  const ask = async (name, pick) => { await a.p.locator('[data-a=hevyAsk]', { hasText: name }).tap(); await a.tap(`[data-pick=${pick}]`); };
  await ask('Bench Press (Barbell)', 'use'); await ask('Weird Band Thing', 'new'); await ask('Plank', 'use'); await ask('Skip Me', 'skip');
  assert((await a.text()).includes('✓ All 4 done · 1 not imported'));
  await a.tap('.btn[data-a=hevyGo]'); await a.p.waitForSelector('#sheet [data-pick=y]');
  assert((await a.p.locator('#sheet').innerText()).includes('Imported 2 routines from Hevy')); assert((await a.p.locator('#sheet').innerText()).includes('Made 1 routine')); await a.tap('#sheet [data-pick=y]');
  const got = await a.p.evaluate(async () => { const { DB } = await import('./js/core.js'); const w = DB.workouts.find(x => x.id === 'hevy_202610121802'); return { w, custom: DB.custom.map(e => e.n), routine: DB.routines.find(r => r.id === 'hevy_routine_push_day'), map: DB.files['hevy_map.json'] }; });
  assert.equal(got.w.items.length, 2); assert.deepEqual(got.w.items[0].sets[0], { f: false, x: true, wu: true, w: 95, r: 10 }); assert.equal(got.w.items[0].note, 'felt "good"'); assert.equal(got.w.end - got.w.start, 59 * 60e3);
  assert(got.custom.includes('Weird Band Thing')); assert.equal(got.routine.items.length, 2); assert(got.map.includes('Skip Me'));

  console.log('sync ok, errors', errs); await br.close(); if (errs.length) process.exit(1);
})().catch(e => { console.error(e); process.exit(1); });
