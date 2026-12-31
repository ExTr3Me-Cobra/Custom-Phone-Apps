// The rules of the game, with no graphics and no network in them, so they can be tested on their own.
// The host's device works out every shot here and sends everyone the list of what happened; the others only show it.
export const N = 161, SIZE = 128, CELL = SIZE / (N - 1), HALF = SIZE / 2;
export const GRAVITY = 16, SPEED_MIN = 8, SPEED_MAX = 46, STEP = 1 / 60, MAX_PITCH = 1.45, MIN_PITCH = -0.2;
export const COLORS = ['#ff4d4d', '#2ea8ff', '#ffc52e', '#4fd662'];
export const MAPS = [['cove', 'Cobra Cove'], ['twins', 'Twin Fangs'], ['ring', 'The Coil']];
export const TURN_MS = 45000;

// blast: how wide, hurt: damage at the centre, dig: how deep the hole is. kind says how it behaves (see fly below).
export const WEAPONS = [
  { id: 'ball', name: 'Cannonball', cost: 0, blast: 3.6, hurt: 60, dig: 1.6, tip: 'Free, and never runs out' },
  { id: 'mound', name: 'Dirt Mound', cost: 20, kind: 'mound', tip: 'Raises a hill where it lands' },
  { id: 'digger', name: 'Digger', cost: 20, blast: 4.5, hurt: 15, dig: 4, tip: 'A deep hole, little damage' },
  { id: 'tower', name: 'Tower', cost: 200, kind: 'tower', tip: 'Lifts your own cannon up high' },
  { id: 'bigdig', name: 'Mega Digger', cost: 200, blast: 8, hurt: 25, dig: 7, tip: 'Digs down to the sea' },
  { id: 'cross', name: 'Cross Shot', cost: 300, kind: 'cross', blast: 3.2, hurt: 45, dig: 1.2, tip: 'Splits into five at the top' },
  { id: 'bounce', name: 'Bouncer', cost: 300, kind: 'bounce', blast: 3.4, hurt: 45, dig: 1, tip: 'Explodes on every bounce' },
  { id: 'rocket', name: 'Rocket', cost: 400, kind: 'rocket', blast: 5, hurt: 80, dig: 2, tip: 'Flies flat and ignores wind' },
  { id: 'roller', name: 'Roller', cost: 400, kind: 'roller', blast: 5.5, hurt: 90, dig: 2, tip: 'Rolls downhill, then explodes' },
  { id: 'keg', name: 'Powder Keg', cost: 500, blast: 8.5, hurt: 110, dig: 3.5, tip: 'A very big explosion' },
  { id: 'hop', name: 'Lucky Hop', cost: 500, kind: 'hop', tip: 'Moves you somewhere random' },
  { id: 'warp', name: 'Warp Shot', cost: 800, kind: 'warp', tip: 'Moves you to where it lands' },
];
export const weapon = id => WEAPONS.find(w => w.id === id) || WEAPONS[0];

export function rng(seed) { let a = seed >>> 0; return () => { a = (a + 0x6D2B79F5) >>> 0; let t = Math.imul(a ^ (a >>> 15), 1 | a); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; }; }
const smooth = (a, b, x) => { x = Math.max(0, Math.min(1, (x - a) / (b - a))); return x * x * (3 - 2 * x); };
const round = v => Math.round(v * 100) / 100;

