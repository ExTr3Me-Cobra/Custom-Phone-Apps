// Runs a match: whose turn it is, what a shot does, who has won. It runs on one device, the host's (also when playing alone against
// the computer), and tells every device, its own included, through [tell].
import { newMatch, pack, standing, fire, think, weapon, TURN_MS, MAX_PITCH, MIN_PITCH } from './sim.js';
const num = (v, a, b) => typeof v === 'number' && Number.isFinite(v) ? Math.max(a, Math.min(b, v)) : null;
export class Host {
  constructor(seats, { map, lives, skill = 1 }, tell) { this.tell = tell; this.skill = skill; this.w = newMatch(Math.random() * 4294967296 >>> 0, map, seats, { lives }); this.away = new Set(); this.tries = {}; this.n = 0; this.turn = null; this.timers = new Set(); }
  after(ms, f) { const t = setTimeout(() => { this.timers.delete(t); if (!this.shut) f(); }, ms); this.timers.add(t); }
  calm() { for (const t of this.timers) clearTimeout(t); this.timers.clear(); }
  start() { this.tell({ t: 'start', d: pack(this.w) }); this.last = Math.floor(Math.random() * this.w.players.length); this.after(2600, () => this.next()); }
  /** For a device that comes in while the match is going. */
  again() { return [{ t: 'start', d: pack(this.w) }, ...(this.turn ? [{ ...this.said, left: Math.max(0, this.ends - Date.now()) }] : [])]; }
  next() {
    this.calm(); const all = this.w.players, up = this.w.alive();
    if (up.length < 2 || !up.some(p => !p.bot && !this.away.has(p.id))) { this.over = true; this.turn = null; return this.tell({ t: 'over', p: up.length === 1 ? up[0].id : null }); }
    do this.last = (this.last + 1) % all.length; while (all[this.last].lives <= 0);
    const p = all[this.last]; this.turn = p.id; if (this.n++ >= all.length) p.gold += 50; if (this.n % all.length === 1) this.w.blow();
    this.ends = Date.now() + TURN_MS; this.said = { t: 'turn', p: p.id, n: this.n, gold: p.gold, wind: this.w.wind, left: TURN_MS }; this.tell(this.said);
    if (p.bot) this.after(900, () => this.#bot(p)); else this.after(this.away.has(p.id) ? 2500 : TURN_MS + 1500, () => this.next());
  }
  #bot(p) {
    this.tries[p.id] = (this.tries[p.id] || 0) + 1; const a = think(this.w, p.id, this.skill, this.tries[p.id]); if (!a) return this.next();
    this.tell({ t: 'aim', p: p.id, yaw: a.yaw, pitch: a.pitch }); this.after(1500, () => this.shoot(p.id, a));
  }
  aim(id, m) { if (id !== this.turn) return; const yaw = num(m.yaw, -1e4, 1e4), pitch = num(m.pitch, MIN_PITCH, MAX_PITCH); if (yaw != null && pitch != null) this.tell({ t: 'aim', p: id, yaw, pitch }); }
  shoot(id, m) {
    if (id !== this.turn || this.over) return; const yaw = num(m.yaw, -1e4, 1e4), pitch = num(m.pitch, MIN_PITCH, MAX_PITCH), power = num(m.power, 0, 1), arm = weapon(m.w), p = this.w.players.find(p => p.id === id);
    if (yaw == null || pitch == null || power == null || arm.cost > p.gold) return;
    this.turn = null; this.calm(); const o = fire(this.w, id, yaw, pitch, power, arm.id); this.tell({ t: 'shot', yaw, pitch, o, now: standing(this.w) }); this.after(o.end * 1000 + 700, () => this.next());
  }
  gone(id) { this.away.add(id); if (this.turn === id) { this.calm(); this.after(2500, () => this.next()); } }
  back(id) { this.away.delete(id); }
  stop() { this.shut = true; this.calm(); }
}
