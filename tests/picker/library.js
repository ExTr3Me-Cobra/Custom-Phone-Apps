// Checks the library list: the filter finds the right entries, a changed entry is redrawn, an unchanged one is
// reused rather than rebuilt, and removed entries go. Synthetic entries only, in headless Chromium.
// Run: node tests/picker/library.js   (prints LIBRARY TESTS PASSED, exits 1 on any failure)
const path = require('path');
const { chromium } = require('playwright');

const page = path.join(__dirname, '..', '..', 'ui', 'index.html');
let failed = 0;
const check = (name, ok, got) => { console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  got: ' + JSON.stringify(got))); if (!ok) failed++; };

(async () => {
  const b = await chromium.launch(); const p = await b.newPage();
  const errors = [];
  p.on('pageerror', e => errors.push(e.message));
  await p.addInitScript(() => {
    const lib = Array.from({ length: 300 }, (_, i) => ({ id: 'e' + i, title: 'Synthetic clip ' + i, uploader: 'Channel ' + (i % 7),
      site: 'example', name: 'clip' + i + '.mp4', folder: 'C:\\Videos', path: 'C:\\Videos\\clip' + i + '.mp4', exists: true,
      size: 1e6, added: '2026-01-01 10:00:00', duration: 60, thumb: '' }));
    window.pywebview = { api: new Proxy({}, { get: (t, k) => k === 'state' ? async () => ({ folder: 'C:\\x', library: lib, jobs: [] }) : async () => null }) };
  });
  await p.goto('file://' + page);
  await p.waitForFunction(() => document.querySelectorAll('#library .card').length === 300);
  const titles = () => p.evaluate(() => [...document.querySelectorAll('#library .card .title')].map(t => t.textContent));
  const type = async (text) => { await p.fill('#filter', text); await p.waitForTimeout(250); };

  await type('clip 12');
  let t = await titles();
  check('filter: every word must match (as part of a word)', t.length === 13 && t.every(x => /clip \d*12/.test(x)), t);
  await type('channel 3 clip 10');
  t = await titles();
  check('filter: matches across fields', t.length > 0 && t.every(x => /clip 10/.test(x)), t);
  await type('nothing like this');
  check('filter: no match shows the no-match note', (await titles()).length === 0 && await p.isVisible('#nomatch'));
  await type('');
  check('filter cleared: all back', (await titles()).length === 300);

  const reused = await p.evaluate(() => {
    const before = document.querySelector('#library .card[data-id="e5"]');
    const other = document.querySelector('#library .card[data-id="e6"]');
    upsert(Object.assign({}, state.library.find(x => x.id === 'e5'), { title: 'Renamed clip' }));
    const after = document.querySelector('#library .card[data-id="e5"]');
    return { redrawn: after !== before && after.querySelector('.title').textContent === 'Renamed clip',
      kept: document.querySelector('#library .card[data-id="e6"]') === other };
  });
  check('a changed entry is redrawn', reused.redrawn, reused);
  check('an unchanged entry keeps its card', reused.kept, reused);

  const gone = await p.evaluate(() => {
    state.library = state.library.filter(x => x.id !== 'e7'); renderLibrary();
    return { card: !!document.querySelector('#library .card[data-id="e7"]'), count: document.getElementById('count').textContent };
  });
  check('a removed entry goes', !gone.card && gone.count === '299', gone);

  await type('renamed');
  t = await titles();
  check('filter sees the changed title', t.length === 1 && t[0] === 'Renamed clip', t);

  check('no page errors', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' LIBRARY TEST(S) FAILED'); process.exit(1); }
  console.log('LIBRARY TESTS PASSED');
})().catch(e => { console.error(e); process.exit(1); });
