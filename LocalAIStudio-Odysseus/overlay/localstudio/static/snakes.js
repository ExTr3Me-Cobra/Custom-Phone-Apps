// Medusa AI Studio: experimental "Snakes" background.
//
// Soft, see-through snakes that fade in, slither across the window and fade out again. Drawn in
// the same style as the falling leaves (flat shapes in the theme's effect colour at low opacity)
// on their own canvas behind the app. Everything is adjustable from Settings > Snakes, and the
// choices are kept in this browser only (localStorage), like the theme.

const KEY = 'ls-snakes-v1';
export const SNAKE_DEFAULTS = {
  on: false,
  hideLeaves: true,   // Demi Lab only: its own leaves go while the snakes show
  count: 7,           // how many snakes at once
  size: 100,          // body thickness, percent
  length: 100,        // body length, percent
  speed: 100,         // slither speed, percent
  wiggle: 100,        // how wide the S-curves swing, percent
  tightness: 100,     // how close together the curves are, percent
  turning: 100,       // how much they wander off a straight line, percent
  opacity: 22,        // 5..80 percent
  fade: 3,            // seconds to fade in and to fade out
  stay: 14,           // seconds fully visible
  gap: 2,             // longest pause before a new snake appears, seconds
  fadeIn: 'whole',    // how it appears: 'whole' | 'head' (head first) | 'tail' (tail first)
  fadeOut: 'whole',   // how it leaves:  'whole' | 'head' (head goes first) | 'tail' (tail goes first)
  colorMode: 'theme', // 'theme' | 'custom'
  color: '#7cb871',
  tongue: true,
  flick: 5,           // seconds between tongue flicks, on average (each snake varies around it)
  eyes: true,
  pattern: true,      // lighter bands along the back
  edges: true,        // true: come in from the window edges; false: appear anywhere
};

let cfg = load();
const flickFrames = () => Math.max(0.5, Number(cfg.flick) || 5) * 60;   // frames between flicks, on average
let canvas = null, ctx = null, W = 0, H = 0, raf = 0, last = 0;
let snakes = [];
const dpr = () => Math.min(window.devicePixelRatio || 1, 2);

function load() {
  try { return { ...SNAKE_DEFAULTS, ...(JSON.parse(localStorage.getItem(KEY) || '{}') || {}) }; }
  catch (_) { return { ...SNAKE_DEFAULTS }; }
}
function save() { try { localStorage.setItem(KEY, JSON.stringify(cfg)); } catch (_) {} }
export function snakeSettings() { return { ...cfg }; }

function themeColor() {
  if (cfg.colorMode === 'custom' && cfg.color) return cfg.color;
  const s = getComputedStyle(document.documentElement);
  return s.getPropertyValue('--bg-effect-color').trim() || s.getPropertyValue('--fg').trim() || '#a8d5a2';
}

const rnd = (a, b) => a + Math.random() * (b - a);

// ---------------------------------------------------------------- routes
// Every snake's whole route is worked out before it appears: where it comes in, every curve, and
// where it fades out. A route is only used if, at every moment ahead, its body stays clear of
// every other snake's body, so two snakes never touch or pass over each other. A route also has
// to stay inside the window, so a snake is never "alive" somewhere you can't see it.
const STEP = 3;                       // px between route points
const lifeOf = () => Math.max(0.05, cfg.fade) * 2 + cfg.stay;
const pxPerSec = (s) => s.speed * cfg.speed / 100 * 60;
const wrap = (a) => { while (a > Math.PI) a -= Math.PI * 2; while (a < -Math.PI) a += Math.PI * 2; return a; };

