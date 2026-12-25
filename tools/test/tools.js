// The gym tools on an iPhone-sized screen: the calculator's sums and keys, then Reference Mode (add with a photo, reload, edit, delete to the Recycle Bin, restore).
// Run: python3 -m http.server 8205 &  then  PORT=8205 node tools/test/tools.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert');
(async () => {
  const br = await chromium.launch(); const ctx = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 });
  const p = await ctx.newPage(); p.setDefaultTimeout(4000); const errs = [];
  p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() == 'error' && errs.push(m.text())); p.on('response', r => r.status() >= 400 && errs.push(r.status() + r.url()));
  const tap = s => p.locator(s).first().tap(); const shot = n => process.env.SHOTS && p.screenshot({ path: `${process.env.SHOTS}/${n}.png` }); const txt = () => p.locator('#screen').innerText();
  await p.goto('http://localhost:' + (process.env.PORT || 8205) + '/'); await require('./firstrun')(p, 'ios'); await p.waitForSelector('.tabs');

  // The sums themselves, against answers worked out by hand (the same cases the Android calculator gives).
  const sums = await p.evaluate(async () => {
    const t = await import('./js/f/tools.js'), type = keys => keys.split(' ').reduce((e, k) => t.press(e, k === '()' ? '( )' : k), ''), ans = e => { const v = t.evaluate(e); return v && t.format(v); };
    return [['0 . 1 + 0 . 2', '0.1+0.2', '0.3'], ['2 2 5 × 8 5 %', '225×85%', '191.25'], ['1 ÷ 3', '1÷3', '0.3333333333'], ['2 ÷ 3', '2÷3', '0.6666666667'], ['( 4 5 + 2 5 ) × 2'.replace(/[()]/g, '()'), '(45+25)×2', '140'],
      ['2 () 3 + 4', '2×(3+4', '14'], ['− 5 × − 2', '−5−2', '−7'], ['2 × ( ) − 3'.replace('( )', '()'), '2×(−3', '−6'], ['5 ÷ 0', '5÷0', null], ['1 2 3 4 5 6 7 × 1 0 0 0', '1234567×1000', '1,234,567,000'], ['0 0 7', '7', '7'], ['5 + ×', '5×', '5'], ['. 5 . 5', '0.55', '0.55'],
      ['5 0 % 2', '50%×2', '1'], ['3 − 1 0', '3−10', '−7'], ['9 9 9 9 9 9 9 9 9 9 9 9 9 9 9 9 9', '999999999999999', '999,999,999,999,999'], ['1 0 ÷ 4 ⌫ 8', '10÷8', '1.25'], ['2 × () 3 () () 4', '2×(3)×(4', '24']]
      .map(([keys, want, answer]) => [keys, type(keys), want, ans(type(keys)), answer]);
  });
  for (const [keys, got, want, answer, wantAnswer] of sums) { assert.equal(got, want, `keys ${keys}`); assert.equal(answer, wantAnswer, `answer of ${want}`); }
  assert.equal(await p.evaluate(async () => (await import('./js/f/tools.js')).pretty('1234567.123456+1000')), '1,234,567.123456+1,000');

  // The calculator, from the Workout tab.
  await tap('[data-v=workout]'); await shot('t01workout'); await tap('[data-a=calc]');
  const key = async ks => { for (const k of ks) await tap(`.c-keys [data-k="${k}"]`); };
  await key(['4', '5', '+', '2', '×', '4', '5']); assert.equal(await p.locator('#cexpr').innerText(), '45+2×45'); assert.equal(await p.locator('#clive').innerText(), '135'); await shot('t02calc');
  await key(['=']); assert.equal(await p.locator('#cexpr').innerText(), '135'); assert.equal(await p.locator('#clive').innerText(), '');
  await key(['÷', '2']); assert.equal(await p.locator('#clive').innerText(), '67.5');       // an operator carries on from the answer
  await key(['=', '7']); assert.equal(await p.locator('#cexpr').innerText(), '7');          // a digit starts a new sum
  await key(['C']); assert.equal(await p.locator('#cexpr').innerText(), '0');
  const keyBox = await p.locator('.c-keys [data-k="7"]').boundingBox(); assert(keyBox.height >= 44 && keyBox.width >= 44, 'calculator keys are big enough to tap');
  await tap('.calc [data-pick]'); assert.equal(await p.locator('#sheet .modal').count(), 0);
  assert(await p.evaluate(() => import('./js/ui.js').then(u => typeof u.api.openCalculator === 'function' && u.api.toolButtons().includes('data-a="calc"'))));

  // Reference Mode: add with a photo.
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAABAAAAAMCAIAAADkharWAAAAF0lEQVR42mM8YSPHQApgYiARjGoYKRoAtngBOpcEvTIAAAAASUVORK5CYII=', 'base64');
  await tap('[data-a=reference]'); assert((await txt()).includes('Nothing yet. Tap + Add')); await shot('t03refEmpty');
  await tap('[data-a=refEdit]'); assert((await txt()).includes('Add to Reference Mode'));
  const [fc] = await Promise.all([p.waitForEvent('filechooser'), tap('[data-a=refPhoto]:not([data-v])')]); await fc.setFiles({ name: 'bar.png', mimeType: 'image/png', buffer: png });
  await p.waitForSelector('.t-big img');
  await p.locator('[data-k=name]').fill('Black <EZ> bar'); await p.locator('[data-k=weight]').fill('17,5'); await shot('t04refEdit');
  await tap('.btn[data-a=refSave]'); await p.waitForSelector('.t-ref');
  assert((await txt()).includes('Black <EZ> bar') && (await txt()).includes('17.5 lbs')); assert.equal(await p.locator('.t-ref img').count(), 1); await shot('t05refList');
  // A second one with no photo or weight; cancelling a third saves nothing.
  await tap('[data-a=refEdit]'); await p.locator('[data-k=name]').fill('Mystery dumbbell'); await tap('.top [data-a=refSave]'); await p.waitForSelector('.t-ref >> nth=1');
  assert((await txt()).includes('No weight set'));
  await tap('.top [data-a=refEdit]'); await p.locator('[data-k=name]').fill('Never saved'); await tap('.top [data-a=back]'); await p.waitForSelector('.t-ref'); assert.equal(await p.locator('.t-ref').count(), 2);
  // Reload: both are still there, with the photo.
  await p.waitForTimeout(300); await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=settings]'); await tap('[data-a=reference]');
  assert.equal(await p.locator('.t-ref').count(), 2); assert.equal(await p.locator('.t-ref img').count(), 1);
  // Edit the weight, in kg.
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ kg: true }))); await tap('.t-ref'); assert.equal(await p.locator('[data-k=weight]').inputValue(), '7.94');
  await p.locator('[data-k=weight]').fill('10'); await tap('.btn[data-a=refSave]'); await p.waitForSelector('.t-ref'); assert((await txt()).includes('10 kg'));
  await p.evaluate(() => import('./js/ui.js').then(u => u.setProfile({ kg: false }))); 
  // Delete: it goes to the Recycle Bin with its photo, and comes back.
  await tap('.t-ref'); await tap('[data-a=refDelete]'); assert((await p.locator('#sheet').innerText()).includes('Recycle Bin for 30 days')); await tap('[data-pick=y]'); await p.waitForFunction(() => document.querySelectorAll('.t-ref').length === 1);
  let s = await p.evaluate(() => Promise.all([import('./js/ui.js'), import('./js/core.js')]).then(([u, c]) => ({ bin: c.DB.bin.map(x => [x.kind, x.label]), pics: [...u.state.pics.keys()], n: c.DB.reference.length })));
  assert.deepEqual(s.bin, [['reference', 'Black <EZ> bar']]); assert(s.pics.some(k => k.startsWith('refbin:')) && !s.pics.some(k => k.startsWith('ref:')));
  await p.evaluate(() => Promise.all([import('./js/ui.js'), import('./js/core.js')]).then(([u, c]) => u.restoreFromBin(c.DB.bin[0].id).then(() => u.render())));
  assert.equal(await p.locator('.t-ref').count(), 2); assert.equal(await p.locator('.t-ref img').count(), 1);
  s = await p.evaluate(() => import('./js/ui.js').then(u => [...u.state.pics.keys()])); assert(s.some(k => k.startsWith('ref:')) && !s.some(k => k.startsWith('refbin:')));
  const over = await p.evaluate(() => document.documentElement.scrollWidth > innerWidth);
  assert(!over, 'nothing wider than the screen'); assert.deepEqual(errs, []);
  console.log('tools ok'); await br.close();
})().catch(e => { console.error(e); process.exit(1); });