export class World {
  constructor(seed, map) {
    this.seed = seed >>> 0; this.map = map; this.h = new Float32Array(N * N); this.dirt = new Float32Array(N * N);
    this.edits = []; this.players = []; this.chests = []; this.wind = { x: 0, z: 0 };
    this.#raise(); this.#plant();
  }
  #raise() {
    const salt = this.seed;
    const dot = (x, z) => { let n = Math.imul(x, 374761393) + Math.imul(z, 668265263) + Math.imul(salt, 974634777) | 0; n = Math.imul(n ^ (n >>> 13), 1274126177); return ((n ^ (n >>> 16)) >>> 0) / 4294967296; };
    const noise = (x, z) => { const a = Math.floor(x), b = Math.floor(z), u = smooth(0, 1, x - a), v = smooth(0, 1, z - b); return (dot(a, b) * (1 - u) + dot(a + 1, b) * u) * (1 - v) + (dot(a, b + 1) * (1 - u) + dot(a + 1, b + 1) * u) * v; };
    const hump = (x, z, cx, cz, r) => 1 - smooth(0, 1, Math.sqrt((x - cx) ** 2 + (z - cz) ** 2) / r);
    for (let j = 0; j < N; j++) for (let i = 0; i < N; i++) {
      const x = i * CELL - HALF, z = j * CELL - HALF, far = Math.sqrt(x * x + z * z) / HALF;
      const wob = (noise(x * 0.05 + 9, z * 0.05 + 9) - 0.5) * 0.3, rough = noise(x * 0.06, z * 0.06) * 0.65 + noise(x * 0.14 + 40, z * 0.14) * 0.35;
      let land, hill;
      if (this.map === 'ring') { land = smooth(0.94, 0.78, far + wob) * smooth(0.2, 0.36, far + wob * 0.6); hill = rough * 9; }
      else if (this.map === 'twins') { land = Math.max(hump(x, z * 0.8, -26, 0, 34), hump(x, z * 0.8, 26, 0, 34), 0.75 * hump(x, z, 0, 0, 22)); land = smooth(0.12, 0.5, land + wob * 0.6); hill = rough * 5 + 13 * Math.max(hump(x, z, -27, 4, 20), hump(x, z, 27, -4, 20)); }
      else { land = smooth(0.92, 0.62, far + wob); hill = rough * 11 + 5 * hump(x, z, 4, -4, 26); }
      land *= smooth(0.98, 0.85, far);
      this.h[j * N + i] = -5 + land * (6.3 + hill * land);
    }
  }
  #plant() {
    const r = rng(this.seed ^ 0x5bd1e995); this.palms = [];
    for (let n = 0; n < 900 && this.palms.length < 75; n++) { const x = (r() - 0.5) * SIZE, z = (r() - 0.5) * SIZE, y = this.at(x, z), s = 0.8 + r() * 0.6, turn = r() * 6.28; if (y > 1 && y < 9 && this.normal(x, z).y > 0.85) this.palms.push({ x, z, s, turn, up: true }); }
  }
  at(x, z) {
    const u = Math.max(0, Math.min(N - 1.001, (x + HALF) / CELL)), v = Math.max(0, Math.min(N - 1.001, (z + HALF) / CELL)), i = Math.floor(u), j = Math.floor(v), a = u - i, b = v - j, k = j * N + i, h = this.h;
    return (h[k] * (1 - a) + h[k + 1] * a) * (1 - b) + (h[k + N] * (1 - a) + h[k + N + 1] * a) * b;
  }
  normal(x, z) { const e = 0.6, nx = this.at(x - e, z) - this.at(x + e, z), nz = this.at(x, z - e) - this.at(x, z + e), l = Math.sqrt(nx * nx + nz * nz + 4 * e * e); return { x: nx / l, y: 2 * e / l, z: nz / l }; }
  /** Changes the ground. shape: hole, mound, column (steep sides) or level (flat, at height d). */
  edit(e) {
    this.edits.push(e); const lo = v => Math.max(0, Math.floor((v - e.r + HALF) / CELL)), hi = v => Math.min(N - 1, Math.ceil((v + e.r + HALF) / CELL));
    for (let j = lo(e.z); j <= hi(e.z); j++) for (let i = lo(e.x); i <= hi(e.x); i++) {
      const x = i * CELL - HALF - e.x, z = j * CELL - HALF - e.z, f = Math.sqrt(x * x + z * z) / e.r; if (f >= 1) continue; const k = j * N + i;
      if (e.k === 'hole') this.h[k] = Math.max(-5, this.h[k] - e.d * (1 - f * f)); else if (e.k === 'mound') this.h[k] += e.d * smooth(1, 0, f);
      else if (e.k === 'column') this.h[k] += e.d * smooth(1, 0.7, f); else this.h[k] += (e.d - this.h[k]) * smooth(1, 0.6, f);
      if (e.k !== 'level') this.dirt[k] = Math.max(this.dirt[k], smooth(1, 0.6, f));
    }
    if (e.k !== 'level' || e.d) for (const p of this.palms) if (p.up && (p.x - e.x) ** 2 + (p.z - e.z) ** 2 < e.r * e.r) p.up = false;
  }
  alive() { return this.players.filter(p => p.lives > 0); }
  /** Dry, fairly level ground with nobody near. */
  spot(r = Math.random, apart = 30) {
    for (let n = 0; n < 4000; n++) { const x = (r() - 0.5) * SIZE * 0.95, z = (r() - 0.5) * SIZE * 0.95, y = this.at(x, z), gap = apart * (1 - n / 4000);
      if (y > 1.2 && this.normal(x, z).y > 0.8 && this.alive().every(p => p.x == null || (p.x - x) ** 2 + (p.z - z) ** 2 > gap * gap)) return { x: round(x), z: round(z) }; }
    return { x: 0, z: 0 };
  }
  blow(r = Math.random) { const a = r() * 6.283, f = r() * r() * 4; this.wind = { x: round(Math.cos(a) * f), z: round(Math.sin(a) * f) }; }
  chest(r = Math.random) { const s = this.spot(r, 9); return { ...s, gold: 100 * (1 + Math.floor(r() * 4)) }; }
}