function planRoute(startVisible) {
  const len = rnd(110, 210) * cfg.length / 100;          // body length in px
  const width = rnd(5, 9) * cfg.size / 100;              // widest part of the body in px
  const s = {
    len, width,
    speed: rnd(0.55, 1.1),                 // px per design frame (60 fps), before the speed setting
    // Each snake has its own swing: a little wider or narrower, tighter or looser than the setting.
    amp: 0.55 * cfg.wiggle / 100 * rnd(0.6, 1.4),
    freq: 0.055 * cfg.tightness / 100 * rnd(0.65, 1.45),
    age: 0, x: 0, y: 0, path: [], body: Math.ceil(len / STEP) + 2,
    tongue: 0, tongueTimer: rnd(0.2, 1.2) * flickFrames(),
  };
  let x, y, heading;
  if (cfg.edges && !startVisible) {
    // The nose starts right on the edge, so it is seen the moment it fades in.
    const side = Math.floor(Math.random() * 4);
    if (side === 0) { x = 0; y = rnd(H * 0.12, H * 0.88); heading = rnd(-0.5, 0.5); }
    else if (side === 1) { x = W; y = rnd(H * 0.12, H * 0.88); heading = Math.PI + rnd(-0.5, 0.5); }
    else if (side === 2) { x = rnd(W * 0.12, W * 0.88); y = 0; heading = Math.PI / 2 + rnd(-0.5, 0.5); }
    else { x = rnd(W * 0.12, W * 0.88); y = H; heading = -Math.PI / 2 + rnd(-0.5, 0.5); }
  } else { x = rnd(W * 0.1, W * 0.9); y = rnd(H * 0.1, H * 0.9); heading = rnd(0, Math.PI * 2); }
  const phase0 = rnd(0, Math.PI * 2), m1 = rnd(0, 6.28), m2 = rnd(0, 6.28);
  // The swing itself drifts a little along the route, so no stretch looks stamped out.
  const ampAt = (d) => s.amp * (1 + 0.28 * Math.sin(d * 0.0045 + m1));
  const freqAt = (d) => s.freq * (1 + 0.22 * Math.sin(d * 0.0031 + m2));
  // Body first, laid out behind the nose (tail tip is path[0], nose is path[body]).
  const back = [];
  let px = x, py = y, ph = phase0;
  for (let i = 0; i < s.body; i++) {
    ph -= STEP * freqAt(-i * STEP);
    const a = heading + Math.sin(ph) * ampAt(-i * STEP);
    px -= Math.cos(a) * STEP; py -= Math.sin(a) * STEP;
    back.push({ x: px, y: py });
  }
  s.path = back.reverse(); s.path.push({ x, y });
  // Then the way ahead, for as far as it travels in its time on screen.
  const ahead = Math.ceil(pxPerSec(s) * lifeOf() / STEP) + 4;
  const inset = Math.min(90, W * 0.12, H * 0.12);
  let turn = 0, turnTarget = 0, turnLeft = 0, inside = 0;
  ph = phase0; px = x; py = y;
  for (let i = 0; i < ahead; i++) {
    const d = i * STEP;
    if (turnLeft <= 0) { turnTarget = rnd(-0.012, 0.012) * cfg.turning / 100; turnLeft = rnd(60, 240); }
    turnLeft -= STEP; turn += (turnTarget - turn) * 0.06;
    heading += turn * STEP;
    // Near an edge it curves back toward the middle instead of leaving.
    if (px < inset || px > W - inset || py < inset || py > H - inset) {
      const want = Math.atan2(H / 2 - py, W / 2 - px);
      heading += Math.max(-0.03, Math.min(0.03, wrap(want - heading)));
    }
    ph += STEP * freqAt(d);
    const a = heading + Math.sin(ph) * ampAt(d);
    px += Math.cos(a) * STEP; py += Math.sin(a) * STEP;
    s.path.push({ x: px, y: py });
    if (px >= 0 && px <= W && py >= 0 && py <= H) inside++;
  }
  if (inside < ahead * 0.92) return null;                  // spends too long out of sight
  // It must not loop over its own body.
  const self = s.width + 6, gapIdx = Math.ceil((s.width * 4 + 30) / STEP);
  for (let i = 0; i < s.path.length; i += 3) {
    for (let k = i + gapIdx; k < s.path.length; k += 3) {
      const dx = s.path[i].x - s.path[k].x, dy = s.path[i].y - s.path[k].y;
      if (dx * dx + dy * dy < self * self) return null;
    }
  }
  s.age = startVisible ? rnd(0, lifeOf() * 0.6) : -rnd(0, cfg.gap);
  place(s);
  return s;
}

