// Checks the "At this rate" estimate under a download's bar, in headless Chromium with a made-up backend and a
// fake clock (nothing from the internet, no real waiting): it waits until it can tell, gives minutes and hours,
// names the step when more steps follow, grows when progress stalls, starts over on a new step, and goes away
// when the card is busy, finished or removed.
// Run: node tests/picker/eta.js   (prints ETA UI TESTS PASSED, exits 1 on any failure)
const path = require('path');
const { chromium } = require('playwright');

const page = path.join(__dirname, '..', '..', 'ui', 'index.html');
let failed = 0;
const check = (name, ok, got) => { console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  got: ' + JSON.stringify(got))); if (!ok) failed++; };

(async () => {
  const b = await chromium.launch(); const p = await b.newPage();
  const errors = [];
  p.on('pageerror', (e) => errors.push(e.message));
  await p.clock.install();
  await p.addInitScript(() => {
    window.pywebview = { api: new Proxy({}, { get: (t, k) =>
      k === 'state' ? async () => ({ folder: 'C:\\v', library: [], jobs: [] }) : async () => null }) };
  });
  await p.goto('file://' + page);
  await p.clock.runFor(500);

  const job = (o) => Object.assign({ id: 'j1', url: 'https://example.test/v', title: 'Clip', status: 'downloading',
    busy: false, step: 1, steps: 1, percent: 0, detail: 'Downloading.' }, o);
  const send = (o) => p.evaluate((j) => window.onBackend({ type: 'job', job: j }), job(o));
  const eta = () => p.evaluate(() => { const e = document.querySelector('.job[data-id="j1"] .eta'); return e && !e.hidden ? e.textContent : ''; });
  // advances the clock by ms, sending progress every second, from pct a to pct b
  const go = async (ms, a, bb, o = {}) => {
    const n = Math.round(ms / 1000);
    for (let i = 1; i <= n; i++) { await p.clock.runFor(1000); await send({ ...o, percent: a + (bb - a) * i / n }); }
  };

  await send({ percent: 0 });
  await go(2000, 0, 1);
  check('too soon: nothing shown', await eta() === '', await eta());

  await go(8000, 1, 5);   // 0.5% a second: 95% left is 190 s
  check('one step: "it will be done in about 3 minutes"', await eta() === 'At this rate, it will be done in about 3 minutes', await eta());

  await go(10000, 5, 5);   // stalled: the time grows
  check('stalled: the time grows', /about [4-9] minutes/.test(await eta()), await eta());

  await send({ percent: 0, step: 1, steps: 3 });   // a new download, three steps
  await p.evaluate(() => window.onBackend({ type: 'job_done', id: 'j1' }));
  check('removed: gone', await eta() === '', await eta());

  await send({ percent: 0, step: 1, steps: 3 });
  await go(30000, 0, 1, { step: 1, steps: 3 });   // 1% in 30 s: 99% left is about 50 minutes
  check('more steps follow: "this step"', await eta() === 'At this rate, this step will be done in about 50 minutes', await eta());

  await send({ percent: 0, step: 2, steps: 3 });
  check('new step: starts over (nothing yet)', await eta() === '', await eta());
  await go(20000, 0, 0.5, { step: 2, steps: 3 });   // 0.5% in 20 s: 99.5% left is about 66 minutes
  check('hours and minutes', await eta() === 'At this rate, this step will be done in about 1 hour 6 minutes', await eta());

  await send({ percent: 0, step: 3, steps: 3, busy: true });
  await p.clock.runFor(10000);
  check('busy step (no measure): nothing shown', await eta() === '', await eta());

  await send({ percent: 0, step: 3, steps: 3 });
  await go(10000, 0, 90, { step: 3, steps: 3 });
  check('last step, fast: "less than a minute"', await eta() === 'At this rate, it will be done in less than a minute', await eta());

  await send({ status: 'error', retry: true, error: 'It failed.', step: 3, steps: 3, percent: 90 });
  check('error: nothing shown', await eta() === '', await eta());

  check('no page errors', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' ETA UI TEST(S) FAILED'); process.exit(1); }
  console.log('ETA UI TESTS PASSED');
})().catch((e) => { console.error(e); process.exit(1); });
