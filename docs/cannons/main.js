// The screens, the controls, and what each device does with what the host tells it.
import { WEAPONS, weapon, MAPS, COLORS, newMatch, unpack, MAX_PITCH, MIN_PITCH } from './sim.js';
import { View } from './view.js';
import { Host } from './host.js';
import { HostRoom, joinRoom, openRooms, signIn, signedIn, who, invite, canOnline, device, VERSION } from './net.js';
import { play as sound, wake, muted, setMuted } from './sound.js';

const $ = id => document.getElementById(id), el = (tag, text, cls) => { const e = document.createElement(tag); if (text != null) e.textContent = text; if (cls) e.className = cls; return e; };
const SCREENS = ['menu', 'how', 'sign', 'online', 'lobby', 'hud', 'over', 'ask'], show = id => { for (const s of SCREENS) $(s).hidden = s !== id; $('arms').hidden = true; };
const keep = (k, v) => { try { localStorage[k] = v; } catch (e) {} }, had = k => { try { return localStorage[k]; } catch (e) { return undefined; } };
const view = new View($('sea')); let screenAt = performance.now();
let G = null;          // the match on this screen: { w, me, turn, ends, ... }
let room = null;       // where the players gather: { host, seats, map, lives, skill, net, link, engine, me }
const tell = m => { if (room.host) act(room.me, m); else room.link.send(m); };

// ---------------------------------------------------------------- menu and signing in
function menu(note = '') { $('mNote').textContent = note; $('mNote').hidden = !note; view.mode = 'spin'; view.focus = null; view.above = false; show('menu'); }
document.addEventListener('pointerdown', wake); document.addEventListener('keydown', wake);
for (const b of document.querySelectorAll('[data-back]')) b.onclick = () => menu();
$('mHow').onclick = () => show('how');
$('mSolo').onclick = () => { leave(); room = { host: true, solo: true, map: had('cannonMap') || 'cove', lives: 2, skill: 1, seats: [{ id: 'p0', name: who() }, { id: 'p1', name: 'Barnacle', bot: true }], me: 'p0' }; lobby(); };
$('mOnline').onclick = () => { if (!canOnline) return menu('Matches with friends work on the game\'s own site, not in this preview. You can play the computer here.'); if (signedIn()) online(); else { $('signNote').textContent = ''; show('sign'); } };
$('signGo').onclick = async () => { $('signGo').disabled = true; $('signNote').textContent = 'Checking'; try { await signIn($('nameIn').value, $('keyIn').value, $('keyIn').dataset.repo); $('keyIn').value = ''; online(); } catch (e) { $('signNote').textContent = 'Could not sign in: ' + e.message + '.'; } $('signGo').disabled = false; };
let roomLook = 0;
function online() {
  $('hello').textContent = 'Ahoy, ' + who(); $('onNote').textContent = ''; $('rooms').replaceChildren(); show('online'); const turn = ++roomLook;
  (async () => { while (turn === roomLook && !$('online').hidden) { if (!document.hidden) try { const all = await openRooms(); if (turn !== roomLook) return; $('rooms').replaceChildren(...all.slice(0, 5).map(r => { const s = el('div', null, 'seat'), b = el('button', 'Join'); b.onclick = () => join(r.code); s.append(el('span', r.host + '\'s room, ' + r.code), b); return s; })); } catch (e) { $('onNote').textContent = 'Could not look for rooms: ' + e.message + '.'; } await new Promise(ok => setTimeout(ok, 6000)); } })();
  const code = new URLSearchParams(location.search).get('room'); if (code) { history.replaceState(null, '', location.pathname); $('codeIn').value = code.slice(0, 4).toUpperCase(); join(code); }
}
const busy = on => { for (const b of $('online').querySelectorAll('button')) b.disabled = on; };
$('oJoin').onclick = () => { if ($('codeIn').value.trim().length === 4) join($('codeIn').value); else $('onNote').textContent = 'A room code has four letters.'; };
$('codeIn').onkeydown = ev => { if (ev.key === 'Enter') $('oJoin').click(); };