// Where the nose is on its route right now (a fractional index into path).
function headIndex(s, age) {
  const a = age === undefined ? s.age : age;
  return Math.min(s.path.length - 1, s.body + Math.max(0, a) * pxPerSec(s) / STEP);
}
function place(s) {
  const f = headIndex(s), i = Math.floor(f), t = f - i;
  const p = s.path[i], q = s.path[Math.min(i + 1, s.path.length - 1)];
  s.x = p.x + (q.x - p.x) * t; s.y = p.y + (q.y - p.y) * t; s.hi = i;
}
// The body as points from the nose back to the tail tip.
function bodyPoints(s) {
  const pts = [{ x: s.x, y: s.y }];
  for (let i = s.hi; i >= Math.max(0, s.hi - s.body); i--) pts.push(s.path[i]);
  return pts;
}

// Does this route stay clear of the others? It looks ahead over the new snake's whole time on
// screen and compares where every body will be at the same moment. Two snakes may use the same
// patch of window at different times; they never touch or pass over each other.
function clearOfOthers(c, others) {
  const end = lifeOf() - c.age;
  for (const o of others) {
    const need = (c.width + o.width) / 2 + 12, need2 = need * need;
    for (let t = 0; t <= end; t += 0.25) {
      const ca = c.age + t, oa = o.age + t;
      if (ca < 0 || oa < 0 || oa > lifeOf()) continue;       // one of them is not showing then
      const ci = Math.floor(headIndex(c, ca)), oi = Math.floor(headIndex(o, oa));
      for (let i = ci; i >= Math.max(0, ci - c.body); i -= 2) {
        const p = c.path[i];
        for (let k = oi; k >= Math.max(0, oi - o.body); k -= 2) {
          const dx = p.x - o.path[k].x, dy = p.y - o.path[k].y;
          if (dx * dx + dy * dy < need2) return false;
        }
      }
    }
  }
  return true;
}

let nextTry = 0, firstFill = true;
// One new snake, or null when no clear route was found this time (tried again shortly).
function makeSnake(startVisible) {
  if (!W || !H) return null;
  for (let n = 0; n < 10; n++) {
    const c = planRoute(startVisible);
    if (c && clearOfOthers(c, snakes)) return c;
  }
  return null;
}

function alphaOf(s) {
  const f = Math.max(0.05, cfg.fade), a = s.age;
  if (a < 0) return 0;
  if (a < f) return a / f;
  if (a < f + cfg.stay) return 1;
  return Math.max(0, 1 - (a - f - cfg.stay) / f);
}

// How visible each part of the body is right now. q is the overall fade (0 gone, 1 fully there).
// keep says which end is still showing part-way through: 'head', 'tail', or '' for the whole
// body fading evenly.
const SOFT = 0.4;                      // how much of the body the fading edge is spread over
function fadeState(s) {
  const f = Math.max(0.05, cfg.fade), a = s.age, q = alphaOf(s);
  if (q >= 1 || q <= 0) return { q, keep: '' };
  if (a < f) return { q, keep: cfg.fadeIn === 'head' ? 'head' : cfg.fadeIn === 'tail' ? 'tail' : '' };
  // Leaving tail first means the head is what is still showing, and the other way round.
  return { q, keep: cfg.fadeOut === 'tail' ? 'head' : cfg.fadeOut === 'head' ? 'tail' : '' };
}
function visAt(st, t) {
  if (!st.keep) return st.q;
  const along = st.keep === 'head' ? t : 1 - t;
  return Math.max(0, Math.min(1, (st.q * (1 + SOFT) - along) / SOFT));
}

function step(s, k) {
  s.age += k / 60;
  if (s.age < 0) return;
  place(s);
  s.tongueTimer -= k;
  s.tongueTimer = Math.min(s.tongueTimer, 1.5 * flickFrames());      // a shorter setting takes effect at once
  if (s.tongueTimer <= 0) { s.tongue = 1; s.tongueTimer = rnd(0.5, 1.5) * flickFrames(); }
  if (s.tongue > 0) s.tongue = Math.max(0, s.tongue - 0.035 * k);
}

// Body half-width at t (0 = nose, 1 = tail tip): a small neck, a full middle, a long taper.
function halfWidth(s, t) {
  const w = s.width / 2;
  if (t < 0.06) return w * (0.75 + 0.25 * (t / 0.06));
  return w * Math.pow(Math.max(0, 1 - (t - 0.06) / 0.94), 0.75);
}