export const heading = (yaw, pitch) => ({ x: Math.sin(yaw) * Math.cos(pitch), y: Math.sin(pitch), z: Math.cos(yaw) * Math.cos(pitch) });
export function muzzle(p, yaw, pitch) { const d = heading(yaw, pitch); return { x: p.x + d.x * 2.2, y: p.y + 1.3 + d.y * 2.2, z: p.z + d.z * 2.2 }; }

/** Sets up a fresh match: seats is [{ id, name, bot }]. */
export function newMatch(seed, map, seats, { lives = 2, gold = 1000 } = {}) {
  const w = new World(seed, map), r = rng(seed ^ 77);
  w.players = seats.map((s, i) => ({ ...s, color: i, lives, hp: 100, gold, x: null, y: 0, z: null, yaw: 0, pitch: 0.7, hits: 0 }));
  for (const p of w.players) { Object.assign(p, w.spot(r, 50)); w.edit({ k: 'level', x: p.x, z: p.z, r: 4, d: round(w.at(p.x, p.z)) }); p.y = w.at(p.x, p.z); p.yaw = round(Math.atan2(-p.x, -p.z)); }
  for (let i = 0; i < 6; i++) w.chests.push(w.chest(r));
  w.blow(r); return w;
}
/** What a device that joins needs to build the same match, and the way back. */
export const pack = w => JSON.parse(JSON.stringify({ seed: w.seed, map: w.map, edits: w.edits, players: w.players, chests: w.chests, wind: w.wind }));
export function unpack(d) { const w = new World(d.seed, d.map); for (const e of d.edits) w.edit(e); w.players = d.players; w.chests = d.chests; w.wind = d.wind; return w; }
export const standing = w => JSON.parse(JSON.stringify({ players: w.players, chests: w.chests, wind: w.wind }));

/**
 * Fires, changes the world, and gives the list of what happened with the time of each: the balls' paths (30 spots a second), explosions,
 * changes to the ground, damage, gold, lives. [dry] (for the computer's aiming): only follows the ball and says where it came down.
 */
