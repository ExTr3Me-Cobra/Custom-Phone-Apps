// Checks the library's size / frame rate line and Edit: a video card shows "180p · 24 fps", a sound file shows
// neither; the menu offers Edit only for a video; Edit opens the picker with "Save copy", bigger sizes and audio,
// and sends the entry's id; a measured entry is redrawn in place. Synthetic entries only, in headless Chromium.
// Run: node tests/picker/edit.js   (prints EDIT UI TESTS PASSED, exits 1 on any failure)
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
    const base = { site: 'example', uploader: 'Channel', folder: 'C:\\Videos', exists: true, size: 1e6,
      added: '2026-01-01 10:00:00', duration: 60, thumb: '' };
    const lib = [
      { ...base, id: 'v1', title: 'Synthetic clip', name: 'clip.mp4', path: 'C:\\Videos\\clip.mp4', width: 320, height: 180, fps: 24 },
      { ...base, id: 'v2', title: 'Old clip', name: 'old.mp4', path: 'C:\\Videos\\old.mp4' },
      { ...base, id: 'a1', title: 'Synthetic song', name: 'song.mp3', path: 'C:\\Videos\\song.mp3' },
    ];
    const info = { kind: 'video', edit: 'v1', url: '', title: 'Synthetic clip', site: 'On this PC', duration: 60, live: false,
      subs: [], width: 960, height: 540, fps: 24, default: 'same',
      options: [{ id: 'same', kind: 'video', label: '540p as it is', height: 540, fps: 24, fps_text: '24 fps', boost: true },
                { id: 'audio', kind: 'audio', label: 'Audio only (MP3)', fps_text: '', boost: false }],
      booster: { name: 'RIFE' }, tools: { whisper: null, upscalers: { live: 'L', anime: 'A' }, first: {} },
      prefs: { boost: false, anime: false, whisper: false, vocals: false, subs: [] } };
    window.__calls = [];
    window.pywebview = { api: new Proxy({}, { get: (t, k) =>
      k === 'state' ? async () => ({ folder: 'C:\\x', library: lib, jobs: [] })
      : k === 'edit_info' ? async (id) => { window.__calls.push([k, id]); return info; }
      : async (...a) => { window.__calls.push([k, ...a]); return k === 'edit' ? 'job1' : null; } }) };
  });
  await p.goto('file://' + page);
  await p.waitForFunction(() => document.querySelectorAll('#library .card').length === 3);
  const meta = (id) => p.evaluate((id) => document.querySelector(`#library .card[data-id="${id}"] .meta`).textContent, id);

  let m = await meta('v1');
  check('a video card shows its size and frame rate', /180p/.test(m) && /24 fps/.test(m), m);
  m = await meta('a1');
  check('a sound file shows no size or frame rate', !/\dp\b/.test(m) && !/fps/.test(m), m);
  m = await meta('v2');
  check('a video not yet measured shows neither (yet)', !/fps/.test(m), m);

  const menu = async (id) => {
    await p.click(`#library .card[data-id="${id}"] .acts button:last-child`);
    const items = await p.evaluate(() => [...document.querySelectorAll('#menu button')].map(x => x.textContent));
    await p.keyboard.press('Escape'); await p.evaluate(() => closeMenu());
    return items;
  };
  check('the menu of a video has Edit', (await menu('v1')).some(t => /^Edit/.test(t)));
  check('the menu of a sound file has no Edit', !(await menu('a1')).some(t => /^Edit/.test(t)));

  // Edit opens the picker for the file on this PC
  await p.click('#library .card[data-id="v1"] .acts button:last-child');
  await p.evaluate(() => [...document.querySelectorAll('#menu button')].find(x => /^Edit/.test(x.textContent)).click());
  await p.waitForFunction(() => !document.getElementById('pickBody').hidden);
  const view = await p.evaluate(() => ({
    ok: document.getElementById('pickOk').textContent.trim(),
    meta: document.getElementById('pickMeta').textContent,
    opts: [...document.querySelectorAll('#pickOptions .opt')].map(o => o.textContent.replace(/\s+/g, ' ').trim()),
  }));
  check('the picker button says Save copy', view.ok === 'Save copy', view.ok);
  check('the picker says it makes a copy', /On this PC/.test(view.meta) && /new copy/.test(view.meta), view.meta);
  check('bigger sizes are offered (up to 4x)', view.opts.some(t => /1080p/.test(t)) && view.opts.some(t => /4K|2160p/.test(t)), view.opts);
  check('audio only is offered', view.opts.some(t => /Audio only/.test(t)), view.opts);
  check('the booster is offered for 24 fps', await p.evaluate(() => document.getElementById('pickBoostRow').offsetParent !== null));
  await p.click('#pickOk');
  await p.waitForFunction(() => window.__calls.some(c => c[0] === 'edit'));
  const sent = await p.evaluate(() => window.__calls.find(c => c[0] === 'edit'));
  check('Save copy sends the entry id and the choice', sent[1] === 'v1' && sent[2] && sent[2].kind === 'video', sent);
  check('nothing was sent as a download', !(await p.evaluate(() => window.__calls.some(c => c[0] === 'download'))));
  await p.waitForFunction(() => document.getElementById('picker').hidden);

  // the picker afterwards is a normal one again: a later link isn't taken for an edit
  check('edit mode is cleared', await p.evaluate(() => pick.edit === null));

  // measured later: the card is redrawn where it is, not moved to the top
  const order = await p.evaluate(() => {
    onBackend({ type: 'updated', entry: { ...find('v2'), width: 1920, height: 1080, fps: 29.97 } });
    onBackend({ type: 'updated', entry: { id: 'gone', title: 'x', path: 'x' } });
    return [...document.querySelectorAll('#library .card')].map(c => c.dataset.id);
  });
  check('an updated entry stays in its place; an unknown one is ignored', order.join() === 'v1,v2,a1', order);
  m = await meta('v2');
  check('the updated card shows 1080p · 29.97 fps', /1080p/.test(m) && /29\.97 fps/.test(m), m);

  check('no page errors', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' EDIT UI TEST(S) FAILED'); process.exit(1); }
  console.log('EDIT UI TESTS PASSED');
})().catch(e => { console.error(e); process.exit(1); });