// ---------------------------------------------------------------- the room
const MOST = 4, NAMES = ['Barnacle', 'Cutlass', 'Squid'];
$('oHost').onclick = async () => {
  leave(); busy(true); $('onNote').textContent = 'Opening a room';
  const r = { host: true, map: had('cannonMap') || 'cove', lives: 2, skill: 1, seats: [{ id: 'p0', name: who(), dev: device() }], me: 'p0' };
  r.net = new HostRoom({ join() {}, message: (m, l) => fromGuest(r, m, l), leave: l => guestGone(r, l), trouble: t => { if (room === r) $('lNote').textContent = 'Trouble reaching the library: ' + t + '.'; } });
  try { r.code = await r.net.open(); room = r; lobby(); } catch (e) { $('onNote').textContent = 'Could not open a room: ' + e.message + '.'; } busy(false);
};
function fromGuest(r, m, link) {
  if (r !== room) return;
  if (m.t === 'hi') {
    if (link.seat) return; if (m.v !== VERSION) return link.send({ t: 'no', why: 'One of you has an older version. Close the game on both devices and open it again.' });
    const dev = String(m.dev || '').slice(0, 20); let s = r.seats.find(s => s.dev === dev && s.id !== 'p0' && (s.away || !s.link));
    if (!s) {
      if (r.engine && !r.engine.over) return link.send({ t: 'no', why: 'That match has already started.' });
      if (r.seats.length >= MOST) { const i = r.seats.findIndex(s => s.bot); if (i < 0) return link.send({ t: 'no', why: 'The room is full.' }); r.seats.splice(i, 1); }
      let name = String(m.name || 'Guest').trim().slice(0, 9) || 'Guest'; for (let n = 2; r.seats.some(s => s.name === name); n++) name = String(m.name).slice(0, 8) + n;
      const id = ['p1', 'p2', 'p3'].find(id => !r.seats.some(s => s.id === id)); s = { id, name, dev }; r.seats.push(s); r.seats.sort((a, b) => a.id < b.id ? -1 : 1);
    }
    s.away = false; s.link = link; link.seat = s; link.send({ t: 'you', id: s.id, code: r.code }); sound.puff();
    if (r.engine && !r.engine.over) { r.engine.back(s.id); for (const x of r.engine.again()) link.send(x); } seatsNow();
  } else if (link.seat) act(link.seat.id, m);
}
function guestGone(r, link) { const s = link.seat; if (r !== room || !s || s.link !== link) return; s.link = null; if (r.engine && !r.engine.over) { s.away = true; r.engine.gone(s.id); feed(s.name + ' lost the connection'); } else r.seats.splice(r.seats.indexOf(s), 1); seatsNow(); }
/** What a player does reaches the engine of the match, on the host's device only. */
function act(id, m) { const e = room.engine; if (!e) return; if (m.t === 'aim') e.aim(id, m); else if (m.t === 'fire') e.shoot(id, m); }
const plain = r => ({ t: 'room', seats: r.seats.map(({ id, name, bot, away }) => ({ id, name, bot, away })), map: r.map, lives: r.lives, skill: r.skill, code: r.code });
function seatsNow() { if (room.net) room.net.send(plain(room)); if (!$('lobby').hidden) lobby(); if (G) people(); }
async function join(code) {
  leave(); busy(true); const r = { seats: [], me: null }, say = t => { $('onNote').textContent = t; };
  try { r.link = await joinRoom(code, { message: m => fromHost(r, m), close: () => lost(r) }, say); room = r; r.link.send({ t: 'hi', name: who(), dev: device(), v: VERSION }); say('Waiting for the host'); } catch (e) { say('Could not join: ' + e.message + '.'); }
  busy(false);
}
function lost(r, why = 'The host left, or the connection was lost.') { if (room !== r) return; leave(); menu(why); }
function fromHost(r, m) { if (r !== room) { if (!room) room = r; else return; } if (m.t === 'no') return lost(r, String(m.why)); if (m.t === 'bye') return lost(r, 'The host closed the room.'); if (m.t === 'you') { r.me = m.id; r.code = m.code; } else if (m.t === 'lobby') { G = null; queue = []; lobby(); } else if (m.t === 'room') { Object.assign(r, { seats: m.seats, map: m.map, lives: m.lives, skill: m.skill }); if (G && !$('hud').hidden) people(); else if ($('over').hidden) lobby(); } else hear(m); }
function leave() { roomLook++; const r = room; room = null; G = null; queue = []; if (!r) return; if (r.engine) r.engine.stop(); if (r.net) r.net.close(); if (r.link) r.link.close(); awake(false); }
function picks(id, list, now, set) { $(id).replaceChildren(...list.map(([v, name]) => { const b = el('button', name); b.setAttribute('aria-pressed', v === now); b.disabled = !room.host; b.onclick = () => { set(v); seatsNow(); lobby(); }; return b; })); }
let shownMap = '';
function lobby() {
  const r = room; show('lobby'); $('lTitle').textContent = r.solo ? 'You against the computer' : r.host ? 'Your room' : 'Waiting for the host'; $('codeBox').hidden = $('lShare').hidden = r.solo; $('code').textContent = r.code || '';
  const seats = r.seats.map((s, i) => { const d = el('div', null, 'seat'), dot = el('i'); dot.style.background = COLORS[i]; d.append(dot, el('span', s.name + (s.id === r.me && s.name !== 'You' ? ' (you)' : s.bot ? ' (computer)' : ''))); if (r.host && s.bot) { const x = el('button', 'Remove'); x.onclick = () => { r.seats.splice(r.seats.indexOf(s), 1); seatsNow(); lobby(); }; d.append(x); } return d; });
  if (r.host && r.seats.length < MOST) { const d = el('div', null, 'seat'), b = el('button', 'Add a computer player'); b.onclick = () => { r.seats.push({ id: ['p1', 'p2', 'p3'].find(id => !r.seats.some(s => s.id === id)), name: NAMES.find(n => !r.seats.some(s => s.name === n)), bot: true }); r.seats.sort((a, b) => a.id < b.id ? -1 : 1); seatsNow(); lobby(); }; d.append(b); seats.push(d); }
  $('seats').replaceChildren(...seats); picks('oMap', MAPS, r.map, v => { r.map = v; keep('cannonMap', v); }); picks('oLives', [[1, '1'], [2, '2'], [3, '3']], r.lives, v => r.lives = v); picks('oSkill', [[0, 'Easy'], [1, 'Normal'], [2, 'Hard']], r.skill, v => r.skill = v);
  $('lStart').hidden = !r.host; $('lStart').disabled = r.seats.length < 2; $('lNote').textContent = r.host ? r.seats.length < 2 ? 'Send the code to a friend, or add a computer player.' : '' : 'The match starts when the host presses Start.';
  if (shownMap !== r.map) { shownMap = r.map; view.open(newMatch(7, r.map, [])); } view.mode = 'spin'; view.focus = null;
}
$('lShare').onclick = async () => { const url = location.origin + location.pathname + '?room=' + room.code; try { if (navigator.share) await navigator.share({ title: 'Cobra Cannons', text: 'Join my cannon match, room ' + room.code, url }); else { await navigator.clipboard.writeText(url); $('lNote').textContent = 'Invite link copied.'; } } catch (e) { if (e.name !== 'AbortError') $('lNote').textContent = 'Tell them the code: ' + room.code; } };
$('lLeave').onclick = () => { leave(); menu(); };
$('lStart').onclick = start;
function start() { const r = room; if (r.engine) r.engine.stop(); r.seats = r.seats.filter(s => !s.away); r.engine = new Host(r.seats.map(({ id, name, bot }) => ({ id, name, bot: !!bot })), r, m => { if (r.net) r.net.send(m); hear(m); }); r.engine.start(); }

