// AI pictures against a pretend OpenAI: the key stays on the phone, one picture with an edited prompt and a reference,
// your own photo over an AI picture and back, a routine's batch with a rate limit, a wrong key, stop and carry on.
// Run: PORT=8123 node tools/test/aipics.js
const { chromium, devices } = require('playwright'), assert = require('assert'), zlib = require('zlib');
const firstRun = require('./firstrun');
const URL_ = `http://localhost:${process.env.PORT || 8207}/`, SHOTS = process.env.SHOTS;
// A small real JPEG is made in the page (a canvas), so the pretend OpenAI can send a picture back.
(async () => {
  const br = await chromium.launch(), c = await br.newContext({ ...devices['iPhone 14'], deviceScaleFactor: 1 }), p = await c.newPage(); p.setDefaultTimeout(5000);
  const errs = []; p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() === 'error' && !/Failed to load resource/.test(m.text()) && errs.push(m.text()));
  const tap = s => p.locator(s).first().tap(), txt = (s = '#screen') => p.locator(s).first().innerText(), wait = ms => p.waitForTimeout(ms);
  const shot = async n => { if (SHOTS) { await wait(300); await p.screenshot({ path: `${SHOTS}/ai-${n}.png` }); } };
  const db = f => p.evaluate(`import('./js/core.js').then(m => (${f})(m.DB))`);
  await p.goto(URL_); await firstRun(p, 'ios'); await p.waitForSelector('.tabs');
  const jpeg = await p.evaluate(() => { const cv = document.createElement('canvas'); cv.width = cv.height = 64; const x = cv.getContext('2d'); x.fillStyle = '#c33'; x.fillRect(0, 0, 64, 64); return cv.toDataURL('image/jpeg').split(',')[1]; });
  const calls = []; let mode = 'ok', hold = null;
  await p.route('https://api.openai.com/**', async r => {
    const q = r.request(), body = q.postData() ?? '', call = { path: new URL(q.url()).pathname, auth: q.headers().authorization, type: q.headers()['content-type'], body };
    calls.push(call);
    if (hold) await hold;
    const send = (status, o) => r.fulfill({ status, contentType: 'application/json', headers: { 'access-control-allow-origin': '*' }, body: JSON.stringify(o) });
    if (call.auth !== 'Bearer sk-test-good') return send(401, { error: { message: 'Incorrect API key provided.' } });
    if (mode === 'busy') { mode = 'ok'; return send(429, { error: { message: 'Rate limit reached, slow down.' } }); }
    send(200, { data: [{ b64_json: jpeg }] });
  });

  // No key: no AI buttons anywhere. Settings takes the key and it is saved on this phone only.
  await p.evaluate(() => import('./js/ui.js').then(u => u.go('exercise', { id: 'Barbell_Squat' }))); await p.waitForSelector('[data-a=exPicture]');
  assert.equal(await p.locator('[data-a=aiOne]').count(), 0); assert((await txt()).includes('AI generated image'));
  await p.evaluate(() => import('./js/ui.js').then(u => u.home('settings'))); await p.waitForSelector('#ai-key');
  assert.equal(await p.locator('[data-a=aiAll]').count(), 0);
  await p.locator('#ai-key').fill('sk-test-good'); await p.locator('#ai-key').dispatchEvent('change'); await p.waitForSelector('[data-a=aiAll]');
  await p.locator('#ai-key').scrollIntoViewIfNeeded(); await shot('1settings');
  await tap('[data-a=aiQuality][data-v=low]'); assert((await txt()).includes('about $0.01 a picture'));
  assert.equal(await db('d => d.profile.quality'), 'low'); assert.equal(await db('d => d.ai.key'), 'sk-test-good');
  const backup = await p.evaluate(() => import('./js/ui.js').then(u => JSON.stringify(u.fullBackup())));
  assert(!backup.includes('sk-test-good'), 'the key is in a backup'); assert(JSON.parse(backup).profile.quality === 'low');
  await tap('[data-a=aiQuality][data-v=medium]');

  // One picture: cost, the standard prompt, an edit, the reference tick; it is saved as the exercise's picture.
  await p.evaluate(() => import('./js/ui.js').then(u => u.go('exercise', { id: 'Barbell_Squat' }))); await tap('[data-a=aiOne]'); await p.waitForSelector('#ai-prompt');
  let t = await txt('#sheet'); assert(t.includes('Make an AI picture?') && t.includes('at medium quality costs about $0.042') && t.includes("replaces this exercise's current picture"), t);
  const std = await p.locator('#ai-prompt').inputValue();
  assert(std.includes('performing the exercise "Barbell Squat"') && std.includes('Highlight the quadriceps') && std.includes('Show the barbell and any bench or machine'), std);
  assert(await p.locator('#ai-reset').isHidden()); await p.locator('#ai-prompt').fill(std + ' Wearing a hat.'); assert(await p.locator('#ai-reset').isVisible());
  await tap('#ai-reset'); assert.equal(await p.locator('#ai-prompt').inputValue(), std); await p.locator('#ai-prompt').fill(std + ' Wearing a hat.');
  await shot('2dialog'); let free; hold = new Promise(ok => { free = ok; });
  await tap('#sheet [data-pick=y]'); await p.waitForFunction(() => document.querySelector('[data-a=aiOne]')?.textContent === 'Generating…');
  assert((await txt()).includes('Asking OpenAI for a picture')); free(); hold = null;
  await p.waitForFunction(() => document.querySelector('#screen').innerText.includes('Done! Saved as this exercise'));
  let call = calls.at(-1); assert.equal(call.path, '/v1/images/generations'); let sent = JSON.parse(call.body);
  assert.deepEqual({ ...sent, prompt: 0 }, { model: sent.model, prompt: 0, size: '1024x1024', n: 1, quality: 'medium', output_format: 'jpeg', output_compression: 80 });
  assert(sent.prompt.endsWith('Wearing a hat.') && sent.model.startsWith('gpt-image'));
  assert((await p.locator('.heropic img').getAttribute('src')).startsWith('blob:')); assert((await txt()).includes('AI generated image'));
  assert.equal(await db('d => JSON.parse(d.files["own_photos.json"] ?? "[]").length'), 0); await shot('3made');
  // With the reference ticked it goes to the edit endpoint with the picture attached.
  await tap('[data-a=aiOne]'); await tap('#ai-ref'); await tap('#sheet [data-pick=y]'); await p.waitForFunction(() => document.querySelector('#screen').innerText.includes('Done! Saved'));
  call = calls.at(-1); assert.equal(call.path, '/v1/images/edits'); assert(call.type.startsWith('multipart/form-data')); assert(call.body.includes('name="image"; filename="reference.jpg"') && call.body.includes('name="prompt"'));

  // Your own photo over the AI picture: no watermark, Remove picture is offered, and removing it brings the AI picture back.
  await p.evaluate(async () => { const u = await import('./js/ui.js'), cv = document.createElement('canvas'); cv.width = cv.height = 32; cv.getContext('2d').fillRect(0, 0, 32, 32);
    const b = await new Promise(ok => cv.toBlob(ok, 'image/jpeg')); window.aiBefore = (await u.picBlob('Barbell_Squat')).size; window.pickStub = b; });
  const [chooser] = await Promise.all([p.waitForEvent('filechooser'), tap('[data-a=exPicture]')]);
  await chooser.setFiles({ name: 'me.jpg', mimeType: 'image/jpeg', buffer: Buffer.from(jpeg, 'base64') });
  await p.waitForFunction(() => !document.querySelector('#screen').innerText.includes('AI generated image'));
  assert.equal(await p.evaluate(() => import('./js/ui.js').then(async u => (await u.picBlob('ai:Barbell_Squat')).size === window.aiBefore)), true);
  await tap('[data-a=exPicture]'); await tap('#sheet [data-pick=del]'); await p.waitForFunction(() => document.querySelector('#screen').innerText.includes('AI generated image'));
  assert.equal(await p.evaluate(() => import('./js/ui.js').then(async u => [(await u.picBlob('Barbell_Squat')).size === window.aiBefore, !!u.picUrl('ai:Barbell_Squat')])).then(String), 'true,false');
  assert.equal(await db('d => d.bin.filter(b => b.kind === "picture").length'), 1);

  // A routine's batch: counts and cost, a rate limit is waited out, the pictures land and the list is cleared.
  await p.evaluate(() => { window.aiFast = import('./js/ui.js').then(u => { u.api.aiWaitMs = 30; }); return window.aiFast; });
  await p.evaluate(() => import('./js/ui.js').then(async u => { const C = await import('./js/core.js');
    C.DB.routines.push({ id: 'r-ai', name: 'AI day', items: ['Barbell_Squat', 'Barbell_Deadlift', 'Leg_Extensions'].map(ex => ({ ex, rest: 90, sets: [{ w: 100, r: 5 }] })) }); await u.put('routines'); u.home('workout', ['routine', { id: 'r-ai' }]); }));
  await p.waitForSelector('[data-a=aiRoutine]'); await tap('[data-a=aiRoutine]'); t = await txt('#sheet');
  assert(t.includes('AI pictures: AI day') && t.includes('3 exercises, 3 already have a picture') && t.includes('New pictures for all 3 (replaces) · about $0.13'), t);
  assert(await p.locator('#sheet [data-pick=missing]').isDisabled()); await shot('4batch');
  mode = 'busy'; const n0 = calls.length; await tap('#sheet [data-pick=all]');
  await p.waitForFunction(() => document.querySelector('#ai-panel')?.innerText.includes('Finished: 3 of 3 pictures.'), null, { timeout: 8000 });
  assert.equal(calls.length - n0, 4); assert.equal(await db('d => d.ai.queue'), null);
  assert.equal(await p.evaluate(() => import('./js/ui.js').then(u => ['Barbell_Deadlift', 'Leg_Extensions'].every(id => u.picUrl(id)))), true); await shot('5finished');

  // A wrong key stops the run at once and keeps the list; with the right key it carries on after a reload.
  await db('d => { d.ai.key = "sk-wrong"; }'); await tap('[data-a=aiRoutine]'); await tap('#sheet [data-pick=all]');
  await p.waitForFunction(() => document.querySelector('#ai-panel')?.innerText.includes('Stopped: OpenAI said: Incorrect API key'));
  assert.equal(await db('d => d.ai.queue.ids.length'), 3); assert((await txt('#ai-panel')).includes('AI pictures paused'));
  await p.reload(); await p.waitForSelector('.tabs'); await p.evaluate(() => import('./js/ui.js').then(u => u.home('settings'))); await p.waitForSelector('#ai-key');
  assert((await txt('#ai-panel')).includes('3 still to make')); assert.equal(await p.locator('#ai-key').inputValue(), 'sk-wrong');
  await p.locator('#ai-key').fill('sk-test-good'); await p.locator('#ai-key').dispatchEvent('change'); await wait(200);
  // Stop: the pictures being made finish, the rest wait.
  hold = new Promise(ok => { free = ok; }); await tap('[data-a=aiResume]'); await p.waitForSelector('[data-a=aiStop]'); await tap('[data-a=aiStop]'); free(); hold = null;
  await p.waitForFunction(() => document.querySelector('#ai-panel')?.innerText.includes('Stopped. '));
  const leftN = await db('d => d.ai.queue.ids.length'); assert(leftN >= 1 && leftN < 3, String(leftN));
  await tap('[data-a=aiResume]'); await p.waitForFunction(() => document.querySelector('#ai-panel')?.innerText.includes('Finished: 3 of 3'), null, { timeout: 8000 });
  // Forgetting the key takes the buttons away again.
  await tap('[data-a=aiKeyClear]'); await wait(200); assert.equal(await p.locator('[data-a=aiAll]').count(), 0); assert.equal(await db('d => d.ai.key'), '');
  assert.deepEqual(errs, []); console.log('aipics ok'); await br.close();
})().catch(e => { console.error(e); process.exit(1); });