export function fire(w, id, yaw, pitch, power, weaponId, r = Math.random, dry = false) {
  const me = w.players.find(p => p.id === id), arm = weapon(weaponId), ev = [], balls = []; let t = 0, down = null, last = 0;
  const say = (k, more) => { ev.push({ t: round(t), k, ...more }); last = t; };
  const pay = (p, gold, why) => { p.gold += gold; say('gold', { p: p.id, gold, why }); };
  if (!dry) { me.gold -= arm.cost; me.yaw = yaw; me.pitch = pitch; }
  const change = e => { e = { ...e, x: round(e.x), z: round(e.z) }; w.edit(e); say('edit', { e }); settle(); };
  const lose = (p, why) => {
    if (p.lives <= 0 || p.lost) return; p.lost = true; p.hp = 0; p.lives--; say('lost', { p: p.id, lives: p.lives, why });
    if (p !== me) { me.hits++; pay(me, 300, 'sunk'); }
  };
  const harm = (p, n) => { if (p.lives <= 0 || p.lost) return; n = Math.round(Math.min(n, p.hp)); if (n < 1) return; p.hp -= n; say('hurt', { p: p.id, n, hp: p.hp }); if (p !== me) pay(me, n * 2, 'hit'); if (p.hp <= 0) lose(p, 'hit'); };
  // The cannons stand on the ground: when it goes, they fall, and in the sea they are lost.
  function settle() { for (const p of w.alive()) { const y = w.at(p.x, p.z), fell = p.y - y; if (Math.abs(fell) < 0.02) continue; p.y = y; say('drop', { p: p.id, y: round(y) }); if (y < 0.1) lose(p, 'sea'); else if (fell > 2.5) harm(p, (fell - 2.5) * 9); } }
  function blast(x, y, z, arm) {
    say('boom', { x: round(x), y: round(y), z: round(z), r: arm.blast });
    for (const p of w.alive()) { const d = Math.sqrt((p.x - x) ** 2 + (p.y + 0.8 - y) ** 2 + (p.z - z) ** 2); if (d < arm.blast + 1.2) harm(p, arm.hurt * (d < 2 ? 1 : 1 - 0.75 * (d - 2) / (arm.blast - 0.8))); }
    w.chests.forEach((c, i) => { if ((c.x - x) ** 2 + (c.z - z) ** 2 < (arm.blast + 0.6) ** 2 && Math.abs(w.at(c.x, c.z) - y) < arm.blast + 2) { say('chest', { i, x: c.x, z: c.z }); pay(me, c.gold, 'treasure'); w.chests[i] = w.chest(r); say('hide', { i, c: w.chests[i] }); } });
    if (w.at(x, z) > -4.5) change({ k: 'hole', x, z, r: arm.blast * 0.95, d: arm.dig });
  }
  const move = (p, to) => { p.x = to.x; p.z = to.z; p.y = w.at(p.x, p.z); say('move', { p: p.id, x: p.x, y: round(p.y), z: p.z }); };

  if (arm.kind === 'tower' && !dry) { t = 0.3; say('puff', { x: me.x, y: me.y, z: me.z }); change({ k: 'column', x: me.x, z: me.z, r: 3.4, d: 7 }); }
  else if (arm.kind === 'hop' && !dry) { t = 0.3; say('puff', { x: me.x, y: me.y, z: me.z }); t = 0.9; move(me, w.spot(r, 25)); }
  else {
    const d = heading(yaw, pitch), m = muzzle(me, yaw, pitch), v = (SPEED_MIN + (SPEED_MAX - SPEED_MIN) * Math.max(0, Math.min(1, power)));
    balls.push({ kind: arm.kind || 'ball', x: m.x, y: m.y, z: m.z, vx: d.x * v, vy: d.y * v, vz: d.z * v, t0: 0, pts: [], left: 4 }); if (!dry) say('shot', { p: id, w: arm.id });
  }
  const tracks = balls.slice();
  for (let n = 0; balls.length && n < 60 * 25; n++) {
    for (const b of balls.slice()) {
      if (n % 2 === 0 && !dry) b.pts.push(round(b.x), round(b.y), round(b.z));
      const end = () => { b.pts.push(round(b.x), round(b.y), round(b.z)); b.over = true; balls.splice(balls.indexOf(b), 1); };
      if (b.rolling) {
        const g = w.normal(b.x, b.z); b.vx += g.x * GRAVITY * STEP; b.vz += g.z * GRAVITY * STEP; b.vx *= 0.993; b.vz *= 0.993;
        b.x += b.vx * STEP; b.z += b.vz * STEP; b.y = w.at(b.x, b.z) + 0.5; b.rolling += STEP; b.slow = Math.sqrt(b.vx * b.vx + b.vz * b.vz) < 1.2 ? (b.slow || 0) + STEP : 0;
        const touch = w.alive().some(p => (p !== me || b.rolling > 0.6) && (p.x - b.x) ** 2 + (p.z - b.z) ** 2 < 4);
        if (b.y < 0.3) { end(); say('splash', { x: round(b.x), z: round(b.z) }); } else if (touch || b.slow > 0.4 || b.rolling > 7) { end(); blast(b.x, b.y, b.z, arm); }
        continue;
      }
      const light = b.kind === 'rocket';
      b.vy -= GRAVITY * (light ? 0.45 : 1) * STEP; if (!light) { b.vx += w.wind.x * STEP; b.vz += w.wind.z * STEP; }
      b.x += b.vx * STEP; b.y += b.vy * STEP; b.z += b.vz * STEP;
      if (b.kind === 'cross' && !b.split && b.vy <= 0 && !dry) {
        b.split = true; const l = Math.hypot(b.vx, b.vz) || 1, fx = b.vx / l * 4.5, fz = b.vz / l * 4.5;
        for (const [a, c] of [[1, 1], [1, -1], [-1, 1], [-1, -1]]) { const k = { ...b, vx: b.vx + fx * a + fz * c, vz: b.vz + fz * a - fx * c, t0: round(t), pts: [round(b.x), round(b.y), round(b.z)] }; balls.push(k); tracks.push(k); }
        say('puff', { x: round(b.x), y: round(b.y), z: round(b.z) });
      }
      const ground = w.at(b.x, b.z), out = Math.abs(b.x) > HALF || Math.abs(b.z) > HALF, hit = w.alive().find(p => (p !== me || n > 40) && (p.x - b.x) ** 2 + (p.y + 0.9 - b.y) ** 2 + (p.z - b.z) ** 2 < 2.4);
      if (!hit && (out || ground < 0 ? b.y > 0 : b.y > ground + 0.2)) { if (b.y < -20) end(); continue; }
      if (dry) { down = { x: b.x, y: b.y, z: b.z, t }; end(); continue; }
      if (!hit && (out || ground < 0)) { end(); say('splash', { x: round(b.x), z: round(b.z) }); continue; }
      if (b.kind === 'mound') { end(); change({ k: 'mound', x: b.x, z: b.z, r: 6.5, d: 4.5 }); say('puff', { x: round(b.x), y: round(b.y), z: round(b.z) }); }
      else if (b.kind === 'warp') { end(); say('puff', { x: me.x, y: me.y, z: me.z }); if (ground > 0.6) move(me, { x: round(b.x), z: round(b.z) }); }
      else if (b.kind === 'roller' && !hit) { b.rolling = STEP; b.vx *= 0.6; b.vz *= 0.6; b.y = ground + 0.5; }
      else if (b.kind === 'bounce' && !hit && b.left-- > 0) {
        const g = w.normal(b.x, b.z), s = b.vx * g.x + b.vy * g.y + b.vz * g.z; blast(b.x, b.y, b.z, arm);
        b.vx = (b.vx - 1.7 * s * g.x) * 0.75; b.vy = Math.max(6, (b.vy - 1.7 * s * g.y) * 0.85); b.vz = (b.vz - 1.7 * s * g.z) * 0.75; b.y = Math.max(b.y, w.at(b.x, b.z) + 0.6);
      } else { end(); blast(b.x, b.y, b.z, arm); }
    }
    t += STEP;
  }
  if (dry) return down;
  t = last + 1.2;
  for (const p of w.players) if (p.lost) { delete p.lost; if (p.lives > 0) { p.hp = 100; const s = w.spot(r, 28); move(p, s); } }
  for (const b of tracks) ev.push({ t: b.t0, k: 'ball', kind: b.kind, pts: b.pts });
  ev.sort((a, b) => a.t - b.t);      // (a stable sort: things at the same moment stay in the order they happened)
  return { by: id, w: arm.id, ev, end: round(Math.max(last, ...ev.map(e => e.k === 'ball' ? e.t + e.pts.length / 90 : e.t)) + 0.8) };
}

