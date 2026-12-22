// Recording a page whose player puts other videos (ad breaks) in the middle of the show: those stretches are
// left out, the show is recorded whole, once, in order. Synthetic pages and clips made here with ffmpeg:
// the show is red getting brighter as it plays, the "ad" is green. Nothing is fetched from the internet.
// Run: node tests/ad_pages/run.js   (prints AD BREAK TESTS PASSED, exits 1 on any failure)
const http = require('http'), fs = require('fs'), path = require('path'), os = require('os');
const { execFileSync } = require('child_process');
const { chromium } = require('playwright');

const here = __dirname;
const script = fs.readFileSync(path.join(here, '..', '..', 'ui', 'recorder.js'), 'utf8');
const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'vg-ad-'));
const mk = (name, src) => execFileSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', src, '-c:v', 'libvpx', '-b:v', '400k', '-y', path.join(dir, name)]);
mk('main.webm', "color=c=black:s=320x180:r=25:d=6,format=yuv444p,geq=r='60+T*30':g='20':b='20',format=yuv420p");
mk('ad.webm', 'color=c=green:s=320x180:r=25:d=3');

const server = http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  if (u.pathname.endsWith('.webm')) {      // with byte ranges, as real servers answer, so the player can seek
    const data = fs.readFileSync(path.join(dir, path.basename(u.pathname)));
    const m = /bytes=(\d*)-(\d*)/.exec(req.headers.range || '');
    if (!m) { res.writeHead(200, { 'content-type': 'video/webm', 'accept-ranges': 'bytes', 'content-length': data.length }); return res.end(data); }
    const a = m[1] ? +m[1] : 0, z = m[2] ? +m[2] : data.length - 1;
    res.writeHead(206, { 'content-type': 'video/webm', 'accept-ranges': 'bytes', 'content-range': `bytes ${a}-${z}/${data.length}`, 'content-length': z - a + 1 });
    return res.end(data.subarray(a, z + 1));
  }
  const f = path.join(here, path.basename(u.pathname));
  if (fs.existsSync(f) && f.endsWith('.html')) { res.writeHead(200, { 'content-type': 'text/html' }); return res.end(fs.readFileSync(f)); }
  res.writeHead(404); res.end();
});

async function recordPage(browser, page) {
  const ctx = await browser.newContext();
  const chunks = [], logs = []; let done = null;
  await ctx.exposeBinding('__api', (src, fn, ...a) => {
    if (fn === 'rec_chunk') chunks.push([a[0], a[1], a[2] | 0]);
    else if (fn === 'rec_log') logs.push(a.join(' '));
    else if (fn === 'rec_done') done = a[0];
  });
  await ctx.addInitScript(() => { window.pywebview = { api: new Proxy({}, { get: (_, fn) => (...a) => window.__api(fn, ...a) }) }; });
  await ctx.addInitScript(script);
  const p = await ctx.newPage();
  const errors = []; p.on('pageerror', (e) => errors.push(e.message));
  await p.goto(`http://127.0.0.1:${server.address().port}/${page}`);
  await p.waitForTimeout(800);
  const started = await p.evaluate(() => window.__vg.record());
  const end = Date.now() + 30000;
  while (!done && Date.now() < end) await p.waitForTimeout(300);
  await ctx.close();
  // the app's own code writes the pieces and joins them
  const out = fs.mkdtempSync(path.join(dir, page + '-'));
  const list = path.join(out, 'chunks.json'); fs.writeFileSync(list, JSON.stringify(chunks));
  const joined = JSON.parse(execFileSync('python', [path.join(here, 'join.py'), out, list, JSON.stringify(done || {})]).toString());
  fs.unlinkSync(list);
  const file = path.join(out, 'recording.part');
  const dur = +execFileSync('ffprobe', ['-v', 'error', '-show_entries', 'format=duration', '-of', 'csv=p=0', file]).toString();
  const px = execFileSync('ffmpeg', ['-v', 'error', '-i', file, '-vf', 'scale=1:1,format=rgb24', '-f', 'rawvideo', '-']);
  const frames = [];
  for (let i = 0; i + 2 < px.length; i += 3) frames.push([px[i], px[i + 1], px[i + 2]]);
  return { started, done, logs, errors, joined, dur, frames, files: fs.readdirSync(out) };
}

const failures = [];
const check = (ok, what, detail) => { console.log((ok ? 'ok   ' : 'FAIL ') + what + (ok ? '' : '  ' + JSON.stringify(detail))); if (!ok) failures.push(what); };

server.listen(0, async () => {
  const browser = await chromium.launch({ args: ['--autoplay-policy=no-user-gesture-required'] });
  try {
    const cases = [
      ['swap.html', 'an ad swapped into the same video, then the show from where it was', 1],
      ['restart.html', 'an ad, then the player puts the show back at its start', 1],
      ['overlay.html', 'an ad in a second video on top while the show waits', 0],
      ['reload.html', 'the player loads the show again from another address', 0],
      ['same.html', 'the player loads the show again from the same address', 0],
    ];
    for (const [page, what, breaks] of cases) {
      const r = await recordPage(browser, page);
      const green = r.frames.filter(([R, G]) => G > 90 && R < 100).length;
      const show = r.frames.filter(([R, G]) => R > G + 25);
      // brighter as it plays: a frame darker than the one before by more than codec noise was recorded twice
      let back = 0; for (let i = 1; i < show.length; i++) if (show[i][0] < show[i - 1][0] - 12) back++;
      const sum = { done: r.done, joined: r.joined, dur: r.dur, frames: r.frames.length, show: show.length, green, back, files: r.files, logs: r.logs.slice(-6) };
      check(r.started && r.started.ok && r.done && !r.done.error, `${page}: recorded to the end without an error`, sum);
      check(green === 0, `${page}: no frame of the ad in the recording`, sum);
      check(Math.abs(r.dur - 6) < 0.4 && show.length >= 140 && show.length <= 160, `${page}: the whole 6 s show, once (${r.dur.toFixed(2)} s, ${show.length} frames)`, sum);
      check(back === 0, `${page}: in order, nothing recorded twice`, sum);
      check((r.done && r.done.left_out) === breaks, `${page}: ${breaks} break(s) counted as left out (${what})`, sum);
      check(r.files.length === 1 && r.files[0] === 'recording.part', `${page}: one file left once joined`, sum);
      check(!r.errors.length, `${page}: no page errors`, r.errors);
    }
  } finally {
    await browser.close(); server.close();
  }
  if (failures.length) { console.log(`\n${failures.length} FAILED`); process.exit(1); }
  console.log('\nAD BREAK TESTS PASSED');
});
