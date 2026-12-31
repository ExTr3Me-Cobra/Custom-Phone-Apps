// Signing in, and links between phones. The name and the key are the ones Cobra Keys uses, kept under the same names in the browser:
// this page lives on the same site, so whoever is signed in there is signed in here. The key is never on the page itself.
// Phones find each other through small files in the private library, on a branch of its own (Cobra Keys never sees it), and then talk directly.
const REPO = 'ExTr3Me-Cobra/cobra-keys-library', BRANCH = 'cannons', ROOM_AGE = 45 * 60000;
export const VERSION = 1;
const ICE = { iceServers: [{ urls: 'stun:stun.l.google.com:19302' }, { urls: 'stun:stun.cloudflare.com:3478' }] };
const wait = ms => new Promise(ok => setTimeout(ok, ms)), box = (() => { try { localStorage.x_ = '1'; localStorage.removeItem('x_'); return localStorage; } catch (e) { return {}; } })();
/** Online play needs the game's own site: elsewhere (a preview) nothing asks for the key. */
export const canOnline = /\.github\.io$|^localhost$|^127\.0\.0\.1$/.test(location.hostname) && 'RTCPeerConnection' in window;
export const signedIn = () => !!(box.libKey && box.who), who = () => box.who || 'You';
export const slugOf = name => (name || '').trim().toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 24) || 'player';
export const device = () => box.cannonDev || (box.cannonDev = Math.random().toString(36).slice(2, 10));

