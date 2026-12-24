// Medusa AI Studio: experimental "Snakes" background.
//
// Soft, see-through snakes that fade in, slither across the window and fade out again. Drawn in
// the same style as the falling leaves (flat shapes in the theme's effect colour at low opacity)
// on their own canvas behind the app. Everything is adjustable from Settings > Snakes, and the
// choices are kept in this browser only (localStorage), like the theme.

const KEY = 'ls-snakes-v1';
export const SNAKE_DEFAULTS = {
  on: false,
  hideLeaves: true,   // take the leaves away while the snakes are on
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
  colorMode: 'theme', // 'theme' | 'custom'
  color: '#7cb871',
  tongue: true,
  eyes: true,
  pattern: true,      // lighter bands along the back
  edges: true,        // true: come in from the window edges; false: appear anywhere
};

let cfg = load();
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

function makeSnake(startVisible) {
  const len = rnd(110, 210) * cfg.length / 100;          // body length in px
  const width = rnd(5, 9) * cfg.size / 100;              // widest part of the body in px
  let x, y, heading;
  if (cfg.edges && !startVisible) {
    const side = Math.floor(Math.random() * 4), m = len * 0.4;
    if (side === 0) { x = -m; y = rnd(0, H); heading = rnd(-0.6, 0.6); }
    else if (side === 1) { x = W + m; y = rnd(0, H); heading = Math.PI + rnd(-0.6, 0.6); }
    else if (side === 2) { x = rnd(0, W); y = -m; heading = Math.PI / 2 + rnd(-0.6, 0.6); }
    else { x = rnd(0, W); y = H + m; heading = -Math.PI / 2 + rnd(-0.6, 0.6); }
  } else { x = rnd(0, W); y = rnd(0, H); heading = rnd(0, Math.PI * 2); }
  const s = {
    x, y, heading, len, width,
    speed: rnd(0.55, 1.1),                 // px per design frame (60 fps), before the speed setting
    phase: rnd(0, Math.PI * 2),            // where in the S-curve the head is
    turn: 0, turnTarget: 0, turnTimer: 0,  // slow wandering
    age: startVisible ? rnd(0, cfg.fade + cfg.stay) : -rnd(0, cfg.gap),
    trail: [],                             // past head positions, newest first
    tongue: 0, tongueTimer: rnd(60, 400),
  };
  // Lay the body out behind the head so a new snake is whole from its first frame.
  const step = 3, n = Math.ceil(len / step) + 2;
  let px = x, py = y, ph = s.phase;
  for (let i = 0; i < n; i++) {
    s.trail.push({ x: px, y: py });
    ph -= step * 0.055 * cfg.tightness / 100;
    const a = heading + Math.sin(ph) * 0.55 * cfg.wiggle / 100;
    px -= Math.cos(a) * step; py -= Math.sin(a) * step;
  }
  return s;
}

function alphaOf(s) {
  const f = Math.max(0.05, cfg.fade), a = s.age;
  if (a < 0) return 0;
  if (a < f) return a / f;
  if (a < f + cfg.stay) return 1;
  return Math.max(0, 1 - (a - f - cfg.stay) / f);
}

function step(s, k) {
  const dt = k / 60;
  s.age += dt;
  if (s.age < 0) return;
  // Wander: pick a new gentle turn every so often and ease toward it.
  s.turnTimer -= k;
  if (s.turnTimer <= 0) { s.turnTarget = rnd(-0.012, 0.012) * cfg.turning / 100; s.turnTimer = rnd(60, 240); }
  s.turn += (s.turnTarget - s.turn) * 0.02 * k;
  s.heading += s.turn * k;
  const v = s.speed * cfg.speed / 100 * k;
  s.phase += v * 0.055 * cfg.tightness / 100;
  const a = s.heading + Math.sin(s.phase) * 0.55 * cfg.wiggle / 100;
  s.x += Math.cos(a) * v; s.y += Math.sin(a) * v;
  const head = s.trail[0];
  if (!head || Math.hypot(s.x - head.x, s.y - head.y) >= 3) {
    s.trail.unshift({ x: s.x, y: s.y });
    const keep = Math.ceil(s.len / 3) + 3;
    if (s.trail.length > keep) s.trail.length = keep;
  }
  s.tongueTimer -= k;
  if (s.tongueTimer <= 0) { s.tongue = 1; s.tongueTimer = rnd(160, 520); }
  if (s.tongue > 0) s.tongue = Math.max(0, s.tongue - 0.035 * k);
}

