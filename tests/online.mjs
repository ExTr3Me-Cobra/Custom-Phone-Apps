// Real pages, real links between them, and a stand-in for the private library. node tests/online.mjs [duel|four|back]
import { createRequire } from 'node:module'; import http from 'node:http'; import fs from 'node:fs'; import path from 'node:path'; import assert from 'node:assert/strict';
const { chromium } = createRequire(import.meta.url)('playwright'), which = process.argv[2] || 'duel', dir = path.resolve(import.meta.dirname, '../docs/cannons'), types = { html: 'text/html', js: 'text/javascript', png: 'image/png' };
const srv = http.createServer((q, r) => { const f = path.join(dir, q.url.split('?')[0].replace(/\/$/, '/index.html')); if (!fs.existsSync(f)) { r.writeHead(404); return r.end(); } r.writeHead(200, { 'content-type': types[f.split('.').pop()] || '' }); r.end(fs.readFileSync(f)); }).listen(0), url = 'http://127.0.0.1:' + srv.address().port + '/';
const files = new Map(), writes = []; let branch = false, n = 0;
async function library(route) {
  const q = route.request(), u = new URL(q.url()), p = decodeURIComponent(u.pathname.replace('/repos/ExTr3Me-Cobra/cobra-cannons-library', '')), cors = { 'access-control-allow-origin': '*', 'access-control-allow-headers': '*', 'access-control-allow-methods': '*', 'access-control-expose-headers': 'etag' }, say = (status, body = {}, more = {}) => route.fulfill({ status, headers: { ...cors, ...more }, body: status === 304 ? '' : JSON.stringify(body) });
  if (q.method() === 'OPTIONS') return say(200); if (q.headers().authorization !== 'Bearer good') return say(401); if (p === '') return say(200, {});
  const body = q.postData() ? JSON.parse(q.postData()) : {}; if (q.method() !== 'GET') writes.push(p);
  if (p === '/git/trees' || p === '/git/commits') return say(201, { sha: 'x' }); if (p === '/git/refs') { branch = true; return say(201); }
  const f = p.replace('/contents/', ''); assert.equal(body.branch || u.searchParams.get('ref'), 'rooms', 'never the main branch');
  if (q.method() === 'PUT') { if (!branch) return say(404); if (Math.random() < 0.2) return say(409); files.set(f, { sha: 's' + ++n, text: Buffer.from(body.content, 'base64').toString() }); return say(201); }
  if (q.method() === 'DELETE') { files.delete(f); return say(200); }
  if (files.has(f)) return route.fulfill({ status: 200, headers: cors, body: files.get(f).text });
  const kids = new Map(); for (const [k, v] of files) if (k.startsWith(f + '/')) { const name = k.slice(f.length + 1).split('/')[0], file = k === f + '/' + name; kids.set(name, { name, path: f + '/' + name, type: file ? 'file' : 'dir', sha: v.sha }); }
  if (!kids.size) return say(404); const tag = '"' + [...kids.keys()].join() + '"'; return q.headers()['if-none-match'] === tag ? say(304) : say(200, [...kids.values()], { etag: tag });
}
const b = await chromium.launch({ args: ['--use-gl=angle', '--use-angle=swiftshader', '--enable-unsafe-swiftshader', '--mute-audio', '--disable-features=WebRtcHideLocalIpsWithMdns'] }), bad = [];
const player = async (name, key = 'good') => {
  const c = await b.newContext({ viewport: { width: 260, height: 500 } }); await c.route('https://api.github.com/**', library); await c.route('https://fonts.googleapis.com/**', r => r.abort()); const p = await c.newPage(); p.on('pageerror', e => bad.push(name + ': ' + e.message)); await p.goto(url); await p.click('#mOnline');
  await p.fill('#nameIn', name); await p.fill('#keyIn', key); await p.click('#signGo'); if (key !== 'good') { await p.waitForFunction(() => /key is wrong/.test(signNote.textContent)); await p.fill('#keyIn', url + '#name=x&key=good'); await p.click('#signGo'); } await p.waitForSelector('#online:not([hidden])'); return p; };
