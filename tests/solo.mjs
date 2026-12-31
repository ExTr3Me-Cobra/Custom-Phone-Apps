// Opens the real page on a phone screen and plays a match against the computer. Pictures go to the folder given.
import { createRequire } from 'node:module'; import http from 'node:http'; import fs from 'node:fs'; import path from 'node:path';
const { chromium, devices } = createRequire(import.meta.url)('playwright'), out = process.argv[2] || '/tmp', dir = path.resolve(import.meta.dirname, '../docs/cannons'), types = { html: 'text/html', js: 'text/javascript', png: 'image/png', webmanifest: 'application/manifest+json' };
const srv = http.createServer((q, r) => { const f = path.join(dir, q.url.split('?')[0].replace(/\/$/, '/index.html')); if (!fs.existsSync(f)) { r.writeHead(404); return r.end(); } r.writeHead(200, { 'content-type': types[f.split('.').pop()] || '' }); r.end(fs.readFileSync(f)); }).listen(0); const url = 'http://127.0.0.1:' + srv.address().port + '/';
const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--mute-audio'] });
const one = async (name, opt) => {
  const p = await (await b.newContext(opt)).newPage(), bad = []; p.on('pageerror', e => bad.push(e.message)); p.on('console', m => { if (m.type() === 'error' && !/fonts|404|ERR_/.test(m.text())) bad.push(m.text()); }); const pic = n => p.screenshot({ path: `${out}/${name}-${n}.png` });
  await p.goto(url); await p.waitForTimeout(1500); await pic('menu'); await p.click('#mSolo'); await p.waitForTimeout(700); await pic('lobby'); await p.click('#lStart');
  await p.waitForFunction(() => game.G && game.G.state === 'aim', null, { timeout: 40000 }); await p.waitForTimeout(1500); await pic('aim');
  const v = p.viewportSize(); await p.mouse.move(v.width / 2, v.height / 2); await p.mouse.down(); await p.mouse.move(v.width / 2 + 60, v.height / 2 - 20, { steps: 4 }); await p.mouse.up();
  await p.click('#arm'); await p.waitForTimeout(200); await pic('arms'); await p.click('#armList button:nth-child(10)'); await p.click('#fire'); await p.waitForTimeout(500); await p.click('#fire');
  await p.waitForFunction(() => game.view.run && game.view.run.t > 1.2, null, { timeout: 20000 }); await pic('flight'); await p.waitForFunction(() => !game.view.run || game.view.seen, null, { timeout: 20000 }); await pic('boom');
  console.log(name, bad.length ? 'ERRORS ' + bad.join(' | ') : 'no errors', await p.evaluate(() => JSON.stringify({ state: game.G.state, calls: game.view.gl.info.render.calls, tris: game.view.gl.info.render.triangles }))); await p.context().close(); return bad.length;
};
const fails = await Promise.all([one('phone', devices['Pixel 7']), one('wide', devices['iPhone 14 landscape'] && { ...devices['iPhone 14 landscape'], defaultBrowserType: undefined }), one('pc', { viewport: { width: 1280, height: 720 } })]); await b.close(); srv.close(); process.exit(fails.some(Boolean) ? 1 : 0);