async function gh(path, opt = {}) {
  let r; const stop = new AbortController(), timer = setTimeout(() => stop.abort(), 20000);
  try { r = await fetch('https://api.github.com/repos/' + (opt.repo || box.repo || REPO) + path, { method: opt.method, body: opt.body && JSON.stringify(opt.body), cache: 'no-store', keepalive: !!opt.keepalive, signal: opt.keepalive ? undefined : stop.signal,
    headers: { Authorization: 'Bearer ' + (opt.key || box.libKey), Accept: opt.raw ? 'application/vnd.github.raw' : 'application/vnd.github+json', ...(opt.tag ? { 'If-None-Match': opt.tag } : {}) } }); }
  catch (e) { throw new Error('there is no connection'); } finally { clearTimeout(timer); }
  if (!r.ok && !(opt.ok || []).includes(r.status)) { const e = new Error(r.status === 401 ? 'the key is wrong or was cancelled' : r.status === 404 ? 'the key does not open the library' : r.status === 403 || r.status === 429 ? 'the library is busy, try again in a few minutes' : 'the library said no (' + r.status + ')'); e.status = r.status; throw e; }
  return r;
}
export async function signIn(name, key, repo) {
  key = (key || '').trim(); name = (name || '').trim().slice(0, 9).trim();
  if (/[#&]key=/.test(key)) { const q = new URLSearchParams(key.slice(key.indexOf('#') + 1)); key = q.get('key') || ''; repo = q.get('repo') || repo; name = name || (q.get('name') || '').slice(0, 9); }
  if (!name) throw new Error('choose a name'); if (!key) throw new Error('fill in the key');
  repo = (repo || '').trim(); await gh('', { key, repo: repo || REPO });
  if (repo) box.repo = repo; else delete box.repo; box.libKey = key; box.who = name; box.outSeen = 'new';
}
/** An invite link, the same kind Cobra Keys makes: #name=...&key=... It is taken out of the address at once. */
export function invite() { const q = new URLSearchParams(location.hash.slice(1)); if (!q.get('key')) return null; history.replaceState(null, '', location.pathname + location.search); return { name: q.get('name') || '', key: q.get('key'), repo: q.get('repo') || '' }; }

// ---------------------------------------------------------------- the files two phones meet through
const enc = o => btoa(unescape(encodeURIComponent(JSON.stringify(o))));
/** The branch, made the first time anyone plays: it starts empty, with nothing of the library in it. */
async function makeBranch() {
  const tree = await (await gh('/git/trees', { method: 'POST', body: { tree: [{ path: 'README.md', mode: '100644', type: 'blob', content: 'Rooms of the cannon game. Small files two phones find each other through. Nothing here is worth keeping.\n' }] } })).json();
  const c = await (await gh('/git/commits', { method: 'POST', body: { message: 'Cannon game rooms', tree: tree.sha, parents: [] } })).json();
  await gh('/git/refs', { method: 'POST', ok: [422], body: { ref: 'refs/heads/' + BRANCH, sha: c.sha } });
}
async function put(path, doc) {
  for (let n = 0; ; n++) {
    const r = await gh('/contents/' + path, { method: 'PUT', ok: [404, 409, 422], body: { message: 'Cannons: room', branch: BRANCH, content: enc(doc) } }); if (r.ok) return;
    if (r.status === 404) { if (n > 1) throw new Error('the key cannot write to the library'); await makeBranch(); } else if (n > 6) throw new Error('the library is busy, try again'); else await wait((300 + 300 * n) * (0.5 + Math.random()));
  }
}
const list = async (path, tag) => { const r = await gh('/contents/' + path + '?ref=' + BRANCH, { ok: [404, 304], tag }); return r.status === 304 ? null : { tag: r.headers.get('etag'), files: r.ok ? await r.json() : [] }; };
const read = async path => { const r = await gh('/contents/' + path + '?ref=' + BRANCH, { raw: true, ok: [404] }); return r.ok ? r.json() : null; };
async function sweep(dir) { try { for (const f of (await list('rooms/' + dir)).files) for (let n = 0; n < 4; n++) { const r = await gh('/contents/' + f.path, { method: 'DELETE', ok: [404, 409, 422], body: { message: 'Cannons: room closed', branch: BRANCH, sha: f.sha } }); if (r.status !== 409) break; await wait(300 + Math.random() * 500); } } catch (e) {} }
const roomOf = f => { const [code, host, at] = f.name.split('~'); return { dir: f.name, code, host, at: parseInt(at, 36) || 0 }; };
const allRooms = async () => (await list('rooms')).files.filter(f => f.type === 'dir').map(roomOf);
/** Rooms waiting for players, newest first. */
export const openRooms = async () => (await allRooms()).filter(r => Date.now() - r.at < ROOM_AGE).sort((a, b) => b.at - a.at);

const gathered = pc => new Promise(ok => { if (pc.iceGatheringState === 'complete') return ok(); const t = setTimeout(ok, 2500); pc.addEventListener('icegatheringstatechange', () => { if (pc.iceGatheringState === 'complete') { clearTimeout(t); ok(); } }); });
/** One link to another device. on: { open, message, close } */
class Link {
  constructor(on) { this.on = on; this.pc = new RTCPeerConnection(ICE); this.heard = Date.now(); this.pc.addEventListener('connectionstatechange', () => { if (this.pc.connectionState === 'failed' || this.pc.connectionState === 'closed') this.close(); }); }
  wire(ch) {
    this.ch = ch; const up = () => { this.heard = Date.now(); this.live = true; this.beat = setInterval(() => { if (Date.now() - this.heard > 15000) return this.close(); this.send({ t: 'ping' }); }, 3000); this.on.open && this.on.open(this); };
    ch.onmessage = ev => { this.heard = Date.now(); let m; try { m = JSON.parse(ev.data); } catch (e) { return; } if (m && m.t !== 'ping') this.on.message(m, this); }; ch.onclose = () => this.close(); if (ch.readyState === 'open') up(); else ch.onopen = up;
  }
  send(m) { if (this.ch && this.ch.readyState === 'open') try { this.ch.send(typeof m === 'string' ? m : JSON.stringify(m)); } catch (e) {} }
  close() { if (this.shut) return; this.shut = true; clearInterval(this.beat); try { this.pc.close(); } catch (e) {} this.on.close && this.on.close(this); }
}

/** A room this device hosts. on: { join(link), message(m, link), leave(link), trouble(text) } */
export class HostRoom {
  constructor(on) { this.on = on; this.links = new Set(); this.seen = new Set(); this.listening = true; }
  async open() {
    const mine = slugOf(who()), old = await allRooms().catch(e => { if (e.status) throw e; throw e; }); const used = new Set(old.map(r => r.code)), abc = 'ABCDEFGHJKLMNPQRSTUVWXYZ';
    do this.code = Array.from({ length: 4 }, () => abc[Math.random() * abc.length | 0]).join(''); while (used.has(this.code));
    this.dir = this.code + '~' + mine + '~' + Date.now().toString(36); await put('rooms/' + this.dir + '/host.json', { name: who(), v: VERSION }); this.#listen();
    (async () => { for (const r of old) if (Date.now() - r.at > ROOM_AGE) await sweep(r.dir); })(); return this.code;
  }
  async #listen() {
    let tag, bad = 0;
    while (!this.shut) {
      if (this.listening) try { const got = await list('rooms/' + this.dir, tag); bad = 0; if (got) { tag = got.tag; for (const f of got.files) if (/^o-/.test(f.name) && !this.seen.has(f.name)) { this.seen.add(f.name); this.#answer(f.name).catch(() => {}); } } } catch (e) { if (++bad === 3) this.on.trouble && this.on.trouble(e.message); }
      await wait(2000 + bad * 2000);
    }
  }
  async #answer(name) {
    const o = await read('rooms/' + this.dir + '/' + name); if (!o || !o.sdp || this.shut) return; const link = new Link({ open: l => { this.links.add(l); this.on.join(l); }, message: this.on.message, close: l => { if (this.links.delete(l)) this.on.leave(l); } });
    link.pc.ondatachannel = ev => link.wire(ev.channel); await link.pc.setRemoteDescription({ type: 'offer', sdp: o.sdp }); await link.pc.setLocalDescription(await link.pc.createAnswer()); await gathered(link.pc);
    await put('rooms/' + this.dir + '/a-' + name.slice(2), { sdp: link.pc.localDescription.sdp }); setTimeout(() => { if (!link.live) link.close(); }, 40000);
  }
  send(m) { const s = JSON.stringify(m); for (const l of this.links) l.send(s); }
  close() { if (this.shut) return; this.shut = true; this.send({ t: 'bye' }); const links = [...this.links]; this.links.clear(); setTimeout(() => links.forEach(l => l.close()), 300); if (this.dir) sweep(this.dir); }
}
/** Joins the room with this code. on: { message, close }. say: tells the person how far it is. */
export async function joinRoom(code, on, say = () => {}) {
  code = code.trim().toUpperCase(); say('Looking for the room'); const room = (await openRooms()).find(r => r.code === code); if (!room) throw new Error('there is no open room ' + code);
  const id = slugOf(who()) + '-' + Date.now().toString(36) + '.json', base = 'rooms/' + room.dir + '/'; let ok, fail; const live = new Promise((a, b) => { ok = a; fail = b; }); live.catch(() => {});
  const link = new Link({ open: ok, message: on.message, close: l => { fail(new Error('could not reach the other phone')); if (l.live) on.close(); } }); link.wire(link.pc.createDataChannel('game'));
  try {
    await link.pc.setLocalDescription(await link.pc.createOffer()); await gathered(link.pc); await put(base + 'o-' + id, { sdp: link.pc.localDescription.sdp }); say('Knocking');
    let a = null; for (const from = Date.now(); !a; ) { if (Date.now() - from > 30000) throw new Error('the host is not answering. Is the game still open on their screen?'); await wait(1200); a = await read(base + 'a-' + id); }
    say('Connecting'); await link.pc.setRemoteDescription({ type: 'answer', sdp: a.sdp });
    await Promise.race([live, wait(20000).then(() => { throw new Error('the two devices could not reach each other. Try with both on Wi-Fi'); })]); return link;
  } catch (e) { link.close(); throw e; }
}
