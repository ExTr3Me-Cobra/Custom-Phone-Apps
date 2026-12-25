// Checks that the download picker shows only the extras that apply to the chosen size, and that ticking a
// switch brings in or takes away the options that depend on it. Runs ui/index.html in headless Chromium with a
// made-up backend; nothing is fetched from the internet.
// Run: node tests/picker/run.js   (prints PICKER TESTS PASSED, exits 1 on any failure)
const path = require('path');
const { chromium } = require('playwright');

const page = path.join(__dirname, '..', '..', 'ui', 'index.html');
const res = (o) => JSON.stringify(Object.assign({
  kind: 'video', url: 'https://example.test/v', title: 'Clip', duration: 100, default: 'v1080-30',
  options: [
    { id: 'v1080-60', kind: 'video', label: '1080p', height: 1080, fps: 60, fps_text: '60 fps', boost: false, size: 9e8 },
    { id: 'v1080-30', kind: 'video', label: '1080p', height: 1080, fps: 30, fps_text: '30 fps', boost: true, size: 5e8 },
    { id: 'a', kind: 'audio', label: 'Audio only (MP3)', fps_text: '', boost: false, size: 5e6 },
  ],
  subs: [{ code: 'en', name: 'English' }], booster: null,
  tools: { whisper: null, upscalers: { live: 'L', anime: 'A' }, first: {} },
  prefs: { boost: true, anime: false, whisper: false, vocals: false, subs: [] },
}, o));

