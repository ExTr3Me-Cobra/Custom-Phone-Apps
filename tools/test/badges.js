// Badges end to end on an iPhone-sized screen, once as an iPhone and once as an Android phone: the 🏅 on Home, the Badges
// screen, a badge's pop-up, Export, a badge earned by ticking a set (after the rank pop-up), "Badges earned" on the Summary,
// and that it's all still there after a reload.
// Run: python3 -m http.server 8204 &  then  PORT=8204 node tools/test/badges.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert');
const URL = `http://localhost:${process.env.PORT || 8204}/`;
async function run(br, os, width) {
  const ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1, ...(width ? { viewport: { width, height: 640 } } : {}) });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000); const errs = [];
  p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && errs.push(m.text())); p.on('response', r => r.status() >= 400 && errs.push(r.status() + r.url()));
  const tap = s => p.locator(s).first().tap(), txt = s => p.locator(s).innerText(), shot = n => p.screenshot({ path: `${process.env.SHOTS || '/tmp'}/badges-${os}-${n}.png` });
  const narrow = async () => assert(!await p.evaluate(() => document.documentElement.scrollWidth > innerWidth), 'wider than the screen');
  await p.goto(URL); await p.waitForSelector('.tabs');
  // The share menu and the buzz, recorded instead of shown.
  const stub = () => p.evaluate(() => { window.shared = []; window.buzzed = []; navigator.share = async d => { window.shared.push(d); }; navigator.vibrate = v => { window.buzzed.push(v); return true; }; });
  await stub();
  // 49 finished chest workouts, three days apart: the next one earns Iron Habit I (50 routines).
  await p.evaluate(async os => {
    const C = await import('./js/core.js'), U = await import('./js/ui.js'), ex = 'Barbell_Bench_Press_-_Medium_Grip', now = Date.now();
    await U.setPlatform(os); await U.setProfile({ bw: 180, age: 30 });
    C.DB.routines = [{ id: 'r1', name: 'Push', items: [{ ex, rest: 0, note: '', sets: [{ w: 135, r: 8, f: false }, { w: 135, r: 8, f: false }] }] }];
    C.DB.workouts = Array.from({ length: 49 }, (_, k) => { const start = now - (k + 1) * 3 * 864e5; return { id: `t${k}`, routine: 'r1', name: 'Push', start, end: start + 1800e3, bw: 180, items: [{ ex, rest: 0, note: '', sets: [{ w: 135, r: 8, f: k % 2 === 0, x: true }, { w: 95, r: 5, wu: true, f: false, x: true }] }] }; });
    await U.put('routines', 'workouts'); U.render();
  }, os);

  // Home: the medal sits in the top bar, left of whatever is on the right, and the fallback row is gone.
  assert.equal(await p.locator('.top [data-s=badges]').count(), 1); assert.equal(await p.locator('.bhome').count(), 0);
  await shot('1home'); await tap('.top [data-s=badges]');
  assert((await txt('#screen')).includes('2 of 109 earned'), await txt('.bgrid > p')); // Chest Day I and Steady Rhythm I
  assert.equal(await p.locator('.bgrid > h3').count(), 20); assert.equal(await p.locator('.bgrid > button').count(), 109);
  assert.equal(await p.locator('.bgrid .bicon:not(.no)').count(), 2);
  await p.waitForFunction(() => [...document.querySelectorAll('.bgrid img')].every(i => i.complete && i.naturalWidth));
  await narrow(); await shot('2badges');
  // An earned badge, then one not earned yet with its progress.
  await tap('[data-id=chest_1]'); let d = await txt('#sheet');
  assert(d.includes('Chest Day I') && d.includes('Train your chest in 40 routines.') && d.includes('40 / 40 chest routines') && /Earned \w+ \d+, \d{4}/.test(d) && d.includes('All levels') && d.includes('Chest Day V'), d);
  await shot('3earned'); await tap('#sheet [data-pick]');
  await tap('[data-id=workouts_1]'); d = await txt('#sheet');
  assert(d.includes('Iron Habit I') && d.includes('Finish 50 routines.') && d.includes('49 / 50 workouts') && d.includes('Not earned yet'), d);
  assert.equal(await p.locator('#sheet .bbar i').evaluate(e => e.style.width), '98%');
  await narrow(); await shot('4notyet'); await tap('#sheet [data-pick]');
  await p.locator('[data-id=tests_10]').scrollIntoViewIfNeeded(); await shot('5bottom');
  await tap('[data-a=badgeExport]'); await p.waitForFunction(() => window.shared.length);
  const text = await p.evaluate(() => window.shared[0].text);
  assert(text.startsWith('Loadout badges: 2 of 109 earned · 49 routines logged\nTraining for 147 days\n') && text.includes('Chest Day [chest]: 49 chest routines\n   ✓ Chest Day I – 40 (earned 20') && text.includes('To the Edge [failure]: 25 failure sets'), text);

  // A ticked set earns Iron Habit I: it waits for the rank pop-up, then only Continue closes it.
  await p.goBack(); await tap('[data-v=workout]'); await tap('[data-a=start]'); await p.waitForSelector('#it0');
  await p.locator('input[data-f=r][data-i="0"][data-n="0"]').fill('20'); await tap('.tick[data-i="0"][data-n="0"]'); await p.waitForTimeout(600);
  assert(/RANK UP!|RANKED!/.test(await txt('#wk-pop'))); assert.equal(await p.locator('#badgepop > *').count(), 0); await shot('6rank'); while (await p.locator('#wk-pop [data-ans]').count()) { await p.locator('#wk-pop [data-ans]').first().dispatchEvent('click'); await p.waitForTimeout(80); }
  await p.waitForSelector('#badgepop [role=dialog]'); d = await txt('#badgepop');
  assert(d.includes('BADGE EARNED!') && d.includes('Iron Habit I') && d.includes('Finish 50 routines.'), d);
  assert(!await p.locator('#badgepop > button').isVisible());
  if (os === 'android') { assert.deepEqual(await p.evaluate(() => window.buzzed.at(-1)), 4800); await p.waitForTimeout(2500); assert(!await p.locator('#badgepop > button').isVisible()); }
  else assert(!await p.evaluate(() => window.buzzed.includes(4800)));
  await p.waitForSelector('#badgepop > button:not([hidden])', { timeout: 5000 }); await p.waitForTimeout(700); await narrow(); await shot('7earned');
  await p.locator('#badgepop > button').tap({ force: true }); // it pulses, so it never holds still
  assert.equal(await p.locator('#badgepop > *').count(), 0);
  // Unticking and ticking again doesn't show it twice; the second set earns nothing new.
  const clear = async () => { await p.waitForTimeout(300); while (await p.locator('#wk-pop [data-ans]').count()) { await p.locator('#wk-pop [data-ans]').first().dispatchEvent('click'); await p.waitForTimeout(80); } };
  await tap('.tick[data-i="0"][data-n="0"]'); await tap('.tick[data-i="0"][data-n="0"]'); await clear(); await tap('.tick[data-i="0"][data-n="1"]'); await clear();
  await p.waitForTimeout(400); assert.equal(await p.locator('#badgepop > *').count(), 0);

  // Summary lists it; tapping opens the same pop-up.
  await tap('.top [data-a=finish]'); await tap('[data-pick=y]'); await p.waitForSelector('text=Badges earned'); await p.waitForTimeout(500);
  assert.equal(await p.locator('#badgepop > *').count(), 0);
  assert.equal(await p.locator('#screen [data-a=badge]').count(), 1); assert((await txt('#screen [data-a=badge]')).includes('Iron Habit I'));
  await p.locator('#screen [data-a=badge]').scrollIntoViewIfNeeded(); await narrow(); await shot('8summary');
  await tap('#screen [data-a=badge]'); assert((await txt('#sheet')).includes('50 / 50 workouts')); await tap('#sheet [data-pick]');

  // Still earned after a reload.
  await p.waitForTimeout(300); await p.reload(); await p.waitForSelector('.tabs'); await tap('.top [data-s=badges]');
  assert((await txt('#screen')).includes('3 of 109 earned')); assert.equal(await p.locator('[data-id=workouts_1] .bicon.no').count(), 0); assert.equal(await p.locator('[data-id=workouts_2] .bicon.no').count(), 1);
  assert.deepEqual(errs, []); await ctx.close();
}
(async () => {
  const br = await chromium.launch();
  await run(br, 'ios'); await run(br, 'android', 360);
  await br.close(); console.log('badges: ok');
})().catch(e => { console.error(e); process.exit(1); });
