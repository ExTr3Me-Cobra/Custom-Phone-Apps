// Synthetic checks of the page script's English-dub choice (ui/recorder.js), in a real headless Chromium.
// Every page here is made up and served from this folder; nothing is fetched from the internet.
// Run: node tests/dub_pages/run.js   (prints DUB PAGE TESTS PASSED, exits 1 on any failure)
const http = require('http');
const os = require('os');
const { execFileSync } = require('child_process');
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
  if (u.pathname === '/good/clip.webm' && clip) { res.writeHead(200, { 'content-type': 'video/webm' }); return res.end(fs.readFileSync(clip)); }
  if (fs.existsSync(f) && f.endsWith('.html')) { res.writeHead(200, { 'content-type': 'text/html' }); return res.end(fs.readFileSync(f)); }
  res.writeHead(200, { 'content-type': 'text/html' }); res.end('<!doctype html><title>other page</title>');
});

// a short playable clip for the server that works (made here with ffmpeg; without it that part is skipped)
let clip = null;
try {
  clip = path.join(fs.mkdtempSync(path.join(os.tmpdir(), 'vg-')), 'clip.webm');
  execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'testsrc=size=160x90:rate=10:duration=3', '-c:v', 'libvpx', '-y', clip]);
} catch (e) { clip = null; }

