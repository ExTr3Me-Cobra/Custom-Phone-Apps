// Checks that library thumbnails are fetched only for the cards in (or near) sight, in small batches, more as
// the list scrolls, never twice for the same version, and again when a thumbnail changes. Synthetic entries.
// Run: node tests/picker/thumbs.js   (prints THUMB TESTS PASSED, exits 1 on any failure)
const path = require('path');
const { chromium } = require('playwright');

const page = path.join(__dirname, '..', '..', 'ui', 'index.html');
let failed = 0;
const check = (name, ok, got) => { console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  got: ' + JSON.stringify(got))); if (!ok) failed++; };
const PIXEL = 'data:image/gif;base64,R0lGODlhAQABAIAAAP///wAAACH5BAEAAAAALAAAAAABAAEAAAICRAEAOw==';

(async () => {
  const b = await chromium.launch(); const p = await b.newPage({ viewport: { width: 1000, height: 800 } });
  const errors = [];
  p.on('pageerror', e => errors.push(e.message));
  await p.addInitScript((PIXEL) => {
    window.asked = [];
    const lib = Array.from({ length: 300 }, (_, i) => ({ id: 'e' + i, title: 'Synthetic clip ' + i, uploader: 'Channel',
      site: 'example', name: 'clip' + i + '.mp4', folder: 'C:\\Videos', path: 'C:\\Videos\\clip' + i + '.mp4', exists: true,
      size: 1e6, added: '2026-01-01 10:00:00', duration: 60, thumb_v: i % 10 === 9 ? null : '100' }));
    const api = {
      state: async () => ({ folder: 'C:\\x', library: lib, jobs: [] }),
      thumbs: async (ids) => { window.asked.push(ids); return Object.fromEntries(ids.map(id => [id, PIXEL])); },
    };
    window.pywebview = { api: new Proxy(api, { get: (t, k) => t[k] || (async () => null) }) };
  }, PIXEL);
  await p.goto('file://' + page);
  await p.waitForFunction(() => document.querySelectorAll('#library .card').length === 300);
  await p.waitForTimeout(500);
  const ids = () => p.evaluate(() => window.asked.flat());
  let got = await ids();
  check('only the cards near sight are fetched at first', got.length > 0 && got.length < 60, got.length);
  check('batches are small', await p.evaluate(() => window.asked.every(a => a.length <= 24)));
  check('a card without a thumbnail asks for none', !got.includes('e9'), got);
  const shown = await p.evaluate(() => [...document.querySelectorAll('#library .card')].slice(0, 3).map(c => !!c.querySelector('.thumb img')));
  check('the first cards show their pictures', shown.every(Boolean), shown);

  await p.evaluate(() => { const c = document.querySelector('#library .card[data-id="e150"]'); c.scrollIntoView(); });
  await p.waitForTimeout(500);
  got = await ids();
  check('scrolling down fetches the cards that came into sight', got.includes('e150'), got.length);
  check('no picture fetched twice', new Set(got).size === got.length, got.length);

  await p.evaluate(() => window.scrollTo(0, 0));
  await p.waitForTimeout(300);
  const before = (await ids()).length;
  await p.fill('#filter', 'clip 1');
  await p.waitForTimeout(300);
  await p.fill('#filter', '');
  await p.waitForTimeout(300);
  got = await ids();
  check('filtering and scrolling back fetch no picture again (only cards never seen before)', new Set(got).size === got.length,
    got.slice(before));

  const again = await p.evaluate(async () => {
    window.asked = [];
    upsert(Object.assign({}, state.library.find(x => x.id === 'e1'), { thumb_v: '200' }));
    await new Promise(r => setTimeout(r, 400));
    return { asked: window.asked.flat(), img: !!document.querySelector('#library .card[data-id="e1"] .thumb img') };
  });
  check('a changed thumbnail is fetched again', again.asked.length === 1 && again.asked[0] === 'e1' && again.img, again);

  check('no page errors', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' THUMB TEST(S) FAILED'); process.exit(1); }
  console.log('THUMB TESTS PASSED');
})();