// ---------------------------------------------------------------- the match on this screen
let queue = [], waking = null;
async function awake(on) { try { if (on && navigator.wakeLock && !waking) waking = await navigator.wakeLock.request('screen'); else if (!on && waking) { waking.release(); waking = null; } } catch (e) { waking = null; } }
document.addEventListener('visibilitychange', () => { if (!document.hidden && G) { waking = null; awake(true); } });
/** Things happen on the screen one after the other, so what comes while a shot is still being shown waits for it. */
function hear(m) { if (m.t === 'start') { queue = []; return begin(m); } if (!G) return; queue.push(m); next(); }
function next() {
  while (queue.length && G) {
    if (view.run) { if (queue.filter(m => m.t === 'shot').length > 1) view.run.t = 1e6; return; }      // this screen was away for a while: catch up
    const m = queue.shift(), p = m.p && G.w.players.find(p => p.id === m.p);
    if (m.t === 'aim') { if (!(m.p === room.me && G.turn === room.me)) view.aim(m.p, m.yaw, m.pitch); }
    else if (m.t === 'turn') {
      G.turn = m.p; G.ends = Date.now() + m.left; G.w.wind = m.wind; p.gold = m.gold; G.state = m.p === room.me ? 'aim' : 'wait'; view.mode = 'aim'; view.focus = m.p; view.above = false; view.seen = null;
      if (G.state === 'aim') { const c = view.cannons.get(room.me); G.yaw = c.yaw; G.pitch = c.pitch; if (weapon(G.arm).cost > p.gold) G.arm = 'ball'; sound.turn(); if (navigator.vibrate) try { navigator.vibrate(60); } catch (e) {} banner('Your turn'); } else banner(p.name + '\'s turn'); people(); controls();
    } else if (m.t === 'shot') {
      G.state = 'show'; G.turn = null; const by = G.w.players.find(p => p.id === m.o.by), c = view.cannons.get(by.id); view.aim(by.id, m.yaw, m.pitch); c.yaw = m.yaw; c.pitch = m.pitch; by.gold -= weapon(m.o.w).cost; controls(); if (m.o.w !== 'ball') feed(by.name + ' uses ' + weapon(m.o.w).name);
      view.above = false; view.show(m.o, told); view.run.done = () => { settle(m.now); next(); };
    } else if (m.t === 'over') finish(m.p);
  }
}
/** After a shot everything is set to what the host has, so no two screens can ever differ for longer than one shot. */
function settle(now) { if (!G) return; now.players.forEach((q, i) => Object.assign(G.w.players[i], q)); G.w.chests = now.chests; view.setChests(); for (const p of G.w.players) { const c = view.cannons.get(p.id); c.x = p.x; c.z = p.z; view.tag(p); } people(); }
function begin(m) { G = { w: unpack(m.d), state: 'wait', arm: 'ball', turn: null, power: 0, last: null }; view.open(G.w); shownMap = ''; view.mode = 'aim'; view.focus = room.me; view.above = false; show('hud'); $('feed').replaceChildren(); banner(MAPS.find(x => x[0] === G.w.map)[1]); people(); controls(); awake(true); }
function told(e, p) {
  if (e.k === 'gold') { if (p.id === room.me) feed('+' + e.gold + ' gold' + (e.why === 'treasure' ? ', treasure!' : '')); people(); } else if (e.k === 'hurt') { if (e.n > 4) feed(p.name + ' -' + e.n); people(); }
  else if (e.k === 'lost') { feed(e.why === 'sea' ? p.name + ' fell into the sea!' : p.name + ' was blown up!'); if (!e.lives) banner(p.name + ' is out'); people(); }
}
let bannerOff = 0; function banner(t) { $('banner').textContent = t; $('banner').classList.add('on'); clearTimeout(bannerOff); bannerOff = setTimeout(() => $('banner').classList.remove('on'), 1700); }
function feed(t) { const d = el('div', t); $('feed').append(d); while ($('feed').children.length > 4) $('feed').firstChild.remove(); setTimeout(() => d.remove(), 2200); }
function people() {
  if (!G) return; $('who').replaceChildren(...G.w.players.map(p => { const s = room.seats.find(s => s.id === p.id), d = el('div', null, 'p plate' + (p.id === G.turn ? ' now' : '') + (p.lives <= 0 ? ' out' : '')), i = el('i'), hp = el('s'); i.style.background = COLORS[p.color]; hp.style.setProperty('--hp', p.hp + '%'); const hearts = el('u', '♥'.repeat(Math.max(0, p.lives))); hearts.setAttribute('aria-label', p.lives + ' lives'); d.append(i, el('b', p.name + (s && s.away ? ' (away)' : '')), hearts, hp); return d; }));
  const me = G.w.players.find(p => p.id === room.me); $('gold').textContent = me ? me.gold : ''; $('arm').disabled = !me || me.lives <= 0;
}
function controls() { const a = weapon(G.arm), mine = G.state === 'aim' || G.state === 'power'; $('ctl').style.visibility = mine ? '' : 'hidden'; $('deg').hidden = !mine; $('arm').children[0].textContent = a.name; $('arm').children[1].textContent = a.cost ? a.cost + ' gold' : 'Free'; $('bar').style.visibility = a.kind === 'tower' || a.kind === 'hop' ? 'hidden' : ''; $('fire').textContent = G.state === 'power' ? 'Stop' : a.kind === 'tower' || a.kind === 'hop' ? 'Use' : 'Fire'; if (G.state === 'aim') $('fill').style.transform = 'scaleX(0)'; $('mark').hidden = G.last == null; if (G.last != null) $('mark').style.left = G.last * 100 + '%'; if (!mine) $('arms').hidden = true; }
function trigger() {
  if (!G || !$('arms').hidden || !$('ask').hidden) return; const a = weapon(G.arm);
  if (G.state === 'aim') { view.above = false; if (a.kind === 'tower' || a.kind === 'hop') return send(0); G.state = 'power'; G.since = performance.now(); controls(); } else if (G.state === 'power') { G.power = powerAt(performance.now()); G.last = G.power; send(G.power); }
}
function send(power) { G.state = 'sent'; controls(); $('fill').style.transform = `scaleX(${power})`; tell({ t: 'fire', yaw: G.yaw, pitch: G.pitch, power, w: G.arm }); }
const powerAt = now => { const f = ((now - G.since) / 1500) % 2; return f > 1 ? 2 - f : f; };
$('fire').addEventListener('pointerdown', ev => { ev.preventDefault(); trigger(); }); $('fire').addEventListener('click', ev => { if (ev.detail === 0) trigger(); });
$('arm').onclick = () => { if (G.state !== 'aim') return; const me = G.w.players.find(p => p.id === room.me); $('armList').replaceChildren(...WEAPONS.map(a => { const b = el('button'); b.append(el('span', a.name), el('em', a.cost || 'Free'), el('small', a.tip)); b.setAttribute('aria-pressed', a.id === G.arm); b.disabled = a.cost > me.gold; b.onclick = () => { G.arm = a.id; $('arms').hidden = true; controls(); }; return b; })); $('arms').hidden = false; };
$('arms').onclick = ev => { if (ev.target === $('arms')) $('arms').hidden = true; };
$('map').onclick = () => { view.above = !view.above; };
const muteText = () => { $('mute').textContent = muted ? 'Sound off' : 'Sound on'; }; muteText(); $('mute').onclick = () => { setMuted(!muted); muteText(); };
$('quit').onclick = () => { $('askNote').textContent = room.solo ? 'This match will be over.' : room.host ? 'You are the host, so it ends for everyone.' : 'You can join again with the same code while it is going.'; $('ask').hidden = false; };
$('askNo').onclick = () => { $('ask').hidden = true; }; $('askYes').onclick = () => { leave(); menu(); };