let failed = 0;
const check = (name, ok, got) => { console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  got: ' + JSON.stringify(got))); if (!ok) failed++; };

(async () => {
  const b = await chromium.launch(); const p = await b.newPage();
  const errors = [];
  p.on('pageerror', e => errors.push(e.message));
  await p.addInitScript(() => {
    window.pywebview = { api: new Proxy({}, { get: (t, k) =>
      k === 'inspect' ? async () => JSON.parse(window.__res)
      : k === 'links' ? async (s) => s.split(' ')
      : k === 'state' ? async () => ({ folder: 'C:\\x', library: [], jobs: [] })
      : async (...a) => { (window.__calls = window.__calls || []).push([k, ...a]); return null; } }) };
  });
  await p.goto('file://' + page);
  const shown = () => p.evaluate(() => {
    const vis = (id) => { const e = document.getElementById(id); return !!e && e.offsetParent !== null; };
    return { extras: vis('pickToolsWrap'), boost: vis('pickBoostRow'), anime: vis('pickAnimeRow'), whisper: vis('pickWhisperRow'),
      mode: vis('pickWhisperMode'), vocals: vis('pickVocalsRow'), animeNote: document.getElementById('pickAnimeNote').textContent };
  });
  const open = async (r, click) => {
    await p.evaluate((r) => { window.__res = r; }, r);
    await p.evaluate(() => { document.getElementById('picker').hidden = true; pick.queue.length = 0; grab('https://example.test/v'); });
    await p.waitForSelector('#pickBody:not([hidden])');
    if (click) await p.click(click);
    return shown();
  };
  const same = (got, want) => Object.keys(want).every(k => got[k] === want[k]);

  let s = await open(res({}));
  check('30 fps: booster and anime offered, whisper offered, no language list', same(s, { extras: true, boost: true, anime: true, whisper: true, mode: false, vocals: true }), s);
  check('30 fps: anime note names only the FPS booster', /FPS booster/.test(s.animeNote) && !/upscaler/.test(s.animeNote), s.animeNote);

  await p.click('#pickBoost');
  s = await shown();
  check('booster unticked: anime stays at the top (no jumping)', same(s, { boost: true, anime: true }), s);
  await p.click('#pickBoost');
  s = await shown();
  check('booster ticked again: anime still there', same(s, { boost: true, anime: true }), s);

  await p.click('#pickAnime');
  s = await shown();
  check('anime ticked: note says which model it uses', /Using the anime models: the Fortuna FPS Booster/.test(s.animeNote), s.animeNote);
  await p.click('#pickAnime');

  s = await open(res({ tools: { whisper: null, upscalers: { live: 'L', anime: 'A' }, first: {} } }));
  await p.click('#pickWhisper');
  s = await shown();
  check('whisper ticked: language list shows', s.mode === true, s);
  await p.click('#pickWhisper');
  s = await shown();
  check('whisper unticked: language list hides', s.mode === false, s);

  s = await open(res({}), '#pickOptions input[data-id="v1080-60"]');
  check('60 fps: no booster; anime stays at the top, noted as not used', same(s, { extras: true, boost: false, anime: true, whisper: true, vocals: true }) && /Not used/.test(s.animeNote), s);

  s = await open(res({}), '#pickOptions input[data-id="a"]');
  check('audio: only split vocals; anime noted as not used', same(s, { extras: true, boost: false, anime: true, whisper: false, mode: false, vocals: true }) && /Not used/.test(s.animeNote), s);

  s = await open(res({}), '#pickOptions input[data-id="v1080-30"]');
  check('nothing chosen: no extras, anime still at the top', s.extras === false && s.anime === true, s);

  s = await open(res({}), '#pickOptions input[data-id="up-2160"]');
  check('upscale from 60 fps: anime for the upscaler, no booster', same(s, { boost: false, anime: true }) && /upscaler/.test(s.animeNote) && !/FPS/.test(s.animeNote), s);

  s = await open(res({ options: [{ id: 'v2160-60', kind: 'video', label: '2160p', height: 2160, fps: 60, fps_text: '60 fps', boost: false, size: 9e8 }],
    default: 'v2160-60' }));
  check('nothing could use it (4K at 60 fps: no upscale, no booster): no anime box', s.anime === false, s);

  // the Anime box is above the sizes, before them in the page
  check('anime sits above the sizes', await p.evaluate(() => !!(document.getElementById('pickAnimeRow').compareDocumentPosition(
    document.getElementById('pickOptions')) & Node.DOCUMENT_POSITION_FOLLOWING)));

  s = await open(res({ kind: 'record' }));
  check('record: booster and anime', same(s, { extras: true, boost: true, anime: true }), s);

  s = await open(res({ prefs: { boost: true, anime: true, whisper: false, vocals: false, subs: [] } }));
  check('anime saved on: note says it is in use', /^Using the anime models/.test(s.animeNote), s.animeNote);

  s = await open(res({ booster: 'Booster not installed' }));
  // the anime switch stays, because it swaps in a different FPS booster that may be installed
  check('default booster missing: row greyed, anime offered for the FPS booster', same(s, { boost: true, anime: true }) &&
    /swaps in the FPS booster/.test(s.animeNote) && await p.evaluate(() => document.getElementById('pickBoost').disabled), s);

  // several links at once: the ones waiting their turn are checked in the background, two ahead
  await p.evaluate((r) => { window.__res = r; window.__calls = []; document.getElementById('picker').hidden = true; pick.queue.length = 0;
    grab('https://example.test/1 https://example.test/2 https://example.test/3 https://example.test/4', true); }, res({}));
  await p.waitForSelector('#pickBody:not([hidden])');
  let ahead = await p.evaluate(() => window.__calls.filter(c => c[0] === 'prefetch').map(c => c[1]));
  check('queued links: the next two are checked ahead', JSON.stringify(ahead) === JSON.stringify(['https://example.test/2', 'https://example.test/3']), ahead);
  await p.click('#pickCancel');   // "Skip": on to link 2, so link 4 comes into reach
  await p.waitForSelector('#pickBody:not([hidden])');
  ahead = await p.evaluate(() => window.__calls.filter(c => c[0] === 'prefetch').map(c => c[1]));
  check('after skipping, the next link in reach is checked too', ahead.includes('https://example.test/4'), ahead);
  await p.evaluate(() => closePicker());

  check('no page errors', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' PICKER TEST(S) FAILED'); process.exit(1); }
  console.log('PICKER TESTS PASSED');
})().catch(e => { console.error(e); process.exit(1); });