function drawSnake(s, color) {
  const st = fadeState(s), base = cfg.opacity / 100;
  if (st.q <= 0.003) return;
  const pts = bodyPoints(s);
  if (pts.length < 4) return;
  // Walk the spine and build the outline (left side out, right side back).
  const left = [], right = [], mid = [];
  let dist = 0;
  for (let i = 0; i < pts.length; i++) {
    let p = pts[i];
    // The nose glides between route points, so the first stretch of spine is anywhere from
    // nothing to a full step long. Its direction is taken one point further back, or the head
    // would twitch each time the nose reached a route point.
    const q = pts[Math.min(i + (i === 0 ? 2 : 1), pts.length - 1)], o = pts[Math.max(i - 1, 0)];
    let dx = o.x - q.x, dy = o.y - q.y; const d = Math.hypot(dx, dy) || 1; dx /= d; dy /= d;
    if (i > 0) {
      const seg = Math.hypot(p.x - pts[i - 1].x, p.y - pts[i - 1].y);
      // The tail tip ends at the snake's exact length, not at the next route point, so it
      // slides along with the nose instead of hopping a step at a time.
      if (dist + seg > s.len && seg > 0) {
        const f = (s.len - dist) / seg;
        p = { x: pts[i - 1].x + (p.x - pts[i - 1].x) * f, y: pts[i - 1].y + (p.y - pts[i - 1].y) * f };
        dist = s.len;
      } else dist += seg;
    }
    const t = Math.min(1, dist / s.len), hw = halfWidth(s, t);
    left.push({ x: p.x - dy * hw, y: p.y + dx * hw }); right.push({ x: p.x + dy * hw, y: p.y - dx * hw });
    mid.push({ x: p.x, y: p.y, t, dx, dy, hw });
    if (t >= 1) break;
  }
  ctx.fillStyle = color; ctx.strokeStyle = color;
  // The body between two points along the spine, as one filled shape.
  const fillBody = (from, to) => {
    if (to - from < 1) return;
    ctx.beginPath();
    ctx.moveTo(left[from].x, left[from].y);
    for (let i = from + 1; i <= to; i++) ctx.lineTo(left[i].x, left[i].y);
    for (let i = to; i >= from; i--) ctx.lineTo(right[i].x, right[i].y);
    ctx.closePath(); ctx.fill();
  };
  const lastI = left.length - 1;
  if (!st.keep) { ctx.globalAlpha = base * st.q; fillBody(0, lastI); }
  else {
    // Fading from one end: the same shape drawn a few times, each a little shorter and very
    // faint, so the layers add up to a smooth fade toward that end with no joins.
    const LAYERS = 10;
    let under = 0;
    for (let n = 1; n <= LAYERS; n++) {
      const level = (n - 0.5) / LAYERS, reach = st.q * (1 + SOFT) - SOFT * level;   // how far this layer goes
      if (reach <= 0) break;
      const want = base * n / LAYERS;
      ctx.globalAlpha = Math.max(0, Math.min(1, 1 - (1 - want) / (1 - under)));
      under = want;
      let cut = lastI;
      if (reach < 1) { cut = 0; while (cut < lastI && (st.keep === 'head' ? mid[cut + 1].t : 1 - mid[lastI - cut - 1].t) <= reach) cut++; }
      if (st.keep === 'head') fillBody(0, cut); else fillBody(lastI - cut, lastI);
    }
  }
  const al = base * visAt(st, 0);       // the head, eyes and tongue follow the front of the body
  // Head: a second soft shape over the neck, like the leaves' two overlapping halves.
  const h = mid[0], ang = Math.atan2(h.dy, h.dx), hw = s.width / 2;
  if (al > 0.003) {
  ctx.save(); ctx.translate(s.x + h.dx * hw * 0.5, s.y + h.dy * hw * 0.5); ctx.rotate(ang);
  ctx.globalAlpha = al * 0.75;
  ctx.beginPath(); ctx.ellipse(0, 0, hw * 1.55, hw * 1.12, 0, 0, Math.PI * 2); ctx.fill();
  if (cfg.eyes) {
    ctx.globalCompositeOperation = 'destination-out'; ctx.globalAlpha = 0.85;
    const r = Math.max(0.6, hw * 0.2);
    ctx.beginPath(); ctx.arc(hw * 0.45, -hw * 0.55, r, 0, Math.PI * 2); ctx.arc(hw * 0.45, hw * 0.55, r, 0, Math.PI * 2); ctx.fill();
    ctx.globalCompositeOperation = 'source-over';
  }
  if (cfg.tongue && s.tongue > 0) {
    const out = Math.sin(Math.min(1, s.tongue) * Math.PI) * hw * 2.6, x0 = hw * 1.5;
    // The tongue is thin, so it is drawn well above the body's faintness or it disappears.
    ctx.globalAlpha = Math.min(1, al * 2.2 + 0.15 * visAt(st, 0)); ctx.lineWidth = Math.max(0.8, hw * 0.2); ctx.lineCap = 'round';
    ctx.beginPath(); ctx.moveTo(x0, 0); ctx.lineTo(x0 + out * 0.7, 0);
    ctx.moveTo(x0 + out * 0.7, 0); ctx.lineTo(x0 + out, -out * 0.22);
    ctx.moveTo(x0 + out * 0.7, 0); ctx.lineTo(x0 + out, out * 0.22); ctx.stroke();
  }
  ctx.restore();
  }
  if (cfg.pattern) {
    // Bands along the back: slightly denser patches, so the body reads as scaled.
    // Each band sits at an exact distance behind the nose, found between two spine points.
    // Snapped to the nearest route point they hopped back and forth as the snake crept along,
    // which showed most at slow speeds.
    let next = s.width * 1.6;
    let run = 0;
    const gap = s.width * 1.7;
    for (let i = 1; i < mid.length; i++) {
      const a = mid[i - 1], b = mid[i], seg = Math.hypot(b.x - a.x, b.y - a.y);
      while (seg > 0 && run + seg >= next) {
        const f = (next - run) / seg, t = a.t + (b.t - a.t) * f;
        next += gap;
        if (t > 0.9) break;
        ctx.globalAlpha = base * visAt(st, t) * 0.55;
        if (ctx.globalAlpha <= 0.003) continue;
        const hw = a.hw + (b.hw - a.hw) * f;
        ctx.save(); ctx.translate(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f);
        ctx.rotate(Math.atan2(a.dy + (b.dy - a.dy) * f, a.dx + (b.dx - a.dx) * f));
        ctx.beginPath(); ctx.ellipse(0, 0, hw * 0.55, hw * 0.8, 0, 0, Math.PI * 2); ctx.fill();
        ctx.restore();
      }
      run += seg;
    }
  }
  ctx.globalAlpha = 1;
}

