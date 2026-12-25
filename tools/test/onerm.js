// 1 Rep Max mode on an iPhone-sized screen: the button, the list (sort, filter, search, add, remove to the Recycle Bin), a test
// (notes, typing, ticking, an unusually high number, reload, finish), the saved workout and the rank it sets.
// Run: python3 -m http.server 8205 &  then  PORT=8205 node tools/test/onerm.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert');
(async () => {
  const br = await chromium.launch(); const ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000); const errs = [];
  p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() == 'error' && errs.push(m.text())); p.on('response', r => r.status() >= 400 && errs.push(r.status() + r.url()));
  const tap = s => p.locator(s).first().tap(); const shot = n => process.env.SHOTS && p.screenshot({ path: `${process.env.SHOTS}/${n}.png` }); const txt = () => p.locator('#screen').innerText();
  const db = f => p.evaluate(f => import('./js/core.js').then(c => new Function('DB', 'C', `return (${f})(DB, C)`)(c.DB, c)), f.toString());
  const narrow = async () => assert(!await p.evaluate(() => document.documentElement.scrollWidth > innerWidth), 'nothing wider than the screen');
  await p.goto('http://localhost:' + (process.env.PORT || 8205) + '/'); await require('./firstrun')(p, 'ios'); await p.waitForSelector('.tabs');
  await tap('[data-a=sample]'); await p.waitForTimeout(300);

  // The button on the Workout tab, and the list.
  await tap('[data-v=workout]'); assert((await txt()).includes('1 REP MAX MODE')); await shot('o01button');
  await tap('[data-a=oList]'); await p.waitForSelector('.o-row'); await p.waitForTimeout(400); await shot('o02entry'); await p.waitForTimeout(2300);
  assert.equal(await p.locator('.o-fire').count(), 0, 'the opening effect cleans up after itself');
  assert((await txt()).includes('Pick an exercise to test your true one-rep max')); await shot('o03list'); await narrow();
  const rows = await p.locator('.o-row').count(); assert(rows >= 5, 'sample exercises are listed');
  assert((await p.locator('.o-row').first().innerText()).includes('Completed'));
  // Sort by lowest rank, then back; filter out the untested ones (none are tested yet).
  await tap('[data-a=oSort]'); await tap('[data-pick=low]'); assert((await txt()).includes('Sort: Lowest rank'));
  const pcts = await p.evaluate(() => import('./js/core.js').then(c => { const r = c.allRanks(); return [...document.querySelectorAll('.o-row [data-a=oOpen]')].map(b => r.get(b.dataset.id)?.pct ?? -1); }));
  assert.deepEqual(pcts, [...pcts].sort((a, b) => a - b), 'sorted by rank');
  await tap('[data-a=oFilter]'); await tap('[data-a=oFlip][data-k=untested]'); await shot('o04filter'); await tap('#sheet [data-pick]');
  assert((await txt()).includes('Filter (1 of 2)') && (await txt()).includes('No exercises match the filter.')); assert.equal(await p.locator('.o-row').count(), 0);
  await tap('[data-a=oFilter]'); await tap('[data-a=oFlip][data-k=untested]'); await tap('#sheet [data-pick]'); assert.equal(await p.locator('.o-row').count(), rows);
  await tap('[data-a=oSort]'); await tap('[data-pick=most]');
  // Search.
  await tap('[data-a=oSearch]'); await p.locator('#oq').fill('zzz'); assert((await txt()).includes('No exercise in your list matches "zzz"'));
  await p.locator('#oq').fill('bench'); assert(await p.locator('.o-row').count() >= 1); await shot('o05search'); await tap('.o-search [data-a=oSearch]'); assert.equal(await p.locator('.o-row').count(), rows);

  // Add an exercise that hasn't been done, then remove it: it goes to the Recycle Bin and comes back.
  const fresh = await db((DB, C) => [...DB.exercises.values()].find(e => e.t === 'WEIGHT' && C.covers(e.i) && e.n.includes('Front Squat') && !DB.workouts.some(w => w.items.some(i => i.ex === e.i))).n);
  await tap('[data-a=oAdd]'); await p.locator('#q').fill(fresh); await p.waitForTimeout(300); await tap('[data-a=pick]'); await p.waitForSelector('.o-row');
  assert.equal(await p.locator('.o-row').count(), rows + 1); assert((await txt()).includes('Not completed yet'));
  assert.equal((await db(DB => JSON.parse(DB.files['onerm_list.json']))).length, 1); await shot('o06added');
  await tap('[data-a=oRemove]'); await tap('[data-pick=y]'); await p.waitForFunction(n => document.querySelectorAll('.o-row').length === n, rows);
  assert.deepEqual(await db(DB => [DB.bin[0].kind, Object.keys(DB.bin[0].data), DB.files['onerm_list.json']]), ['onerm', ['exerciseId'], '[]']);
  await p.evaluate(() => Promise.all([import('./js/ui.js'), import('./js/core.js')]).then(([u, c]) => u.restoreFromBin(c.DB.bin[0].id).then(() => u.render())));
  assert.equal(await p.locator('.o-row').count(), rows + 1);
  // A reload keeps the list.
  await p.waitForTimeout(300); await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=workout]'); await tap('[data-a=oList]'); await p.waitForSelector('.o-row'); assert.equal(await p.locator('.o-row').count(), rows + 1);

  // A test of the bench press: the plan comes from your best, the notes from the app's file.
  const bench = await db(DB => DB.workouts.flatMap(w => w.items.map(i => i.ex)).find(id => id.includes('Bench_Press')));
  await tap(`.o-row [data-a=oOpen][data-id="${bench}"]`); await p.waitForSelector('#osets'); await p.waitForTimeout(2700);
  let t = await txt(); await shot('o07test'); await narrow();
  for (const s of ['1RM: ', 'Now: ', 'Warm-up plan', 'Based on your current best of about', '(attempt 2, 100%)', 'Optional attempt 3', 'Form', 'Safety', 'Stop straight away for sharp or joint pain', 'Your sets & attempts', 'RANK UP', 'FINISH TEST', 'Log the total weight: the bar plus all plates']) assert(t.includes(s), `test screen says "${s}"`);
  assert(/spotter/i.test(t), "the exercise's own safety notes are shown");
  // The first set starts from the set your rank comes from.
  const start = await db(DB => DB.onermTest.rows[0]); assert(start.w > 0 && start.r > 0 && start.x === false);
  // Folding a card is remembered.
  await tap('[data-a=oFold][data-t="Form"]'); assert.equal(await p.locator('[data-a=oFold][data-t="Form"]').getAttribute('aria-expanded'), 'false'); assert.deepEqual(await db(DB => DB.onermFolded), ['Form']);
  // Finishing with nothing ticked says why.
  await tap('#ofin'); assert.equal(await p.locator('#oerr').innerText(), 'Tick at least one completed set first.');
  // An unusually high number asks first; "No" unticks it.
  const w0 = p.locator('input[data-k=w][data-i="0"]'), r0 = p.locator('input[data-k=r][data-i="0"]');
  await w0.fill('2000'); await r0.fill('1'); await tap('.tick[data-i="0"]'); await p.waitForSelector('#sheet .o-no'); await shot('o08unusual');
  assert((await p.locator('#sheet').innerText()).includes('2000 lbs has been detected as unusually high. Are you sure?')); await tap('#sheet .o-no');
  assert.equal(await p.locator('.o-set.done').count(), 0);
  // A warm-up single, then a real one far above the sample bests (but believable): it ranks up as it's ticked.
  const top = Math.round(start.w * 1.45 / 5) * 5; await w0.fill(String(start.w)); await r0.fill('3'); await tap('.tick[data-i="0"]'); await p.waitForTimeout(200);
  if (await p.locator('#sheet [data-pick]').count()) await tap('#sheet [data-pick]');
  await tap('[data-a=oAddSet]'); assert.equal(await p.locator('#osets .o-set').count(), 2); assert.equal(await p.locator('input[data-k=r][data-i="1"]').inputValue(), '3');
  await p.locator('input[data-k=w][data-i="1"]').fill(String(top)); await p.locator('input[data-k=r][data-i="1"]').fill('1');
  assert(/^\d+$|^N\/A$|^max$/.test(await p.locator('#on1').innerText()), 'the rank up column shows the reps needed');
  await tap('.tick[data-i="1"]'); await p.waitForSelector('#sheet .up'); await shot('o09rankup'); assert(/Rank up!|Ranked!/.test(await p.locator('#sheet').innerText()));
  while (await p.locator('#sheet [data-pick]').count()) { await tap('#sheet [data-pick]'); await p.waitForTimeout(100); }
  assert.equal(await p.locator('.o-set.done').count(), 2); assert(await p.locator('#ofin.hot').count(), 'Finish heats up once a set is in'); await shot('o10ticked');
  // Add and remove a spare set.
  await tap('[data-a=oAddSet]'); await tap('[data-a=oDel][data-i="2"]'); assert.equal(await p.locator('#osets .o-set').count(), 2);
  // The phone's back button and a reload both keep the test; the Workout tab offers it again.
  await p.waitForTimeout(400); await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=workout]'); assert((await txt()).includes('1 Rep Max test in progress')); await shot('o11resume');
  await tap('.o-resume'); await p.waitForSelector('#osets'); assert.equal(await p.locator('.o-set.done').count(), 2); assert.equal(await p.locator('input[data-k=w][data-i="1"]').inputValue(), String(top));
  // Back asks before throwing ticked sets away.
  await tap('[data-a=oLeave]'); assert((await p.locator('#sheet').innerText()).includes('Go back without saving?')); await tap('#sheet [data-pick=""]'); assert(await p.locator('#osets').count());
  // Finish: saved as a one-exercise workout marked as a test, and the rank comes from the single.
  const before = await db(DB => DB.workouts.length);
  await tap('.top [data-a=oFinish]'); await p.waitForSelector('.tabs, .scroll.center, .rank-chart, #sheet [data-pick]'); await p.waitForTimeout(500);
  // (The reload above forgot which rank-ups were already shown, so the rise shows once more here.)
  while (await p.locator('#sheet [data-pick]').count()) { await tap('#sheet [data-pick]'); await p.waitForTimeout(100); }
  await shot('o12done');
  const saved = await db((DB, C) => { const w = DB.workouts.find(x => x.test); return { n: DB.workouts.length, w, active: DB.active, test: DB.onermTest, rank: C.allRanks().get(w.items[0].ex).value, name: C.exercise(w.items[0].ex).n }; });
  assert.equal(saved.n, before + 1); assert.equal(saved.test, null); assert.equal(saved.active, null);
  assert.equal(saved.w.name, `1RM test: ${saved.name}`); assert.equal(saved.w.test, true); assert(saved.w.end >= saved.w.start && saved.w.bw > 0 && !('routine' in saved.w));
  assert.deepEqual(saved.w.items, [{ ex: bench, rest: 180, note: '', sets: [{ w: start.w, r: 3, f: false, x: true }, { w: top, r: 1, f: false, x: true }] }]);
  assert.equal(saved.rank, top, 'a single in a test is the rank, not an estimate');
  t = await txt(); assert(t.includes('Top ') && t.includes(saved.name), 'your rank shows after the test');
  await tap('.top [data-a=back]'); await p.waitForSelector('.tabs'); assert(await p.locator('.tabs .on[data-v=home]').count(), 'back from the rank goes Home');
  // The list now counts the test, and the test's numbers are the greyed-out ones next time. (Effects off from here on.)
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ xa: false })));
  await p.waitForTimeout(300); await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=workout]'); assert(!(await txt()).includes('test in progress'));
  await tap('[data-a=oList]'); await p.waitForSelector('.o-row'); assert((await p.locator(`.o-row:has([data-id="${bench}"])`).first().innerText()).includes('1RM tested 1 time'));
  await tap(`.o-row [data-a=oOpen][data-id="${bench}"]`); await p.waitForSelector('#osets'); assert((await txt()).includes('Greyed-out numbers: your last test'));
  assert.equal(await p.locator('input[data-k=w][data-i="0"]').getAttribute('placeholder'), String(start.w));
  // Leaving with nothing ticked just leaves.
  await tap('[data-a=oLeave]'); await p.waitForSelector('.o-row'); assert.equal(await db(DB => DB.onermTest), null);

  // A reps test (no weight box), with the effects switched off.
  const pull = await db((DB, C) => [...DB.exercises.values()].find(e => C.isReps(e.i) && C.covers(e.i) && e.t === 'BODYWEIGHT').i);
  assert(await p.evaluate(id => import('./js/ui.js').then(u => u.api.oneRmTest(id)), pull)); await p.waitForSelector('#osets'); await p.waitForTimeout(400);
  assert.equal(await p.locator('.o-fire').count(), 0, 'no effects when they are switched off'); assert.equal(await p.locator('input[data-k=w]').count(), 0);
  t = await txt(); assert(t.includes('Your sets') && t.includes('Then one all-out set') && t.includes('No weight to log')); await shot('o13reps');
  await tap('.tick[data-i="0"]'); await tap('#ofin'); assert.equal(await p.locator('#oerr').innerText(), 'Enter the reps you did.');
  await p.locator('input[data-k=r][data-i="0"]').fill('8'); await tap('#ofin'); await p.waitForSelector('.scroll.center, .tabs, .rank-chart, #sheet [data-pick]'); await p.waitForTimeout(400);
  while (await p.locator('#sheet [data-pick]').count()) { await tap('#sheet [data-pick]'); await p.waitForTimeout(100); }
  assert.deepEqual(await db(DB => DB.workouts.filter(w => w.test).map(w => w.items[0].sets).find(s => s[0].w == null)), [{ r: 8, f: false, x: true }]);
  // Ranks switched off: the button goes.
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ webRank: 'off' }).then(() => u.home('workout')))); await p.waitForSelector('.tabs .on[data-v=workout]'); assert(!(await txt()).includes('1 REP MAX MODE'));
  assert.deepEqual(errs, []);
  console.log('onerm ok'); await br.close();
})().catch(e => { console.error(e); process.exit(1); });
