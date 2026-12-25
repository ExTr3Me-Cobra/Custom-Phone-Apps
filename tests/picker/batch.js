// Checks the batch window and the one-link rule of the link box. Runs ui/index.html in headless Chromium with a
// made-up backend that answers each link on its own; nothing is fetched from the internet.
// Run: node tests/picker/batch.js   (prints BATCH TESTS PASSED, exits 1 on any failure)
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
    // synthetic videos, keyed by the last part of the link
    const vid = (url, o) => Object.assign({
      kind: 'video', url, title: 'Sample ' + url.split('/').pop(), duration: 125, uploader: 'Uploader', site: 'Example',
      default: 'v1080-30',
      options: [
        { id: 'v2160-30', kind: 'video', label: '4K', height: 2160, fps: 30, fps_text: '30 fps', boost: true, size: 2e9 },
        { id: 'v1080-60', kind: 'video', label: '1080p', height: 1080, fps: 60, fps_text: '60 fps', boost: false, size: 9e8 },
        { id: 'v1080-30', kind: 'video', label: '1080p', height: 1080, fps: 30, fps_text: '30 fps', boost: true, size: 5e8 },
        { id: 'v720-30', kind: 'video', label: '720p', height: 720, fps: 30, fps_text: '30 fps', boost: true, size: 2e8 },
        { id: 'a', kind: 'audio', label: 'Audio only (MP3)', fps_text: '', boost: false, size: 5e6 },
      ],
      subs: [{ code: 'en', name: 'English' }], booster: null,
      tools: { whisper: null, upscalers: { live: 'L', anime: 'A' }, first: {} },
      prefs: { boost: false, anime: false, whisper: false, vocals: false, subs: ['en'] },
    }, o);
    const small = (url) => vid(url, { default: 'v720-30', options: [
      { id: 'v720-30', kind: 'video', label: '720p', height: 720, fps: 30, fps_text: '30 fps', boost: true, size: 2e8 },
      { id: 'v480-30', kind: 'video', label: '480p', height: 480, fps: 30, fps_text: '30 fps', boost: true, size: 1e8 },
      { id: 'a', kind: 'audio', label: 'Audio only (MP3)', fps_text: '', boost: false, size: 5e6 },
    ] });
    window.__hold = {};
    window.__calls = [];
    window.pywebview = { api: new Proxy({}, { get: (t, k) =>
      k === 'inspect' ? async (url) => {
        window.__calls.push(['inspect', url]);
        while (window.__hold[url]) await new Promise((r) => setTimeout(r, 20));
        const name = url.split('/').pop();
        if (name.startsWith('bad')) return { kind: 'error', url, can_record: true, error: 'No video found on this page.' };
        if (name.startsWith('small')) return small(url);
        return vid(url);
      }
      : k === 'links' ? async (s, limit) => { window.__calls.push(['links', limit]); return [...new Set(s.split(/\s+/).filter((x) => /^https?:/.test(x)))]; }
      : k === 'state' ? async () => ({ folder: 'C:\\x', library: [], jobs: [] })
      : k === 'clipboard' ? async () => window.__clip || ''
      : k === 'download' ? async (...a) => { window.__calls.push(['download', ...a]); return 'job' + window.__calls.length; }
      : async (...a) => { window.__calls.push([k, ...a]); return null; } }) };
  });
  await p.goto('file://' + page);
  const calls = (k) => p.evaluate((k) => window.__calls.filter((c) => c[0] === k), k);

  // --- the link box takes one link
  await p.focus('#url');
  await p.evaluate(() => {
    const dt = new DataTransfer();
    dt.setData('text/plain', 'https://example.test/one https://example.test/two');
    document.getElementById('url').dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
  });
  let v = await p.inputValue('#url');
  let t = await p.evaluate(() => document.getElementById('toast').textContent);
  check('pasting two links into the box keeps only the first', v === 'https://example.test/one', v);
  check('and says to use Batch for several', /Batch/.test(t), t);
  await p.fill('#url', '');
  await p.type('#url', 'https://example.test/a https://example.test/b');
  await p.press('#url', 'Enter');
  await p.waitForSelector('#picker:not([hidden])');
  v = await p.evaluate(() => [pick.url, document.getElementById('batch').hidden]);
  check('sending two typed links takes only the first', v[0] === 'https://example.test/a' && v[1] === true, v);
  await p.evaluate(() => closePicker());
  await p.fill('#url', '');
  await p.evaluate(() => { window.__clip = 'see https://example.test/c and https://example.test/d'; });
  await p.click('#paste');
  await p.waitForSelector('#picker:not([hidden])');
  v = await p.evaluate(() => pick.url);
  check('the Paste button takes the first link of several', v === 'https://example.test/c', v);
  await p.evaluate(() => closePicker());

  // --- Batch took the theme button's place
  check('the top bar has the Batch button', await p.isVisible('#batchBtn'), null);
  check('the theme button is gone', await p.evaluate(() => !document.getElementById('themeBtn')), null);

  // --- the batch window
  await p.click('#batchBtn');
  check('Batch opens its window', await p.isVisible('#batch'), null);
  check('nothing to download yet', await p.isDisabled('#batchGo'), null);
  await p.evaluate(() => { window.__hold['https://example.test/clip3'] = true; });
  // a real paste only fills the box
  await p.focus('#batchInput');
  await p.evaluate(() => {
    const dt = new DataTransfer(); dt.setData('text/plain', 'https://example.test/pasted9');
    const box = document.getElementById('batchInput');
    box.dispatchEvent(new ClipboardEvent('paste', { clipboardData: dt, bubbles: true, cancelable: true }));
    box.value += 'https://example.test/pasted9';
  });
  await p.waitForTimeout(400);
  let staged = await p.evaluate(() => [batch.items.length, document.getElementById('batchInput').value]);
  check('pasting into the box does not add the link yet', staged[0] === 0 && staged[1] === 'https://example.test/pasted9', staged);
  await p.evaluate(() => { window.__clip = 'https://example.test/pasted10'; });
  await p.click('#batchPaste');
  await p.waitForTimeout(300);
  staged = await p.evaluate(() => [batch.items.length, document.getElementById('batchInput').value]);
  check('the Paste button adds to the box, not the list', staged[0] === 0 && staged[1] === 'https://example.test/pasted9\nhttps://example.test/pasted10\n', staged);
  await p.fill('#batchInput', 'https://example.test/clip1\nhttps://example.test/small2  https://example.test/clip3 https://example.test/bad4 https://example.test/clip1');
  await p.press('#batchInput', 'Enter');
  await p.waitForFunction(() => document.querySelectorAll('#batchList .bitem').length === 4);
  const lim = await calls('links');
  check('the batch asks for more than the usual 25 links', lim.length && lim[lim.length - 1][1] >= 200, lim);
  check('a repeated link is listed once', await p.evaluate(() => batch.items.length) === 4, null);
  await p.waitForFunction(() => batch.items[2].status === 'checking');
  check('Download waits while links are being checked', await p.isDisabled('#batchGo'), null);
  const ahead = (await calls('prefetch')).map((c) => c[1]);
  check('the next links are looked up ahead', ahead.includes('https://example.test/bad4'), ahead);
  await p.evaluate(() => window.onBackend({ type: 'inspect', url: 'https://example.test/clip3', text: 'Looking in the page' }));
  t = await p.evaluate(() => batch.items[2].card.querySelector('.plan').textContent);
  check('a link being checked shows what the check is doing', /Looking in the page/.test(t), t);
  await p.evaluate(() => { window.__hold['https://example.test/clip3'] = false; });
  await p.waitForFunction(() => batch.items.every((x) => x.status === 'ready' || x.status === 'error'));

  const cards = () => p.evaluate(() => batch.items.map((x) => ({
    title: x.card.querySelector('.title').textContent, plan: x.card.querySelector('.plan').textContent, status: x.status })));
  let c = await cards();
  check('each checked link shows its title', c[0].title === 'Sample clip1' && c[1].title === 'Sample small2', c);
  check('"best for each video" uses what the picker would tick', /^1080p/.test(c[0].plan) && /^720p/.test(c[1].plan), c);
  check('a link that can\'t be downloaded says why', c[3].status === 'error' && /No video found/.test(c[3].plan), c[3]);
  t = await p.textContent('#batchGo');
  check('Download counts the ready links', /3/.test(t) && !(await p.isDisabled('#batchGo')), t);

  // settings for every link
  await p.selectOption('#bsSize', '1440');
  c = await cards();
  check('1440p: the biggest size that fits, for each link', /^1080p/.test(c[0].plan) && /^720p/.test(c[1].plan), c);
  check('and a word when a link has nothing that big', /No 1440p/.test(c[1].plan), c[1]);
  check('the upscale box shows for 1080p and up', await p.isVisible('#bsUp'), null);
  await p.check('#bsUp');
  c = await cards();
  check('upscale ticked: a smaller video is AI upscaled to 1440p', /^1440p, AI upscaled from 720p/.test(c[1].plan), c[1]);
  check('one that has a bigger size of its own is not upscaled, and not called small', /^1080p/.test(c[0].plan) && !/No 1440p/.test(c[0].plan), c[0]);
  await p.uncheck('#bsUp');
  await p.selectOption('#bsSize', '1080');
  await p.selectOption('#bsFps', 'high');
  c = await cards();
  check('1080p, highest frame rate: the 60 fps one', /^1080p\s+·\s+60 fps|^1080p  ·  60 fps/.test(c[0].plan), c[0]);
  await p.check('#bsBoost');
  c = await cards();
  check('boost is left off where it is already 60 fps', !/boost/.test(c[0].plan), c[0]);
  check('and used where it is slower', /boost to 60 fps/.test(c[1].plan), c[1]);
  await p.selectOption('#bsFps', 'low');
  c = await cards();
  check('30 fps or less: the 30 fps one, boosted', /30 fps/.test(c[0].plan) && /boost/.test(c[0].plan), c[0]);
  await p.selectOption('#bsSize', 'audio');
  c = await cards();
  check('audio only: MP3, no boost', /^Audio only/.test(c[0].plan) && !/boost/.test(c[0].plan), c[0]);
  await p.selectOption('#bsSize', 'rec');
  await p.selectOption('#bsFps', 'high');
  await p.uncheck('#bsBoost');

  // Options on one link: the picker, with this link's own settings kept apart
  await p.click('#batchList .bitem:nth-child(1) .btn-s');
  await p.waitForSelector('#picker:not([hidden])');
  t = await p.textContent('#pickOk');
  check('Options opens the picker for that link', /Use for this link/.test(t), t);
  check('the picker starts from the batch settings', await p.evaluate(() => pick.sel) === 'v1080-30', await p.evaluate(() => pick.sel));
  await p.click('#pickOptions input[data-id="v2160-30"]');
  await p.click('#pickOk');
  check('the picker closes back to the batch window', !(await p.isVisible('#picker')) && await p.isVisible('#batch'), null);
  c = await cards();
  check('that link keeps its own settings', /Own settings/.test(c[0].plan) && /4K/.test(c[0].plan), c[0]);
  check('nothing was downloaded yet', (await calls('download')).length === 0, await calls('download'));
  await p.selectOption('#bsSize', '720');
  c = await cards();
  check('changing the settings for every link leaves it alone', /4K/.test(c[0].plan) && /^720p/.test(c[2].plan), c);
  await p.click('#batchList .bitem:nth-child(1) .btn-s');
  await p.waitForSelector('#picker:not([hidden])');
  check('opening Options again shows its own choice', await p.evaluate(() => pick.sel) === 'v2160-30', null);
  await p.keyboard.press('Escape');
  check('Escape in the picker goes back to the batch window', !(await p.isVisible('#picker')) && await p.isVisible('#batch'), null);
  await p.selectOption('#bsSize', 'rec');

  // a link can come out of the list
  await p.click('#batchList .bitem:nth-child(4) .icon');
  check('the X takes a link out', await p.evaluate(() => batch.items.length) === 3, null);

  // Close keeps the list; the Batch button says how many are waiting
  await p.click('#batchClose');
  check('Close hides the window', !(await p.isVisible('#batch')), null);
  t = await p.textContent('#batchBadge');
  check('the Batch button shows the links waiting', t === '3', t);
  await p.click('#batchBtn');
  check('opening it again keeps the list', await p.evaluate(() => batch.items.length) === 3, null);

  // dropping several links while it's open adds them
  await p.evaluate(() => grab('https://example.test/clip5 https://example.test/clip6'));
  staged = await p.evaluate(() => [batch.items.length, document.getElementById('batchInput').value]);
  check('links grabbed while it is open wait in the box, not on the list', staged[0] === 3 && /clip5/.test(staged[1]) && /clip6/.test(staged[1]), staged);
  await p.click('#batchAddBtn');
  await p.waitForFunction(() => batch.items.length === 5 && batch.items.every((x) => x.status === 'ready'));
  check('Add puts them on the list and empties the box', await p.evaluate(() => document.getElementById('batchInput').value) === '', null);
  await p.click('#batchList .bitem:nth-child(5) .icon');
  await p.click('#batchList .bitem:nth-child(4) .icon');

  // Download: in order, the first starts and the rest queue behind it
  await p.click('#batchGo');
  await p.waitForFunction(() => document.getElementById('batch').hidden);
  const d = await calls('download');
  check('Download sends every ready link, in order', d.map((x) => x[1]).join() === 'https://example.test/clip1,https://example.test/small2,https://example.test/clip3', d.map((x) => x[1]));
  check('the link with its own settings gets them', d[0][2].height === 2160 && d[0][2].kind === 'video', d[0][2]);
  check('the others get the settings for every link', d[1][2].height === 720 && d[2][2].height === 1080 && d[2][2].fps === 30, [d[1][2], d[2][2]]);
  check('titles and pictures go along', d[1][3] === 'Sample small2', d[1]);
  check('subtitles ticked last time come along', d[2][2].subs.length === 1 && d[2][2].subs[0].code === 'en', d[2][2].subs);
  t = await p.evaluate(() => document.getElementById('toast').textContent);
  check('it says they run one after another', /one after another/.test(t), t);
  check('the list is empty afterwards', await p.evaluate(() => batch.items.length) === 0 && await p.isHidden('#batchBadge'), null);

  // several links dropped on the main window open the batch
  await p.evaluate(() => grab('https://example.test/clip7 https://example.test/clip8'));
  await p.waitForFunction(() => !document.getElementById('batch').hidden);
  staged = await p.evaluate(() => [batch.items.length, document.getElementById('batchInput').value]);
  check('several links at once open the batch window, waiting in the box', staged[0] === 0 && /clip7/.test(staged[1]) && /clip8/.test(staged[1]), staged);
  await p.keyboard.press('Escape');
  check('Escape closes the batch window', !(await p.isVisible('#batch')), null);

  check('no page errors', errors.length === 0, errors);
  await b.close();
  if (failed) { console.log(failed + ' BATCH TEST(S) FAILED'); process.exit(1); }
  console.log('BATCH TESTS PASSED');
})().catch(e => { console.error(e); process.exit(1); });