// Aiming: a finger or the mouse anywhere on the picture, or the arrow keys.
let drag = null; const sea = $('sea'), keys = new Set(); let sentAim = 0, sentAs = '';
function turnBy(dx, dy) { if (!G || G.state !== 'aim') return; G.yaw -= dx; G.pitch = Math.max(MIN_PITCH, Math.min(MAX_PITCH, G.pitch + dy)); view.aim(room.me, G.yaw, G.pitch); }
sea.addEventListener('pointerdown', ev => { if (drag) return; drag = { id: ev.pointerId, x: ev.clientX, y: ev.clientY }; try { sea.setPointerCapture(ev.pointerId); } catch (e) {} });
sea.addEventListener('pointermove', ev => { if (!drag || ev.pointerId !== drag.id) return; const dx = ev.clientX - drag.x, dy = ev.clientY - drag.y; drag.x = ev.clientX; drag.y = ev.clientY; turnBy(dx * 0.0042, -dy * 0.0036); });
for (const t of ['pointerup', 'pointercancel']) sea.addEventListener(t, ev => { if (drag && ev.pointerId === drag.id) drag = null; });
addEventListener('keydown', ev => { if (/^(INPUT|TEXTAREA)$/.test(ev.target.tagName) || !G || $('hud').hidden) return; if (/^Arrow/.test(ev.key)) { keys.add(ev.key); ev.preventDefault(); } keys[ev.shiftKey ? 'add' : 'delete']('Shift'); if (ev.code === 'Space' && !ev.repeat) { ev.preventDefault(); trigger(); } if (ev.key === 'Escape') $('arms').hidden = $('ask').hidden = true; if (ev.key === 'm') $('map').click(); if (ev.key === 'w') $('arm').click(); });
addEventListener('keyup', ev => { keys.delete(ev.key); }); addEventListener('blur', () => keys.clear());
for (const t of ['gesturestart', 'contextmenu', 'dblclick']) document.addEventListener(t, ev => ev.preventDefault());