function resize() {
  if (!canvas) return;
  W = window.innerWidth; H = window.innerHeight;
  const r = dpr();
  canvas.width = Math.round(W * r); canvas.height = Math.round(H * r);
  ctx.setTransform(r, 0, 0, r, 0, 0);
  snakes = []; firstFill = true; nextTry = 0;   // routes were planned for the old size
}

function gone(s) {
  return s.age > lifeOf() || s.hi >= s.path.length - 1;
}

function frame(now) {
  raf = 0;
  if (!canvas || !canvas.isConnected) return;
  if (document.hidden) { last = 0; raf = requestAnimationFrame(frame); return; }
  if (last && now - last < 15) { raf = requestAnimationFrame(frame); return; }  // 60 frames a second (never more, even on a faster screen)
  const k = last ? Math.min((now - last) / (1000 / 60), 4) : 1;
  last = now;
  const still = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  if (snakes.length > cfg.count) snakes.length = cfg.count;
  if (!still) snakes = snakes.filter((sn) => !gone(sn));
  if (snakes.length < cfg.count && now >= nextTry) {
    // A few per frame at most; when there is no clear route, look again in a moment.
    for (let n = 0; n < 2 && snakes.length < cfg.count; n++) {
      const fresh = makeSnake(firstFill && snakes.length < cfg.count / 2);
      if (!fresh) { nextTry = now + 120; break; }
      snakes.push(fresh);
    }
    if (snakes.length >= cfg.count) firstFill = false;
  }
  ctx.clearRect(0, 0, W, H);
  const color = themeColor();
  for (let i = 0; i < snakes.length; i++) {
    if (!still) step(snakes[i], k);
    else if (snakes[i].age < cfg.fade) snakes[i].age = cfg.fade;   // reduced motion: shown, not moving
    drawSnake(snakes[i], color);
  }
  raf = requestAnimationFrame(frame);
}

