// The exercise library end to end on an iPhone-sized screen: list, filters, picker, exercise page, chart, your own picture,
// create / edit / reset / duplicate / link / delete, the Recycle Bin, and moving panels. Each part reloads to prove it saved.
// Run: python3 -m http.server 8202 &  then  PORT=8202 node tools/test/library.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert');
(async () => {
  const br = await chromium.launch(), ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000);
  const errs = []; p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && errs.push(m.text()));
  const tap = s => p.locator(s).first().tap(), wait = ms => p.waitForTimeout(ms), txt = (s = '#screen') => p.locator(s).first().innerText();
  const shot = n => process.env.SHOTS ? p.screenshot({ path: `${process.env.SHOTS}/${n}.png` }) : null;
  const ui = f => p.evaluate(`import('./js/ui.js').then(async U => { const C = await import('./js/core.js'); return (${f})(U, C); })`);
  const reload = async () => { await wait(250); await p.reload(); await p.waitForSelector('.tabs'); };
  const homeTab = async () => { await ui('(U) => { if (U.depth() > 1) U.home("home"); }'); await wait(200); };
  const openEx = async name => { await homeTab(); await tap('[data-a=library]'); await p.locator('#q').fill(name); await wait(250); await tap('.exrow [data-a=exercise]'); await p.waitForSelector('#expage'); };
  const order = () => p.locator('#expage > .pn').evaluateAll(l => l.map(x => x.dataset.k));
  const noOverflow = async () => assert(!await p.evaluate(() => document.documentElement.scrollWidth > innerWidth), 'wider than the screen');

  await p.goto(`http://localhost:${process.env.PORT || 8202}/`); await require('./firstrun')(p, 'ios'); await p.waitForSelector('.tabs');
  await tap('[data-a=sample]'); await wait(300); await ui('(U) => U.setPlatform("ios")');

  // ---- List: search, filters, sort, stars ----
  await tap('[data-a=library]'); assert((await txt()).includes('Recent Exercises')); assert(/All Exercises \(7\d\d\)/.test(await txt())); await shot('L01list');
  await p.locator('.exrow .body').first().tap(); assert(await p.locator('#list').count(), 'browsing, the row itself does nothing');
  await p.locator('#q').fill('dumbbell curl'); await wait(250); assert(/\d+ found/.test(await txt())); assert(!(await txt()).includes('Recent Exercises'));
  await p.locator('#q').fill(''); await p.locator('#eq').selectOption('Kettlebell'); assert(/^\d\d? found/.test(await txt('#list')));
  await p.locator('#mu').selectOption('grip'); await p.locator('#mu').selectOption(''); await p.locator('#eq').selectOption('');
  await tap('[data-a=sortMenu]'); await tap('[data-pick=muscle]'); await wait(100); assert(/Abdominals \(\d+\)/.test(await txt('#list'))); await shot('L02muscle');
  await tap('[data-a=sortMenu]'); await tap('[data-pick=mine]'); await wait(100); assert((await txt('#list')).includes('In your routines')); await shot('L03mine');
  await reload(); await tap('[data-a=library]'); assert((await txt('#list')).includes('In your routines'), 'sort order saved');
  await tap('[data-a=sortMenu]'); await tap('[data-pick=az]'); await wait(100);
  const all = Number((await txt('#list')).match(/All Exercises \((\d+)\)/)[1]);
  await tap('[data-a=starFilter][data-v=""]'); const starred = Number((await txt('#list')).match(/(\d+) found/)[1]); assert(starred > 0 && starred < all); await shot('L04stars');
  await tap('[data-a=starFilter][data-v=""]'); await noOverflow();

  // ---- Exercise page ----
  await p.locator('#q').fill('barbell bench press medium'); await wait(250); await tap('.exrow [data-a=exercise]'); await p.waitForSelector('#expage'); await wait(500); await shot('L05exercise');
  assert.deepEqual((await order()).filter(k => k !== 'more'), ['picture', 'name', 'howto', 'muscles', 'records', 'progress', 'history', 'form']);
  const page = await txt(); for (const t of ['Primary: Chest', 'Barbell · Weight & reps', 'How to log', 'Log the total weight', 'Muscles worked', 'Personal Records', 'Heaviest weight', 'Progress', 'History (', 'Proper Form', 'Tip: hold any panel']) assert(page.includes(t), t);
  assert(!page.includes('Your rank') || page.includes('Top'), 'the simple rank card is gone');
  await tap('[data-a=sources]'); await wait(300); assert((await txt()).includes('Hide sources')); assert(/J Strength Cond Res|Estimated from/.test(await txt())); await tap('[data-a=sources]');
  // chart: range, metric, tapping a point
  await p.locator('#chart').scrollIntoViewIfNeeded(); const n3 = await p.locator('#chart circle').count(); assert(n3 > 1);
  await p.locator('#crCount').selectOption('1'); await p.locator('#crUnit').selectOption('0'); assert((await txt('#crUnit')).includes('Week\n') || (await p.locator('#crUnit option').first().innerText()) === 'Week');
  assert(await p.locator('#chart circle').count() < n3); await p.locator('#crCount').selectOption('2'); await p.locator('#crUnit').selectOption('2'); assert(await p.locator('#chart circle').count() >= n3);
  const before = await txt('#chart .val'); const box = await p.locator('#chart svg').boundingBox(); await p.touchscreen.tap(box.x + 50, box.y + 100); await wait(100);
  assert.notEqual(await txt('#chart .val'), before, 'tapping a point shows its value'); await shot('L06chart');
  await tap('[data-a=metric][data-v=VOLUME]'); assert(/[\d,]+ lbs/.test(await txt('#chart .val')));
  await tap('[data-a=exHistory]'); assert(await p.locator('.ses').count() > 0); assert(await p.locator('.ses').count() <= 10);
  await tap('[data-a=exForm]'); assert(/1\. /.test(await txt())); await shot('L07history'); await noOverflow();
  await reload(); await openEx('barbell bench press medium'); assert.equal(await p.locator('#crUnit').inputValue(), '2', 'chart range saved'); assert.equal(await p.locator('#crCount').inputValue(), '2');

  // ---- Your own picture: set, reload, remove to the bin, restore ----
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAACgAAAA8CAIAAACb22+3AAAAO0lEQVR4nO3NMQ0AMAgAsDE1iMB/kIUHHp7WQKMr34V/sorFYrFYLBaLxWKxWCwWi8VisVgsFovF4qUB/k0BpF0+QBEAAAAASUVORK5CYII=', 'base64');
  const setPicture = async () => { const [fc] = await Promise.all([p.waitForEvent('filechooser'), tap('[data-a=exPicture]').then(async () => { if (await p.locator('#sheet [data-pick=pick]').count()) await tap('#sheet [data-pick=pick]'); })]); await fc.setFiles({ name: 'me.png', mimeType: 'image/png', buffer: png }); await p.waitForSelector('.heropic img[src^="blob:"]'); };
  await setPicture(); assert(!(await txt('.heropic')).includes('AI generated'));
  assert.deepEqual(await p.evaluate(() => { const i = document.querySelector('.heropic img'); return [i.naturalWidth, i.naturalHeight]; }), [40, 40], 'saved as the middle square');
  await reload(); await openEx('barbell bench press medium'); await p.waitForSelector('.heropic img[src^="blob:"]'); await shot('L08picture');
  assert((await ui('(U, C) => C.DB.files["own_photos.json"]')).includes('.jpg'));
  await tap('[data-a=exPicture]'); await tap('[data-pick=del]'); await wait(300); assert(!await p.locator('.heropic img[src^="blob:"]').count());
  let bin = await ui('(U, C) => C.DB.bin.map(b => [b.kind, b.id, b.data.key])'); assert.equal(bin[0][0], 'picture'); assert(bin[0][2].startsWith('bin:'));
  await reload(); await ui(`(U) => U.restoreFromBin(${JSON.stringify(bin[0][1])})`); await openEx('barbell bench press medium'); await p.waitForSelector('.heropic img[src^="blob:"]');
  assert.equal(await ui('(U) => U.picUrl("' + bin[0][2] + '")'), null, 'the bin copy is cleaned up');
  await homeTab();

  // ---- Create an exercise ----
  await tap('[data-a=library]'); await tap('[data-a=createExercise]'); await tap('[data-pick=new]'); await p.waitForSelector('.xedit');
  await tap('[data-a=saveExercise]'); assert((await txt('#xerr')).includes('Give it a name.'));
  await p.locator('#xname').fill('Test <b>Lift</b>'); await tap('[data-a=saveExercise]'); assert((await txt('#xerr')).includes('100% credits left'));
  await tap('[data-a=xadd]'); await tap('[data-pick="biceps (long head)"]'); await wait(100); assert.equal(await txt('.mrow .pct'), '100%');
  await tap('[data-a=xadd]'); assert(!await p.locator('#sheet [data-pick="biceps (long head)"]').count()); await tap('[data-pick="forearms (brachioradialis)"]'); await wait(100);
  const slide = (i, v) => p.locator(`input[data-in=xshare][data-i="${i}"]`).evaluate((el, x) => { el.value = x; el.dispatchEvent(new Event('input', { bubbles: true })); }, v);
  await slide(1, 40); assert.equal(await p.locator('input[data-i="1"]').inputValue(), '0', "can't spend credits you don't have");
  await slide(0, 70); assert((await txt('#xcredits')).includes('Credits: 30% left')); await slide(1, 50); assert.equal(await p.locator('input[data-i="1"]').inputValue(), '30'); assert((await txt('#xcredits')).includes('All 100% given out'));
  await p.locator('#xdir').fill('Stand tall.\n\n  Curl it up.  '); await tap('[data-a=xeq][data-v=Dumbbell]'); await tap('[data-a=xtype][data-v=WEIGHT]'); await noOverflow(); await p.locator('.xedit').evaluate(el => { el.scrollTop = 0; }); await shot('L09create');
  await tap('[data-a=saveExercise]'); await p.waitForSelector('#expage'); let t = await txt();
  for (const s of ['Test <b>Lift</b>', 'Primary: Biceps', 'Dumbbell · Weight & reps', 'Your numbers', 'Biceps (Long Head)', '70%', '30%', 'No data yet']) assert(t.includes(s), s);
  assert.equal(await p.locator('#expage b:text-is("Lift")').count(), 0, 'typed text is escaped'); await shot('L10custom');
  await reload(); await tap('[data-a=library]'); await p.locator('#q').fill('test lift'); await wait(250); assert((await txt('#list')).includes('Custom'));
  let saved = await ui('(U, C) => C.DB.custom[0]'); assert(saved.i.startsWith('custom_')); assert.deepEqual([saved.p, saved.s, saved.t, saved.e, saved.h, saved.m['biceps (long head)']], [['biceps'], ['forearms'], 'WEIGHT', 'Dumbbell', ['Stand tall.', 'Curl it up.'], 1]); assert(!('custom' in saved));
  const customId = saved.i;

  // ---- Edit a built-in exercise, then reset it (the edit goes to the bin and can come back) ----
  await openEx('barbell squat'); const builtIn = await ui('(U) => U.top().id'); await tap('[data-a=exMenu]'); await tap('[data-pick=edit]'); await p.waitForSelector('.xedit'); assert((await txt('.top')).includes('Edit Exercise'));
  await p.locator('#xname').fill('My Squat'); await tap('[data-a=saveExercise]'); await p.waitForSelector('#expage'); assert((await txt()).includes('My Squat')); assert((await txt()).includes('Your numbers'));
  await reload(); assert.equal((await ui('(U, C) => C.DB.edited.map(e => e.n)'))[0], 'My Squat'); await openEx('my squat');
  await tap('[data-a=exMenu]'); await tap('[data-pick=reset]'); await wait(250); assert(!(await txt()).includes('My Squat'));
  bin = await ui('(U, C) => C.DB.bin.map(b => [b.kind, b.id, b.label])'); assert.deepEqual([bin[0][0], bin[0][2]], ['edit', 'My Squat']);
  await ui(`(U) => U.restoreFromBin(${JSON.stringify(bin[0][1])}).then(() => U.redraw())`); assert((await txt()).includes('My Squat'));
  await tap('[data-a=exMenu]'); await tap('[data-pick=edit]'); await tap('[data-a=xreset]'); await p.waitForSelector('#expage'); assert(!(await txt()).includes('My Squat')); assert.equal((await ui('(U, C) => C.DB.edited.length')), 0);
  await tap('.top [data-a=back]'); await wait(150);

  // ---- Duplicate ----
  await tap('[data-a=createExercise]'); await tap('[data-pick=dup]'); await wait(200); assert((await txt('.top')).includes('Duplicate which exercise?')); assert((await txt()).includes('Read Proper Form'));
  await p.locator('#q').fill('barbell squat'); await wait(250); await tap('[data-a=pick]'); await p.waitForSelector('.xedit'); assert((await p.locator('#xname').inputValue()).endsWith('(copy)')); await shot('L11duplicate');
  await tap('[data-a=saveExercise]'); await p.waitForSelector('#expage'); assert((await txt()).includes('(copy)')); const copyId = await ui('(U) => U.top().id'); assert(copyId.startsWith('custom_'));

  // ---- Delete your own exercise, restore it from the bin ----
  await setPicture(); await tap('[data-a=exMenu]'); await tap('[data-pick=del]'); assert((await txt('#sheet')).includes('Recycle Bin')); await tap('[data-pick=y]'); await wait(300);
  assert.equal(await ui(`(U, C) => !!C.exercise(${JSON.stringify(copyId)})`), false); assert.equal(await ui(`(U) => U.picUrl(${JSON.stringify(copyId)})`), null);
  bin = await ui('(U, C) => C.DB.bin.map(b => [b.kind, b.id, b.data.key])'); assert.equal(bin[0][0], 'exercise');
  await reload(); await ui(`(U) => U.restoreFromBin(${JSON.stringify(bin[0][1])})`); assert.equal(await ui(`(U, C) => !!C.exercise(${JSON.stringify(copyId)}) && !!U.picUrl(${JSON.stringify(copyId)})`), true, 'exercise and its picture are back');

  // ---- A logged exercise of yours stays (hidden) when deleted; linking moves its history to a built-in one ----
  await ui(`(U, C) => { const w = C.DB.workouts[0], r = C.DB.routines[0]; w.items.push({ ex: ${JSON.stringify(copyId)}, rest: 90, note: '', sets: [{ w: 100, r: 5, x: true }, { w: 100, r: 4, x: true }] }); r.items.push({ ex: ${JSON.stringify(copyId)}, rest: 90, note: '', sets: [{}] }); return U.put('workouts', 'routines'); }`);
  await openEx('(copy)'); assert((await txt()).includes('History (1)')); await tap('[data-a=exMenu]'); await tap('[data-pick=link]'); await wait(200); assert((await txt('.top')).includes('Link "'));
  await p.locator('#q').fill('barbell deadlift'); await wait(250); await tap('[data-a=pick]'); await p.waitForSelector('#sheet .modal'); t = await txt('#sheet'); assert(t.includes('Move all 2 logged sets of'), t); await shot('L12link');
  await tap('[data-pick=y]'); await wait(400); await p.waitForSelector('#expage'); const linked = await ui('(U) => U.top().id'); assert.notEqual(linked, copyId);
  assert.equal(await ui(`(U, C) => !!C.exercise(${JSON.stringify(copyId)})`), false);
  assert.deepEqual(await ui(`(U, C) => [C.DB.workouts[0].items.at(-1).ex, C.DB.routines[0].items.at(-1).ex]`), [linked, linked]);
  await ui(`(U, C) => { C.DB.workouts[0].items.push({ ex: ${JSON.stringify(customId)}, rest: 90, note: '', sets: [{ w: 20, r: 8, x: true }] }); return U.put('workouts'); }`);
  await tap('.top [data-a=back]'); await wait(150); await openEx('test lift'); await tap('[data-a=exMenu]'); await tap('[data-pick=del]'); await tap('[data-pick=y]'); await wait(300);
  assert.equal(await ui(`(U, C) => C.exercise(${JSON.stringify(customId)}).x`), 1, 'kept, hidden'); await p.waitForSelector('#list'); await p.locator('#q').fill('test lift'); await wait(250); assert((await txt('#list')).includes('0 found'));
  await reload();

  // ---- Panels: move with the sheet, by holding and dragging, restore the default; the order is saved ----
  await openEx('barbell bench press medium'); const o0 = await order();
  await tap('[data-a=exMenu]'); await tap('[data-pick=move]'); await shot('L13move'); await tap('[data-a=panelMove][data-i="0"][data-v="1"]'); await wait(200); await tap('#sheet [data-pick]');
  let o1 = await order(); assert.deepEqual(o1.slice(0, 2), [o0[1], o0[0]]);
  await reload(); await openEx('barbell bench press medium'); assert.deepEqual(await order(), o1, 'panel order saved');
  assert((await ui('(U, C) => C.DB.profile.lay["detail.ranked"] ?? C.DB.profile.lay["detail.unranked"]')).includes('rank.header'), 'saved with the app\'s panel names');
  const b0 = await p.locator('#expage > .pn').nth(0).boundingBox(), b1 = await p.locator('#expage > .pn').nth(1).boundingBox();
  await p.mouse.move(b0.x + 200, b0.y + 30); await p.mouse.down(); await wait(950); assert(await p.locator('.pn.held').count(), 'holding picks the panel up');
  await p.mouse.move(b0.x + 200, b0.y + 30 + b1.height + 40, { steps: 6 }); await shot('L14drag'); await p.mouse.up(); await wait(250);
  assert.deepEqual((await order()).slice(0, 2), [o1[1], o1[0]], 'dragging moves the panel');
  await p.mouse.move(b0.x + 200, b0.y + 60); await p.mouse.down(); await wait(200); await p.mouse.up(); assert(!await p.locator('.pn.held').count(), 'a short press does not');
  await tap('[data-a=exMenu]'); await tap('[data-pick=layout]'); await wait(200); assert.deepEqual(await order(), o0);
  await homeTab();

  // ---- Cable settings ----
  await openEx('cable crossover'); assert((await txt('.stack')).includes('Pulley 1:1')); await tap('[data-a=pulley]'); assert((await txt('.stack')).includes('Pulley 2:1')); await tap('[data-a=stacks][data-v="1"]');
  assert.deepEqual(await ui('(U, C) => [Object.values(C.DB.profile.pul), Object.values(C.DB.profile.stk)]'), [[2], [1]]); await shot('L15cable');
  await tap('[data-a=pulley]'); await tap('[data-a=pulley]'); await tap('[data-a=pulley]'); assert.deepEqual(await ui('(U, C) => Object.keys(C.DB.profile.pul)'), []);
  await homeTab();

  // ---- The picker for other features ----
  await p.evaluate(`import('./js/ui.js').then(U => { window.picked = 'waiting'; U.api.pickExercises({ title: 'Pick some', confirm: 'Use' }).then(v => { window.picked = v; }); })`); await p.waitForSelector('#list');
  await tap('[data-a=pick]'); await p.locator('[data-a=pick]').nth(1).tap(); assert.equal(await txt('#pickbar'), 'Use (2)'); await shot('L16picker');
  await p.locator('[data-a=pick]').nth(1).tap(); assert.equal(await txt('#pickbar'), 'Use (1)'); await tap('.exrow [data-a=exercise]'); await p.waitForSelector('#expage'); await tap('.top [data-a=back]'); await p.waitForSelector('#list');
  assert.equal(await txt('#pickbar'), 'Use (1)', 'the pick survives reading about an exercise'); assert(await p.locator('.exrow.on').count()); await tap('[data-a=pickDone]'); await wait(250); assert.equal((await p.evaluate(() => window.picked)).length, 1);
  await p.evaluate(`import('./js/ui.js').then(U => { window.picked = 'waiting'; U.api.pickExercises({ multi: false }).then(v => { window.picked = v; }); })`); await p.waitForSelector('#list');
  await tap('.top [data-a=back]'); await wait(250); assert.equal(await p.evaluate(() => window.picked), null, 'leaving the picker gives null');

  // ---- Narrow phone, Android wording ----
  await p.setViewportSize({ width: 360, height: 700 }); await ui('(U) => U.setPlatform("android")'); await openEx('cable crossover'); await noOverflow(); await tap('[data-a=exPicture]'); assert((await txt('#sheet')).includes('Take a photo')); await tap('#sheet [data-pick=""]');
  await tap('.top [data-a=back]'); await wait(150); await noOverflow(); await shot('L17narrow');

  assert.deepEqual(errs, []); console.log('library: all passed'); await br.close();
})().catch(e => { console.error(e); process.exit(1); });