function finish(id) {
  const won = G.w.players.find(p => p.id === id), me = id === room.me; $('oText').textContent = !won ? 'Nobody wins' : me ? 'You win!' : won.name + ' wins'; if (me) sound.win();
  $('oList').replaceChildren(...G.w.players.slice().sort((a, b) => (b.id === id) - (a.id === id) || b.hits - a.hits).map(p => { const d = el('div', null, 'seat'), i = el('i'); i.style.background = COLORS[p.color]; d.append(i, el('span', p.name), el('span', p.hits + ' sunk, ' + p.gold + ' gold')); return d; }));
  $('oAgain').hidden = !room.host; view.mode = 'spin'; view.focus = null; view.above = false; $('ask').hidden = true; show('over'); awake(false);
}
$('oAgain').onclick = () => { G = null; if (room.engine) { room.engine.stop(); room.engine = null; } room.seats = room.seats.filter(s => !s.away); if (room.net) { room.net.send({ t: 'lobby' }); room.net.send(plain(room)); } lobby(); };
$('oOut').onclick = () => { leave(); menu(); };

let clockWas = -1;
function frame(now) {
  requestAnimationFrame(frame); const dt = (now - screenAt) / 1000; screenAt = now;
  if (G && !$('hud').hidden) {
    if (G.state === 'aim' && keys.size) { const s = (keys.has('Shift') ? 0.12 : 0.75) * Math.min(dt, 0.05); turnBy((keys.has('ArrowRight') - keys.has('ArrowLeft')) * s, (keys.has('ArrowUp') - keys.has('ArrowDown')) * s); }
    if (G.state === 'aim' && now - sentAim > 130) { const as = G.yaw.toFixed(3) + G.pitch.toFixed(3); if (as !== sentAs) { sentAs = as; sentAim = now; tell({ t: 'aim', yaw: G.yaw, pitch: G.pitch }); } }
    if (G.state === 'power') $('fill').style.transform = `scaleX(${powerAt(now)})`;
    if (G.state === 'aim') $('deg').textContent = Math.round(G.pitch * 57.3) + '° up';
    const left = G.turn ? Math.max(0, Math.ceil((G.ends - Date.now()) / 1000)) : -1; if (left !== clockWas) { clockWas = left; $('clock').textContent = left + ' s'; $('clock').style.visibility = left < 0 ? 'hidden' : ''; $('clock').style.color = left < 11 ? '#ff9a8a' : ''; if (G.state === 'aim' && left < 6 && left > 0) sound.tick(); if (left === 0 && (G.state === 'aim' || G.state === 'power')) { G.state = 'wait'; controls(); banner('Too slow!'); } }
    const { x, z } = G.w.wind, d = view.look.clone().sub(view.eye); $('wind').children[1].textContent = Math.round(Math.hypot(x, z) * 10); $('arrow').setAttribute('transform', `rotate(${(Math.atan2(d.x, d.z) - Math.atan2(x, z)) * 57.3})`); view.drawMap($('map').firstChild, G.turn);
  }
  view.frame(dt);
}
addEventListener('pagehide', () => { if (room && room.net) room.net.close(); });
document.fonts && document.fonts.load('30px "Lilita One"').then(() => { if (G) G.w.players.forEach(p => view.tag(p)); }).catch(() => {});

shownMap = 'cove'; view.open(newMatch(7, 'cove', [])); requestAnimationFrame(frame);
const inv = canOnline && invite(); if (inv && !signedIn()) { $('nameIn').value = inv.name; $('keyIn').value = inv.key; $('keyIn').dataset.repo = inv.repo; show('sign'); } else if (canOnline && new URLSearchParams(location.search).get('room')) { if (signedIn()) online(); else show('sign'); } else menu();
if (/^(localhost|127\.)/.test(location.hostname)) window.game = { view, get G() { return G; }, get room() { return room; } };      // for the tests