function start() {
  if (canvas && canvas.isConnected) return;
  canvas = document.createElement('canvas');
  canvas.id = 'ls-snakes-canvas';
  canvas.setAttribute('aria-hidden', 'true');
  canvas.style.cssText = 'position:fixed;top:0;left:0;width:100%;height:100%;pointer-events:none;z-index:0;';
  document.body.prepend(canvas);
  ctx = canvas.getContext('2d');
  resize();
  snakes = []; firstFill = true; nextTry = 0;
  last = 0;
  window.addEventListener('resize', resize);
  raf = requestAnimationFrame(frame);
}

function stop() {
  if (raf) cancelAnimationFrame(raf);
  raf = 0;
  window.removeEventListener('resize', resize);
  if (canvas) canvas.remove();
  canvas = null; ctx = null; snakes = [];
}

const snakesWanted = () => !!cfg.on || document.body.classList.contains('bg-pattern-snakes');

export function applySnakes() {
  // In Medusa the snakes are one of the theme's backgrounds (Theme > Customize > Background),
  // which marks the page with bg-pattern-snakes. Demi Lab has no theme window and is told "on".
  const on = snakesWanted();
  document.body.classList.toggle('ls-snakes-on', on);
  document.body.classList.toggle('ls-snakes-no-leaves', on && !!cfg.hideLeaves);
  if (on) start(); else stop();
}

export function setSnakeSetting(name, value, { rebuild = false } = {}) {
  cfg[name] = value; save();
  if (rebuild && canvas) { snakes = []; firstFill = true; nextTry = 0; }
  applySnakes();
}

// Demi Lab shows the same snakes as Medusa: it is handed Medusa's settings and never saves them.
export function useSnakeSettings(next) {
  const fresh = { ...SNAKE_DEFAULTS, ...(next || {}) };
  if (JSON.stringify(fresh) === JSON.stringify(cfg)) return;
  cfg = fresh;
  if (canvas) { snakes = []; firstFill = true; nextTry = 0; }
  applySnakes();
}

export function resetSnakes() {
  const on = cfg.on;
  cfg = { ...SNAKE_DEFAULTS, on }; save();
  if (canvas) { snakes = []; firstFill = true; nextTry = 0; }
  applySnakes();
}

// ---------------------------------------------------------------- settings window
// Drag the window by its title bar, like the other windows. It stays inside the app window and
// opens where it was left.
const POS_KEY = 'ls-snakes-panel-pos';
function makeMovable(box, handle) {
  const put = (x, y) => {
    const r = box.getBoundingClientRect();
    x = Math.max(4, Math.min(window.innerWidth - r.width - 4, x));
    y = Math.max(4, Math.min(window.innerHeight - 40, y));
    box.style.left = x + 'px'; box.style.top = y + 'px'; box.style.right = 'auto';
    return [x, y];
  };
  try { const p = JSON.parse(localStorage.getItem(POS_KEY) || 'null'); if (p) put(p[0], p[1]); } catch (_) {}
  handle.addEventListener('pointerdown', (e) => {
    if (e.button !== 0 || e.target.closest('button, input, select')) return;
    const r = box.getBoundingClientRect(), dx = e.clientX - r.left, dy = e.clientY - r.top;
    let pos = null;
    const move = (ev) => { pos = put(ev.clientX - dx, ev.clientY - dy); };
    const up = () => {
      window.removeEventListener('pointermove', move); window.removeEventListener('pointerup', up);
      if (pos) { try { localStorage.setItem(POS_KEY, JSON.stringify(pos)); } catch (_) {} }
    };
    window.addEventListener('pointermove', move); window.addEventListener('pointerup', up);
    e.preventDefault();
  });
}

const SLIDERS = [
  ['count', 'How many', 1, 40, 1, '', true],
  ['size', 'Thickness', 30, 400, 5, '%', true],
  ['length', 'Length', 30, 400, 5, '%', true],
  ['speed', 'Speed', 10, 400, 5, '%', true],
  ['wiggle', 'Wiggle width', 0, 250, 5, '%', true],
  ['tightness', 'Wiggle tightness', 30, 300, 5, '%', true],
  ['turning', 'Wandering', 0, 400, 10, '%', true],
  ['opacity', 'Visibility', 5, 80, 1, '%', false],
  ['fade', 'Fade in / out', 0.5, 15, 0.5, ' s', true],
  ['stay', 'Time on screen', 2, 90, 1, ' s', true],
  ['gap', 'Pause before the next one', 0, 30, 0.5, ' s', false],
  ['flick', 'Tongue flick every', 0.5, 30, 0.5, ' s', false],
];
const TOGGLES = [
  ['edges', 'Come in from the window edges (off: appear anywhere)'],
  ['tongue', 'Flicking tongue'],
  ['eyes', 'Eyes'],
  ['pattern', 'Bands along the back'],
];