const enter = async (p, code) => { await p.fill('#codeIn', code); await p.click('#oJoin'); await p.waitForSelector('#lobby:not([hidden])', { timeout: 40000 }); };
const state = p => p.evaluate(() => { const { G } = game; if (!G) return null; let sum = 0; for (const v of G.w.h) sum += v; return { s: G.state, turn: G.turn, run: !!game.view.run, me: game.room.me, players: G.w.players.map(({ id, name, hp, lives, gold, x, z }) => ({ id, name, hp, lives, gold, x, z })), chests: G.w.chests, sum: Math.round(sum * 1000) }; });
/** The one whose turn it is fires, from its own screen; then all screens must show the same. */
async function round(pages, arm) {
  let who; for (const from = Date.now(); !who; ) { assert.ok(Date.now() - from < 40000, 'nobody got a turn'); for (const p of pages) if ((await state(p) || {}).s === 'aim') who = p; if (!who) await pages[0].waitForTimeout(100); }
  await who.evaluate(arm => { game.G.arm = arm; }, arm); const count = await Promise.all(pages.map(p => p.evaluate(() => game.G.w.edits.length)));
  await who.keyboard.down('ArrowLeft'); await who.waitForTimeout(200); await who.keyboard.up('ArrowLeft'); await who.keyboard.press('Space'); await who.waitForTimeout(450); await who.keyboard.press('Space');
  await Promise.all(pages.map(p => p.waitForFunction(() => game.view.run, null, { timeout: 8000 }))); await Promise.all(pages.map(p => p.evaluate(() => { game.view.run.t = 1e6; }))); await Promise.all(pages.map(p => p.waitForFunction(() => game.G && !game.view.run, null, { timeout: 8000 })));
  const all = await Promise.all(pages.map(state)), core = ({ players, chests, sum }) => ({ players: players.map(({ gold, ...p }) => p), chests, sum }); for (const o of all) assert.deepEqual(core(o), core(all[0]), 'the screens differ'); return who;
}
try {
  const host = await player('Cobra', which === 'duel' ? 'wrong' : 'good'), others = await Promise.all((which === 'four' ? ['Puffy', 'Leckels', 'Cobra'] : ['Puffy']).map(x => player(x)));
  await host.click('#oHost'); await host.waitForSelector('#lobby:not([hidden])', { timeout: 20000 }); const code = await host.textContent('#code'); assert.match(code, /^[A-Z]{4}$/);
  await Promise.all(others.map(p => enter(p, code))); await host.waitForFunction(n => game.room.seats.length === n, others.length + 1); const names = await host.evaluate(() => game.room.seats.map(s => s.name)); console.log('in the room:', names.join(', ')); assert.equal(new Set(names).size, names.length);
  const pages = [host, ...others]; await host.click('#lStart'); await Promise.all(pages.map(p => p.waitForFunction(() => game.G)));
  const turns = new Set(); for (const arm of which === 'four' ? ['ball', 'bounce', 'keg', 'hop'] : which === 'back' ? ['ball'] : ['cross', 'tower', 'ball']) turns.add(await round(pages, arm)); assert.equal(turns.size, which === 'back' ? 1 : pages.length, 'everyone had a turn');
  if (which === 'back') { const p = others[0]; await p.reload(); await p.click('#mOnline'); await host.waitForFunction(() => game.room.seats.some(s => s.away), null, { timeout: 25000 }); await enter(p, code).catch(() => {}); await p.waitForFunction(() => game.G, null, { timeout: 20000 }); const [a, c] = await Promise.all([state(host), state(p)]); assert.equal(c.sum, a.sum); assert.equal(c.me, 'p1'); console.log('came back to the same match'); await round(pages, 'ball'); }
  await host.click('#quit'); await host.click('#askYes'); await Promise.all(others.map(p => p.waitForFunction(() => !menu.hidden && /host/.test(mNote.textContent), null, { timeout: 20000 }))); await host.waitForTimeout(2500); assert.equal(files.size, 0, 'the room files are cleaned up: ' + [...files.keys()]);
  assert.deepEqual(bad, []); console.log(which, 'OK,', writes.length, 'writes to the library'); await b.close(); srv.close(); process.exit(0);
} catch (e) { console.log(which, 'FAILED', e.message.slice(0, 600), bad.slice(0, 5)); await b.close(); process.exit(1); }
