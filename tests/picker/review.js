// Checks the window fixes from the whole-app review, in headless Chromium with a made-up backend (nothing from
// the internet): a name question shows above the picker; it closes when its download ends; a removed library
// entry disappears; Locate/Move keep other entries; skipping a link still being checked stops the check; the
// theme button closes its own menu; Tab stays inside a dialog; Ctrl+F leaves an open dialog alone; a dropped
// file doesn't replace the app; the Edit picker words its extras for a copy.
// Run: node tests/picker/review.js   (prints REVIEW UI TESTS PASSED, exits 1 on any failure)
const path = require('path');
const { chromium } = require('playwright');

const page = path.join(__dirname, '..', '..', 'ui', 'index.html');
let failed = 0;
const check = (name, ok, got) => { console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  got: ' + JSON.stringify(got))); if (!ok) failed++; };
const entry = (i, o = {}) => Object.assign({ id: 'e' + i, title: 'Clip ' + i, path: 'C:\\v\\Clip ' + i + '.mp4', folder: 'C:\\v',
  name: 'Clip ' + i + '.mp4', exists: true, size: 1e6, kind: 'video', width: 1280, height: 720, fps: 30 }, o);
const res = JSON.stringify({
  kind: 'video', url: 'https://example.test/v', title: 'Clip', duration: 100, default: 'v720',
  options: [{ id: 'v720', kind: 'video', label: '720p', height: 720, fps: 30, fps_text: '30 fps', boost: true, size: 5e8 }],
  subs: [], booster: null, tools: { whisper: null, upscalers: { live: 'L', anime: 'A' }, first: {} },
  prefs: { boost: false, anime: false, whisper: false, vocals: false, subs: [] },
});

(async () => {
  const b = await chromium.launch(); const p = await b.newPage();
  const errors = [];
  p.on('pageerror', (e) => errors.push(e.message));
  await p.addInitScript(([lib, res]) => {
    window.__calls = [];
    window.__hold = false;   // while true, inspect never answers (a slow link)
    window.pywebview = { api: new Proxy({}, { get: (t, k) =>
      k === 'inspect' ? async () => (window.__hold ? new Promise(() => {}) : JSON.parse(res))
      : k === 'edit_info' ? async () => ({ ...JSON.parse(res), edit: 'e1' })
      : k === 'links' ? async (s) => s.split(' ')
      : k === 'state' ? async () => ({ folder: 'C:\\v', library: lib, jobs: [] })
      : k === 'show' ? async () => ({ ok: false, error: 'Neither the file nor its folder is there any more.' })
      : k === 'answer_name' ? async (...a) => { window.__calls.push([k, ...a]); return window.__answer !== false; }
      : async (...a) => { window.__calls.push([k, ...a]); return null; } }) };
  }, [[entry(1), entry(2), entry(3)], res]);
  await p.goto('file://' + page);
  await p.waitForFunction(() => document.querySelectorAll('#library .card').length === 3);

  // a name question while the picker is open: on top, and Enter answers the question, not the picker
  await p.evaluate(() => grab('https://example.test/v'));
  await p.waitForSelector('#pickBody:not([hidden])');
  await p.evaluate(() => window.onBackend({ type: 'name_clash', id: 'j1', name: 'Clip', suggest: 'Clip (2)', existing: 'Clip.mp4' }));
  const onTop = await p.evaluate(() => {
    const r = document.getElementById('modalOk').getBoundingClientRect();
    const hit = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
    return document.getElementById('modal').contains(hit);
  });
  check('a name question shows above the open picker', onTop, onTop);
  await p.keyboard.press('Enter');
  let calls = await p.evaluate(() => window.__calls.filter((c) => c[0] === 'answer_name' || c[0] === 'download'));
  check('Enter in it answers the question, not the picker', calls.length === 1 && calls[0][0] === 'answer_name' && calls[0][2] === 'rename', calls);
  await p.evaluate(() => closePicker());

  // the question closes when its download ends; a late answer that wasn't needed says so
  await p.evaluate(() => window.onBackend({ type: 'name_clash', id: 'j2', name: 'Clip', suggest: 'Clip (2)', existing: 'Clip.mp4' }));
  await p.evaluate(() => window.onBackend({ type: 'name_clash', id: 'j2', name: 'Clip', suggest: 'Clip (3)', existing: 'Clip.mp4' }));
  await p.evaluate(() => window.onBackend({ type: 'job_done', id: 'j2' }));
  await p.waitForTimeout(50);
  let open = await p.evaluate(() => !document.getElementById('modal').hidden);
  check('a name question closes, and its queued repeat goes, when its download ends', !open, open);
  await p.evaluate(() => { window.__answer = false; window.onBackend({ type: 'name_clash', id: 'j3', name: 'Clip', suggest: 'Clip (2)', existing: 'Clip.mp4' }); });
  await p.click('#modalCancel');
  await p.waitForTimeout(50);
  const t = await p.evaluate(() => !document.getElementById('toast').hidden && document.getElementById('toast').textContent);
  check('an answer the backend no longer needed is explained', /already finished or stopped/.test(t || ''), t);

  // library events
  await p.evaluate(() => window.onBackend({ type: 'removed', id: 'e2' }));
  let ids = await p.evaluate(() => [...document.querySelectorAll('#library .card .title')].map((x) => x.textContent));
  check('a removed entry disappears from the library', ids.length === 2 && !ids.includes('Clip 2'), ids);
  await p.evaluate(() => window.onBackend({ type: 'updated', entry: { ...find('e1'), title: 'Clip 1 moved' } }));
  ids = await p.evaluate(() => state.library.map((x) => x.id));
  check('an updated entry keeps its place and the others', ids.join() === 'e1,e3', ids);
  await p.evaluate(() => window.onBackend({ type: 'added', entry: { ...find('e3'), id: 'e9' } }));
  ids = await p.evaluate(() => state.library.map((x) => x.id));
  check('a new download of the same file replaces its old entry, at the top', ids.join() === 'e9,e1', ids);

  // skipping a link that is still being checked stops its hidden-browser look
  await p.evaluate(() => { window.__hold = true; window.__calls.length = 0; grab('https://example.test/a https://example.test/b', true); });
  await p.waitForFunction(() => document.getElementById('pickCancel').textContent === 'Skip');
  await p.click('#pickCancel');
  await p.waitForTimeout(50);
  calls = await p.evaluate(() => window.__calls.filter((c) => c[0] === 'inspect_stop'));
  check('skipping a link still being checked stops that check', calls.length === 1 && calls[0][1] === 'https://example.test/a', calls);

  // Tab stays in the picker; Ctrl+F doesn't jump behind it
  for (let i = 0; i < 12; i++) await p.keyboard.press('Tab');
  let inside = await p.evaluate(() => document.getElementById('picker').contains(document.activeElement));
  check('Tab stays inside the open picker', inside, inside);
  await p.keyboard.press('Control+f');
  inside = await p.evaluate(() => document.activeElement.id !== 'filter');
  check('Ctrl+F leaves the open picker alone', inside, inside);
  await p.evaluate(() => { window.__hold = false; closePicker(); });

  // the theme button closes the menu it opened
  await p.click('#themeBtn');
  let menu = await p.evaluate(() => !document.getElementById('menu').hidden);
  await p.click('#themeBtn');
  const after = await p.evaluate(() => !document.getElementById('menu').hidden);
  check('the theme button opens its menu, and a second click closes it', menu && !after, [menu, after]);

  // a file dragged over the window can't be dropped into it (it would replace the app)
  const prevented = await p.evaluate(() => {
    const dt = new DataTransfer();
    dt.items.add(new File(['x'], 'clip.mp4', { type: 'video/mp4' }));
    const ev = new DragEvent('dragover', { dataTransfer: dt, cancelable: true, bubbles: true });
    document.body.dispatchEvent(ev);
    return ev.defaultPrevented;
  });
  check('a file dragged over the window is held off, not opened in place of the app', prevented, prevented);

  // the Edit picker: extras worded for a copy
  await p.evaluate(() => openEdit(find('e1')));
  await p.waitForSelector('#pickBody:not([hidden])');
  const when = await p.evaluate(() => document.getElementById('pickToolsWhen').textContent);
  check('Edit: extras say they run while the copy is made', /copy/.test(when) && !/download/.test(when), when);

  // Show in folder when nothing is there any more: said, not silent
  await p.evaluate(() => { closePicker(); document.getElementById('toast').hidden = true; showIn(find('e1')); });
  await p.waitForTimeout(50);
  const shown = await p.evaluate(() => !document.getElementById('toast').hidden && document.getElementById('toast').textContent);
  check('Show in folder explains when the file and its folder are gone', /folder is there/.test(shown || ''), shown);

  check('no errors on the page', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' FAILED'); process.exit(1); }
  console.log('REVIEW UI TESTS PASSED');
})();
