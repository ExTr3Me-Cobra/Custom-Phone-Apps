// Home and ranks, walked like a user on an iPhone-sized screen: empty Home, sample data, the rank card and its muscle groups,
// choosing a group's exercises, the rank screen and its chart, how ranks work, the body-fat picker, the calendar and the
// completed-routines list, then a reload to prove what was saved. Also runs the standards check (tools/test/standards.mjs).
// Run: python3 -m http.server 8203 &  then  PORT=8203 node tools/test/ranks.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert');
require('child_process').execFileSync('node', [__dirname + '/standards.mjs'], { stdio: 'inherit' });
(async () => {
  const br = await chromium.launch(), ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000);
  const errs = []; p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && errs.push(m.text())); p.on('response', r => r.status() >= 400 && errs.push(r.status() + r.url()));
  const tap = s => p.locator(s).first().tap(), txt = (s = '#screen') => p.locator(s).first().innerText(), wait = ms => p.waitForTimeout(ms);
  const shot = n => process.env.SHOTS && p.screenshot({ path: `${process.env.SHOTS}/${n}.png` });
  const noOverflow = async n => assert(!await p.evaluate(() => document.documentElement.scrollWidth > innerWidth || [...document.querySelectorAll('.scroll *')].some(e => !e.closest('.scrollx') && e.getBoundingClientRect().right > innerWidth + 1)), 'wider than the screen: ' + n);
  const prof = () => p.evaluate(() => new Promise(ok => { const r = indexedDB.open('loadout'); r.onsuccess = () => { const q = r.result.transaction(r.result.objectStoreNames[0]).objectStore(r.result.objectStoreNames[0]).get('profile'); q.onsuccess = () => ok(q.result); }; }));
  await p.goto('http://localhost:' + (process.env.PORT || 8203) + '/'); await p.waitForSelector('.tabs');

  // Empty Home: the welcome, the "?" and no rank numbers yet.
  assert((await txt()).includes('Welcome to Loadout')); assert((await txt()).includes('Add your body weight (and age) in Settings'));
  await shot('r01-empty'); await noOverflow('empty home');
  await tap('.top [data-s=rankHelp]'); assert((await txt()).includes('1. The ranks') && (await txt()).includes('9. Sources')); await shot('r02-help'); await noOverflow('help');
  await tap('.help [data-s=bodyFat]'); assert((await txt()).includes('Body fat 18–24%')); await p.goBack(); await p.goBack(); await wait(150);

  // Sample data: a rank card with a heatmap, groups closed.
  await tap('[data-a=sample]'); await wait(400);
  assert((await txt()).includes('Current overall rank')); assert.equal(await p.locator('.group').count(), 0);
  const overall = await txt('.rank-card h2'); await shot('r03-home');
  await tap('[data-a=groups]'); await wait(150); assert((await txt()).includes('Rank Guide') && (await txt()).includes('Legend (Top 5%)') && (await txt()).includes('Not ranked yet'));
  await shot('r04-groups'); await noOverflow('groups');

  // Choose a group's exercises: untick all = left out, then back to the top two.
  const groups = await p.locator('.group [data-a=groupPick]').count(), g = await p.locator('.group [data-a=groupPick]').first().getAttribute('data-g');
  await tap('.group [data-a=groupPick]'); await p.waitForSelector('.gp-row'); await shot('r05-pick');
  while (await p.locator('.gp-row[aria-checked=true]').count()) await tap('.gp-row[aria-checked=true]');
  assert.equal(await p.locator('.gp-row[aria-checked=true]').count(), 0);
  await tap('[data-pick=save]'); await wait(250);
  assert((await txt()).includes('Left out')); assert.deepEqual(Object.values((await prof()).gp), [['-']]); assert(Object.keys((await prof()).gp)[0].endsWith('|' + g));
  assert.notEqual(await txt('.rank-card h2') + await txt('.rank-card .row p:nth-of-type(2)'), null);
  await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-a=groups]'); await wait(150); assert((await txt()).includes('Left out'), 'left out survives a reload');
  await tap(`[data-a=groupPick][data-g="${g}"]`); await p.waitForSelector('.gp-row'); await tap('.gp-row'); assert.equal(await p.locator('.gp-row[aria-checked=true]').count(), 1);
  await tap('[data-pick=save]'); await wait(250); assert(!(await txt()).includes('Left out')); assert.equal(Object.values((await prof()).gp)[0].length, 1);
  await tap(`[data-a=groupPick][data-g="${g}"]`); await tap('[data-pick=top]'); await wait(250); assert.deepEqual((await prof()).gp, {});
  assert.equal(await p.locator('.group [data-a=groupPick]').count(), groups); assert.equal(await txt('.rank-card h2'), overall);

  // The rank screen: header, chart you can drag, levels, who you're compared with, the set that earned it.
  await tap('.group .ex'); await p.waitForSelector('.rank-chart svg'); let t = await txt();
  for (const s of ['Your est. 1-rep max:', 'Where you sit', 'The levels for you', 'Beginner', 'Elite', 'Next rank (', "Who you're compared with", 'Body weight', 'The set that earned this rank', '👑']) assert(t.includes(s), 'rank screen: ' + s);
  const cap = await txt('.cap'); assert(cap.startsWith('● You: '));
  const box = await p.locator('.rank-chart svg').boundingBox();
  await p.locator('.rank-chart svg').scrollIntoViewIfNeeded(); const b2 = await p.locator('.rank-chart svg').boundingBox();
  await p.mouse.move(b2.x + b2.width * .8, b2.y + 80); await p.mouse.down(); await p.mouse.move(b2.x + b2.width * .9, b2.y + 80);
  assert((await txt('.cap')).includes(' · '), 'dragging reads a point'); await shot('r06-rank-probe');
  await p.mouse.up(); assert.equal(await txt('.cap'), cap); assert(box.width <= 390);
  await tap('.rank-who summary'); assert((await txt('.rank-who')).includes('Compared with men who lift at your body weight of 180 lbs'));
  await shot('r07-rank'); await noOverflow('rank'); await p.goBack(); await wait(200);

  // Body fat: pick, see it on the rank screen, reload, clear.
  await p.evaluate(() => document.querySelector('.top [data-s=rankHelp]').click()); await tap('.help [data-s=bodyFat]');
  assert.equal(await p.locator('.bf img').count(), 5); await p.waitForFunction(() => [...document.querySelectorAll('.bf img')].every(i => i.complete && i.naturalWidth > 0));
  await tap('.bf[data-v="5"]'); await wait(200); assert.equal((await prof()).bf, 5); assert((await txt()).includes('your lifts are ranked as if you weighed 163.3 lbs')); await shot('r08-bodyfat'); await noOverflow('body fat');
  await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-a=groups]'); await tap('.group .ex'); await tap('.rank-who summary');
  t = await txt('.rank-who'); assert(t.includes('32%+ (compared as 163.3 lbs)') && t.includes('adjusted for body fat 32%+'));
  await p.goBack(); await wait(150); await p.evaluate(() => document.querySelector('.top [data-s=rankHelp]').click()); await tap('.help [data-s=bodyFat]');
  assert.equal(await p.locator('.bf.on').getAttribute('data-v'), '5'); await tap('.bf[data-v="5"]'); await wait(200); assert(!('bf' in await prof()), 'tapping your picture again clears it');
  await tap('.bf[data-v="3"]'); await wait(150); assert.equal((await prof()).bf, 3); await tap('.bf[data-v=""]'); await wait(150); assert(!('bf' in await prof()));
  await p.goBack(); await p.goBack(); await wait(200);

  // Totals, calendar and the completed-routines drop-down.
  await tap('[data-a=range][data-v=all]'); await wait(100); assert((await txt('.home .stats')).includes('27')); assert.equal((await prof()).range, 'all');
  await tap('[data-a=calendar]'); assert(/routine days? this month/.test(await txt())); const month = await txt('.cal-head b'); await tap('[data-a=cal][data-v="-1"]'); assert.notEqual(await txt('.cal-head b'), month); await shot('r09-calendar');
  await tap('[data-a=calendar]'); assert.equal(await p.locator('.cal').count(), 0);
  assert.equal(await p.locator('.wcard').count(), 0); await tap('[data-a=done]'); assert.equal(await p.locator('.wcard').count(), 10); assert((await txt()).includes('See All Routines'));
  await p.locator('.wcard').first().scrollIntoViewIfNeeded(); await shot('r10-done'); await noOverflow('completed routines');
  await tap('.wcard'); await wait(200); await p.goBack(); await wait(200); assert.equal(await p.locator('.wcard').count(), 10, 'the list stays open when you come back');
  await tap('[data-a=history]'); await wait(200); assert((await txt()).includes('All Routines')); await p.goBack(); await wait(200);

  // The rank section on an exercise's page, and its link to the rank screen.
  await tap('[data-a=library]'); await p.locator('#q').fill('bench press medium'); await wait(400); await tap('[data-a=exercise]'); await p.waitForSelector('.rank-chart svg');
  t = await txt(); assert(t.includes('Rank screen ›') && t.includes('The levels for you')); await p.locator('.rank-levels').scrollIntoViewIfNeeded(); await shot('r11-exercise'); await noOverflow('exercise');
  await tap('[data-s=rank]'); await wait(200); assert.equal(await p.locator('.top b').innerText(), 'Barbell Bench Press - Medium Grip'); await p.goBack(); await p.goBack(); await p.goBack(); await wait(200);

  // The rank pop-up's look, for the workout screen to use.
  for (const [n, args] of [['up', '[e, 10, 52, 9]'], ['first', '[e, 4, 22, null]'], ['down', '[e, 8, 44, 9]'], ['overall', '[null, 12, 61, 11]']]) {
    await p.evaluate(a => import('./js/ui.js').then(async u => { const C = await import('./js/core.js'), e = C.exercise('Barbell_Squat'); u.api.rankUp(...eval(a)); }), args);
    await p.waitForSelector('.rankup'); await wait(2600); await shot('r12-popup-' + n);
    assert((await txt('.rankup')).includes(n === 'up' ? 'RANK UP!' : n === 'first' ? 'RANKED!' : n === 'down' ? 'RANK DOWN' : 'OVERALL RANK UP!'));
    await p.mouse.click(20, 20); assert.equal(await p.locator('.rankup').count(), 1, 'only Continue closes it'); await p.locator('.ru-go').tap({ force: true }); assert.equal(await p.locator('.rankup').count(), 0);
  }

  // Ranks off hides the card; "Accurate only" with an age the research doesn't fit leaves nothing ranked.
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ webRank: 'off' }).then(u.render))); await wait(150); assert(!(await txt()).includes('overall rank'));
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ webRank: 'accurate', age: 80 }).then(u.render))); await wait(150); assert((await txt()).includes('Log an exercise marked ★ to get ranked'));
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ webRank: 'all', age: 30 }).then(u.render))); await wait(150);
  for (const os of ['ios', 'android']) { await p.evaluate(o => import('./js/ui.js').then(u => u.setPlatform(o).then(u.render)), os); await wait(100); assert((await txt()).includes('Current overall rank')); }
  assert.deepEqual(errs, []); console.log('home + ranks: ok'); await br.close();
})().catch(e => { console.error(e); process.exit(1); });
