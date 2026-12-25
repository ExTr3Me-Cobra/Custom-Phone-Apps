// Settings, the first pop-up, the welcome, the app lock and the share pictures, on an iPhone-sized and a 360px Android screen.
// Run: python3 -m http.server 8206 &  then  PORT=8206 node tools/test/settings.js   (SHOTS=dir saves screenshots there)
const { chromium, devices } = require('playwright'); const assert = require('assert'); const fs = require('fs');
const firstRun = require('./firstrun');
const URL = 'http://localhost:' + (process.env.PORT || 8206) + '/', SHOTS = process.env.SHOTS;
const errs = [];
async function open(br, dev) {
  const ctx = await br.newContext({ ...dev, deviceScaleFactor: 1, acceptDownloads: true }), p = await ctx.newPage(); p.setDefaultTimeout(4000);
  p.on('pageerror', e => errs.push(e.message)); p.on('console', m => m.type() == 'error' && errs.push(m.text())); p.on('response', r => r.status() >= 400 && errs.push(r.status() + r.url()));
  const tap = s => p.locator(s).first().tap(), shot = n => SHOTS ? p.screenshot({ path: `${SHOTS}/${n}.png` }) : null;
  const narrow = async () => assert(!await p.evaluate(() => document.documentElement.scrollWidth > innerWidth), 'wider than the screen');
  /** Opens a screen the way another feature's button would: <button data-a="go" data-s="…">. */
  const go = (s, id) => p.evaluate(([s, id]) => { const b = document.createElement('button'); b.dataset.a = 'go'; b.dataset.s = s; if (id) b.dataset.id = id; document.body.append(b); b.click(); b.remove(); }, [s, id]);
  return { ctx, p, tap, shot, narrow, go, cover: () => p.locator('#cover').innerText(), val: s => p.locator(s).inputValue() };
}
(async () => {
  const br = await chromium.launch();

  // ---------- iPhone: pop-up, Add to Home Screen guide, welcome, Settings ----------
  let { ctx, p, tap, shot, narrow, go, cover, val } = await open(br, devices['iPhone 14']);
  await p.goto(URL); await p.waitForSelector('#cover .pop'); await shot('s01-popup');
  assert.equal(await p.locator('.phone.on').getAttribute('data-v'), 'ios', 'guessed iPhone from the browser');
  // Nothing behind the pop-up can be used, and Back doesn't close it.
  assert.equal(await p.evaluate(() => document.elementFromPoint(40, innerHeight - 20).closest('#cover') != null), true);
  await p.keyboard.press('Escape'); assert((await cover()).includes('Android or iPhone?'));
  await tap('[data-a=osPick][data-v=android]'); await tap('[data-a=osPick][data-v=ios]'); await tap('[data-a=osGo]');
  await p.waitForSelector('.guide'); await shot('s02-guide'); await narrow();
  let t = await cover(); assert(t.includes('before you log anything') && t.includes('Add to Home Screen') && t.includes('separate data') && t.includes('•••'));
  assert.equal(await p.locator('.guide svg[aria-label=Share]').count(), 1);
  await tap('[data-a=guideDone]'); await p.waitForSelector('.wel'); await shot('s03-welcome');
  assert((await cover()).includes('Welcome to Loadout'));
  await tap('#welnext'); await tap('#welnext'); assert((await cover()).includes('Choose one to continue.'), 'start page needs a choice');
  await tap('[data-a=welStart][data-v=true]'); assert.equal(await p.locator('#cover [data-a=import]').count(), 1); await shot('s04-start');
  await tap('[data-a=welStart][data-v=false]'); await tap('#welnext');
  await tap('#welnext'); assert((await cover()).includes('Enter your body weight to continue.'));
  await tap('[data-k=kg][data-v=true]'); await p.locator('#p-bw').fill('20'); assert((await cover()).includes("That body weight doesn't look right."));
  await p.locator('#p-bw').fill('80'); await p.locator('#p-age').fill('9'); assert((await cover()).includes('Age must be between 13 and 100.'));
  await p.locator('#p-age').fill('31'); await p.locator('#p-ft').fill('5'); await p.locator('#p-in').fill('11');
  await tap('[data-k=male][data-v=false]'); assert.equal(await val('#p-bw'), '80', 'typing survives a chip tap');
  await tap('.bfrow:nth-of-type(2)'); await shot('s05-you'); await narrow();
  await tap('#welnext'); assert((await cover()).includes("this phone's browser")); await shot('s06-data');
  await tap('#welnext'); await p.waitForTimeout(300); t = await cover(); assert(t.includes('Wood to Legend') && t.includes('All on + AI')); await shot('s07-ranks');
  await tap('.wel [data-k=webRank][data-v*=accurate]'); await narrow();
  await tap('#welnext'); assert((await cover()).includes("You're all set")); await tap('#welnext');
  await p.waitForFunction(() => !document.querySelector('#cover').innerHTML);
  await p.waitForTimeout(300); await p.reload(); await p.waitForSelector('.tabs'); assert.equal(await cover(), '', 'the welcome is done for good');
  // Home keeps a reminder until it's opened from the icon; it opens the guide again.
  assert((await p.locator('#screen').innerText()).includes('Add Loadout to your Home Screen')); await shot('s08-home');
  await tap('.nudge [data-a=a2hs]'); assert((await cover()).includes('Close')); await tap('[data-a=guideDone]'); await tap('[data-a=installLater]');
  assert.equal(await p.locator('.nudge').count(), 0);

  await tap('[data-v=settings]'); await shot('s09-settings'); await narrow();
  assert.equal(await val('#p-bw'), '80'); assert.equal(await val('#p-age'), '31'); assert.equal(await val('#p-ft'), '5'); assert.equal(await val('#p-in'), '11'); assert.equal(await val('#p-bf'), '2');
  assert.equal(await p.locator('.chip.on[data-k=male]').getAttribute('data-v'), 'false');
  assert.equal(await p.locator('.opt.on').getAttribute('data-v'), '"accurate"');
  assert.equal(await p.locator('[data-k=restVibrate]').count(), 0, 'no vibrate setting on an iPhone');
  assert((await p.locator('#screen').innerText()).includes("can't sound while the phone is locked"));
  await tap('[data-k=kg][data-v=false]'); assert.equal(await val('#p-bw'), '176.37');
  await p.locator('#p-bw').fill('5'); await p.locator('#p-bw').blur(); assert((await p.locator('#toast').innerText()).includes('looks off')); assert.equal(await val('#p-bw'), '176.37');
  await p.locator('#p-rest').selectOption('120'); await tap('[data-k=restSound]'); await tap('[data-k=xa]'); await tap('[data-k=grip]'); await tap('[data-k=webRank][data-v*=ai]');
  await p.locator('#p-acc').evaluate(e => { e.value = 120; e.dispatchEvent(new Event('input', { bubbles: true })); e.dispatchEvent(new Event('change', { bubbles: true })); });
  const blue = () => p.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--blue').trim());
  assert.equal(await blue(), '#2dff2d'); await shot('s10-accent');
  await tap('[data-a=testAlert]'); await p.waitForFunction(() => document.querySelector('#toast').textContent.includes('Rest over'));
  // Android shows vibration and an Install button, and it all survives a reload.
  await tap('[data-a=os][data-v=android]'); await p.waitForSelector('[data-k=restVibrate]'); assert.equal(await p.locator('[data-a=install]').count(), 1);
  await p.waitForTimeout(300); await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=settings]');
  assert.equal(await blue(), '#2dff2d'); assert.equal(await val('#p-rest'), '120'); assert.equal(await p.locator('body').getAttribute('data-os'), 'android');
  for (const k of ['restSound', 'xa', 'grip']) assert.equal(await p.locator(`[data-k=${k}]`).getAttribute('aria-checked'), 'false', k);
  assert.equal(await p.locator('.opt.on').getAttribute('data-v'), '"ai"');
  await tap('[data-a=accentReset]'); assert.equal(await blue(), '#2d8cff');
  // The saved profile uses the Android app's own names, and the website's rank choice leaves the app's alone.
  await p.evaluate(() => { navigator.canShare = undefined; }); const [d] = await Promise.all([p.waitForEvent('download'), tap('[data-a=export]')]);
  const prof = JSON.parse(fs.readFileSync(await d.path())).profile;
  assert.deepEqual([prof.onb, prof.male, prof.kg, prof.age, prof.h, prof.bf, prof.rest, prof.restSound, prof.xa, prof.grip, prof.webRank, prof.rankMode], [true, false, false, 31, 71, 2, 120, 'none', false, false, 'ai', 'accurate']);
  assert(Math.abs(prof.bw - 176.37) < .01 && prof.acc === (0xff2d8cff | 0));
  await ctx.close();

  // ---------- Android at 360px: install, bringing a backup into the welcome, share pictures, app lock ----------
  ({ ctx, p, tap, shot, narrow, go, cover, val } = await open(br, { ...devices['Pixel 7'], viewport: { width: 360, height: 740 } }));
  const cdp = await ctx.newCDPSession(p); await cdp.send('WebAuthn.enable');
  const { authenticatorId } = await cdp.send('WebAuthn.addVirtualAuthenticator', { options: { protocol: 'ctap2', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true } });
  await p.goto(URL); await p.waitForSelector('#cover .pop'); await narrow();
  assert.equal(await p.locator('.phone.on').getAttribute('data-v'), 'android'); await tap('[data-a=osGo]');
  await p.waitForSelector('.wel'); assert.equal(await p.locator('.guide').count(), 0, 'no iPhone guide on Android');
  await tap('#welnext'); await tap('[data-a=welStart][data-v=true]');
  let [fc] = await Promise.all([p.waitForEvent('filechooser'), tap('#cover [data-a=import]')]); await fc.setFiles(__dirname + '/fixtures/android-backup.zip'); await tap('[data-pick=y]');
  await p.waitForFunction(() => !document.querySelector('#cover').innerHTML); await p.waitForSelector('.tabs');
  assert((await p.locator('#screen').innerText()).includes('Completed Routines (1)'), 'a backup skips the questions');
  // Install: Chrome's own box when it offers one, plain directions when it doesn't.
  await tap('.nudge [data-a=install]'); assert((await p.locator('#sheet').innerText()).includes('Add to Home screen')); await tap('#sheet [data-pick]');
  await p.evaluate(() => { const e = new Event('beforeinstallprompt', { cancelable: true }); e.prompt = () => { window.asked = true; }; e.userChoice = Promise.resolve({ outcome: 'dismissed' }); dispatchEvent(e); });
  await tap('.nudge [data-a=install]'); assert.equal(await p.evaluate(() => window.asked), true);
  await tap('[data-a=installLater]'); await p.waitForTimeout(200); await p.reload(); await p.waitForSelector('.tabs'); assert.equal(await p.locator('.nudge').count(), 0, 'closed for good on Android');

  // Share: nothing ranked yet, then pictures for ranks and for a workout.
  await tap('[data-v=settings]');
  await tap('[data-k=webRank][data-v*=off]'); await go('share'); assert((await p.locator('#screen').innerText()).includes('Ranks are off.')); await p.goBack(); await p.waitForTimeout(150);
  await tap('[data-k=webRank][data-v*=all]'); await tap('[data-a=sample]'); await p.waitForTimeout(200);
  await go('share'); await p.waitForSelector('canvas.sharepic');
  await tap('[data-k=overall]'); assert.equal(await p.locator('.cbox.on').count(), 1, 'one always stays ticked');
  await tap('[data-k=groups]'); await tap('[data-k=exercise]'); await tap('[data-a=shareExAdd]'); await p.locator('.sharex select').nth(1).selectOption({ index: 3 });
  assert((await p.locator('#screen').innerText()).includes('Preview (4 pictures)')); await narrow();
  /** Every picture is 1080 x 1920 with something drawn in the middle (not just the background). */
  const drawn = () => p.locator('canvas.sharepic').evaluateAll(cs => cs.map(c => { const d = c.getContext('2d').getImageData(0, 300, c.width, 1100).data; let n = 0; for (let i = 0; i < d.length; i += 4000) if (d[i] > 40 || d[i + 1] > 40) n++; return [c.width, c.height, n > 50]; }));
  await p.waitForTimeout(900); assert.deepEqual(await drawn(), Array(4).fill([1080, 1920, true])); await shot('s11-share');
  await tap('[data-a=shareExDel]');
  let downs = []; p.on('download', x => downs.push(x)); await tap('[data-a=shareSave]'); await p.waitForTimeout(1200);
  assert.equal(downs.length, 3); assert(/^Loadout_\d+_1\.jpg$/.test(downs[0].suggestedFilename()));
  assert.deepEqual([...fs.readFileSync(await downs[0].path()).subarray(0, 3)], [0xff, 0xd8, 0xff], 'a real JPG');
  // Share hands the same files to the phone's share menu.
  await p.evaluate(() => { navigator.canShare = () => true; navigator.share = x => { window.shared = x.files.map(f => f.type + f.size); return Promise.resolve(); }; });
  await tap('[data-a=shareSend]'); await p.waitForFunction(() => window.shared?.length === 3 && window.shared.every(s => /^image\/jpeg\d{5,}$/.test(s)));
  await p.goBack(); await tap('[data-v=home]'); const wid = await p.locator('[data-a=workout]').first().getAttribute('data-id');
  await go('shareWorkout', wid); await p.waitForSelector('canvas.sharepic'); assert((await p.locator('#screen').innerText()).includes('Routine + muscles worked map'));
  await tap('[data-k=muscles]'); await p.waitForTimeout(700); assert.deepEqual(await drawn(), Array(2).fill([1080, 1920, true])); await shot('s12-shareworkout');
  await p.goBack(); await p.waitForTimeout(150); await go('shareWorkout', 'nope'); await p.waitForTimeout(300); assert.equal(await p.locator('canvas.sharepic').count(), 0, 'a deleted workout goes back');

  // App lock, with a pretend fingerprint reader. A reload within a minute doesn't ask; a later visit does.
  await p.reload(); await p.waitForSelector('.tabs'); await tap('[data-v=settings]');
  await tap('[data-a=appLock]'); await p.waitForFunction(() => document.querySelector('[data-a=appLock]')?.getAttribute('aria-checked') === 'true');
  await p.waitForTimeout(200); await p.reload(); await p.waitForSelector('.tabs'); assert.equal(await cover(), '', 'within the minute');
  await ctx.addInitScript(() => localStorage.setItem('loadout.leftAt', '1'));   // every later load: left long ago
  await cdp.send('WebAuthn.setUserVerified', { authenticatorId, isUserVerified: false });
  await p.reload(); await p.waitForSelector('.lock [data-a=lockLost]'); await shot('s13-locked');
  assert.equal(await p.evaluate(() => document.elementFromPoint(180, innerHeight - 20).closest('#cover') != null), true, 'the lock covers the tabs');
  await tap('[data-a=unlock]'); await p.waitForFunction(() => document.querySelector('#lockmsg')?.textContent.includes('Cancelled')); assert((await cover()).includes('Loadout is locked'));
  // Lost passkey: the lock can be turned off, but only after the wait.
  await tap('[data-a=lockLost]'); await tap('[data-pick=y]'); await p.waitForSelector('#lockwait'); assert.equal(await p.locator('[data-a=lockOff]').count(), 0);
  await cdp.send('WebAuthn.setUserVerified', { authenticatorId, isUserVerified: true });
  await tap('[data-a=unlock]'); await p.waitForFunction(() => !document.querySelector('#cover').innerHTML);
  await p.reload(); await p.waitForFunction(() => !document.querySelector('#cover').innerHTML && document.querySelector('.tabs'));   // asks by itself on opening
  await tap('[data-v=settings]'); await tap('[data-a=appLock]'); await p.waitForFunction(() => document.querySelector('[data-a=appLock]')?.getAttribute('aria-checked') === 'false');
  await p.reload(); await p.waitForSelector('.tabs'); assert.equal(await cover(), '');
  await narrow(); await ctx.close();

  // ---------- A browser that says nothing about the phone: no guess, and Continue waits for a choice ----------
  ({ ctx, p, tap, go, cover } = await open(br, { viewport: { width: 360, height: 640 }, hasTouch: true, userAgent: 'Mozilla/5.0 (X11; Linux x86_64) Test' }));
  await p.goto(URL); await p.waitForSelector('#cover .pop'); assert.equal(await p.locator('.phone.on').count(), 0);
  await tap('[data-a=osGo]'); assert((await cover()).includes('Choose one to continue.'));
  // A screen opened from under the welcome (as restoring from the private backup does) shows over it; coming back, the welcome is still there.
  await tap('[data-a=osPick][data-v=android]'); await tap('[data-a=osGo]'); await p.waitForSelector('.wel'); await tap('#welnext');
  await go('library'); await p.waitForFunction(() => !document.querySelector('#cover').innerHTML); await p.goBack();
  await p.waitForSelector('.wel'); assert((await cover()).includes('Are you new to Loadout?'));
  await ctx.close();

  // ---------- iPhone, opened from the Home Screen icon: no guide, no reminder ----------
  ({ ctx, p, tap, cover } = await open(br, devices['iPhone 14']));
  await ctx.addInitScript(() => Object.defineProperty(navigator, 'standalone', { get: () => true }));
  await p.goto(URL); await firstRun(p, 'ios'); await p.waitForSelector('.tabs');
  assert.equal(await p.locator('.nudge').count(), 0); await tap('[data-v=settings]'); assert((await p.locator('#screen').innerText()).includes('Opened from your Home Screen'));
  await ctx.close();

  // ---------- iPhone, but in another browser: told to open Safari ----------
  ({ ctx, p, tap, shot, narrow, cover } = await open(br, { ...devices['iPhone 14'], viewport: { width: 360, height: 640 }, userAgent: devices['iPhone 14'].userAgent.replace('Version/', 'CriOS/120.0 Version/') }));
  await p.goto(URL); await p.waitForSelector('#cover .pop'); await shot('s14-popup360'); await tap('[data-a=osGo]'); await p.waitForSelector('.guide');
  assert((await cover()).includes('Open this page in Safari first.')); await shot('s15-notsafari'); await narrow();
  await ctx.close();

  await br.close();
  console.log('errors', errs); if (errs.length) process.exit(1);
  console.log('settings: all passed');
})().catch(e => { console.error(e); process.exit(1); });
