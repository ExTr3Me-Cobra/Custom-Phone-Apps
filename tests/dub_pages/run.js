// Synthetic checks of the page script's English-dub choice (ui/recorder.js), in a real headless Chromium.
// Every page here is made up and served from this folder; nothing is fetched from the internet.
// Run: node tests/dub_pages/run.js   (prints DUB PAGE TESTS PASSED, exits 1 on any failure)
const http = require('http');
const fs = require('fs');
const path = require('path');
const { chromium } = require('playwright');

const here = __dirname;
const script = fs.readFileSync(path.join(here, '..', '..', 'ui', 'recorder.js'), 'utf8');
const served = [];
const server = http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  served.push(u.pathname + u.search);
  const f = path.join(here, path.basename(u.pathname));
  if (u.pathname.startsWith('/media/')) { res.writeHead(404); return res.end(); }
  if (fs.existsSync(f) && f.endsWith('.html')) { res.writeHead(200, { 'content-type': 'text/html' }); return res.end(fs.readFileSync(f)); }
  res.writeHead(200, { 'content-type': 'text/html' }); res.end('<!doctype html><title>other page</title>');
});

const FINAL = new Set(['selected', 'already', 'failed']);
async function visit(browser, page, opts = {}) {
  const ctx = await browser.newContext();
  await ctx.addInitScript(script);
  const p = await ctx.newPage();
  const base = `http://127.0.0.1:${server.address().port}`;
  await p.goto(base + '/' + page);
  let st = null, lang = null, frameLang = null, rounds = 0;
  const end = Date.now() + (opts.seconds || 16000);
  while (Date.now() < end) {
    st = await p.evaluate((r) => window.__vg && window.__vg.kick(r), rounds).catch(() => null);
    rounds++;
    if (st) {
      lang = st.lang;
      for (const f of Object.values(st.frames || {})) if (f.lang && f.lang.state !== 'none') frameLang = f.lang;
      const best = frameLang && FINAL.has(frameLang.state) ? frameLang : lang;
      if (best && FINAL.has(best.state)) break;
      if (rounds > 6 && lang && lang.state === 'none' && (!frameLang || frameLang.state === 'none')) break;
    }
    await p.waitForTimeout(500);
  }
  const pageVals = await p.evaluate(() => ({ url: location.pathname + location.search, picked: window.picked, dubClicks: window.dubClicks,
    clicked: window.clicked, src: (document.getElementById('v') || {}).src || '' })).catch(() => ({}));
  const frameVals = [];
  for (const fr of p.frames()) if (fr !== p.mainFrame()) frameVals.push(await fr.evaluate(() => ({ url: location.pathname + location.search, audio: window.audioPicked, sub: window.subtitleClicked })).catch(() => ({})));
  await ctx.close();
  return { lang, frameLang, page: pageVals, frames: frameVals, rounds };
}

let failures = 0;
function check(name, ok, detail) {
  console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  ' + JSON.stringify(detail)));
  if (!ok) failures++;
}

(async () => {
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  const browser = await chromium.launch();
  try {
    // 1. dub and sub both offered as tabs; choosing Dub loads the dubbed player in the frame
    let r = await visit(browser, 'dubsub.html');
    check('dub+sub tabs: dub chosen and confirmed', r.lang.state === 'selected' && r.lang.dub === 1 && r.lang.sub >= 1, r);
    check('dub+sub tabs: player frame now plays the dubbed version', r.frames.some((f) => /v=dub/.test(f.url)), r.frames);
    check('dub+sub tabs: episode links left alone', r.page.url === '/dubsub.html' && !served.includes('/ep2'), r.page);

    // 2. dub as a separate source (server list marked dubbed only by its markup)
    r = await visit(browser, 'servers.html');
    check('separate dubbed source: chosen, confirmed by the source change', r.lang.state === 'selected' && r.lang.kind === 'source', r.lang);
    check('separate dubbed source: first dubbed server in page order', /dub1\.mp4$/.test(r.page.picked || ''), r.page);
    check('separate dubbed source: no navigation', r.page.url === '/servers.html', r.page);

    // 3a. dub as an alternate audio track in the player's own audio menu (inside an embedded frame)
    r = await visit(browser, 'framed.html');
    check('audio menu in a frame: English audio chosen there', r.frameLang && r.frameLang.state === 'selected' && r.frames.some((f) => f.audio === 'en'), r);
    check('audio menu in a frame: subtitle "English" never clicked', !r.frames.some((f) => f.sub), r.frames);
    // 3b. dub as an alternate audio track the browser lists on the video itself
    r = await visit(browser, 'tracks.html');
    check('audio track list: English track switched on and checked', r.lang.state === 'selected' && r.lang.kind === 'track' && r.lang.tracks.join() === 'ja,en', r.lang);

    // 4. subtitled only: falls back to the default without failing, captions untouched
    r = await visit(browser, 'subonly.html');
    check('sub only: default version kept', r.lang.state === 'none' && r.lang.dub === 0 && r.lang.sub === 1, r.lang);

    // 5. several sources: an English dub wins over generic dubbed servers; a Spanish dub is never chosen
    r = await visit(browser, 'multi.html');
    check('multiple sources: English Dub chosen', r.lang.state === 'selected' && r.page.picked === 'English Dub', r);
    check('multiple sources: other-language dub counted, not chosen', r.lang.other === 1, r.lang);

    // 6. selection failing: the option does nothing; two tries, then the default version, no exception
    r = await visit(browser, 'broken.html', { seconds: 20000 });
    check('selection failing: reported as failed after two tries', r.lang.state === 'failed' && r.page.dubClicks === 2, r);

    // extras: already on the dub (nothing clicked), and a drop-down of versions
    r = await visit(browser, 'already.html');
    check('already dubbed: nothing clicked', r.lang.state === 'already' && !r.page.clicked, r);
    r = await visit(browser, 'select.html');
    check('drop-down: English Dubbed chosen', r.lang.state === 'selected' && /\/d\.mp4$/.test(r.page.src), r);

    // 7. a toggle made of plain clickable boxes (no button, link or role; selection shown only by colour),
    //    switching the player frame's version while the page's own address stays the same
    r = await visit(browser, 'toggle.html');
    check('plain toggle: Dub found and Soft Sub counted', r.lang.dub === 1 && r.lang.sub === 1, r.lang);
    check('plain toggle: Dub chosen once and confirmed by the player change', r.lang.state === 'selected' && r.page.dubClicks === 1, r);
    check('plain toggle: player frame now plays the dubbed version', r.frames.some((f) => /t=dub/.test(f.url)), r.frames);
    check('plain toggle: page address unchanged', r.page.url === '/toggle.html', r.page);

    // 8. servers listed under a "SUB:" / "DUB:" heading; the server boxes say nothing about the version
    r = await visit(browser, 'grouped.html');
    check('grouped servers: first server under the dub heading chosen', r.lang.state === 'selected' && r.page.picked === '3', r);
    check('grouped servers: no navigation', r.page.url === '/grouped.html', r.page);
  } finally {
    await browser.close();
    server.close();
  }
  console.log(failures ? `${failures} DUB PAGE TEST(S) FAILED` : 'DUB PAGE TESTS PASSED');
  process.exit(failures ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(1); });