// The server choice: the page is opened, the video given a moment to fail, then the page script is asked
// for the next server the way recorder.py asks for it.
async function serverVisit(browser, page, steps) {
  const ctx = await browser.newContext();
  await ctx.addInitScript(script);
  const p = await ctx.newPage();
  await p.goto(`http://127.0.0.1:${server.address().port}/` + page);
  const out = {};
  for (let r = 0; r < 4; r++) { await p.evaluate((x) => window.__vg.kick(x), r); await p.waitForTimeout(400); }
  await steps(p, out);
  await ctx.close();
  return out;
}
const vg = (p, code) => p.evaluate(code);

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
    clicked: window.clicked, epClicks: window.epClicks, src: (document.getElementById('v') || {}).src || '' })).catch(() => ({}));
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

    // 8b. version tabs that only swap in their own server list: after Dub shows as chosen and the player is
    //     still on the subtitled video, a server from the (now shown) dubbed list is chosen
    r = await visit(browser, 'tabservers.html');
    check('tabs with server lists: Dub chosen and confirmed', r.lang.state === 'selected' && r.page.dubClicks === 1, r);
    check('tabs with server lists: a server of the dubbed list chosen once', r.lang.servers && r.lang.servers.clicked === 1, r.lang);
    check('tabs with server lists: player frame now plays the dubbed version', r.frames.some((f) => /t=dub/.test(f.url)), r.frames);
    // the same page, but the Dub click reloads the player at a fresh address (still subtitled): the page itself
    // sees a change and stops; the app, finding the same video on the network, asks for the server step
    let o = await serverVisit(browser, 'tabservers.html?fresh=1', async (p, out) => {
      for (let i = 0; i < 8; i++) { out.lang = (await vg(p, () => window.__vg.kick(9))).lang; if (out.lang.state === 'selected') break; await p.waitForTimeout(500); }
      out.r = await vg(p, () => window.__vg.dubServer());
      out.again = await vg(p, () => window.__vg.dubServer());
      out.last = await vg(p, () => window.__vg.dubServer());
      await p.waitForTimeout(800);
      out.frames = p.frames().map((f) => f.url());
      out.clicks = await vg(p, () => window.serverClicks);
    });
    check('fresh address after Dub: the page alone takes no server step', o.lang.servers && o.lang.servers.changed && !o.lang.servers.clicked, o.lang);
    check('fresh address after Dub: asked by the app, a dubbed-list server chosen', o.r.state === 'clicked' && o.r.servers.clicked === 1 && o.clicks >= 1, o);
    check('fresh address after Dub: asked again, the next untried server, then none left',
      o.again.state === 'clicked' && o.again.servers.clicked === 2 && o.last.state === 'all-tried' && o.clicks === 2, o);
    // the dubbed list's first server only carries the subtitled version: the page alone ends on it; asked by
    // the app (which sees the subtitled version still loading), the next server is chosen and plays the dub
    o = await serverVisit(browser, 'tabservers.html?subfirst=1', async (p, out) => {
      for (let i = 0; i < 12; i++) { out.lang = (await vg(p, () => window.__vg.kick(9))).lang; if (out.lang.state === 'selected') break; await p.waitForTimeout(500); }
      out.mid = p.frames().map((f) => f.url());
      out.r = await vg(p, () => window.__vg.dubServer());
      await p.waitForTimeout(800);
      out.frames = p.frames().map((f) => f.url());
    });
    check('first dubbed server is subtitled: the page alone ends on it', o.lang.servers && o.lang.servers.clicked === 1 && o.mid.some((u) => /t=sub&s=1/.test(u)), o);
    check('first dubbed server is subtitled: asked again, server 2 chosen and plays the dub', o.r.state === 'clicked' && o.r.servers.clicked === 2 && o.frames.some((u) => /t=dub&s=2/.test(u)), o);
    // ...but a long row of numbered episode boxes beside the tabs is never taken for a server list
    r = await visit(browser, 'tabgrid.html');
    check('tabs beside an episode grid: no episode clicked', r.lang.state === 'selected' && !r.page.epClicks && !(r.lang.servers && r.lang.servers.clicked), r);
    // ...and where the Dub option changes the player itself, no server is clicked
    r = await visit(browser, 'dubsub.html');
    check('dub+sub tabs: no server clicked when the player changed', !(r.lang.servers && r.lang.servers.clicked), r.lang);

    // 9. a server that is down: the failure is seen, and the page's other servers are chosen one after another
    o = await serverVisit(browser, 'serverdown.html', async (p, out) => {
      out.before = await vg(p, () => window.__vg.status().error);
      out.list = await vg(p, () => window.__vg.servers());
      out.first = await vg(p, () => window.__vg.nextServer([]));
      out.picked1 = await vg(p, () => window.picked);
      out.second = await vg(p, () => window.__vg.nextServer([]));
      out.picked2 = await vg(p, () => window.picked);
      await p.waitForTimeout(1500);
      out.after = await vg(p, () => window.__vg.status().error);
      out.third = await vg(p, () => window.__vg.nextServer([]));
      out.switches = await vg(p, () => window.switches);
    });
    check('server down: the video\'s failure is reported', o.before > 0, o);
    check('server down: three servers counted, the first in use ("Report a problem" is not one)', o.list.count === 3 && o.list.on === 0, o.list);
    check('server down: the next server chosen with the page\'s own control', o.first.state === 'clicked' && o.first.index === 1 && o.picked1 === 'Server 2', o);
    check('server down: then the one after it', o.second.state === 'clicked' && o.second.index === 2 && o.picked2 === 'Server 3', o);
    if (clip) check('server down: the working server\'s video loads without an error', o.after === 0, o);
    else console.log('skip server down: no ffmpeg to make a playable clip');
    check('server down: all tried, nothing more clicked', o.third.state === 'all-tried' && o.switches === 2, o);

    // 9b. the page loaded again (it forgets its choice): servers tried before are skipped
    o = await serverVisit(browser, 'serverdown.html', async (p, out) => {
      out.r = await vg(p, () => window.__vg.nextServer([0, 1]));
      out.picked = await vg(p, () => window.picked);
      out.back = await vg(p, () => window.__vg.pickServer(1));
      out.picked2 = await vg(p, () => window.picked);
    });
    check('reloaded page: servers tried before are skipped', o.r.state === 'clicked' && o.r.index === 2 && o.picked === 'Server 3', o);
    check('reloaded page: a server that worked before can be chosen again', o.back.state === 'clicked' && o.picked2 === 'Server 2', o);

    // 9c. servers grouped under SUB: / DUB: headings: the next one comes from the dubbed list only
    o = await serverVisit(browser, 'grouped.html', async (p, out) => {
      out.list = await vg(p, () => window.__vg.servers());
      out.r = await vg(p, () => window.__vg.nextServer([]));
      out.picked = await vg(p, () => window.picked);
      out.r2 = await vg(p, () => window.__vg.nextServer([]));
    });
    check('grouped servers: two dubbed servers counted', o.list.count === 2, o);
    check('grouped servers: next server is the second dubbed one, never a subtitled one', o.r.state === 'clicked' && o.picked === '4', o);
    check('grouped servers: then all tried', o.r2.state === 'all-tried', o);

    // 9d. one server only: nothing to switch to, nothing clicked
    o = await serverVisit(browser, 'subonly.html', async (p, out) => { out.r = await vg(p, () => window.__vg.nextServer([])); });
    check('no server list: nothing to switch to', o.r.state === 'none', o);
  } finally {
    await browser.close();
    server.close();
  }
  console.log(failures ? `${failures} DUB PAGE TEST(S) FAILED` : 'DUB PAGE TESTS PASSED');
  process.exit(failures ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(1); });