/** The computer's turn: looks for a shot that lands on someone, then misses a little, less every time. skill 0 to 2. */
export function think(w, id, skill = 1, tries = 0, r = Math.random) {
  const me = w.players.find(p => p.id === id), foes = w.alive().filter(p => p !== me); if (!foes.length) return null;
  const near = foes.slice().sort((a, b) => Math.hypot(a.x - me.x, a.z - me.z) - Math.hypot(b.x - me.x, b.z - me.z)), foe = r() < 0.7 ? near[0] : near[Math.floor(r() * near.length)];
  const rich = WEAPONS.filter(a => ['cross', 'bounce', 'keg', 'rocket'].includes(a.id) && a.cost <= me.gold), arm = rich.length && r() < 0.35 ? rich[Math.floor(r() * rich.length)] : WEAPONS[0];
  let best = null;
  for (const pitch of arm.kind === 'rocket' ? [0.15, 0.35, 0.6] : [0.75, 1, 0.5, 1.2]) {
    let yaw = Math.atan2(foe.x - me.x, foe.z - me.z), power = 0.5, step = 0.25; const want = Math.hypot(foe.x - me.x, foe.z - me.z);
    for (let n = 0; n < 14; n++) {
      const d = fire(w, id, yaw, pitch, power, arm.id, r, true); if (!d) break;
      const miss = Math.hypot(d.x - foe.x, d.z - foe.z); if (!best || miss < best.miss) best = { yaw, pitch, power, miss };
      yaw += Math.atan2(Math.sin(Math.atan2(foe.x - me.x, foe.z - me.z) - Math.atan2(d.x - me.x, d.z - me.z)), Math.cos(Math.atan2(foe.x - me.x, foe.z - me.z) - Math.atan2(d.x - me.x, d.z - me.z)));
      power = Math.max(0, Math.min(1, power + (Math.hypot(d.x - me.x, d.z - me.z) < want ? step : -step))); step *= 0.62;
    }
    if (best && best.miss < 2) break;
  }
  if (!best) return null;
  const off = [0.16, 0.08, 0.03][skill] / (1 + tries * 0.5), g = () => (r() + r() + r() - 1.5) / 1.5;
  return { yaw: round(best.yaw + g() * off), pitch: round(best.pitch), power: Math.round(Math.max(0, Math.min(1, best.power + g() * off * 0.7)) * 1000) / 1000, w: arm.id };
}