// Body half-width at t (0 = nose, 1 = tail tip): a small neck, a full middle, a long taper.
function halfWidth(s, t) {
  const w = s.width / 2;
  if (t < 0.06) return w * (0.75 + 0.25 * (t / 0.06));
  return w * Math.pow(Math.max(0, 1 - (t - 0.06) / 0.94), 0.75);
}

function drawSnake(s, color) {
  const al = alphaOf(s) * cfg.opacity / 100;
  if (al <= 0.003) return;
  const pts = [{ x: s.x, y: s.y }, ...s.trail];
  if (pts.length < 4) return;
  // Walk the spine and build the outline (left side out, right side back).
  const left = [], right = [], mid = [];
  let dist = 0;
  for (let i = 0; i < pts.length; i++) {
    const p = pts[i], q = pts[Math.min(i + 1, pts.length - 1)], o = pts[Math.max(i - 1, 0)];
    let dx = o.x - q.x, dy = o.y - q.y; const d = Math.hypot(dx, dy) || 1; dx /= d; dy /= d;
    if (i > 0) dist += Math.hypot(p.x - pts[i - 1].x, p.y - pts[i - 1].y);
    const t = Math.min(1, dist / s.len), hw = halfWidth(s, t);
    left.push({ x: p.x - dy * hw, y: p.y + dx * hw }); right.push({ x: p.x + dy * hw, y: p.y - dx * hw });
    mid.push({ x: p.x, y: p.y, t, dx, dy, hw });
    if (t >= 1) break;
  }
  ctx.fillStyle = color; ctx.strokeStyle = color;
  ctx.globalAlpha = al;
  ctx.beginPath();
  ctx.moveTo(left[0].x, left[0].y);
  for (let i = 1; i < left.length; i++) ctx.lineTo(left[i].x, left[i].y);
  for (let i = right.length - 1; i >= 0; i--) ctx.lineTo(right[i].x, right[i].y);
  ctx.closePath(); ctx.fill();
  // Head: a second soft shape over the neck, like the leaves' two overlapping halves.
  const h = mid[0], ang = Math.atan2(h.dy, h.dx), hw = s.width / 2;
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
    ctx.globalAlpha = al * 0.9; ctx.lineWidth = Math.max(0.6, hw * 0.16); ctx.lineCap = 'round';
    ctx.beginPath(); ctx.moveTo(x0, 0); ctx.lineTo(x0 + out * 0.7, 0);
    ctx.moveTo(x0 + out * 0.7, 0); ctx.lineTo(x0 + out, -out * 0.22);
    ctx.moveTo(x0 + out * 0.7, 0); ctx.lineTo(x0 + out, out * 0.22); ctx.stroke();
  }
  ctx.restore();
  if (cfg.pattern) {
    // Bands along the back: slightly denser patches, so the body reads as scaled.
    ctx.globalAlpha = al * 0.55;
    let next = s.width * 1.6;
    let run = 0;
    for (let i = 1; i < mid.length; i++) {
      run += Math.hypot(mid[i].x - mid[i - 1].x, mid[i].y - mid[i - 1].y);
      if (run < next || mid[i].t > 0.9) continue;
      next = run + s.width * 1.7;
      const m = mid[i];
      ctx.save(); ctx.translate(m.x, m.y); ctx.rotate(Math.atan2(m.dy, m.dx));
      ctx.beginPath(); ctx.ellipse(0, 0, m.hw * 0.55, m.hw * 0.8, 0, 0, Math.PI * 2); ctx.fill();
      ctx.restore();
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
}

function gone(s) {
  if (s.age > cfg.fade * 2 + cfg.stay) return true;
  const m = s.len + 60;
  return s.age > cfg.fade && (s.x < -m || s.x > W + m || s.y < -m || s.y > H + m);
}

function frame(now) {
  raf = 0;
  if (!canvas || !canvas.isConnected) return;
  if (document.hidden) { last = 0; raf = requestAnimationFrame(frame); return; }
  if (last && now - last < 31) { raf = requestAnimationFrame(frame); return; }  // about 30 frames a second
  const k = last ? Math.min((now - last) / (1000 / 60), 4) : 1;
  last = now;
  const still = typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;
  while (snakes.length < cfg.count) snakes.push(makeSnake(snakes.length < cfg.count / 2 && !last));
  if (snakes.length > cfg.count) snakes.length = cfg.count;
  ctx.clearRect(0, 0, W, H);
  const color = themeColor();
  for (let i = 0; i < snakes.length; i++) {
    if (!still) step(snakes[i], k);
    else if (snakes[i].age < cfg.fade) snakes[i].age = cfg.fade;   // reduced motion: shown, not moving
    if (!still && gone(snakes[i])) snakes[i] = makeSnake(false);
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
  snakes = [];
  for (let i = 0; i < cfg.count; i++) snakes.push(makeSnake(i % 2 === 0));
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

export function applySnakes() {
  document.body.classList.toggle('ls-snakes-on', !!cfg.on);
  document.body.classList.toggle('ls-snakes-no-leaves', !!(cfg.on && cfg.hideLeaves));
  if (cfg.on) start(); else stop();
}

export function setSnakeSetting(name, value, { rebuild = false } = {}) {
  cfg[name] = value; save();
  if (rebuild && canvas) snakes = [];
  applySnakes();
}

export function resetSnakes() {
  const on = cfg.on;
  cfg = { ...SNAKE_DEFAULTS, on }; save();
  if (canvas) snakes = [];
  applySnakes();
}

// ---------------------------------------------------------------- settings window
const SLIDERS = [
  ['count', 'How many', 1, 40, 1, '', true],
  ['size', 'Thickness', 30, 400, 5, '%', true],
  ['length', 'Length', 30, 400, 5, '%', true],
  ['speed', 'Speed', 10, 400, 5, '%', false],
  ['wiggle', 'Wiggle width', 0, 250, 5, '%', false],
  ['tightness', 'Wiggle tightness', 30, 300, 5, '%', false],
  ['turning', 'Wandering', 0, 400, 10, '%', false],
  ['opacity', 'Visibility', 5, 80, 1, '%', false],
  ['fade', 'Fade in / out', 0.5, 15, 0.5, ' s', false],
  ['stay', 'Time on screen', 2, 90, 1, ' s', false],
  ['gap', 'Pause before the next one', 0, 30, 0.5, ' s', false],
];
const TOGGLES = [
  ['hideLeaves', 'Replace the leaves (turn off to have both)'],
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
    <div class="ls-sn-head"><strong>Snakes background</strong><span class="ls-sn-tag">experimental</span>
      <button type="button" class="ls-sn-close" aria-label="Close">&times;</button></div>
    <div class="ls-sn-body">
      <label class="ls-sn-check ls-sn-main"><input type="checkbox" data-k="on"> <span>Show snakes</span></label>
      ${TOGGLES.map(([k, l]) => `<label class="ls-sn-check"><input type="checkbox" data-k="${k}"> <span>${l}</span></label>`).join('')}
      ${SLIDERS.map(([k, l, mn, mx, st]) => row(l, `<input type="range" data-k="${k}" min="${mn}" max="${mx}" step="${st}"><output data-o="${k}"></output>`)).join('')}
      ${row('Colour', `<select data-k="colorMode"><option value="theme">Match the theme</option><option value="custom">My own colour</option></select><input type="color" data-k="color">`)}
      <div class="ls-sn-foot"><button type="button" class="ls-sn-reset">Reset to defaults</button>
        <span class="ls-sn-note">Changes show straight away and are remembered on this device.</span></div>
    </div>`;
  document.body.appendChild(box);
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

applySnakes();