export function openSnakeSettings() {
  let box = document.getElementById('ls-snakes-panel');
  if (box) { box.remove(); }
  box = document.createElement('div');
  box.id = 'ls-snakes-panel';
  box.setAttribute('role', 'dialog');
  box.setAttribute('aria-label', 'Snakes background settings');
  const row = (label, inner) => `<label class="ls-sn-row"><span class="ls-sn-label">${label}</span>${inner}</label>`;
  box.innerHTML = `
    <div class="ls-sn-head"><strong>Snake settings</strong>
      <button type="button" class="ls-sn-close" aria-label="Close">&times;</button></div>
    <div class="ls-sn-body">
      ${TOGGLES.map(([k, l]) => `<label class="ls-sn-check"><input type="checkbox" data-k="${k}"> <span>${l}</span></label>`).join('')}
      ${SLIDERS.map(([k, l, mn, mx, st]) => row(l, `<input type="range" data-k="${k}" min="${mn}" max="${mx}" step="${st}"><output data-o="${k}"></output>`)).join('')}
      ${row('Fades in', `<select data-k="fadeIn"><option value="whole">Whole body at once</option><option value="head">Head first</option><option value="tail">Tail first</option></select>`)}
      ${row('Fades out', `<select data-k="fadeOut"><option value="whole">Whole body at once</option><option value="head">Head first</option><option value="tail">Tail first</option></select>`)}
      ${row('Colour', `<select data-k="colorMode"><option value="theme">Match the theme</option><option value="custom">My own colour</option></select><input type="color" data-k="color">`)}
      <div class="ls-sn-foot"><button type="button" class="ls-sn-reset">Reset to defaults</button>
        <span class="ls-sn-note">Changes show straight away and are remembered on this device.</span></div>
    </div>`;
  document.body.appendChild(box);
  makeMovable(box, box.querySelector('.ls-sn-head'));
  const fill = () => {
    box.querySelectorAll('[data-k]').forEach((el) => {
      const k = el.dataset.k;
      if (el.type === 'checkbox') el.checked = !!cfg[k]; else el.value = cfg[k];
    });
    SLIDERS.forEach(([k, , , , , unit]) => { const o = box.querySelector(`[data-o="${k}"]`); if (o) o.textContent = cfg[k] + unit; });
    box.querySelector('[data-k="color"]').style.visibility = cfg.colorMode === 'custom' ? 'visible' : 'hidden';
  };
  fill();
  box.addEventListener('input', (e) => {
    const el = e.target.closest('[data-k]'); if (!el) return;
    const k = el.dataset.k;
    const v = el.type === 'checkbox' ? el.checked : (el.type === 'range' ? parseFloat(el.value) : el.value);
    const rebuild = (SLIDERS.find((s) => s[0] === k) || [])[6] || k === 'edges';
    setSnakeSetting(k, v, { rebuild });
    fill();
  });
  box.querySelector('.ls-sn-reset').addEventListener('click', () => { resetSnakes(); fill(); });
  const close = () => { box.remove(); document.removeEventListener('keydown', onKey, true); };
  const onKey = (e) => { if (e.key === 'Escape') { e.stopPropagation(); close(); } };
  box.querySelector('.ls-sn-close').addEventListener('click', close);
  document.addEventListener('keydown', onKey, true);
}

// For tests: the live snakes and the helpers that place them.
export function _snakeDebug() { return { snakes, W, H, headIndex, lifeOf, alphaOf }; }

applySnakes();
// Follow the theme: picking or leaving the Snakes background switches them at once.
new MutationObserver(() => {
  if (snakesWanted() !== document.body.classList.contains('ls-snakes-on')) applySnakes();
}).observe(document.body, { attributes: true, attributeFilter: ['class'] });
