// Viper Vision inside Medusa: Viper Vision's photo editing tools, laid out for a desktop window
// and drawn with Medusa's own theme (colours, font, borders).
//
// The screen opens on one Add button. It takes a single picture, and only a picture. The picture
// is sent to Medusa on this PC, which holds it in memory while it is edited (it is not written to
// disk, and the file that was opened is never changed). This screen shows Medusa's previews and
// draws what sits on top of them: the crop frame, brush strokes, text and layers. Saving
// downloads a new file.
//
// The AI tools run in Medusa too, in a helper of their own with no network. Their models are
// downloaded only from this screen's download buttons.
// A phone or tablet: the picture comes from that device, not from the PC.
const ON_TOUCH = !!(window.matchMedia && window.matchMedia('(pointer: coarse)').matches);
const $ = (html) => { const t = document.createElement('template'); t.innerHTML = html.trim(); return t.content.firstChild; };
const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[c]));

// ---- icons: plain line drawings, 24 units, round caps ---------------------------------------
const P = {
  back: 'M15 5l-7 7 7 7', close: 'M6 6l12 12M18 6L6 18', check: 'M5 12.5l4.5 4.5L19 7.5', more: 'M12 5.5v.01M12 12v.01M12 18.5v.01',
  search: 'M11 4a7 7 0 1 0 0 14 7 7 0 0 0 0-14zM20 20l-4-4', plus: 'M12 5v14M5 12h14', sort: 'M4 7h13M4 12h9M4 17h5M18 9v9m0 0l-3-3m3 3l3-3',
  gear: 'M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6zM12 2.5v3M12 18.5v3M2.5 12h3M18.5 12h3M5.3 5.3l2.1 2.1M16.6 16.6l2.1 2.1M5.3 18.7l2.1-2.1M16.6 7.4l2.1-2.1',
  grid: 'M4 4h7v7H4zM13 4h7v7h-7zM4 13h7v7H4zM13 13h7v7h-7z', albums: 'M3 7h7l2 2h9v10H3zM3 7V5h6l2 2',
  undo: 'M9 7L4 12l5 5M4 12h10a5 5 0 0 1 0 10h-2', redo: 'M15 7l5 5-5 5M20 12H10a5 5 0 0 0 0 10h2',
  star: 'M12 3.5l2.6 5.4 5.9.8-4.3 4.1 1 5.8L12 16.9 6.8 19.6l1-5.8-4.3-4.1 5.9-.8z', pencil: 'M4 20l1-4L16.5 4.5l3 3L8 19zM14.5 6.5l3 3',
  share: 'M12 15V4m0 0L8 8m4-4l4 4M5 13v6h14v-6', trash: 'M5 7h14M10 7V4h4v3M7 7l1 13h8l1-13', info: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 11v6M12 7.5v.01',
  rotate: 'M19 12a7 7 0 1 1-2.2-5.1M19 4v4h-4', rotateL: 'M5 12a7 7 0 1 0 2.2-5.1M5 4v4h4', hide: 'M3 3l18 18M10.6 6.2A9.6 9.6 0 0 1 21 12a11 11 0 0 1-2.6 3.3M6.2 7.6A11 11 0 0 0 3 12a9.6 9.6 0 0 0 12.2 5.5',
  lock: 'M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3', pin: 'M9 4h6l-1 6 3 3H7l3-3zM12 13v7', play: 'M8 5l11 7-11 7z',
  spark: 'M12 3l1.8 5.2L19 10l-5.2 1.8L12 17l-1.8-5.2L5 10l5.2-1.8zM18.5 15.5l.7 2 2 .7-2 .7-.7 2-.7-2-2-.7 2-.7z',
  crop: 'M7 3v14h14M3 7h14v14', sun: 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM12 2.5v2.5M12 19v2.5M2.5 12H5M19 12h2.5M5.2 5.2L7 7M17 17l1.8 1.8M5.2 18.8L7 17M17 7l1.8-1.8',
  pen: 'M4 20c3-1 4-4 6-6l6-6a2.1 2.1 0 0 0-3-3l-6 6c-2 2-2 5-3 9zM13 7l3 3',
  exposure: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM5.6 18.4L18.4 5.6M7.5 9h3M9 7.5v3M14 15.5h3', contrast: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM12 3v18M12 7l5 0M12 11h8M12 15h7.6',
  highlights: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM8 9l8 0M7 12h10', shadows: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM7 12h10M8 15h8M10 18h4',
  drop: 'M12 3.5c3.5 4 6 7 6 10a6 6 0 0 1-12 0c0-3 2.5-6 6-10z', thermo: 'M10 14V5a2 2 0 0 1 4 0v9a4 4 0 1 1-4 0zM12 9v6', palette: 'M12 3a9 9 0 1 0 0 18c1.5 0 2-1 1.5-2.2-.6-1.5.3-2.8 2-2.8H18a3 3 0 0 0 3-3c0-5.5-4-10-9-10zM7.5 12v.01M9.5 8v.01M14 7v.01',
  triangle: 'M12 4l9 16H3z', vignette: 'M3 5h18v14H3zM12 8.5c3 0 5 1.6 5 3.5s-2 3.5-5 3.5-5-1.6-5-3.5 2-3.5 5-3.5z',
  flip: 'M12 3v18M9 7L4 12l5 5zM15 7l5 5-5 5z', reset: 'M4 12a8 8 0 1 0 2.4-5.7M4 4v5h5', sliders: 'M4 7h10M18 7h2M4 17h4M12 17h8M14 5v4M8 15v4',
  person: 'M12 4a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM4 21c0-4 3.5-6 8-6s8 2 8 6', scissors: 'M6 5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM6 14a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5zM8 9l12 9M8 15L20 6',
  eraser: 'M4 16l9-9 6 6-6 6H8zM9 11l6 6M13 20h7', blur: 'M12 8a4 4 0 1 0 0 8 4 4 0 0 0 0-8zM12 3v.01M12 21v.01M3 12v.01M21 12v.01M5.6 5.6v.01M18.4 18.4v.01M5.6 18.4v.01M18.4 5.6v.01',
  tap: 'M9 11V5.5a1.5 1.5 0 0 1 3 0V11l5 1.2a2 2 0 0 1 1.5 2.3L17.5 20h-7L6 14.5a1.5 1.5 0 0 1 2.300-1.900z', text: 'M5 6V4h14v2M12 4v16M9 20h6',
  face: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM9 10v.01M15 10v.01M8.5 14.5c2 2 5 2 7 0', eye: 'M2.5 12s3.5-6.500 9.500-6.500S21.500 12 21.500 12s-3.500 6.500-9.500 6.500S2.500 12 2.500 12zM12 9.500a2.500 2.500 0 1 0 0 5 2.500 2.500 0 0 0 0-5z',
  grain: 'M6 6v.01M12 6v.01M18 6v.01M6 12v.01M12 12v.01M18 12v.01M6 18v.01M12 18v.01M18 18v.01', focus: 'M4 8V4h4M16 4h4v4M20 16v4h-4M8 20H4v-4M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6z',
  blocks: 'M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h6v6h-6z', moon: 'M20 14.500A8 8 0 1 1 9.500 4a6.500 6.500 0 0 0 10.500 10.500z', upscale: 'M4 20h7v-7H4zM13 4h7v7M20 4l-8 8',
  layers: 'M12 3l9 5-9 5-9-5zM3 13l9 5 9-5M3 17l9 5 9-5', image: 'M3 5h18v14H3zM3 16l5-5 4 4 3-3 6 6M15.500 9v.01', smile: 'M12 3a9 9 0 1 0 0 18 9 9 0 0 0 0-18zM9 10v.01M15 10v.01M8 14c2.500 3 5.500 3 8 0',
  shape: 'M4 4h9v9H4zM15 12a4.500 4.500 0 1 0 0 9 4.500 4.500 0 0 0 0-9z', line: 'M5 19L19 5', poly: 'M12 3l8 6-3 10H7L4 9z', neon: 'M5 19c4-9 10-9 14 0M5 15c4-7 10-7 14 0',
  marker: 'M6 20l2-6L17 5l3 3-9 9zM5 21h6', speed: 'M4 16a8 8 0 1 1 16 0M12 16l4-5', steady: 'M4 12c2-4 4-4 6 0s4 4 6 0 2-2 4-2M4 18h16', sound: 'M4 10v4h4l5 4V6L8 10zM16.500 9a4 4 0 0 1 0 6M19 6.500a8 8 0 0 1 0 11',
  mute: 'M4 10v4h4l5 4V6L8 10zM17 9.500l4 5M21 9.500l-4 5', heart: 'M12 20s-7-4.500-7-10a4 4 0 0 1 7-2.500A4 4 0 0 1 19 10c0 5.500-7 10-7 10z', prev: 'M7 5v14M19 5l-9 7 9 7z', next: 'M17 5v14M5 5l9 7-9 7z',
  minus: 'M5 12h14', up: 'M6 14l6-6 6 6', down: 'M6 10l6 6 6-6', flipV: 'M3 12h18M7 9l5-5 5 5zM7 15l5 5 5-5z',
  dropper: 'M14 4l6 6-3 1-8 8H5v-4l8-8zM13 7l4 4',
  eye: 'M2 12s3.6-6.5 10-6.5S22 12 22 12s-3.6 6.5-10 6.5S2 12 2 12zM12 9.2a2.8 2.8 0 1 0 0 5.6 2.8 2.8 0 0 0 0-5.6z',
  target: 'M12 4a8 8 0 1 0 0 16 8 8 0 0 0 0-16zM12 2v5M12 17v5M2 12h5M17 12h5', send: 'M4 12l16-8-6 16-3-7z', stop: 'M7 7h10v10H7z',
};
const ico = (name, size = 20) => `<svg class="vv-ico" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${P[name] || P.info}"/></svg>`;

// ---- talking to Medusa ------------------------------------------------------------------------------
const API = '/lo/api/viper';
const HDR = { 'X-LocalStudio': '1' };
async function problem(r) {
  let m = '';
  try { const j = await r.json(); m = typeof j.detail === 'string' ? j.detail : ''; } catch { /* not JSON */ }
  const e = new Error(m || 'That did not work. Try again.');
  e.status = r.status;
  return e;
}
async function send(path, body, files) {
  let init;
  if (files) {
    const form = new FormData();
    form.append('json', JSON.stringify(body));
    Object.entries(files).forEach(([k, b]) => form.append(k, b, k + '.png'));
    init = { method: 'POST', headers: HDR, body: form };
  } else {
    init = { method: 'POST', headers: { ...HDR, 'Content-Type': 'application/json' }, body: JSON.stringify(body || {}) };
  }
  let r;
  try { r = await fetch(API + path, init); } catch { throw new Error('Medusa did not answer. Is it still open on the PC?'); }
  if (!r.ok) throw await problem(r);
  return r;
}
const sendJson = async (path, body, files) => (await send(path, body, files)).json();
async function getJson(path) {
  let r;
  try { r = await fetch(API + path, { headers: HDR }); } catch { throw new Error('Medusa did not answer. Is it still open on the PC?'); }
  if (!r.ok) throw await problem(r);
  return r.json();
}

// ---- the tools, in the phone app's own order ---------------------------------------------------------
const TYPES = ['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/bmp'];
const ADJUST = [['Brightness', 'sun'], ['Exposure', 'exposure'], ['Contrast', 'contrast'], ['Highlights', 'highlights'], ['Shadows', 'shadows'],
  ['Saturation', 'drop'], ['Warmth', 'thermo'], ['Tint', 'palette'], ['Sharpness', 'triangle'], ['Vignette', 'vignette']];
const TABS = [['ai', 'AI tools', 'spark'], ['crop', 'Rotate and crop', 'crop'], ['adjust', 'Adjust', 'sun'], ['draw', 'Draw and decorate', 'pen']];
const CROP_CHIPS = [['Free', 0], ['Original', -1], ['1:1', 1], ['4:3', 4 / 3], ['3:4', 3 / 4], ['16:9', 16 / 9], ['9:16', 9 / 16]];
const AI_TOOLS = [
  ['bg', 'Auto background remover', 'person'], ['cutout', 'Manual background remover', 'scissors'],
  ['blemish', 'Blemish remover', 'eraser'], ['portrait', 'Portrait blur', 'blur'],
  ['selective', 'Selective adjust', 'tap'], ['removetext', 'Remove text', 'text'],
  ['relight', 'Relight', 'sun'], ['face', 'Face retouch', 'face'], ['redeye', 'Red eye', 'eye'],
  ['faces', 'Restore faces', 'smile'], ['denoise', 'Denoise', 'grain'], ['deblur', 'Deblur', 'focus'],
  ['jpeg', 'JPEG cleanup', 'blocks'], ['lowlight', 'Low light', 'moon'], ['exposure', 'Fix exposure', 'exposure'],
  ['upscale', 'AI upscale', 'upscale'],
];
const STUDIO = ['cutout', 'blemish', 'portrait', 'selective', 'removetext', 'relight', 'face'];
const HINTS = {
  cutout: 'Roughly paint over what to keep. The AI finds its exact edge.',
  blemish: 'Paint over what should go, then Erase. Auto Borders tightens the paint to the real edges first.',
  portrait: "Click the picture to choose what's in focus.",
  selective: 'Click something in the picture to select it. Click it again to let it go.',
  removetext: 'Click on text in the picture to mark it. Click it again to keep it.',
  relight: 'Click the picture to move the light.',
  face: 'Every face in the picture is retouched.',
};
// [key, label, lowest, default]. Highest is always 100.
const DIALS = {
  portrait: [['strength', 'Blur', 0, 50], ['focus_depth', 'Focus', 0, 50], ['depth_of_field', 'Depth', 0, 15], ['highlights', 'Bokeh', 0, 50], ['angle', 'Angle', 0, 0]],
  relight: [['strength', 'Light', 0, 0], ['face_shadow', 'Face shadow', 0, 0], ['remove', 'Remove light', 0, 70], ['size', 'Reach', 0, 50], ['darken', 'Darken', 0, 0], ['warmth', 'Warmth', -100, 0]],
  face: [['skin', 'Skin', 0, 0], ['eyes', 'Eyes', 0, 0], ['teeth', 'Teeth', 0, 0], ['lips', 'Lips', 0, 0], ['complexion', 'Complexion', -100, 0], ['beard', 'Facial hair', -100, 0]],
};
const DRAW_TOOLS = [['pen', 'Pen', 'pen'], ['marker', 'Highlighter', 'marker'], ['neon', 'Neon', 'neon'], ['line', 'Line', 'line'], ['poly', 'Polygon', 'poly'], ['eraser', 'Eraser', 'eraser']];
const LAYER_TOOLS = [['text', 'Text', 'text'], ['picture', 'Picture', 'image'], ['emoji', 'Emoji', 'smile'], ['shape', 'Shape', 'shape']];
const SHAPES = [['rect', 'Box'], ['oval', 'Oval'], ['triangle', 'Triangle'], ['star', 'Star'], ['line', 'Line'], ['arrow', 'Arrow']];
const FONTS = [['sans', 'Plain', 'system-ui, "Segoe UI", Arial, sans-serif'], ['serif', 'Serif', 'Georgia, "Times New Roman", serif'],
  ['mono', 'Typewriter', 'Consolas, "Courier New", monospace'], ['hand', 'Handwritten', '"Segoe Script", "Comic Sans MS", cursive'], ['impact', 'Poster', 'Impact, "Arial Black", sans-serif']];
const EMOJI = ['😀', '😂', '😍', '😎', '🥳', '😢', '😡', '👍', '👏', '🙏', '💪', '❤️', '🔥', '⭐', '✨', '🎉', '🎂', '🌹', '☀️', '🌙', '🐍', '🐶', '🐱', '⚽', '🎵', '📍', '✅', '❌', '💬', '👑'];
const COLOURS = ['#ffffff', '#000000', '#FF3B30', '#FF9500', '#FFCC00', '#34C759', '#007AFF', '#AF52DE', '#FF2D55'];

// ---- small pieces --------------------------------------------------------------------------------------
const iconBtn = (icon, label, attrs = '') => `<button type="button" class="vv-ibtn" title="${esc(label)}" aria-label="${esc(label)}" ${attrs}>${ico(icon)}</button>`;
const head = (t) => `<div class="vv-sec">${esc(t)}</div>`;
const toggle = (label, key, on) => `<button type="button" class="vv-line" data-act="switch" data-id="${key}"><span>${esc(label)}</span><span class="vv-switch${on ? ' vv-on' : ''}"></span></button>`;
const dial = (label, key, v, min = -100, icon = '', max = 100) => `<label class="vv-slide">${icon ? ico(icon, 18) : ''}<span class="vv-slide-n">${esc(label)}</span>
    <input type="range" min="${min}" max="${max}" value="${v}" data-k="${esc(key)}" aria-label="${esc(label)}"><output>${v}</output></label>`;
const chipRow = (list, on, act) => `<div class="vv-row">${list.map(([id, label]) => `<button type="button" class="vv-chip${id === on ? ' vv-on' : ''}" data-act="${act}" data-id="${esc(id)}">${esc(label)}</button>`).join('')}</div>`;
const tileRow = (list, on, act) => `<div class="vv-tiles">${list.map(([id, label, icon]) => `<button type="button" class="vv-tool${id === on ? ' vv-on' : ''}" data-act="${act}" data-id="${esc(id)}">${ico(icon, 22)}<span>${esc(label)}</span></button>`).join('')}</div>`;
const dots = (on, act) => `<div class="vv-row">${COLOURS.map((c) => `<button type="button" class="vv-dot${c.toLowerCase() === String(on).toLowerCase() ? ' vv-on' : ''}" style="background:${c}" data-act="${act}" data-id="${c}" aria-label="Colour ${c}"></button>`).join('')}<label class="vv-dot vv-dot-add" title="Any colour">+<input type="color" data-colour="${act}" value="${/^#[0-9a-f]{6}$/i.test(on) ? on : '#ff3b30'}"></label></div>`;
const mb = (n) => (n >= 1048576 ? Math.round(n / 1048576) + ' MB' : n >= 1024 ? Math.max(1, Math.round(n / 1024)) + ' KB' : n + ' B');
const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));
const dpr = () => Math.min(2, window.devicePixelRatio || 1);

// ---- the page and what it remembers --------------------------------------------------------------------
let page = null;
let picker = null;        // the picture to edit
let layerPicker = null;   // a picture to lay on top
let el = {};              // parts of the editor
let R = { x: 0, y: 0, w: 1, h: 1 };   // where the picture is on the stage, in stage pixels
let drag = null;
let keepAlive = 0;
const S = {};
function fresh() {
  Object.assign(S, {
    info: null, models: null, tab: 'adjust', tool: null, msg: '', busy: null, toast: '', compare: false,
    zoom: 1, pan: { x: 0, y: 0 }, viewMax: 0, space: false,
    vals: {}, adjustBusy: false, adjustAgain: false, shown: null,
    crop: { box: [0, 0, 1, 1], angle: 0, ratio: 'Free', free: false, quad: [[0, 0], [1, 0], [1, 1], [0, 1]], grid: true },
    draw: { mode: 'draw', tool: 'pen', colour: '#FF3B30', size: 20, opacity: 100, strokes: [], redo: [], poly: null },
    layers: [], sel: -1, snap: true, guides: [], pickEmoji: false,
    cands: null, cand: 0, st: null, choice: {},
  });
}
fresh();
const sid = () => S.info && S.info.sid;

// ---- Ask Demi: a small floating button and chat box ------------------------------------------------------
// The button can be dragged anywhere; where it was left is remembered on this device. Messages go to an
// ordinary chat with Demi, who edits the open picture through Medusa's picture tool.
const DEMI_POS = 'ls-viper-demi-pos';
const DEMI_LOGO = '/lo/static/brand/medusa-small.svg';
const DEMI_LOOK = 'ls-viper-demi-look';
const D = { open: false, chat: '', log: [], spot: null, pointing: false, busy: false, status: '', stop: null, fab: null, box: null, look: false };
try { D.look = localStorage.getItem(DEMI_LOOK) === '1'; } catch { /* private window */ }
function demiReset(forget) {
  if (D.stop) { try { D.stop.abort(); } catch { /* fine */ } }
  // The little chat belongs to one picture. It is removed with it, so the chat list is not filled with them.
  if (forget && D.chat) fetch('/api/session/' + encodeURIComponent(D.chat), { method: 'DELETE', headers: HDR }).catch(() => {});
  Object.assign(D, { chat: forget ? '' : D.chat, log: [], spot: null, pointing: false, busy: false, status: '', stop: null });
}
function demiPos() {
  let p = null;
  try { p = JSON.parse(localStorage.getItem(DEMI_POS) || 'null'); } catch { /* fine */ }
  if (!p || typeof p.x !== 'number' || typeof p.y !== 'number') p = { x: 0.5, y: 0.86 };
  return { x: clamp(p.x, 0, 1), y: clamp(p.y, 0, 1) };
}
function demiPlace() {
  if (!D.fab || !page) return;
  const W = page.clientWidth, H = page.clientHeight, size = D.fab.offsetWidth || 52, p = demiPos();
  const x = clamp(p.x * (W - size), 6, Math.max(6, W - size - 6)), y = clamp(p.y * (H - size), 6, Math.max(6, H - size - 6));
  Object.assign(D.fab.style, { left: x + 'px', top: y + 'px' });
  if (D.box && !D.box.hidden) {
    const bw = D.box.offsetWidth, bh = D.box.offsetHeight;
    // Beside the button where there is room: above it first, else below; kept on screen.
    let bx = clamp(x + size / 2 - bw / 2, 8, Math.max(8, W - bw - 8));
    let by = y - bh - 10;
    if (by < 8) by = y + size + 10;
    if (by + bh > H - 8) { by = clamp(y + size / 2 - bh / 2, 8, Math.max(8, H - bh - 8)); bx = x > W / 2 ? x - bw - 10 : x + size + 10; bx = clamp(bx, 8, Math.max(8, W - bw - 8)); }
    Object.assign(D.box.style, { left: bx + 'px', top: by + 'px' });
  }
  demiSpot();
}
function demiSpot() {
  if (!el.stage) return;
  let dot = el.stage.querySelector('.vv-demi-spot');
  if (!D.spot) { if (dot) dot.remove(); return; }
  if (!dot) { dot = $('<div class="vv-demi-spot" aria-hidden="true"></div>'); el.stage.appendChild(dot); }
  Object.assign(dot.style, { left: (R.x + D.spot[0] * R.w) + 'px', top: (R.y + D.spot[1] * R.h) + 'px' });
}
function demiDraw() {
  if (!page) return;
  const want = !!S.info;
  if (!want) { if (D.fab) { D.fab.remove(); D.fab = null; } if (D.box) { D.box.remove(); D.box = null; } return; }
  if (!D.fab) {
    D.fab = $(`<button type="button" class="vv-demi-fab" title="Ask Demi to edit this picture (drag to move)" aria-label="Ask Demi"><img src="${DEMI_LOGO}" alt="" draggable="false"></button>`);
    let move = null;
    D.fab.addEventListener('pointerdown', (e) => {
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      const r = D.fab.getBoundingClientRect();
      move = { sx: e.clientX, sy: e.clientY, ox: e.clientX - r.left, oy: e.clientY - r.top, moved: false };
      try { D.fab.setPointerCapture(e.pointerId); } catch { /* fine */ }
    });
    D.fab.addEventListener('pointermove', (e) => {
      if (!move) return;
      if (!move.moved && Math.hypot(e.clientX - move.sx, e.clientY - move.sy) < 6) return;
      move.moved = true;
      const pr = page.getBoundingClientRect(), size = D.fab.offsetWidth;
      const x = clamp(e.clientX - pr.left - move.ox, 6, pr.width - size - 6), y = clamp(e.clientY - pr.top - move.oy, 6, pr.height - size - 6);
      try { localStorage.setItem(DEMI_POS, JSON.stringify({ x: x / Math.max(1, pr.width - size), y: y / Math.max(1, pr.height - size) })); } catch { /* fine */ }
      demiPlace();
    });
    const end = (e) => {
      if (!move) return;
      const was = move; move = null;
      if (!was.moved && e.type === 'pointerup') { D.open = !D.open; demiDraw(); if (D.open) setTimeout(() => { const t = D.box && D.box.querySelector('textarea'); if (t) t.focus(); }, 0); }
    };
    D.fab.addEventListener('pointerup', end);
    D.fab.addEventListener('pointercancel', end);
    D.fab.addEventListener('click', (e) => e.stopPropagation());
    page.appendChild(D.fab);
  }
  if (!D.box) {
    D.box = $(`<div class="vv-demi-box" role="dialog" aria-label="Ask Demi" hidden>
      <div class="vv-demi-head"><img src="${DEMI_LOGO}" alt=""><b>Ask Demi</b><span class="vv-grow"></span><button type="button" class="vv-ibtn" data-demi="close" title="Close">${ico('close', 18)}</button></div>
      <div class="vv-demi-log" aria-live="polite"></div>
      <div class="vv-demi-tools"><button type="button" class="vv-demi-chip" data-demi="point"></button><button type="button" class="vv-demi-chip" data-demi="look" title="The picture model looks at the picture before the edit and checks the result after. Better answers, but each look takes a while."></button></div>
      <form class="vv-demi-form"><textarea rows="2" maxlength="2000" placeholder="Tell Demi what to change"></textarea><button type="submit" class="vv-demi-send" title="Send"></button></form>
    </div>`);
    D.box.addEventListener('click', (e) => {
      e.stopPropagation();
      const b = e.target.closest('[data-demi]');
      if (!b) return;
      if (b.dataset.demi === 'close') { D.open = false; D.pointing = false; demiDraw(); }
      if (b.dataset.demi === 'look') { D.look = !D.look; try { localStorage.setItem(DEMI_LOOK, D.look ? '1' : '0'); } catch { /* private window */ } demiDraw(); return; }
      if (b.dataset.demi === 'point') {
        if (D.spot) { D.spot = null; D.pointing = false; } else D.pointing = !D.pointing;
        demiDraw();
      }
    });
    D.box.addEventListener('input', (e) => e.stopPropagation());
    D.box.addEventListener('change', (e) => e.stopPropagation());
    D.box.addEventListener('pointerdown', (e) => e.stopPropagation());
    D.box.querySelector('form').addEventListener('submit', (e) => { e.preventDefault(); demiSend(); });
    D.box.querySelector('textarea').addEventListener('keydown', (e) => {
      if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) { e.preventDefault(); demiSend(); }
    });
    page.appendChild(D.box);
  }
  D.fab.classList.toggle('vv-demi-on', D.open);
  D.fab.classList.toggle('vv-demi-busy', D.busy);
  D.box.hidden = !D.open;
  const log = D.box.querySelector('.vv-demi-log');
  const lines = D.log.map((m) => `<div class="vv-demi-msg vv-demi-${m.who}">${esc(m.text)}</div>`);
  if (!lines.length) lines.push('<div class="vv-demi-hint">Ask for a change in plain words: "brighten it a little", "blur the background", "remove the background", "crop it square". You can name a thing ("remove the red car") or point at it with the button below. "Let Demi look" has the picture model view the picture first and check the result after: better, but slower.</div>');
  if (D.busy) lines.push(`<div class="vv-demi-msg vv-demi-wait">${esc(D.status || 'Demi is thinking…')}</div>`);
  log.innerHTML = lines.join('');
  log.scrollTop = log.scrollHeight;
  const chip = D.box.querySelector('[data-demi="point"]');
  chip.innerHTML = D.spot ? `${ico('close', 14)} Spot marked (click to clear)` : D.pointing ? 'Now click that spot in the picture…' : `${ico('target', 14)} Point at something in the picture`;
  chip.classList.toggle('vv-demi-chip-on', !!D.spot || D.pointing);
  const look = D.box.querySelector('[data-demi="look"]');
  look.innerHTML = `${ico(D.look ? 'check' : 'eye', 14)} Let Demi look (slower)`;
  look.classList.toggle('vv-demi-chip-on', !!D.look);
  const send = D.box.querySelector('.vv-demi-send');
  send.innerHTML = D.busy ? ico('stop', 18) : ico('send', 18);
  send.title = D.busy ? 'Stop' : 'Send';
  if (el.over) el.over.style.cursor = D.pointing ? 'crosshair' : '';
  demiPlace();
}
async function demiRefresh() {
  if (!sid()) return;
  try {
    const info = await getJson('/info?sid=' + encodeURIComponent(sid()));
    if (S.info && info.v !== S.info.v) {
      // The picture changed under the tool that was open: start that tool from the new picture.
      leaveStudio();
      S.vals = {}; S.draw.strokes = []; S.draw.redo = []; S.draw.poly = null; S.layers = []; S.sel = -1;
      S.crop = { box: [0, 0, 1, 1], angle: 0, ratio: 'Free', free: false, quad: [[0, 0], [1, 0], [1, 1], [0, 1]], grid: true };
      S.info = info;
      drawBar(); drawSide(); showBase();
    }
  } catch (e) { gone(e); }
}
async function demiSend() {
  if (D.busy) {                                    // the button is Stop while Demi works
    if (D.chat) fetch('/api/chat/stop/' + encodeURIComponent(D.chat), { method: 'POST', headers: HDR }).catch(() => {});
    if (D.stop) D.stop.abort();
    return;
  }
  const box = D.box && D.box.querySelector('textarea');
  const text = box ? box.value.trim() : '';
  if (!text || !sid()) return;
  box.value = '';
  D.pointing = false;
  D.log.push({ who: 'me', text });
  D.log = D.log.slice(-20);
  D.busy = true; D.status = 'Demi is thinking…';
  demiDraw();
  const spot = D.spot;
  let reply = '', shown = '';
  try {
    await settle();                                 // sliders, drawing and layers in progress become part of the picture first
    leaveStudio(); drawSide();
    if (!D.chat) D.chat = (await sendJson('/demi/chat', { sid: sid() })).chat;
    else await sendJson('/demi/target', { sid: sid() });
    // What Demi is told about the picture: its size, the spot, the editor's measurements, and what the picture model sees.
    D.status = D.look ? 'Demi is looking at the picture…' : 'Demi is thinking…'; demiDraw();
    let j = await sendJson('/demi/note', { sid: sid(), text, spot: spot || null, look: !!D.look });
    while (j.state === 'waiting' || j.state === 'running') { await sleep(300); j = await getJson('/job?id=' + encodeURIComponent(j.id)); }
    const note = (j.result && j.result.note) || `(Viper Vision is open with the picture "${S.info.name}", ${S.info.w} x ${S.info.h} pixels. Edit it with picture "open".)\n`;
    D.status = 'Demi is thinking…'; demiDraw();
    const fd = new FormData();
    fd.append('message', note + text); fd.append('session', D.chat); fd.append('mode', 'agent'); fd.append('attachments', '[]');
    D.stop = new AbortController();
    const r = await fetch('/api/chat_stream', { method: 'POST', headers: HDR, body: fd, signal: D.stop.signal });
    if (!r.ok || !r.body) throw new Error(r.status === 404 ? 'again' : 'Demi could not answer just now.');
    const reader = r.body.getReader(), dec = new TextDecoder();
    let buf = '';
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      buf += dec.decode(value, { stream: true });
      let cut;
      while ((cut = buf.indexOf('\n')) >= 0) {
        const line = buf.slice(0, cut).trim();
        buf = buf.slice(cut + 1);
        if (!line.startsWith('data:')) continue;
        const data = line.slice(5).trim();
        if (data === '[DONE]') continue;
        let ev;
        try { ev = JSON.parse(data); } catch { continue; }
        if (!ev || typeof ev !== 'object') continue;
        if (ev.type === undefined && typeof ev.delta === 'string' && !ev.thinking) { reply += ev.delta; D.status = reply.trim().slice(-400) || D.status; demiDraw(); }
        else if (ev.type === 'tool_start') { reply = ''; D.status = String(ev.tool || '').includes('lsviper') ? 'Demi is editing the picture…' : 'Demi is working…'; demiDraw(); }
        else if (ev.type === 'tool_output') { await demiRefresh(); D.status = 'Demi is thinking…'; demiDraw(); }
        else if (ev.type === 'final_response') { const t = String(ev.content || ev.text || ''); if (t.trim()) reply = t; }
        else if (ev.type === 'error') throw new Error(String(ev.message || ev.error || 'Demi ran into a problem.').slice(0, 300));
      }
    }
    shown = reply.trim() || 'Done.';
  } catch (e) {
    if (e && e.message === 'again') { D.chat = ''; shown = 'That chat was gone. Send it once more.'; }
    else shown = e && e.name === 'AbortError' ? (reply.trim() || 'Stopped.') : ((e && e.message) || 'Demi could not answer just now.');
  }
  D.spot = null;
  D.busy = false; D.stop = null; D.status = '';
  // What she wrote is shown as plain text: links and picture lines are for the main chat.
  D.log.push({ who: 'demi', text: shown.replace(/!\[[^\]]*\]\([^)]*\)/g, '').replace(/\[([^\]]+)\]\([^)]*\)/g, '$1').replace(/[*_`#]+/g, '').trim() || 'Done.' });
  await demiRefresh();
  demiDraw();
}

// ---- opening a picture -----------------------------------------------------------------------------------
async function take(files) {
  const list = Array.from(files || []);
  if (!list.length) return;
  if (S.busy) { say('Wait for the tool that is running to finish (or stop it), then open the picture.'); return; }
  if (list.length > 1) { S.msg = 'One picture at a time. Pick a single file.'; return render(); }
  const f = list[0];
  if (!TYPES.includes(f.type)) { S.msg = 'That file is not a picture this editor can open. Pick a JPG, PNG, WebP, GIF or BMP.'; return render(); }
  S.msg = 'Opening the picture…'; render();
  try {
    if (sid()) { await settle(); await sendJson('/history', { sid: sid(), do: 'close' }).catch(() => {}); }
    const r = await fetch(API + '/open', { method: 'POST', headers: { ...HDR, 'Content-Type': 'application/octet-stream', 'X-Viper-Name': encodeURIComponent(f.name) }, body: f });
    if (!r.ok) throw await problem(r);
    const info = await r.json();
    fresh();
    demiReset(true);
    S.info = info;
    render();
    getJson('/models').then((m) => { S.models = m; drawSide(); }).catch(() => {});
  } catch (e) {
    S.msg = e.message; render();
  }
}
function pick() { picker.value = ''; picker.click(); }
function gone(e) {
  // Medusa was restarted, or the picture was left alone for an hour: it is no longer held.
  if (e && e.status === 410) {
    demiReset(true);
    fresh();
    S.msg = 'Medusa no longer has that picture (it was restarted, or the picture sat unused for an hour). Add it again.';
    render();
    return true;
  }
  return false;
}
function say(text) {
  S.toast = text;
  if (el.toast) { el.toast.textContent = text; el.toast.hidden = !text; }
  clearTimeout(say.t);
  if (text) say.t = setTimeout(() => { S.toast = ''; if (el.toast) el.toast.hidden = true; }, 5200);
}
function oops(e) { if (!gone(e)) say(e.message || 'That did not work.'); }

async function close() {
  const id = sid();
  clearInterval(keepAlive);
  document.removeEventListener('keydown', onKey, true);
  document.removeEventListener('keyup', onKeyUp, true);
  window.removeEventListener('resize', layout);
  window.removeEventListener('resize', demiPlace);
  demiReset(true);
  D.open = false; D.fab = null; D.box = null;
  if (page) { page.remove(); page = null; }
  el = {};
  document.body.classList.remove('ls-viper-open');
  if (S.shown) URL.revokeObjectURL(S.shown);
  fresh();
  // Let go of the picture and the AI models (this frees the graphics card's memory).
  if (id) send('/history', { sid: id, do: 'close' }).catch(() => {});
  send('/models', { do: 'rest' }).catch(() => {});
}

// ---- what is waiting to be made part of the picture ----------------------------------------------------------
const adjustOps = () => {
  const values = {};
  ADJUST.forEach(([n]) => { const v = S.vals[n.toLowerCase()] || 0; if (v) values[n.toLowerCase()] = v; });
  return Object.keys(values).length ? [{ op: 'adjust', values }] : [];
};
function waiting() {
  if (adjustOps().length) return 'adjust';
  if (S.draw.strokes.length) return 'draw';
  if (S.layers.length) return 'layers';
  return '';
}
/** Make sliders, drawing and layers part of the picture (one undo step each). */
async function settle() {
  if (!sid()) return;
  const ops = adjustOps();
  if (ops.length) {
    S.info = await sendJson('/apply', { sid: sid(), ops, label: 'Adjust' });
    S.vals = {};
  }
  if (S.draw.strokes.length) {
    const blob = await rasterise((ctx, w, h) => renderStrokes(ctx, S.draw.strokes, w, h));
    S.info = await sendJson('/apply', { sid: sid(), ops: [{ op: 'overlay', blob: 'overlay' }], label: 'Draw' }, { overlay: blob });
    S.draw.strokes = []; S.draw.redo = []; S.draw.poly = null;
  }
  if (S.layers.length) {
    const blob = await rasterise((ctx, w, h) => renderLayers(ctx, w, h, false));
    S.info = await sendJson('/apply', { sid: sid(), ops: [{ op: 'overlay', blob: 'overlay' }], label: 'Text and layers' }, { overlay: blob });
    S.layers = []; S.sel = -1;
  }
}
function rasterise(drawFn) {
  const k = Math.min(1, 4096 / Math.max(S.info.w, S.info.h));
  const c = document.createElement('canvas');
  c.width = Math.max(1, Math.round(S.info.w * k)); c.height = Math.max(1, Math.round(S.info.h * k));
  drawFn(c.getContext('2d'), c.width, c.height);
  return new Promise((res, rej) => c.toBlob((b) => (b ? res(b) : rej(new Error('The drawing could not be prepared.'))), 'image/png'));
}
/** Run something that changes the picture; shows problems, refreshes the screen. */
async function act(fn) {
  if (S.busy) return;
  try { await fn(); } catch (e) { oops(e); }
  if (page && S.info) { drawBar(); drawSide(); showBase(); }
}

// ---- the picture on screen ---------------------------------------------------------------------------------
function wantMax() {
  const need = Math.max(R.w, R.h) * dpr();
  return need > 2100 ? 4096 : 1600;
}
function setShown(blob) {
  const url = URL.createObjectURL(blob);
  const old = S.shown;
  S.shown = url;
  el.img.src = url;
  if (old) setTimeout(() => URL.revokeObjectURL(old), 1500);
}
function showBase() {
  if (!el.img || !S.info) return;
  layout();
  if (!glWanted()) glLater();
  if (S.compare) { el.img.src = `${API}/view?sid=${sid()}&max=1600&original=1`; return; }
  if (S.cands) { const c = S.cands[S.cand]; el.img.src = `${API}/candidate?sid=${sid()}&key=${encodeURIComponent(c.key)}&max=1600`; return; }
  if (S.st && S.st.ready && liveWanted()) { liveSoon(0); return; }
  if (adjustOps().length && S.tab === 'adjust') { if (!glAdjust()) previewSoon(0); return; }
  S.viewMax = wantMax();
  el.img.src = `${API}/view?sid=${sid()}&max=${S.viewMax}&v=${S.info.v}`;
}
function previewSoon(wait = 0) {
  clearTimeout(previewSoon.t);
  previewSoon.t = setTimeout(async () => {
    if (S.adjustBusy) { S.adjustAgain = true; return; }
    S.adjustBusy = true;
    try {
      const ops = adjustOps();
      if (!ops.length) { S.adjustBusy = false; showBase(); return; }
      const r = await send('/preview', { sid: sid(), ops, max: 1280 });
      const b = await r.blob();
      if (page && adjustOps().length && !S.compare && !S.cands && !(G.canvas && G.canvas.style.display === 'block')) setShown(b);
    } catch (e) { oops(e); }
    S.adjustBusy = false;
    if (S.adjustAgain) { S.adjustAgain = false; previewSoon(0); }
  }, wait);
}

// ---- sliders drawn at once -----------------------------------------------------------------------------------
// The Adjust sliders are worked out by the graphics chip of the device showing this page, so the picture
// follows the slider with no trip to Medusa in between. It is the same arithmetic Medusa uses when the
// change is made part of the picture (viper_ops.adjust_array); where the chip cannot do it, the sliders
// fall back to previews made by Medusa.
const G = { off: false, canvas: null, gl: null, uni: null, key: '', loading: '', frame: 0 };
const GL_VERT = 'attribute vec2 p; varying vec2 uv; void main(){ uv = vec2(p.x * 0.5 + 0.5, 0.5 - p.y * 0.5); gl_Position = vec4(p, 0.0, 1.0); }';
const GL_FRAG = `precision highp float;
varying vec2 uv; uniform sampler2D img; uniform vec2 px;
uniform float brightness, contrast, saturation, exposure, highlights, shadows, warmth, tint, sharpness, vignette;
uniform float hasTone;
vec3 sat01(vec3 c) { return clamp(c, 0.0, 1.0); }
vec3 before(vec3 a) {
  a = sat01(a + brightness * 0.6);
  a = sat01((a - 0.5) * (1.0 + contrast * 0.8) + 0.5);
  float l = dot(a, vec3(0.2125, 0.7154, 0.0721));
  a = sat01(vec3(l) + (a - vec3(l)) * (1.0 + saturation));
  a = sat01(a * pow(2.0, exposure * 2.0));
  if (hasTone > 0.5) {
    float sh = max(1.0 + shadows, 1e-4), hl = 1.0 + highlights, hd = max(2.0 - hl, 1e-4);
    float lum = (a.r + a.g + a.b) * 0.3;
    float shadow = clamp(pow(lum, 1.0 / sh) - 0.76 * pow(lum, 2.0 / sh) - lum, 0.0, 1.0);
    float inv = clamp(1.0 - lum, 0.0, 1.0);
    float highlight = clamp(1.0 - (pow(inv, 1.0 / hd) - 0.8 * pow(inv, 2.0 / hd)) - lum, -1.0, 0.0);
    float gain = lum > 1e-6 ? (lum + shadow + highlight) / max(lum, 1e-6) : 0.0;
    vec3 res = a * gain;
    float cl = (lum - 0.5) * 1.5 + 0.5;
    res = res + (1.0 - res) * (cl * cl * cl) * (clamp(hl, 1.0, 2.0) - 1.0);
    float d = 1.0 - cl;
    res = res * (1.0 - (d * d * d) * (1.0 - clamp(sh, 0.0, 1.0)));
    a = sat01(res);
  }
  if (tint != 0.0) {
    float q = dot(a, vec3(0.114, -0.322, 0.311));
    float dq = clamp(q + tint * 0.05226, -0.5226, 0.5226) - q;
    a = a + dq * vec3(1.0, -1.105, 1.702);
  }
  float temp = warmth > 0.0 ? 0.798 * warmth : 0.8 * warmth;
  if (temp != 0.0) {
    vec3 warm = vec3(0.93, 0.54, 0.0);
    vec3 lo = 2.0 * a * warm, hi = 1.0 - 2.0 * (1.0 - a) * (1.0 - warm);
    vec3 pr = vec3(a.r < 0.5 ? lo.r : hi.r, a.g < 0.5 ? lo.g : hi.g, a.b < 0.5 ? lo.b : hi.b);
    a = a + (pr - a) * temp;
  }
  return sat01(a);
}
void main() {
  vec4 t = texture2D(img, uv);
  vec3 a = before(t.rgb);
  if (sharpness != 0.0) {
    vec3 around = before(texture2D(img, uv + vec2(0.0, -px.y)).rgb) + before(texture2D(img, uv + vec2(0.0, px.y)).rgb)
                + before(texture2D(img, uv + vec2(-px.x, 0.0)).rgb) + before(texture2D(img, uv + vec2(px.x, 0.0)).rgb);
    if (sharpness >= 0.0) a = a * (1.0 + 4.0 * sharpness) - around * sharpness;
    else a = a * (1.0 + 0.8 * sharpness) + (around / 4.0) * (-0.8 * sharpness);
    a = sat01(a);
  }
  if (vignette != 0.0) {
    float start = 0.85 - 0.55 * abs(vignette);
    float u = clamp((length(uv - 0.5) - start) / 0.45, 0.0, 1.0);
    a = a + ((vignette > 0.0 ? 0.0 : 1.0) - a) * (u * u * (3.0 - 2.0 * u));
  }
  gl_FragColor = vec4(a * t.a, t.a);
}`;
function glStart() {
  if (G.off) return false;
  if (G.gl && !G.gl.isContextLost()) return true;
  try {
    const c = document.createElement('canvas');
    c.className = 'vv-gl';
    const gl = c.getContext('webgl', { premultipliedAlpha: true, antialias: false, depth: false, stencil: false, preserveDrawingBuffer: false });
    if (!gl || gl.getShaderPrecisionFormat(gl.FRAGMENT_SHADER, gl.HIGH_FLOAT).precision < 23) throw new Error('no webgl');
    const shader = (kind, src) => {
      const sh = gl.createShader(kind);
      gl.shaderSource(sh, src); gl.compileShader(sh);
      if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) throw new Error(gl.getShaderInfoLog(sh) || 'shader');
      return sh;
    };
    const prog = gl.createProgram();
    gl.attachShader(prog, shader(gl.VERTEX_SHADER, GL_VERT)); gl.attachShader(prog, shader(gl.FRAGMENT_SHADER, GL_FRAG));
    gl.linkProgram(prog);
    if (!gl.getProgramParameter(prog, gl.LINK_STATUS)) throw new Error('link');
    gl.useProgram(prog);
    gl.bindBuffer(gl.ARRAY_BUFFER, gl.createBuffer());
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);
    const at = gl.getAttribLocation(prog, 'p');
    gl.enableVertexAttribArray(at); gl.vertexAttribPointer(at, 2, gl.FLOAT, false, 0, 0);
    gl.bindTexture(gl.TEXTURE_2D, gl.createTexture());
    for (const [k, v] of [[gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE], [gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE], [gl.TEXTURE_MIN_FILTER, gl.NEAREST], [gl.TEXTURE_MAG_FILTER, gl.NEAREST]]) gl.texParameteri(gl.TEXTURE_2D, k, v);
    G.uni = {};
    ['px', 'hasTone', ...ADJUST.map(([n]) => n.toLowerCase())].forEach((n) => { G.uni[n] = gl.getUniformLocation(prog, n); });
    c.addEventListener('webglcontextlost', () => { G.key = ''; G.gl = null; glHide(); c.remove(); if (G.canvas === c) G.canvas = null; if (page && S.info) showBase(); });
    G.canvas = c; G.gl = gl; G.key = '';
    return true;
  } catch (e) { G.off = true; G.gl = null; return false; }
}
function glHide() { if (G.canvas) G.canvas.style.display = 'none'; }
const glWanted = () => !!(S.info && adjustOps().length && S.tab === 'adjust' && !S.compare && !S.cands && !(S.st && S.st.ready && liveWanted()));
/** Take the chip's picture away once the picture underneath has caught up, so nothing flashes. */
function glLater() {
  if (!G.canvas || G.canvas.style.display !== 'block' || !el.img) return;
  const im = el.img;
  const done = () => { im.removeEventListener('load', done); im.removeEventListener('error', done); clearTimeout(t); if (!glWanted()) glHide(); };
  im.addEventListener('load', done);
  im.addEventListener('error', done);
  const t = setTimeout(done, 8000);          // a large picture over a slow link: wait for it rather than flash the old one
}
function glPaint() {
  G.frame = 0;
  const gl = G.gl;
  if (!gl || !page || !el.clip || G.key !== `${sid()}:${S.info && S.info.v}` || !glWanted()) return;
  const v = (n) => clamp((S.vals[n] || 0), -100, 100) / 100;
  ADJUST.forEach(([n]) => gl.uniform1f(G.uni[n.toLowerCase()], v(n.toLowerCase())));
  gl.uniform1f(G.uni.hasTone, v('highlights') || v('shadows') ? 1 : 0);
  gl.uniform2f(G.uni.px, 1 / G.canvas.width, 1 / G.canvas.height);
  gl.viewport(0, 0, G.canvas.width, G.canvas.height);
  gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  if (G.canvas.parentNode !== el.clip) el.clip.appendChild(G.canvas);
  G.canvas.style.display = 'block';
}
/** Show the sliders' effect at once. False when Medusa has to make the preview instead. */
function glAdjust() {
  if (!S.info || !el.clip || !glStart()) return false;
  const key = `${sid()}:${S.info.v}`;
  if (G.key === key) { if (!G.frame) G.frame = requestAnimationFrame(glPaint); return true; }
  if (G.loading !== key) {
    G.loading = key;
    const im = new Image();
    im.onload = () => {
      if (G.loading !== key) return;
      G.loading = '';
      const gl = G.gl;
      if (!gl || !page || !S.info || key !== `${sid()}:${S.info.v}`) return;
      try {
        G.canvas.width = im.naturalWidth; G.canvas.height = im.naturalHeight;
        gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
        gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, im);
        if (gl.getError() !== gl.NO_ERROR) throw new Error('texture');
        G.key = key;
        clearTimeout(previewSoon.t);
        glPaint();
      } catch (e) { G.off = true; glHide(); }
    };
    im.onerror = () => { if (G.loading === key) G.loading = ''; };
    im.src = `${API}/view?sid=${sid()}&max=1280&v=${S.info.v}`;
  }
  return false;            // until the picture is on the chip, Medusa makes the first previews
}

function layout() {
  if (!el.stage || !S.info) return;
  const st = el.stage.getBoundingClientRect();
  const pad = st.width < 600 ? 10 : 20, padB = 58;
  const aw = Math.max(40, st.width - 2 * pad), ah = Math.max(40, st.height - pad - padB);
  const pw = S.info.w, ph = S.info.h;
  const fit = Math.min(aw / pw, ah / ph, 8);
  S.fit = fit;
  const k = fit * S.zoom;
  const w = pw * k, h = ph * k;
  const mx = Math.max(0, (w - aw) / 2 + 40), my = Math.max(0, (h - ah) / 2 + 40);
  S.pan.x = S.zoom <= 1 ? 0 : clamp(S.pan.x, -mx, mx);
  S.pan.y = S.zoom <= 1 ? 0 : clamp(S.pan.y, -my, my);
  R = { x: pad + (aw - w) / 2 + S.pan.x, y: pad + (ah - h) / 2 + S.pan.y, w, h };
  Object.assign(el.clip.style, { left: R.x + 'px', top: R.y + 'px', width: w + 'px', height: h + 'px' });
  const turn = S.tab === 'crop' && !S.crop.free ? S.crop.angle : 0;
  if (turn) {
    const a = Math.abs(turn) * Math.PI / 180;
    const s = Math.cos(a) + Math.max(pw / ph, ph / pw) * Math.sin(a);
    el.img.style.transform = `rotate(${turn}deg) scale(${s})`;
  } else el.img.style.transform = '';
  const d = dpr();
  const cw = Math.round(st.width * d), chh = Math.round(st.height * d);
  if (el.over.width !== cw || el.over.height !== chh) { el.over.width = cw; el.over.height = chh; }
  el.zoomText.textContent = Math.round(k * 100) + '%';
  paint();
  demiPlace();
  if (S.viewMax && wantMax() > S.viewMax && !S.cands && !S.compare && !waiting() && !(S.st && S.st.ready)) {
    clearTimeout(layout.t);
    layout.t = setTimeout(() => { if (page && S.info && wantMax() > S.viewMax) showBase(); }, 250);
  }
}
function zoomTo(z, cx, cy) {
  const st = el.stage.getBoundingClientRect();
  const x = cx == null ? st.width / 2 : cx, y = cy == null ? st.height / 2 : cy;
  const fx = (x - R.x) / R.w, fy = (y - R.y) / R.h;
  S.zoom = clamp(z, 1, Math.max(8, 4 / S.fit));
  layout();
  S.pan.x += x - (R.x + fx * R.w);
  S.pan.y += y - (R.y + fy * R.h);
  layout();
}

// ---- what kind of clicking the picture takes right now -----------------------------------------------------------
function mode() {
  if (S.busy || S.cands) return 'pan';
  if (S.tab === 'crop') return S.crop.free ? 'quad' : 'crop';
  if (S.tab === 'draw') return S.draw.mode === 'draw' ? 'draw' : 'layers';
  if (S.tab === 'ai' && S.st && S.st.ready) {
    if (S.st.tool === 'cutout' || S.st.tool === 'blemish') return 'paint';
    if (S.st.tool !== 'face') return 'tap';
  }
  return 'pan';
}
function at(e) {
  const st = el.stage.getBoundingClientRect();
  const x = e.clientX - st.left, y = e.clientY - st.top;
  return { x, y, fx: (x - R.x) / R.w, fy: (y - R.y) / R.h };
}
const inside = (p) => p.fx >= 0 && p.fx <= 1 && p.fy >= 0 && p.fy <= 1;

// crop frame ---------------------------------------------------------------------------------------------------------
function ratioOf() {
  const c = CROP_CHIPS.find((x) => x[0] === S.crop.ratio);
  if (!c || c[1] === 0) return 0;
  return c[1] === -1 ? S.info.w / S.info.h : c[1];
}
function fitRatio() {
  const r = ratioOf();
  if (!r) return;
  const pic = S.info.w / S.info.h;          // box w/h in fractions = r / pic
  let w = 1, h = pic / r;
  if (h > 1) { h = 1; w = r / pic; }
  S.crop.box = [(1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2];
}
function cropHandle(p) {
  const [l, t, r, b] = S.crop.box;
  const X = [R.x + l * R.w, R.x + (l + r) / 2 * R.w, R.x + r * R.w], Y = [R.y + t * R.h, R.y + (t + b) / 2 * R.h, R.y + b * R.h];
  const names = [['nw', 'n', 'ne'], ['w', '', 'e'], ['sw', 's', 'se']];
  const reach = ON_TOUCH ? 26 : 14;
  let best = '', bd = reach;
  for (let j = 0; j < 3; j++) for (let i = 0; i < 3; i++) {
    if (!names[j][i]) continue;
    const d = Math.hypot(p.x - X[i], p.y - Y[j]);
    if (d < bd) { bd = d; best = names[j][i]; }
  }
  if (best) return best;
  return p.fx > l && p.fx < r && p.fy > t && p.fy < b ? 'move' : '';
}
function dragCrop(p) {
  const d = drag, min = 0.03;
  let [l, t, r, b] = d.box;
  const fx = clamp(p.fx, 0, 1), fy = clamp(p.fy, 0, 1);
  if (d.h === 'move') {
    const dx = clamp(p.fx - d.fx, -l, 1 - r), dy = clamp(p.fy - d.fy, -t, 1 - b);
    S.crop.box = [l + dx, t + dy, r + dx, b + dy];
    return;
  }
  if (d.h.includes('w')) l = Math.min(fx, r - min);
  if (d.h.includes('e')) r = Math.max(fx, l + min);
  if (d.h.includes('n')) t = Math.min(fy, b - min);
  if (d.h.includes('s')) b = Math.max(fy, t + min);
  const ratio = ratioOf();
  if (ratio) {
    const k = ratio / (S.info.w / S.info.h);     // wanted (r-l)/(b-t)
    if (d.h.length === 2) {                         // a corner: the opposite corner stays put
      const ax = d.h.includes('w') ? d.box[2] : d.box[0], ay = d.h.includes('n') ? d.box[3] : d.box[1];
      let w = Math.abs((d.h.includes('w') ? l : r) - ax), h = w / k;
      const maxW = d.h.includes('w') ? ax : 1 - ax, maxH = d.h.includes('n') ? ay : 1 - ay;
      if (h > maxH) { h = maxH; w = h * k; }
      if (w > maxW) { w = maxW; h = w / k; }
      l = d.h.includes('w') ? ax - w : ax; r = l + w;
      t = d.h.includes('n') ? ay - h : ay; b = t + h;
    } else if (d.h === 'n' || d.h === 's') {
      let h = b - t, w = h * k;
      const cx = (d.box[0] + d.box[2]) / 2, maxW = 2 * Math.min(cx, 1 - cx);
      if (w > maxW) { w = maxW; h = w / k; if (d.h === 'n') t = b - h; else b = t + h; }
      l = cx - w / 2; r = cx + w / 2;
    } else {
      let w = r - l, h = w / k;
      const cy = (d.box[1] + d.box[3]) / 2, maxH = 2 * Math.min(cy, 1 - cy);
      if (h > maxH) { h = maxH; w = h * k; if (d.h === 'w') l = r - w; else r = l + w; }
      t = cy - h / 2; b = cy + h / 2;
    }
  }
  S.crop.box = [l, t, r, b];
}

// ---- drawing ---------------------------------------------------------------------------------------------------------
function strokePath(ctx, s, w, h) {
  ctx.beginPath();
  s.points.forEach(([x, y], i) => (i ? ctx.lineTo(x * w, y * h) : ctx.moveTo(x * w, y * h)));
  if (s.points.length === 1) ctx.lineTo(s.points[0][0] * w + 0.01, s.points[0][1] * h);
}
/** Draw the strokes on a clear canvas of w x h. The eraser rubs out earlier strokes only. */
function renderStrokes(ctx, strokes, w, h) {
  const short = Math.min(w, h);
  strokes.forEach((s) => {
    const width = Math.max(1, s.size / 500 * short);
    ctx.save();
    ctx.lineJoin = 'round'; ctx.lineCap = 'round';
    ctx.globalAlpha = s.opacity / 100;
    ctx.strokeStyle = s.colour; ctx.fillStyle = s.colour;
    if (s.tool === 'eraser') {
      ctx.globalCompositeOperation = 'destination-out'; ctx.globalAlpha = 1; ctx.lineWidth = width * 1.6;
      strokePath(ctx, s, w, h); ctx.stroke();
    } else if (s.tool === 'marker') {
      ctx.globalAlpha = 0.4 * s.opacity / 100; ctx.lineCap = 'butt'; ctx.lineWidth = width * 2.6;
      strokePath(ctx, s, w, h); ctx.stroke();
    } else if (s.tool === 'neon') {
      ctx.shadowColor = s.colour; ctx.shadowBlur = width * 1.8; ctx.lineWidth = width;
      strokePath(ctx, s, w, h); ctx.stroke(); ctx.stroke();
      ctx.shadowBlur = 0; ctx.strokeStyle = '#ffffff'; ctx.lineWidth = Math.max(1, width * 0.4);
      strokePath(ctx, s, w, h); ctx.stroke();
    } else if (s.tool === 'poly') {
      strokePath(ctx, s, w, h);
      if (s.closed) { ctx.closePath(); ctx.fill(); } else { ctx.lineWidth = Math.max(1, width * 0.5); ctx.stroke(); }
    } else {
      ctx.lineWidth = width;
      strokePath(ctx, s, w, h); ctx.stroke();
    }
    ctx.restore();
  });
}

// ---- text and layers ----------------------------------------------------------------------------------------------------
function newLayer(type, extra) {
  const base = { type, x: 0.5, y: 0.5, rot: 0, opacity: 100, colour: '#ffffff' };
  if (type === 'text') Object.assign(base, { text: 'Your text', size: 8, font: 'sans', bold: true, outline: true, back: false });
  if (type === 'emoji') Object.assign(base, { text: '😀', size: 16 });
  if (type === 'shape') Object.assign(base, { kind: 'rect', size: 30, tall: 100, filled: false, colour: '#FF3B30', line: 12 });
  if (type === 'picture') Object.assign(base, { size: 40 });
  Object.assign(base, extra || {});
  S.layers.push(base);
  S.sel = S.layers.length - 1;
}
function layerName(l) {
  if (l.type === 'text') return 'Text: ' + (l.text.split('\n')[0].slice(0, 22) || '(empty)');
  if (l.type === 'emoji') return 'Emoji ' + l.text;
  if (l.type === 'picture') return 'Picture';
  return (SHAPES.find((s) => s[0] === l.kind) || ['', 'Shape'])[1];
}
/** Draws one layer centred at 0,0 (already moved and turned). Returns its half width and half height. */
function drawLayer(ctx, l, w, h) {
  const short = Math.min(w, h);
  ctx.globalAlpha = l.opacity / 100;
  if (l.type === 'text' || l.type === 'emoji') {
    const px = Math.max(4, l.size / 100 * short);
    const fam = l.type === 'emoji' ? '"Segoe UI Emoji", "Apple Color Emoji", "Noto Color Emoji", sans-serif' : (FONTS.find((f) => f[0] === l.font) || FONTS[0])[2];
    ctx.font = `${l.bold && l.type === 'text' ? '700 ' : ''}${px}px ${fam}`;
    ctx.textAlign = 'center'; ctx.textBaseline = 'middle';
    const lines = String(l.text || ' ').split('\n');
    const lh = px * 1.2;
    const tw = Math.max(1, ...lines.map((t) => ctx.measureText(t).width));
    const hw = tw / 2 + px * 0.25, hh = lines.length * lh / 2 + px * 0.1;
    if (l.back && l.type === 'text') {
      ctx.fillStyle = 'rgba(0,0,0,.55)';
      const r = px * 0.25;
      ctx.beginPath();
      if (ctx.roundRect) ctx.roundRect(-hw, -hh, 2 * hw, 2 * hh, r); else ctx.rect(-hw, -hh, 2 * hw, 2 * hh);
      ctx.fill();
    }
    lines.forEach((t, i) => {
      const y = (i - (lines.length - 1) / 2) * lh;
      if (l.outline && l.type === 'text') {
        ctx.lineJoin = 'round'; ctx.lineWidth = Math.max(1, px * 0.12);
        ctx.strokeStyle = lum(l.colour) > 0.5 ? '#000000' : '#ffffff';
        ctx.strokeText(t, 0, y);
      }
      ctx.fillStyle = l.colour;
      ctx.fillText(t, 0, y);
    });
    return [hw, hh];
  }
  if (l.type === 'picture') {
    const pw = l.size / 100 * w, ph = pw * l.img.naturalHeight / l.img.naturalWidth;
    ctx.drawImage(l.img, -pw / 2, -ph / 2, pw, ph);
    return [pw / 2, ph / 2];
  }
  const sw = l.size / 100 * short, sh = (l.kind === 'line' || l.kind === 'arrow') ? Math.max(8, sw * 0.12) : sw * l.tall / 100;
  const lw = Math.max(1, l.line / 500 * short);
  ctx.strokeStyle = l.colour; ctx.fillStyle = l.colour; ctx.lineWidth = lw; ctx.lineJoin = 'round'; ctx.lineCap = 'round';
  ctx.beginPath();
  if (l.kind === 'line' || l.kind === 'arrow') {
    ctx.moveTo(-sw / 2, 0); ctx.lineTo(sw / 2, 0);
    if (l.kind === 'arrow') { const a = Math.max(lw * 3, sw * 0.08); ctx.moveTo(sw / 2 - a, -a * 0.7); ctx.lineTo(sw / 2, 0); ctx.lineTo(sw / 2 - a, a * 0.7); }
    ctx.stroke();
    return [sw / 2 + lw, Math.max(sh, lw * 3)];
  }
  if (l.kind === 'oval') ctx.ellipse(0, 0, sw / 2, sh / 2, 0, 0, Math.PI * 2);
  else if (l.kind === 'triangle') { ctx.moveTo(0, -sh / 2); ctx.lineTo(sw / 2, sh / 2); ctx.lineTo(-sw / 2, sh / 2); ctx.closePath(); }
  else if (l.kind === 'star') {
    for (let i = 0; i < 10; i++) {
      const rr = i % 2 ? 0.42 : 1, a = -Math.PI / 2 + i * Math.PI / 5;
      const x = Math.cos(a) * sw / 2 * rr, y = Math.sin(a) * sh / 2 * rr;
      if (i) ctx.lineTo(x, y); else ctx.moveTo(x, y);
    }
    ctx.closePath();
  } else ctx.rect(-sw / 2, -sh / 2, sw, sh);
  if (l.filled) ctx.fill(); else ctx.stroke();
  return [sw / 2 + lw / 2, sh / 2 + lw / 2];
}
function lum(hex) {
  const m = /^#?([0-9a-f]{2})([0-9a-f]{2})([0-9a-f]{2})$/i.exec(hex || '');
  return m ? (0.299 * parseInt(m[1], 16) + 0.587 * parseInt(m[2], 16) + 0.114 * parseInt(m[3], 16)) / 255 : 1;
}
function renderLayers(ctx, w, h, remember) {
  S.layers.forEach((l) => {
    ctx.save();
    ctx.translate(l.x * w, l.y * h);
    ctx.rotate(l.rot * Math.PI / 180);
    const [hw, hh] = drawLayer(ctx, l, w, h);
    ctx.restore();
    if (remember) { l.hw = hw; l.hh = hh; }          // in screen pixels, for clicking and the frame
  });
}
function layerAt(p) {
  for (let i = S.layers.length - 1; i >= 0; i--) {
    const l = S.layers[i];
    const dx = p.x - (R.x + l.x * R.w), dy = p.y - (R.y + l.y * R.h);
    const a = -l.rot * Math.PI / 180;
    const x = dx * Math.cos(a) - dy * Math.sin(a), y = dx * Math.sin(a) + dy * Math.cos(a);
    if (Math.abs(x) <= (l.hw || 10) + 6 && Math.abs(y) <= (l.hh || 10) + 6) return i;
  }
  return -1;
}
function handleOf(l) {
  const a = l.rot * Math.PI / 180, hw = (l.hw || 10) + 8, hh = (l.hh || 10) + 8;
  return [R.x + l.x * R.w + hw * Math.cos(a) - hh * Math.sin(a), R.y + l.y * R.h + hw * Math.sin(a) + hh * Math.cos(a)];
}
function snapLayer(l) {
  S.guides = [];
  if (!S.snap) return;
  const tx = 7 / R.w, ty = 7 / R.h, hw = (l.hw || 0) / R.w, hh = (l.hh || 0) / R.h;
  const flat = Math.abs(((l.rot % 180) + 180) % 180) < 1;
  const xs = [[0.5, l.x]], ys = [[0.5, l.y]];
  if (flat) { xs.push([0, l.x - hw], [1, l.x + hw]); ys.push([0, l.y - hh], [1, l.y + hh]); }
  for (const [target, cur] of xs) if (Math.abs(cur - target) < tx) { l.x += target - cur; S.guides.push(['x', target]); break; }
  for (const [target, cur] of ys) if (Math.abs(cur - target) < ty) { l.y += target - cur; S.guides.push(['y', target]); break; }
}

// ---- what is drawn over the picture ---------------------------------------------------------------------------------------
const scratchpads = {};
function scratch(name, w, h) {
  const c = scratchpads[name] || (scratchpads[name] = document.createElement('canvas'));
  w = Math.max(1, Math.round(w)); h = Math.max(1, Math.round(h));
  if (c.width !== w || c.height !== h) { c.width = w; c.height = h; } else c.getContext('2d').clearRect(0, 0, w, h);
  return c;
}
function knob(ctx, x, y, r = 7) {
  ctx.beginPath(); ctx.arc(x, y, r, 0, Math.PI * 2);
  ctx.fillStyle = '#fff'; ctx.fill();
  ctx.lineWidth = 1.5; ctx.strokeStyle = 'rgba(0,0,0,.55)'; ctx.stroke();
}
function paintStrokes(ctx, strokes, colour) {
  // painted areas for the AI tools: a stroke's radius is a fraction of the picture's longer side
  const k = Math.min(1, 1400 / Math.max(R.w, R.h));
  const c = scratch('paint', R.w * k, R.h * k), g = c.getContext('2d');
  const long = Math.max(c.width, c.height);
  g.lineJoin = 'round'; g.lineCap = 'round';
  strokes.forEach((s) => {
    g.globalCompositeOperation = s.exclude ? 'destination-out' : 'source-over';
    g.strokeStyle = colour; g.fillStyle = colour;
    g.lineWidth = Math.max(1, 2 * s.radius * long);
    strokePath(g, s, c.width, c.height);
    if (s.closed) { g.closePath(); g.fill(); }
    g.stroke();
  });
  g.globalCompositeOperation = 'source-over';
  ctx.globalAlpha = 0.5;
  ctx.drawImage(c, R.x, R.y, R.w, R.h);
  ctx.globalAlpha = 1;
}
/** Redraw the marks over the picture: at most once per screen refresh, however often it is asked for. */
function paint() {
  if (!paint.f) paint.f = requestAnimationFrame(() => { paint.f = 0; paintNow(); });
}
/** The brush ring: an element of its own that only moves, so following the mouse never redraws anything. */
function ring(p) {
  const r = el.ring;
  if (!r) return;
  const st = S.st;
  if (!p || ON_TOUCH || !st || !st.ready || mode() !== 'paint') { if (!r.hidden) r.hidden = true; return; }
  const rad = st.shape === 'poly' ? 4 : st.brush;
  if (ring.rad !== rad) { ring.rad = rad; r.style.width = r.style.height = 2 * rad + 'px'; }
  r.style.transform = `translate3d(${p.x - rad}px, ${p.y - rad}px, 0)`;
  if (r.hidden) r.hidden = false;
}
function paintNow() {
  const c = el.over;
  if (!c || !S.info) return;
  if (el.ring && !el.ring.hidden && mode() !== 'paint') el.ring.hidden = true;
  const d = dpr(), ctx = c.getContext('2d');
  ctx.setTransform(d, 0, 0, d, 0, 0);
  ctx.clearRect(0, 0, c.width / d, c.height / d);
  if (S.cands || S.compare) return;
  const m = mode();
  if (S.tab === 'draw') {
    const strokes = S.draw.poly ? S.draw.strokes.concat([S.draw.poly]) : S.draw.strokes;
    if (strokes.length) {
      const k = Math.min(d, 2200 / Math.max(R.w, R.h));
      const lc = scratch('draw', R.w * k, R.h * k);
      renderStrokes(lc.getContext('2d'), strokes, lc.width, lc.height);
      ctx.drawImage(lc, R.x, R.y, R.w, R.h);
    }
    if (S.layers.length) {
      ctx.save();
      ctx.beginPath(); ctx.rect(R.x, R.y, R.w, R.h); ctx.clip();
      ctx.translate(R.x, R.y);
      renderLayers(ctx, R.w, R.h, true);
      ctx.restore();
      const l = S.layers[S.sel];
      if (l && m === 'layers') {
        ctx.save();
        ctx.translate(R.x + l.x * R.w, R.y + l.y * R.h); ctx.rotate(l.rot * Math.PI / 180);
        ctx.setLineDash([6, 4]); ctx.lineWidth = 1.5; ctx.strokeStyle = '#fff';
        ctx.strokeRect(-l.hw - 8, -l.hh - 8, 2 * l.hw + 16, 2 * l.hh + 16);
        ctx.lineDashOffset = 5; ctx.strokeStyle = 'rgba(0,0,0,.6)';
        ctx.strokeRect(-l.hw - 8, -l.hh - 8, 2 * l.hw + 16, 2 * l.hh + 16);
        ctx.restore();
        const [hx, hy] = handleOf(l);
        knob(ctx, hx, hy, 8);
      }
      ctx.strokeStyle = '#ff2d55'; ctx.lineWidth = 1;
      S.guides.forEach(([axis, v]) => {
        ctx.beginPath();
        if (axis === 'x') { ctx.moveTo(R.x + v * R.w, R.y); ctx.lineTo(R.x + v * R.w, R.y + R.h); } else { ctx.moveTo(R.x, R.y + v * R.h); ctx.lineTo(R.x + R.w, R.y + v * R.h); }
        ctx.stroke();
      });
    }
  }
  if (m === 'crop') {
    const [l, t, r, b] = S.crop.box;
    const x = R.x + l * R.w, y = R.y + t * R.h, w = (r - l) * R.w, h = (b - t) * R.h;
    ctx.fillStyle = 'rgba(0,0,0,.55)';
    ctx.beginPath(); ctx.rect(R.x, R.y, R.w, R.h); ctx.rect(x, y, w, h); ctx.fill('evenodd');
    ctx.strokeStyle = '#fff'; ctx.lineWidth = 2; ctx.strokeRect(x, y, w, h);
    if (S.crop.grid) {
      ctx.lineWidth = 1; ctx.strokeStyle = 'rgba(255,255,255,.6)'; ctx.beginPath();
      for (let i = 1; i < 3; i++) { ctx.moveTo(x + w * i / 3, y); ctx.lineTo(x + w * i / 3, y + h); ctx.moveTo(x, y + h * i / 3); ctx.lineTo(x + w, y + h * i / 3); }
      ctx.stroke();
    }
    [[x, y], [x + w / 2, y], [x + w, y], [x, y + h / 2], [x + w, y + h / 2], [x, y + h], [x + w / 2, y + h], [x + w, y + h]].forEach(([kx, ky]) => knob(ctx, kx, ky, 6));
  }
  if (m === 'quad') {
    const pts = S.crop.quad.map(([fx, fy]) => [R.x + fx * R.w, R.y + fy * R.h]);
    ctx.fillStyle = 'rgba(0,0,0,.5)';
    ctx.beginPath(); ctx.rect(R.x, R.y, R.w, R.h);
    pts.forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y))); ctx.closePath(); ctx.fill('evenodd');
    ctx.beginPath(); pts.forEach(([x, y], i) => (i ? ctx.lineTo(x, y) : ctx.moveTo(x, y))); ctx.closePath();
    ctx.strokeStyle = '#fff'; ctx.lineWidth = 2; ctx.stroke();
    pts.forEach(([x, y]) => knob(ctx, x, y, 8));
  }
  const st = S.st;
  if (S.tab === 'ai' && st && st.ready) {
    if (st.tool === 'cutout' || st.tool === 'blemish') {
      if (st.mask) { ctx.globalAlpha = 1; ctx.drawImage(st.mask, R.x, R.y, R.w, R.h); }
      const strokes = st.poly ? st.strokes.concat([st.poly]) : st.strokes;
      if (strokes.length) paintStrokes(ctx, strokes, st.tool === 'cutout' ? '#34C759' : '#FF3B30');
    }
    if (st.tool === 'removetext') {
      ctx.fillStyle = 'rgba(255,59,48,.42)'; ctx.strokeStyle = '#FF3B30'; ctx.lineWidth = 1.5;
      st.picks.forEach((q) => {
        ctx.beginPath(); q.forEach(([fx, fy], i) => (i ? ctx.lineTo(R.x + fx * R.w, R.y + fy * R.h) : ctx.moveTo(R.x + fx * R.w, R.y + fy * R.h)));
        ctx.closePath(); ctx.fill(); ctx.stroke();
      });
    }
    const mark = st.tool === 'relight' ? st.light : st.tool === 'portrait' ? st.focus : null;
    if (mark) {
      const x = R.x + mark[0] * R.w, y = R.y + mark[1] * R.h;
      ctx.lineWidth = 2;
      for (const [col, extra] of [['rgba(0,0,0,.55)', 1], ['#fff', 0]]) {
        ctx.strokeStyle = col; ctx.beginPath(); ctx.arc(x, y, 13 + extra, 0, Math.PI * 2); ctx.stroke();
        if (st.tool === 'relight') for (let i = 0; i < 8; i++) {
          const a = i * Math.PI / 4;
          ctx.beginPath(); ctx.moveTo(x + Math.cos(a) * 18, y + Math.sin(a) * 18); ctx.lineTo(x + Math.cos(a) * 24, y + Math.sin(a) * 24); ctx.stroke();
        }
      }
      if (st.tool === 'portrait') knob(ctx, x, y, 3);
    }
  }
}

// ---- pointer --------------------------------------------------------------------------------------------------------------
function onDown(e) {
  if (!S.info || S.busy) return;
  if (drag && drag.id !== undefined && drag.id !== e.pointerId) return;      // a second finger or the palm: one stroke at a time
  if (e.pointerType === 'mouse' && e.button !== 0 && e.button !== 1) return;
  e.preventDefault();
  if (D.pointing) {                                // the Ask Demi box asked where something is
    const p0 = at(e);
    if (inside(p0)) { D.spot = [p0.fx, p0.fy]; D.pointing = false; demiDraw(); }
    return;
  }
  try { el.over.setPointerCapture(e.pointerId); } catch { /* fine */ }
  const p = at(e), m = mode();
  if (e.button === 1 || S.space || m === 'pan') { drag = { kind: 'pan', sx: e.clientX, sy: e.clientY, px: S.pan.x, py: S.pan.y }; return; }
  if (m === 'crop') {
    const h = cropHandle(p);
    if (h) drag = { kind: 'crop', h, box: S.crop.box.slice(), fx: p.fx, fy: p.fy };
    else drag = { kind: 'pan', sx: e.clientX, sy: e.clientY, px: S.pan.x, py: S.pan.y };
    return;
  }
  if (m === 'quad') {
    let best = -1, bd = ON_TOUCH ? 30 : 18;
    S.crop.quad.forEach(([fx, fy], i) => { const dd = Math.hypot(p.x - (R.x + fx * R.w), p.y - (R.y + fy * R.h)); if (dd < bd) { bd = dd; best = i; } });
    drag = best >= 0 ? { kind: 'quad', i: best } : { kind: 'pan', sx: e.clientX, sy: e.clientY, px: S.pan.x, py: S.pan.y };
    return;
  }
  if (m === 'draw') {
    const D = S.draw, f = [clamp(p.fx, 0, 1), clamp(p.fy, 0, 1)];
    if (D.tool === 'poly') {
      if (!D.poly) D.poly = { tool: 'poly', colour: D.colour, size: D.size, opacity: D.opacity, points: [f], closed: false };
      else {
        const [x0, y0] = D.poly.points[0];
        if (D.poly.points.length >= 3 && Math.hypot((f[0] - x0) * R.w, (f[1] - y0) * R.h) < 14) finishPoly();
        else D.poly.points.push(f);
      }
      paint(); drawSide();
      return;
    }
    const s = { tool: D.tool, colour: D.colour, size: D.size, opacity: D.opacity, points: [f] };
    if (D.tool === 'line') s.points.push(f.slice());
    D.strokes.push(s); D.redo = [];
    drag = { kind: 'stroke', s, line: D.tool === 'line' };
    paint();
    return;
  }
  if (m === 'layers') {
    const cur = S.layers[S.sel];
    if (cur) {
      const [hx, hy] = handleOf(cur);
      if (Math.hypot(p.x - hx, p.y - hy) < (ON_TOUCH ? 24 : 14)) {
        const cx = R.x + cur.x * R.w, cy = R.y + cur.y * R.h;
        drag = { kind: 'lh', l: cur, d0: Math.hypot(p.x - cx, p.y - cy), a0: Math.atan2(p.y - cy, p.x - cx), size: cur.size, rot: cur.rot };
        return;
      }
    }
    const i = layerAt(p);
    if (i !== S.sel) { S.sel = i; S.pickEmoji = false; drawSide(); }
    if (i >= 0) { const l = S.layers[i]; drag = { kind: 'lm', l, dx: p.fx - l.x, dy: p.fy - l.y }; }
    paint();
    return;
  }
  const st = S.st;
  if (m === 'paint') {
    const f = [clamp(p.fx, 0, 1), clamp(p.fy, 0, 1)];
    const long = Math.max(R.w, R.h);
    if (st.shape === 'poly') {
      if (!st.poly) st.poly = { points: [f], radius: 4 / long, closed: false };
      else {
        const [x0, y0] = st.poly.points[0];
        if (st.poly.points.length >= 3 && Math.hypot((f[0] - x0) * R.w, (f[1] - y0) * R.h) < 14) { st.poly.closed = true; st.strokes.push(st.poly); st.poly = null; st.redo = []; drawSide(); } else st.poly.points.push(f);
      }
      paint();
      return;
    }
    const s = { points: [f], radius: st.brush / long, exclude: st.shape === 'eraser' };
    if (st.shape === 'line') s.points.push(f.slice());
    st.strokes.push(s); st.redo = [];
    drag = { kind: 'paint', s, line: st.shape === 'line' };
    paint();
    return;
  }
  if (m === 'tap') drag = { kind: 'tap', sx: e.clientX, sy: e.clientY, p };
}
function onMove(e) {
  if (!S.info) return;
  const p = at(e);
  if (S.st && S.st.ready && mode() === 'paint') { S.st.hover = inside(p) ? p : null; ring(S.st.hover); }
  if (drag && drag.id !== undefined && drag.id !== e.pointerId) return;
  if (!drag) { const c = cursorFor(p); if (onMove.c !== c || el.over.style.cursor !== c) { onMove.c = c; el.over.style.cursor = c; } return; }
  if (drag.kind === 'pan') { S.pan.x = drag.px + e.clientX - drag.sx; S.pan.y = drag.py + e.clientY - drag.sy; layout(); return; }
  if (drag.kind === 'crop') dragCrop(p);
  else if (drag.kind === 'quad') S.crop.quad[drag.i] = [clamp(p.fx, 0, 1), clamp(p.fy, 0, 1)];
  else if (drag.kind === 'stroke' || drag.kind === 'paint') {
    const f = [clamp(p.fx, 0, 1), clamp(p.fy, 0, 1)], pts = drag.s.points;
    if (drag.line) pts[1] = f;
    else {
      // every position the mouse reported since the last screen refresh, so a fast stroke stays a smooth curve
      const many = e.getCoalescedEvents ? e.getCoalescedEvents() : [];
      for (const ev of (many.length ? many : [e])) {
        const q = at(ev), g = [clamp(q.fx, 0, 1), clamp(q.fy, 0, 1)], last = pts[pts.length - 1];
        if (Math.hypot((g[0] - last[0]) * R.w, (g[1] - last[1]) * R.h) >= 1.5) pts.push(g);
      }
    }
  } else if (drag.kind === 'lm') {
    drag.l.x = clamp(p.fx - drag.dx, -0.2, 1.2); drag.l.y = clamp(p.fy - drag.dy, -0.2, 1.2);
    snapLayer(drag.l);
  } else if (drag.kind === 'lh') {
    const l = drag.l, cx = R.x + l.x * R.w, cy = R.y + l.y * R.h;
    const dist = Math.hypot(p.x - cx, p.y - cy), ang = Math.atan2(p.y - cy, p.x - cx);
    l.size = clamp(drag.size * dist / Math.max(4, drag.d0), 1, 400);
    let rot = drag.rot + (ang - drag.a0) * 180 / Math.PI;
    if (S.snap) for (const q of [0, 90, 180, 270, 360, -90, -180, -270]) if (Math.abs(rot - q) < 4) rot = q;
    l.rot = rot;
  }
  paint();
}
function onUp(e) {
  const d = drag;
  if (d && d.id !== undefined && d.id !== e.pointerId) return;
  drag = null;
  if (!d || !S.info) return;
  if (d.kind === 'crop' || d.kind === 'quad') { paint(); return; }
  if (d.kind === 'stroke') { drawSide(); return; }
  if (d.kind === 'lm' || d.kind === 'lh') { S.guides = []; paint(); if (d.kind === 'lh') drawSide(); return; }
  const st = S.st;
  if (d.kind === 'paint') { if (!st) return; drawSide(); if (st.tool === 'cutout') cutPreview(); return; }
  if (d.kind === 'tap' && st && Math.hypot(e.clientX - d.sx, e.clientY - d.sy) < 8 && inside(d.p)) tapTool(d.p);
}
function cursorFor(p) {
  const m = mode();
  if (S.space) return 'grab';
  if (m === 'crop') {
    const h = cropHandle(p);
    return { nw: 'nwse-resize', se: 'nwse-resize', ne: 'nesw-resize', sw: 'nesw-resize', n: 'ns-resize', s: 'ns-resize', e: 'ew-resize', w: 'ew-resize', move: 'move' }[h] || 'default';
  }
  if (m === 'draw' || m === 'tap') return inside(p) ? 'crosshair' : 'default';
  if (m === 'paint') return inside(p) ? 'crosshair' : 'default';      // the real pointer stays: a drawn one always trails it
  if (m === 'layers') return layerAt(p) >= 0 ? 'move' : 'default';
  return S.zoom > 1 ? 'grab' : 'default';
}
function finishPoly() {
  const D = S.draw;
  if (!D.poly) return;
  if (D.poly.points.length >= 2) { D.poly.closed = D.poly.points.length >= 3; D.strokes.push(D.poly); D.redo = []; }
  D.poly = null;
}

// ---- AI: jobs, downloads --------------------------------------------------------------------------------------------------
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function drawBusy() {
  if (!el.busy) return;
  const b = S.busy;
  el.busy.hidden = !b;
  if (!b) return;
  el.busy.querySelector('.vv-busy-t').textContent = b.text || 'Working';
  const bar = el.busy.querySelector('.vv-bar-fill');
  bar.style.width = Math.round((b.progress || 0) * 100) + '%';
  bar.parentNode.classList.toggle('vv-unknown', !(b.progress > 0));
}
async function runJob(first, title) {
  S.busy = { id: first.id, text: first.text || title, title, progress: 0 };
  drawBusy(); paint();
  let j = first;
  try {
    while (j.state === 'waiting' || j.state === 'running') {
      await sleep(200);
      j = await getJson('/job?id=' + encodeURIComponent(first.id));
      if (S.busy) { S.busy.progress = j.progress; S.busy.text = j.text || title; drawBusy(); }
    }
  } finally { S.busy = null; drawBusy(); }
  if (j.state === 'cancelled') { const e = new Error('Stopped.'); e.cancelled = true; throw e; }
  if (j.state === 'error') throw new Error(j.error || 'That did not work.');
  return j.result || {};
}
const have = (id) => !!(S.models && S.models.models.find((m) => m.id === id && m.have));
const sizeOf = (ids) => ids.reduce((n, id) => n + ((S.models.models.find((m) => m.id === id) || {}).size || 0), 0);
const lacking = (ids) => ids.filter((id) => !have(id));
async function download(ids) {
  const need = lacking(ids);
  if (!need.length) return;
  await runJob(await sendJson('/models', { do: 'download', ids: need }), 'Downloading');
  S.models = await getJson('/models');
}
function warm(tool, ids) {
  // load the tool's models now (onto the graphics card where there is one), so its first use does not wait
  const ready = (ids || []).filter(have);
  if (ready.length) send('/models', { do: 'warm', tool, ids: ready }).catch(() => {});
}

// ---- AI: tools that run in one go -------------------------------------------------------------------------------------------
async function runTool(tool, ids) {
  await act(async () => {
    await settle();
    const t = S.models.tools[tool];
    await download([...t.needs, ...ids]);
    const res = await runJob(await sendJson('/ai', { sid: sid(), tool, models: ids }), t.label);
    S.info = res.info;
    S.cands = res.candidates; S.cand = 0;
  });
}
async function keep(yes) {
  await act(async () => {
    const c = S.cands[S.cand];
    S.info = await sendJson('/candidate', { sid: sid(), key: c.key, do: yes ? 'keep' : 'discard' });
    S.cands = null;
    if (yes) { S.tool = null; say('Kept: ' + c.label); }
  });
}

// ---- AI: tools with their own controls ----------------------------------------------------------------------------------------
function openTool(tool) {
  S.tool = tool; S.st = null; S.cands = null;
  const t = S.models && S.models.tools[tool];
  if (!t) return;
  if (STUDIO.includes(tool)) {
    S.st = { tool, ready: false, vals: {}, strokes: [], redo: [], poly: null, shape: 'free', brush: tool === 'cutout' ? 22 : 18, restore: false,
      group: 'inside', inside: {}, outside: {}, picks: [], mask: null, count: 0, red: true, depth: false, type: 'lens', keep: false, focus: null, light: null, touched: false };
    (DIALS[tool] || []).forEach(([k, , , def]) => { S.st.vals[k] = def; });
    warm(tool, [...t.needs, ...t.extra]);
    if (!lacking(t.needs).length) prepare();
  } else warm(tool, [...t.needs, ...t.choices.filter((c) => c.have).slice(0, 1).map((c) => c.id)]);
}
async function prepare() {
  const st = S.st;
  await act(async () => {
    await settle();
    await download(S.models.tools[st.tool].needs);
    const res = await runJob(await sendJson('/ai/prepare', { sid: sid(), tool: st.tool }), 'Getting the tool ready');
    if (S.st !== st) return;
    st.prep = res; st.ready = true;
    if (st.tool === 'portrait') { st.keep = !!res.has_subject; st.focus = res.focus; st.vals.focus_depth = Math.round(res.focus_depth * 100); }
    if (st.tool === 'relight') st.light = [0.3, 0.3];
  }).catch(() => {});
  if (S.st === st && !st.ready) { S.st = null; S.tool = null; drawSide(); }
}
const liveWanted = () => ['portrait', 'relight', 'face', 'selective'].includes(S.st.tool);
function studioParams() {
  const st = S.st, v = st.vals;
  if (st.tool === 'portrait') return { type: st.type, strength: v.strength / 100, focus_depth: v.focus_depth / 100, depth_of_field: v.depth_of_field / 100,
    highlights: v.highlights / 100, angle: v.angle * 1.8, keep_subject: st.keep, focus: st.focus, show_depth: st.depth };
  if (st.tool === 'relight') return { strength: v.strength / 100, face_shadow: v.face_shadow / 100, remove: (st.touched || v.strength > 0) ? v.remove / 100 : 0,
    size: v.size / 100, darken: v.darken / 100, warmth: v.warmth / 100, light: st.light };
  if (st.tool === 'face') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, x / 100]));
  if (st.tool === 'selective') return { inside: st.inside, outside: st.outside, show_red: st.red };
  return {};
}
async function liveCall(params) {
  const r = await send('/ai/live', { sid: sid(), tool: S.st.tool, params, max: 1080 });
  if ((r.headers.get('content-type') || '').startsWith('application/json')) return r.json();
  return { blob: await r.blob(), count: +(r.headers.get('X-Viper-Count') || 0) };
}
function liveSoon(wait = 0, extra) {
  clearTimeout(liveSoon.t);
  const st = S.st;
  liveSoon.t = setTimeout(async () => {
    if (!S.st || S.st !== st || !st.ready) return;
    if (st.liveBusy) { st.liveAgain = extra || st.liveAgain || true; return; }
    st.liveBusy = true;
    try {
      const out = await liveCall({ ...studioParams(), ...(extra || {}) });
      if (S.st === st && page && out.blob) {
        setShown(out.blob);
        if (st.tool === 'selective' && out.count !== st.count) { st.count = out.count; drawSide(); }
      }
    } catch (e) { oops(e); }
    st.liveBusy = false;
    if (st.liveAgain && S.st === st) { const again = st.liveAgain; st.liveAgain = null; liveSoon(0, again === true ? undefined : again); }
  }, wait);
}
function tinted(blob, rgb, strength) {
  // a grey mask picture, as a see-through colour wash
  return new Promise((res, rej) => {
    const im = new Image();
    im.onload = () => {
      const c = document.createElement('canvas');
      c.width = im.naturalWidth; c.height = im.naturalHeight;
      const g = c.getContext('2d');
      g.drawImage(im, 0, 0);
      const d = g.getImageData(0, 0, c.width, c.height), a = d.data;
      for (let i = 0; i < a.length; i += 4) { a[i + 3] = a[i] * strength; a[i] = rgb[0]; a[i + 1] = rgb[1]; a[i + 2] = rgb[2]; }
      g.putImageData(d, 0, 0);
      URL.revokeObjectURL(im.src);
      res(c);
    };
    im.onerror = () => rej(new Error('The preview could not be shown.'));
    im.src = URL.createObjectURL(blob);
  });
}
async function cutPreview() {
  const st = S.st;
  if (!st.strokes.length) { st.mask = null; paint(); return; }
  if (st.cutBusy) { st.cutAgain = true; return; }
  st.cutBusy = true;
  try {
    const out = await liveCall({ strokes: st.strokes });
    if (S.st === st && out.blob) { st.mask = await tinted(out.blob, [0, 122, 255], 0.5); paint(); }
  } catch (e) { oops(e); }
  st.cutBusy = false;
  if (st.cutAgain && S.st === st) { st.cutAgain = false; cutPreview(); }
}
async function tapTool(p) {
  const st = S.st, f = [p.fx, p.fy];
  try {
    if (st.tool === 'relight') { st.light = f; paint(); liveSoon(0); return; }
    if (st.tool === 'portrait') {
      const out = await liveCall({ query: 'focus', at: f });
      st.focus = out.focus; st.keep = out.keep_subject; st.vals.focus_depth = Math.round(out.focus_depth * 100);
      drawSide(); paint(); liveSoon(0);
      return;
    }
    if (st.tool === 'selective') { liveSoon(0, { tap: f }); return; }
    if (st.tool === 'removetext') {
      el.over.style.cursor = 'progress';
      const out = await liveCall({ tap: f });
      st.picks = out.picks || [];
      if (out.note) say(out.note);
      drawSide(); paint();
    }
  } catch (e) { oops(e); }
}
async function applyStudio(params, title, stay) {
  const st = S.st;
  await act(async () => {
    const res = await runJob(await sendJson('/ai/apply', { sid: sid(), tool: st.tool, params }), title || S.models.tools[st.tool].label);
    S.info = res.info;
    if (stay) { Object.assign(st, { ready: false, strokes: [], redo: [], poly: null, mask: null, picks: [], count: 0 }); } else { S.st = null; S.tool = null; say('Done. Undo takes it back.'); }
  });
  if (stay && S.st === st) await prepare();
}
async function studioAct(id) {
  const st = S.st;
  if (!st) return;
  if (id === 'get') { await act(async () => { await download(S.models.tools[st.tool].needs); }); if (S.st === st) prepare(); return; }
  if (id === 'undo-stroke') { if (st.poly) st.poly = null; else if (st.strokes.length) st.redo.push(st.strokes.pop()); drawSide(); paint(); if (st.tool === 'cutout') cutPreview(); return; }
  if (st.tool === 'cutout') {
    if (id === 'cut') return applyStudio({ strokes: st.strokes, action: st.restore ? 'restore' : 'cut' }, st.restore ? 'Bringing it back' : 'Cutting out', true);
    if (id === 'refine') { await act(async () => { await download(['birefnet']); }); if (have('birefnet')) return applyStudio({ action: 'refine' }, 'Refining the edges', true); }
  }
  if (st.tool === 'blemish') {
    if (id === 'erase') return applyStudio({ strokes: st.strokes }, 'Erasing', true);
    if (id === 'borders') {
      await act(async () => {
        await download(['sam_enc', 'sam_dec']);
        S.busy = { text: 'Finding the edges', progress: 0 }; drawBusy();
        try {
          const out = await liveCall({ strokes: st.strokes });
          st.mask = await tinted(out.blob, [255, 59, 48], 0.55);
          st.strokes = []; st.redo = []; st.selected = true;
          if (out.count) say('Some paint had no clear edge under it and stays as painted.');
        } finally { S.busy = null; drawBusy(); }
      });
      return;
    }
    if (id === 'clear') { await act(async () => { await liveCall({ clear: true }); st.mask = null; st.selected = false; st.strokes = []; st.poly = null; }); return; }
  }
  if (st.tool === 'removetext') {
    if (id === 'clear') { await act(async () => { await liveCall({ clear: true }); st.picks = []; }); return; }
    if (id === 'apply') return applyStudio({}, 'Removing the text', true);
  }
  if (st.tool === 'selective' && id === 'clear') { st.count = 0; liveSoon(0, { clear: true }); drawSide(); return; }
  if (id === 'apply') return applyStudio(studioParams());
}

// ---- the screen ------------------------------------------------------------------------------------------------------------
function landing() {
  return `<div class="vv-bar"><div class="vv-bar-l"><button type="button" class="vv-pill" data-act="close">${ico('back', 16)}<span>Back to chat</span></button><span class="vv-brand">Viper Vision</span></div>
      <div class="vv-bar-r"><button type="button" class="vv-btn" data-act="models">AI models</button></div></div>
    <div class="vv-land" data-drop>
      <div class="vv-land-card">
        <button type="button" class="vv-add" data-act="pick" aria-label="Add an image">${ico('plus', 44)}</button>
        <h2>Add an image</h2>
        <p>${ON_TOUCH ? 'Pick one picture from this phone to edit.' : 'Pick one picture from this PC to edit, or drop it here.'}<br>JPG, PNG, WebP, GIF or BMP.</p>
        ${S.msg ? `<p class="vv-warn" role="alert">${esc(S.msg)}</p>` : ''}
        <p class="vv-fine">${ON_TOUCH ? 'The picture is sent to Medusa on your PC, which does the work. Your original file is never changed.' : 'The picture stays on this PC. Your original file is never changed: saving makes a new file.'}</p>
      </div>
    </div>`;
}

function adjustPanel() {
  return `<h3>Adjust</h3>${ADJUST.map(([n, i]) => dial(n, 'adj.' + n.toLowerCase(), S.vals[n.toLowerCase()] || 0, -100, i)).join('')}
    <div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="adj-reset">Reset all</button><button type="button" class="vv-btn vv-primary" data-act="adj-apply">Apply</button></div>
    <p class="vv-note">Sliders also become part of the picture when you save or move to another tool.</p>`;
}
function cropPanel() {
  const c = S.crop;
  return `<h3>Rotate and crop</h3>${head('Rotate and flip')}
    ${tileRow([['left', 'Rotate left', 'rotateL'], ['right', 'Rotate right', 'rotate'], ['h', 'Flip sideways', 'flip'], ['v', 'Flip upside down', 'flipV']], '', 'turn')}
    ${c.free ? '' : dial('Straighten', 'crop.angle', c.angle, -45, 'rotate', 45)}
    ${c.free ? '' : head('Shape') + chipRow(CROP_CHIPS.map((x) => [x[0], x[0]]), c.ratio, 'ratio')}
    ${head('Advanced')}${toggle('Free corners (fix perspective)', 'crop.free', c.free)}${c.free ? '<p class="vv-note">Drag the four corners onto the corners of what should become a flat rectangle.</p>' : toggle('Show thirds grid', 'crop.grid', c.grid)}
    <div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="crop-reset">Reset</button><button type="button" class="vv-btn vv-primary" data-act="crop-apply">${c.free ? 'Fix perspective' : 'Crop'}</button></div>`;
}
function layerControls(l) {
  let h = head(layerName(l));
  if (l.type === 'text') {
    h += `<textarea class="vv-text" rows="2" data-f="text" aria-label="Text">${esc(l.text)}</textarea>`;
    h += chipRow(FONTS.map((f) => [f[0], f[1]]), l.font, 'lfont');
    h += toggle('Bold', 'l.bold', l.bold) + toggle('Outline', 'l.outline', l.outline) + toggle('Dark background', 'l.back', l.back);
  }
  if (l.type === 'emoji') h += '<div class="vv-row"><button type="button" class="vv-btn" data-act="emoji-open">Change emoji</button></div>';
  if (l.type === 'shape') {
    h += chipRow(SHAPES, l.kind, 'lkind');
    if (l.kind !== 'line' && l.kind !== 'arrow') h += toggle('Filled in', 'l.filled', l.filled);
  }
  if (l.type !== 'emoji' && l.type !== 'picture') h += dots(l.colour, 'lcol');
  h += dial('Size', 'l.size', Math.round(l.size), 1, '', l.type === 'picture' || l.type === 'shape' ? 150 : 60);
  if (l.type === 'shape' && l.kind !== 'line' && l.kind !== 'arrow') h += dial('Height', 'l.tall', l.tall, 10, '', 300);
  if (l.type === 'shape' && (!l.filled || l.kind === 'line' || l.kind === 'arrow')) h += dial('Line', 'l.line', l.line, 1, '', 100);
  h += dial('Turn', 'l.rot', Math.round(l.rot), -180, '', 180) + dial('Opacity', 'l.opacity', l.opacity, 5, '', 100);
  return h;
}
function drawPanel() {
  const D = S.draw, d = D.mode === 'draw';
  let h = `<h3>Draw and decorate</h3>
    <div class="vv-seg"><button type="button" class="${d ? 'vv-on' : ''}" data-act="draw-mode" data-id="draw">Draw</button><button type="button" class="${d ? '' : 'vv-on'}" data-act="draw-mode" data-id="layers">Text and layers</button></div>`;
  if (d) {
    h += `${head('Tool')}${tileRow(DRAW_TOOLS, D.tool, 'dtool')}`;
    if (D.tool !== 'eraser') h += `${head('Colour')}${dots(D.colour, 'dcol')}`;
    h += dial('Size', 'draw.size', D.size, 1, '') + (D.tool === 'eraser' ? '' : dial('Opacity', 'draw.opacity', D.opacity, 5, ''));
    if (D.tool === 'poly') h += `<p class="vv-note">Click each corner. Click the first corner again, or Finish shape, to close it.</p>`;
    if (D.tool === 'eraser') h += `<p class="vv-note">The eraser rubs out your drawing, not the picture.</p>`;
    h += `<div class="vv-row vv-end">${D.poly ? '<button type="button" class="vv-btn" data-act="poly-done">Finish shape</button>' : ''}
      <button type="button" class="vv-btn" data-act="draw-undo"${D.strokes.length || D.poly ? '' : ' disabled'}>Undo stroke</button>
      <button type="button" class="vv-btn" data-act="draw-clear"${D.strokes.length || D.poly ? '' : ' disabled'}>Clear</button>
      <button type="button" class="vv-btn vv-primary" data-act="draw-apply"${D.strokes.length ? '' : ' disabled'}>Apply</button></div>`;
    return h;
  }
  h += `${head('Add')}${tileRow(LAYER_TOOLS, '', 'addlayer')}${toggle('Snap to edges and centre', 'snap', S.snap)}`;
  if (S.pickEmoji) h += `<div class="vv-emoji">${EMOJI.map((e) => `<button type="button" data-act="emoji" data-id="${e}">${e}</button>`).join('')}</div>`;
  const l = S.layers[S.sel];
  if (l) h += layerControls(l);
  h += head('Layers');
  if (!S.layers.length) h += '<div class="vv-empty">No layers yet. Add text, a picture, an emoji or a shape.</div>';
  else {
    h += `<div class="vv-layers">${S.layers.map((x, i) => `<div class="vv-layer${i === S.sel ? ' vv-on' : ''}"><button type="button" class="vv-layer-n" data-act="lsel" data-id="${i}">${esc(layerName(x))}</button>
      ${iconBtn('up', 'Bring forward', `data-act="lup" data-id="${i}"`)}${iconBtn('down', 'Send back', `data-act="ldown" data-id="${i}"`)}${iconBtn('trash', 'Delete', `data-act="ldel" data-id="${i}"`)}</div>`).reverse().join('')}</div>
      <div class="vv-row vv-end"><button type="button" class="vv-btn vv-primary" data-act="layers-apply">Apply</button></div>
      <p class="vv-note">Drag a layer to move it. Drag its round handle to resize and turn it.</p>`;
  }
  return h;
}
function needCard(ids, label) {
  const names = ids.map((id) => (S.models.models.find((m) => m.id === id) || {}).name || id).join(', ');
  return `<div class="vv-card"><b>${esc(label)}</b><small style="display:block;margin-top:4px">Needs: ${esc(names)} (${mb(sizeOf(ids))}). Downloads once, then works without the internet.</small>
    <button type="button" class="vv-btn vv-primary" data-act="st" data-id="get">Download (${mb(sizeOf(ids))})</button></div>`;
}
function studioPanel(st) {
  const t = S.models.tools[st.tool];
  const miss = lacking(t.needs);
  if (miss.length) return needCard(miss, 'This tool needs a download first');
  if (!st.ready) return '<p class="vv-note">Getting the tool ready…</p>';
  let h = `<p class="vv-note">${esc(HINTS[st.tool])}</p>`;
  const brush = dial('Brush size', 'st.brush', st.brush, 4, '', 60);
  const strokeBtn = `<button type="button" class="vv-btn" data-act="st" data-id="undo-stroke"${st.strokes.length || st.poly ? '' : ' disabled'}>Undo stroke</button>`;
  if (st.tool === 'cutout') {
    h += toggle('Restore (paint what to bring back)', 'st.restore', st.restore) + brush;
    h += `<div class="vv-row vv-end">${strokeBtn}<button type="button" class="vv-btn vv-primary" data-act="st" data-id="cut"${st.strokes.length ? '' : ' disabled'}>${st.restore ? 'Bring back' : 'Cut out'}</button></div>`;
    if (S.info.alpha) h += `<div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="st" data-id="refine">Refine edges${have('birefnet') ? '' : ` (download ${mb(sizeOf(['birefnet']))})`}</button></div>
      <p class="vv-note">Refine edges redraws the outline of what is left, hair and fur included.</p>`;
  } else if (st.tool === 'blemish') {
    h += chipRow([['free', 'Free'], ['line', 'Line'], ['poly', 'Polygon'], ['eraser', 'Eraser']], st.shape, 'st-shape') + (st.shape === 'poly' ? '' : brush);
    const any = st.strokes.length || st.selected;
    h += `<div class="vv-row vv-end">${strokeBtn}<button type="button" class="vv-btn" data-act="st" data-id="clear"${any || st.poly ? '' : ' disabled'}>Clear</button></div>
      <div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="st" data-id="borders"${st.strokes.length ? '' : ' disabled'}>Auto Borders${lacking(['sam_enc', 'sam_dec']).length ? ` (download ${mb(sizeOf(lacking(['sam_enc', 'sam_dec'])))})` : ''}</button>
      <button type="button" class="vv-btn vv-primary" data-act="st" data-id="erase"${any ? '' : ' disabled'}>Erase</button></div>`;
  } else if (st.tool === 'portrait') {
    h += chipRow([['lens', 'Lens'], ['smooth', 'Smooth'], ['motion', 'Motion'], ['zoom', 'Zoom']], st.type, 'st-type');
    if (st.prep.has_subject) h += toggle('Subject sharp', 'st.keep', st.keep);
    h += toggle('Show depth map', 'st.depth', st.depth);
    DIALS.portrait.forEach(([k, label, min]) => {
      if ((k === 'highlights' && st.type !== 'lens') || (k === 'angle' && st.type !== 'motion')) return;
      h += dial(label, 'sv.' + k, st.vals[k], min);
    });
    h += '<div class="vv-row vv-end"><button type="button" class="vv-btn vv-primary" data-act="st" data-id="apply">Apply</button></div>';
  } else if (st.tool === 'selective') {
    h += `<p class="vv-note"><b>${st.count ? st.count + (st.count === 1 ? ' thing' : ' things') + ' selected' : 'Nothing selected yet'}</b></p>`;
    h += chipRow([['inside', 'Selection'], ['outside', 'Everything else']], st.group, 'st-group') + toggle('Show selection in red', 'st.red', st.red);
    ADJUST.slice(0, 9).forEach(([n, i]) => { h += dial(n, 'sg.' + n.toLowerCase(), st[st.group][n.toLowerCase()] || 0, -100, i); });
    h += '<div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="st" data-id="clear">Clear selection</button><button type="button" class="vv-btn vv-primary" data-act="st" data-id="apply">Apply</button></div>';
  } else if (st.tool === 'removetext') {
    h += `<p class="vv-note"><b>${st.picks.length ? st.picks.length + (st.picks.length === 1 ? ' piece' : ' pieces') + ' of text marked' : 'No text marked yet'}</b></p>
      <div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="st" data-id="clear"${st.picks.length ? '' : ' disabled'}>Clear</button><button type="button" class="vv-btn vv-primary" data-act="st" data-id="apply"${st.picks.length ? '' : ' disabled'}>Remove</button></div>`;
  } else {
    DIALS[st.tool].forEach(([k, label, min]) => {
      if (k === 'face_shadow' && !st.prep.has_faces) return;
      h += dial(label, 'sv.' + k, st.vals[k], min);
    });
    if (st.tool === 'relight' && !st.prep.has_faces && lacking(['bisenet']).length) h += '<p class="vv-note">Face shadow appears here once the Face retouch model is downloaded (AI models).</p>';
    h += '<div class="vv-row vv-end"><button type="button" class="vv-btn vv-primary" data-act="st" data-id="apply">Apply</button></div>';
  }
  return h;
}
function aiPanel() {
  if (!S.models) return '<h3>AI tools</h3><p class="vv-note">Loading…</p>';
  if (S.cands) {
    return `<h3>Pick the best</h3><p class="vv-note">Click a result to look at it. Hold Compare (top right) to see the picture before.</p>
      <div class="vv-list">${S.cands.map((c, i) => `<button type="button" class="vv-item${i === S.cand ? ' vv-on' : ''}" data-act="cand" data-id="${i}">${ico('image', 20)}<span>${esc(c.label)}</span><small>${c.w} × ${c.h}</small></button>`).join('')}</div>
      <div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="discard">Discard</button><button type="button" class="vv-btn vv-primary" data-act="keep">Keep this one</button></div>`;
  }
  if (!S.tool) {
    return `<h3>AI tools</h3><p class="vv-note">The models were put on this PC when Medusa was installed, so the tools work without the internet. Everything runs on this PC.</p>
      <div class="vv-list">${AI_TOOLS.map(([k, l, i]) => {
    const t = S.models.tools[k], miss = lacking(t.needs);
    const note = miss.length ? mb(sizeOf(miss)) : t.choices.length > 1 ? t.choices.length + ' choices' : (t.choices.length && !t.choices[0].have) ? mb(t.choices[0].size) : 'Ready';
    return `<button type="button" class="vv-item" data-act="tool" data-id="${k}">${ico(i, 20)}<span>${esc(l)}</span><small>${esc(note)}</small></button>`;
  }).join('')}</div>`;
  }
  const [k, label, icon] = AI_TOOLS.find((t) => t[0] === S.tool);
  const t = S.models.tools[k];
  let body;
  if (S.st) body = studioPanel(S.st);
  else if (!t.choices.length) {
    const miss = lacking(t.needs);
    body = `<p class="vv-note">Finds the faces and darkens red pupils. Nothing else is touched.</p>
      <div class="vv-row vv-end"><button type="button" class="vv-btn vv-primary" data-act="run" data-id="">${miss.length ? `Download (${mb(sizeOf(miss))}) and run` : 'Run'}</button></div>`;
  } else {
    const needs = lacking(t.needs);
    body = `<p class="vv-note">Pick a model.</p>
      ${t.choices.length > 1 ? `<button type="button" class="vv-card vv-card-on" data-act="run" data-id="*"><b>Try all ${t.choices.length}</b><small>Runs every model, then you compare them and keep the best${lacking(t.choices.map((c) => c.id)).length ? ` (downloads ${mb(sizeOf(lacking([...t.needs, ...t.choices.map((c) => c.id)])))})` : ''}</small></button>` : ''}
      ${t.choices.map((c) => { const ok = have(c.id) && !needs.length; return `<div class="vv-card"><div class="vv-row vv-between"><b>${esc(c.label)}</b><small>${ok ? 'Ready ✓' : mb(sizeOf(lacking([...t.needs, c.id])))}</small></div>
        <button type="button" class="vv-btn vv-primary" data-act="run" data-id="${c.id}">${ok ? 'Use this' : 'Download and use'}</button></div>`; }).join('')}`;
  }
  return `<button type="button" class="vv-crumb" data-act="tool" data-id="">${ico('back', 14)}<span>AI tools</span></button>
    <h3>${ico(icon, 20)} ${esc(label)}</h3>${body}`;
}
function drawSide() {
  if (!el.side || !S.info) return;
  const top = el.side.scrollTop;
  const active = document.activeElement;
  const typing = active && el.side.contains(active) && active.matches('textarea') ? [active.selectionStart, active.selectionEnd] : null;
  el.side.innerHTML = S.tab === 'adjust' ? adjustPanel() : S.tab === 'crop' ? cropPanel() : S.tab === 'draw' ? drawPanel() : aiPanel();
  el.side.scrollTop = top;
  if (typing) { const ta = el.side.querySelector('textarea'); if (ta) { ta.focus(); ta.setSelectionRange(typing[0], typing[1]); } }
  el.rail.querySelectorAll('.vv-rail-b').forEach((b) => b.classList.toggle('vv-on', b.dataset.id === S.tab));
  paint();
}
function drawBar() {
  if (!el.bar || !S.info) return;
  const m = S.info, w = waiting();
  const canUndo = m.undo > 0 || !!w, canRedo = m.redo > 0 || S.draw.redo.length > 0;
  el.bar.innerHTML = `<div class="vv-bar-l"><button type="button" class="vv-pill" data-act="close" title="Back to chat">${ico('back', 16)}<span>Back to chat</span></button><span class="vv-brand">Viper Vision</span>
        <span class="vv-file" title="${esc(m.name)}"><b>${esc(m.name)}</b><small>${m.w} × ${m.h}${m.changed || w ? ' · edited' : ''}</small></span></div>
      <div class="vv-bar-r"><div class="vv-group">${iconBtn('undo', m.undo_label && !w ? 'Undo: ' + m.undo_label : 'Undo', `data-act="undo"${canUndo ? '' : ' disabled'}`)}${iconBtn('redo', m.redo_label ? 'Redo: ' + m.redo_label : 'Redo', `data-act="redo"${canRedo ? '' : ' disabled'}`)}</div>
        <div class="vv-group"><button type="button" class="vv-tbtn" data-hold="compare" title="Hold to see the picture as it was opened"${m.changed ? '' : ' disabled'}>Compare</button>
        <button type="button" class="vv-tbtn" data-act="revert"${m.changed || w ? '' : ' disabled'}>Revert</button><button type="button" class="vv-tbtn vv-strong" data-act="save">Save</button>${iconBtn('more', 'More', 'data-act="more"')}</div></div>`;
}
function editor() {
  return `<div class="vv-bar"></div>
    <div class="vv-work">
      <nav class="vv-rail" aria-label="Tool groups">${TABS.map(([id, label, icon]) => `<button type="button" class="vv-rail-b${id === 'ai' ? ' vv-rail-ai' : ''}" data-act="tab" data-id="${id}">${ico(icon, 24)}<span>${esc(label)}</span></button>`).join('')}</nav>
      <div class="vv-stage" data-drop>
        <div class="vv-clip"><img alt="" draggable="false"></div>
        <canvas class="vv-over"></canvas><div class="vv-ring" hidden></div>
        <div class="vv-busy" hidden><div class="vv-busy-card"><div class="vv-busy-t"></div><div class="vv-barline"><div class="vv-bar-fill"></div></div><button type="button" class="vv-btn" data-act="cancel">Cancel</button></div></div>
        <div class="vv-toast" role="status" hidden></div>
        <div class="vv-zoom vv-group">${iconBtn('minus', 'Zoom out', 'data-act="zoom" data-id="out"')}<span class="vv-zoom-t">Fit</span>${iconBtn('plus', 'Zoom in', 'data-act="zoom" data-id="in"')}<button type="button" class="vv-tbtn" data-act="zoom" data-id="fit">Fit</button><button type="button" class="vv-tbtn" data-act="zoom" data-id="100">100%</button></div>
      </div>
      <aside class="vv-side" aria-label="Tool settings"></aside>
    </div>`;
}
/** Build the whole screen (first screen or editor). Parts are redrawn on their own after that. */
function render() {
  if (!page) return;
  const root = page.querySelector('.vv-root');
  page.dataset.view = S.info ? 'editor' : 'landing';
  if (!S.info) { el = {}; root.innerHTML = landing(); demiDraw(); return; }
  root.innerHTML = editor();
  const q = (s) => root.querySelector(s);
  el = { bar: q('.vv-bar'), rail: q('.vv-rail'), stage: q('.vv-stage'), clip: q('.vv-clip'), img: q('.vv-clip img'), over: q('.vv-over'), ring: q('.vv-ring'), side: q('.vv-side'),
    busy: q('.vv-busy'), toast: q('.vv-toast'), zoomText: q('.vv-zoom-t') };
  el.over.addEventListener('pointerdown', (e) => { onDown(e); if (drag && drag.id === undefined) drag.id = e.pointerId; });
  el.over.addEventListener('pointermove', onMove);
  el.over.addEventListener('pointerup', onUp);
  el.over.addEventListener('pointercancel', () => { drag = null; });
  el.over.addEventListener('pointerleave', () => { if (S.st) S.st.hover = null; ring(null); });
  el.over.addEventListener('dblclick', () => {
    if (mode() === 'draw' && S.draw.poly) { finishPoly(); drawSide(); }
    const st = S.st;
    if (mode() === 'paint' && st.poly && st.poly.points.length >= 3) { st.poly.closed = true; st.strokes.push(st.poly); st.poly = null; drawSide(); }
  });
  el.stage.addEventListener('wheel', (e) => {
    e.preventDefault();
    const st = el.stage.getBoundingClientRect();
    zoomTo(S.zoom * Math.exp(-e.deltaY * (e.ctrlKey ? 0.01 : 0.0018)), e.clientX - st.left, e.clientY - st.top);
  }, { passive: false });
  drawBar(); drawSide(); showBase(); drawBusy();
  if (S.toast) say(S.toast);
  demiDraw();
}

// ---- menus and windows ---------------------------------------------------------------------------------------------------------
function menu(anchor) {
  page.querySelectorAll('.vv-menu').forEach((m) => m.remove());
  const items = [['Save as… (format, size, details)', 'saveas'], ['Open another image', 'pick'], ['AI models', 'models'], ['Close image', 'closeimg']];
  const m = $(`<div class="vv-menu" role="menu">${items.map(([l, a]) => `<button type="button" role="menuitem" data-act="${a}">${esc(l)}</button>`).join('')}</div>`);
  page.appendChild(m);
  const r = anchor.getBoundingClientRect();
  m.style.top = Math.min(r.bottom + 6, window.innerHeight - m.offsetHeight - 8) + 'px';
  m.style.left = Math.max(8, Math.min(r.right - m.offsetWidth, window.innerWidth - m.offsetWidth - 8)) + 'px';
}
function sheet(html) {
  page.querySelectorAll('.vv-sheet-wrap').forEach((x) => x.remove());
  const w = $(`<div class="vv-sheet-wrap"><div class="vv-sheet">${html}</div></div>`);
  w.addEventListener('mousedown', (e) => { if (e.target === w && !w.dataset.locked) w.remove(); });
  page.appendChild(w);
  return w;
}
async function modelsSheet(note) {
  let m;
  try { m = S.models = await getJson('/models'); } catch (e) { return oops(e); }
  const missing = m.models.filter((x) => !x.have), mine = m.models.filter((x) => x.have && !x.shipped);
  const eng = m.engine && m.engine.provider ? `<p class="vv-note">AI tools are running on: <b>${m.engine.provider === 'DirectML' ? 'the graphics card' : 'the processor'}</b>${m.engine.loaded && m.engine.loaded.length ? ' · ' + m.engine.loaded.length + ' in memory' : ''}.</p>` : '';
  sheet(`<h3>AI models</h3>
    <p class="vv-note">The AI tools use these. Medusa's installer downloads them from your own GitHub repository and checks each one. If one is missing, you can download it here, from the same place.</p>
    <p class="vv-note"><b>${(m.here / 1073741824).toFixed(2)} GB of ${(m.total / 1073741824).toFixed(2)} GB here.</b></p>${eng}
    ${note ? `<p class="vv-note vv-good">${esc(note)}</p>` : ''}
    <div class="vv-row">${missing.length ? `<button type="button" class="vv-btn vv-primary" data-act="m-all">Download all (${mb(missing.reduce((n, x) => n + x.size, 0))})</button>` : ''}
      <button type="button" class="vv-btn" data-act="m-find">Find models on this PC</button>
      ${mine.length ? '<button type="button" class="vv-btn" data-act="m-wipe">Delete all downloads</button>' : ''}</div>
    <div class="vv-models">${m.models.map((x) => `<div class="vv-model"><span>${esc(x.name)}</span><small>${mb(x.size)}</small>
      ${x.shipped ? '<small>Built in ✓</small>' : x.have ? `<button type="button" class="vv-link" data-act="m-del" data-id="${x.id}">Delete</button>` : `<button type="button" class="vv-link" data-act="m-get" data-id="${x.id}">Download</button>`}</div>`).join('')}</div>
    <div class="vv-row vv-end"><button type="button" class="vv-btn" data-close>Close</button></div>`);
}
async function modelsDo(a, id) {
  const w = page.querySelector('.vv-sheet-wrap');
  let note = '';
  try {
    if (a === 'm-get' || a === 'm-all') {
      const ids = a === 'm-all' ? S.models.models.filter((x) => !x.have).map((x) => x.id) : [id];
      const first = await sendJson('/models', { do: 'download', ids });
      const row = $('<div class="vv-dl"><div class="vv-busy-t">Downloading</div><div class="vv-barline"><div class="vv-bar-fill"></div></div><button type="button" class="vv-btn" data-act="m-stop">Stop</button></div>');
      w.dataset.locked = '1'; w.dataset.job = first.id;
      w.querySelector('.vv-sheet').insertBefore(row, w.querySelector('.vv-models'));
      let j = first;
      while (j.state === 'waiting' || j.state === 'running') {
        await sleep(250);
        j = await getJson('/job?id=' + encodeURIComponent(first.id));
        row.querySelector('.vv-busy-t').textContent = j.text || 'Downloading';
        row.querySelector('.vv-bar-fill').style.width = Math.round(j.progress * 100) + '%';
      }
      note = j.state === 'error' ? j.error : j.state === 'cancelled' ? 'Stopped. What was downloaded so far is kept and picks up where it left off.' : 'Downloaded.';
    } else if (a === 'm-del' || a === 'm-wipe') {
      const ids = a === 'm-wipe' ? S.models.models.filter((x) => x.have && !x.shipped).map((x) => x.id) : [id];
      await sendJson('/models', { do: 'delete', ids });
      note = 'Deleted.';
    } else if (a === 'm-find') {
      const out = await sendJson('/models', { do: 'find' });
      note = out.found && out.found.length ? `Found and added: ${out.found.length}.` : 'None found in Downloads, Desktop or Documents.';
    }
  } catch (e) { note = e.message; }
  if (page) { await modelsSheet(note); drawSide(); }
}
function saveSheet() {
  const m = S.info;
  sheet(`<h3>Save as</h3>
    <p class="vv-note">Saves a new file to your downloads. The file you opened is never changed.</p>
    ${head('Format')}<div class="vv-row" data-pick="fmt">${[['', 'Same as now'], ['JPEG', 'JPG'], ['PNG', 'PNG'], ['WEBP', 'WebP']].map(([v, l], i) => `<button type="button" class="vv-chip${i ? '' : ' vv-on'}" data-v="${v}">${l}</button>`).join('')}</div>
    ${m.alpha ? '<p class="vv-note">This picture has see-through parts. PNG and WebP keep them; JPG puts white behind.</p>' : ''}
    <label class="vv-slide"><span class="vv-slide-n">Quality (JPG and WebP)</span><input type="range" min="40" max="100" value="95" data-save="quality"><output>95</output></label>
    ${head('Size')}<div class="vv-row" data-pick="size">${[[0, `Full (${m.w} × ${m.h})`], [3840, '3840'], [2048, '2048'], [1280, '1280']].filter(([v]) => !v || v < Math.max(m.w, m.h)).map(([v, l], i) => `<button type="button" class="vv-chip${i ? '' : ' vv-on'}" data-v="${v}">${l}</button>`).join('')}</div>
    <p class="vv-note">A number is the longest side in pixels.</p>
    <button type="button" class="vv-line" data-save-switch><span>Keep the photo's details (date, camera, place)</span><span class="vv-switch vv-on"></span></button>
    <div class="vv-row vv-end"><button type="button" class="vv-btn" data-close>Cancel</button><button type="button" class="vv-btn vv-primary" data-act="saveas-go">Save</button></div>`);
}
async function save(opts) {
  await act(async () => {
    await settle();
    const r = await send('/export', { sid: sid(), ...(opts || {}) });
    const name = decodeURIComponent(r.headers.get('X-Viper-Name') || 'picture_edited.jpg');
    const url = URL.createObjectURL(await r.blob());
    const a = document.createElement('a');
    a.href = url; a.download = name;
    document.body.appendChild(a); a.click(); a.remove();
    setTimeout(() => URL.revokeObjectURL(url), 60000);
    say('Saved to your downloads as ' + name);
  });
}

// ---- undo, tabs ----------------------------------------------------------------------------------------------------------------
function leaveStudio() { if (S.st) { S.st = null; S.tool = null; } S.cands = null; }
async function undo() {
  const D = S.draw;
  if (S.cands) return keep(false);
  if (S.tab === 'draw' && (D.poly || D.strokes.length)) { if (D.poly) D.poly = null; else D.redo.push(D.strokes.pop()); drawBar(); drawSide(); return; }
  if (S.tab === 'draw' && S.layers.length) { S.layers.pop(); S.sel = S.layers.length - 1; drawBar(); drawSide(); return; }
  if (adjustOps().length) { S.vals = {}; drawBar(); drawSide(); showBase(); return; }
  await act(async () => { leaveStudio(); S.info = await sendJson('/history', { sid: sid(), do: 'undo' }); });
}
async function redo() {
  const D = S.draw;
  if (S.tab === 'draw' && D.redo.length) { D.strokes.push(D.redo.pop()); drawBar(); drawSide(); return; }
  await act(async () => { await settle(); leaveStudio(); S.info = await sendJson('/history', { sid: sid(), do: 'redo' }); });
}
async function goTab(id) {
  if (id === S.tab && !S.tool && !S.cands) return;
  await act(async () => {
    if (S.cands) { S.info = await sendJson('/candidate', { sid: sid(), do: 'discard' }); S.cands = null; }
    await settle();
    leaveStudio();
    S.tab = id; S.tool = null;
    S.crop = { box: [0, 0, 1, 1], angle: 0, ratio: 'Free', free: false, quad: [[0, 0], [1, 0], [1, 1], [0, 1]], grid: S.crop.grid };
    if (id === 'ai') S.models = await getJson('/models');
  });
}

// ---- clicks ------------------------------------------------------------------------------------------------------------------------
async function onClick(e) {
  if (!page) return;
  const closer = e.target.closest('[data-close]');
  if (closer) { const w = closer.closest('.vv-sheet-wrap'); if (!w.dataset.locked) w.remove(); return; }
  const pickOne = e.target.closest('[data-pick] > button');
  if (pickOne) { pickOne.parentNode.querySelectorAll('.vv-on').forEach((x) => x.classList.remove('vv-on')); pickOne.classList.add('vv-on'); return; }
  const sw = e.target.closest('[data-save-switch]');
  if (sw) { sw.querySelector('.vv-switch').classList.toggle('vv-on'); return; }
  const openMenu = page.querySelector('.vv-menu');
  const b = e.target.closest('[data-act]');
  if (openMenu && !(b && b.dataset.act === 'more')) openMenu.remove();
  if (!b || b.disabled || b.hasAttribute('disabled')) return;
  const a = b.dataset.act, id = b.dataset.id;
  if (a === 'close') { if (sid()) { try { /* nothing is saved by leaving */ } catch { /* */ } } return close(); }
  if (a === 'pick') return pick();
  if (a === 'models') return modelsSheet();
  if (a.startsWith('m-')) {
    if (a === 'm-stop') { const w = page.querySelector('.vv-sheet-wrap'); if (w && w.dataset.job) send('/job/cancel', { id: w.dataset.job }).catch(() => {}); return; }
    return modelsDo(a, id);
  }
  if (a === 'more') { e.stopPropagation(); return menu(b); }
  if (!S.info) return;
  if (a === 'cancel') { if (S.busy && S.busy.id) send('/job/cancel', { id: S.busy.id }).catch(() => {}); return; }
  if (S.busy) return;
  if (a === 'closeimg') { const old = sid(); fresh(); render(); send('/history', { sid: old, do: 'close' }).catch(() => {}); send('/models', { do: 'rest' }).catch(() => {}); return; }
  if (a === 'tab') return goTab(id);
  if (a === 'undo') return undo();
  if (a === 'redo') return redo();
  if (a === 'revert') return act(async () => { leaveStudio(); S.vals = {}; S.draw.strokes = []; S.draw.poly = null; S.layers = []; S.sel = -1; if (S.info.changed) S.info = await sendJson('/history', { sid: sid(), do: 'revert' }); });
  if (a === 'save') return save();
  if (a === 'saveas') return saveSheet();
  if (a === 'saveas-go') {
    const w = b.closest('.vv-sheet');
    const opts = { format: w.querySelector('[data-pick="fmt"] .vv-on').dataset.v, quality: +w.querySelector('[data-save="quality"]').value,
      max_side: +w.querySelector('[data-pick="size"] .vv-on').dataset.v, keep_details: w.querySelector('[data-save-switch] .vv-switch').classList.contains('vv-on') };
    w.parentNode.remove();
    return save(opts);
  }
  if (a === 'zoom') { if (id === 'fit') { S.zoom = 1; S.pan = { x: 0, y: 0 }; layout(); } else if (id === '100') zoomTo(1 / S.fit); else zoomTo(S.zoom * (id === 'in' ? 1.4 : 1 / 1.4)); return; }
  // adjust
  if (a === 'adj-reset') { S.vals = {}; drawBar(); drawSide(); showBase(); return; }
  if (a === 'adj-apply') return act(settle);
  // rotate and crop
  if (a === 'turn') return act(async () => { S.info = await sendJson('/apply', { sid: sid(), ops: [id === 'left' || id === 'right' ? { op: 'rotate', direction: id } : { op: 'flip', axis: id }] }); });
  if (a === 'ratio') { S.crop.ratio = id; if (ratioOf()) fitRatio(); drawSide(); return; }
  if (a === 'crop-reset') { Object.assign(S.crop, { box: [0, 0, 1, 1], angle: 0, ratio: 'Free', quad: [[0, 0], [1, 0], [1, 1], [0, 1]] }); drawSide(); layout(); return; }
  if (a === 'crop-apply') {
    const c = S.crop;
    const full = c.box[0] < 0.001 && c.box[1] < 0.001 && c.box[2] > 0.999 && c.box[3] > 0.999;
    if (c.free ? c.quad.every(([x, y], i) => Math.abs(x - [0, 1, 1, 0][i]) < 0.002 && Math.abs(y - [0, 0, 1, 1][i]) < 0.002) : (full && !c.angle)) { say(c.free ? 'Drag the corners first.' : 'Drag the frame or the Straighten slider first.'); return; }
    return act(async () => {
      S.info = await sendJson('/apply', { sid: sid(), ops: [c.free ? { op: 'perspective', quad: c.quad } : { op: 'crop', box: c.box, angle: c.angle }] });
      Object.assign(S.crop, { box: [0, 0, 1, 1], angle: 0, quad: [[0, 0], [1, 0], [1, 1], [0, 1]] });
      if (ratioOf()) fitRatio();
      S.zoom = 1; S.pan = { x: 0, y: 0 };
    });
  }
  // draw
  const D = S.draw;
  if (a === 'draw-mode') { if (D.poly) finishPoly(); D.mode = id; S.pickEmoji = false; drawSide(); return; }
  if (a === 'dtool') { if (D.poly) finishPoly(); D.tool = id; drawSide(); return; }
  if (a === 'dcol') { D.colour = id; drawSide(); return; }
  if (a === 'poly-done') { finishPoly(); drawBar(); drawSide(); return; }
  if (a === 'draw-undo') return undo();
  if (a === 'draw-clear') { D.strokes = []; D.redo = []; D.poly = null; drawBar(); drawSide(); return; }
  if (a === 'draw-apply' || a === 'layers-apply') return act(settle);
  // layers
  if (a === 'addlayer') {
    if (id === 'picture') { layerPicker.value = ''; layerPicker.click(); return; }
    if (id === 'emoji') { S.pickEmoji = true; S.sel = -1; drawSide(); return; }
    newLayer(id); drawBar(); drawSide();
    if (id === 'text') { const ta = el.side.querySelector('textarea'); if (ta) { ta.focus(); ta.select(); } }
    return;
  }
  if (a === 'emoji') { const l = S.layers[S.sel]; if (l && l.type === 'emoji') l.text = id; else newLayer('emoji', { text: id }); S.pickEmoji = false; drawBar(); drawSide(); return; }
  if (a === 'emoji-open') { S.pickEmoji = true; drawSide(); return; }
  if (a === 'lsel') { S.sel = +id; S.pickEmoji = false; drawSide(); return; }
  if (a === 'ldel') { S.layers.splice(+id, 1); S.sel = Math.min(S.sel, S.layers.length - 1); drawBar(); drawSide(); return; }
  if (a === 'lup' || a === 'ldown') {
    const i = +id, j = a === 'lup' ? i + 1 : i - 1;
    if (j < 0 || j >= S.layers.length) return;
    [S.layers[i], S.layers[j]] = [S.layers[j], S.layers[i]];
    if (S.sel === i) S.sel = j; else if (S.sel === j) S.sel = i;
    drawSide();
    return;
  }
  const L = S.layers[S.sel];
  if (L && a === 'lfont') { L.font = id; drawSide(); return; }
  if (L && a === 'lkind') { L.kind = id; drawSide(); return; }
  if (L && a === 'lcol') { L.colour = id; drawSide(); return; }
  if (a === 'switch') {
    const st = S.st;
    if (id === 'snap') S.snap = !S.snap;
    else if (id === 'crop.grid') S.crop.grid = !S.crop.grid;
    else if (id === 'crop.free') { S.crop.free = !S.crop.free; layout(); } else if (id.startsWith('l.') && L) L[id.slice(2)] = !L[id.slice(2)];
    else if (id.startsWith('st.') && st) {
      const k = id.slice(3);
      st[k] = !st[k];
      if (k === 'restore') { st.strokes = []; st.mask = null; el.img.src = `${API}/view?sid=${sid()}&max=1600&v=${S.info.v}${st.restore ? '&flat=1' : ''}`; } else liveSoon(0);
    }
    drawSide();
    return;
  }
  // AI
  if (a === 'tool') { if (S.cands) return; S.st = null; if (id) openTool(id); else S.tool = null; drawSide(); showBase(); return; }
  if (a === 'run') { const t = S.models.tools[S.tool]; return runTool(S.tool, id === '*' ? t.choices.map((c) => c.id) : id ? [id] : []); }
  if (a === 'cand') { S.cand = +id; drawSide(); showBase(); return; }
  if (a === 'keep') return keep(true);
  if (a === 'discard') return keep(false);
  if (a === 'st') return studioAct(id);
  if (S.st && a === 'st-shape') { if (S.st.poly) S.st.poly = null; S.st.shape = id; drawSide(); return; }
  if (S.st && a === 'st-type') { S.st.type = id; drawSide(); liveSoon(0); return; }
  if (S.st && a === 'st-group') { S.st.group = id; drawSide(); }
}
function onInput(e) {
  const t = e.target;
  if (t.matches('[data-save]')) { t.parentNode.querySelector('output').textContent = t.value; return; }
  if (t.matches('input[type="color"][data-colour]')) {
    const L = S.layers[S.sel];
    if (t.dataset.colour === 'dcol') S.draw.colour = t.value; else if (L) L.colour = t.value;
    paint();
    return;
  }
  if (t.matches('textarea[data-f="text"]')) { const L = S.layers[S.sel]; if (L) { L.text = t.value; paint(); } return; }
  const r = t.closest('input[type="range"][data-k]');
  if (!r || !S.info) return;
  const k = r.dataset.k, v = +r.value;
  r.parentNode.querySelector('output').textContent = r.value;
  const st = S.st;
  if (k.startsWith('adj.')) { const had = !!adjustOps().length; S.vals[k.slice(4)] = v; if (had !== !!adjustOps().length) drawBar(); if (!adjustOps().length) showBase(); else if (!glAdjust()) previewSoon(); } else if (k === 'crop.angle') { S.crop.angle = v; layout(); } else if (k.startsWith('draw.')) S.draw[k.slice(5)] = v;
  else if (k.startsWith('l.')) { const L = S.layers[S.sel]; if (L) { L[k.slice(2)] = v; paint(); } } else if (!st) return;
  else if (k === 'st.brush') st.brush = v;
  else if (k.startsWith('sv.')) {
    const key = k.slice(3);
    st.vals[key] = v;
    if (key === 'remove') st.touched = true;
    if (key === 'focus_depth') st.keep = false;
    liveSoon();
  } else if (k.startsWith('sg.')) { st[st.group][k.slice(3)] = v; liveSoon(); }
}
function onChange(e) {
  // a slider or colour was let go: panels that depend on it are redrawn
  const t = e.target;
  if (t.matches('input[type="color"][data-colour]')) { drawSide(); return; }
  if (t.matches('input[type="range"][data-k="sv.focus_depth"]')) drawSide();
}
function onHold(e) {
  const b = e.target.closest('[data-hold="compare"]');
  if (!b || b.disabled || !S.info || S.busy) return;
  S.compare = true; showBase(); paint();
  const up = () => { S.compare = false; window.removeEventListener('pointerup', up); window.removeEventListener('pointercancel', up); if (page && S.info) showBase(); };
  window.addEventListener('pointerup', up); window.addEventListener('pointercancel', up);
}
function onDrop(e) {
  if (!e.target.closest('[data-drop]')) return;
  e.preventDefault();
  if (e.type === 'drop') take(e.dataTransfer && e.dataTransfer.files);
}
function typingIn(e) { const t = e.target; return t && (t.tagName === 'TEXTAREA' || (t.tagName === 'INPUT' && t.type !== 'range') || t.isContentEditable); }
function onKey(e) {
  if (!page) return;
  if (e.key === 'Escape') {
    e.stopPropagation();
    const open = page.querySelector('.vv-menu, .vv-sheet-wrap:not([data-locked])');
    if (open) return open.remove();
    if (D.pointing) { D.pointing = false; demiDraw(); return; }
    if (D.open) { D.open = false; demiDraw(); return; }
    if (S.busy) return;
    if (S.cands) return keep(false);
    if (S.draw.poly) { S.draw.poly = null; return drawSide(); }
    if (S.st && S.st.poly) { S.st.poly = null; return paint(); }
    if (S.tool) { S.st = null; S.tool = null; drawSide(); showBase(); return; }
    if (!S.info) close();
    return;
  }
  if (!S.info || typingIn(e) || page.querySelector('.vv-sheet-wrap')) return;
  const mod = e.ctrlKey || e.metaKey, k = e.key.toLowerCase();
  if (mod && k === 'z') { e.preventDefault(); e.stopPropagation(); return e.shiftKey ? redo() : undo(); }
  if (mod && k === 'y') { e.preventDefault(); e.stopPropagation(); return redo(); }
  if (mod && k === 's') { e.preventDefault(); e.stopPropagation(); return save(); }
  if (e.key === ' ') { e.preventDefault(); S.space = true; return; }
  if ((e.key === 'Delete' || e.key === 'Backspace') && S.tab === 'draw' && S.draw.mode === 'layers' && S.layers[S.sel]) { e.preventDefault(); S.layers.splice(S.sel, 1); S.sel = -1; drawBar(); drawSide(); return; }
  if (e.key === '+' || e.key === '=') return zoomTo(S.zoom * 1.4);
  if (e.key === '-') return zoomTo(S.zoom / 1.4);
  if (e.key === '0') { S.zoom = 1; S.pan = { x: 0, y: 0 }; layout(); }
}
function onKeyUp(e) { if (e.key === ' ') S.space = false; }
window.addEventListener('blur', () => { S.space = false; });

export function openViperVision() {
  if (page) return;
  fresh();
  if (!document.getElementById('ls-viper-css')) {
    const link = document.createElement('link');
    link.id = 'ls-viper-css'; link.rel = 'stylesheet'; link.href = new URL('./viper.css?v=8', import.meta.url).href;
    document.head.appendChild(link);
  }
  page = $('<div id="ls-viper-page" role="dialog" aria-modal="true" aria-label="Viper Vision"><div class="vv-root"></div></div>');
  // One file, pictures only. The list of types is checked again once a file comes back.
  picker = $(`<input type="file" accept="${TYPES.join(',')}" hidden>`);
  picker.addEventListener('change', () => take(picker.files));
  layerPicker = $(`<input type="file" accept="${TYPES.join(',')}" hidden>`);
  layerPicker.addEventListener('change', () => {
    const f = layerPicker.files && layerPicker.files[0];
    if (!f || !TYPES.includes(f.type) || !S.info) return;
    const im = new Image();
    im.onload = () => { newLayer('picture', { img: im }); drawBar(); drawSide(); };
    im.onerror = () => say('That picture could not be opened.');
    im.src = URL.createObjectURL(f);
  });
  page.appendChild(picker); page.appendChild(layerPicker);
  page.addEventListener('click', onClick);
  page.addEventListener('input', onInput);
  page.addEventListener('change', onChange);
  page.addEventListener('pointerdown', onHold);
  page.addEventListener('dragover', onDrop);
  page.addEventListener('drop', onDrop);
  document.addEventListener('keydown', onKey, true);
  document.addEventListener('keyup', onKeyUp, true);
  window.addEventListener('resize', layout);
  window.addEventListener('resize', demiPlace);
  // While this window is open with a picture, Medusa keeps the picture and the loaded AI models.
  keepAlive = setInterval(() => {
    if (sid() && !S.busy) send('/history', { sid: sid(), do: 'info' }).catch((e) => gone(e));
    else if (!sid()) getJson('/models').catch(() => {});      // no picture yet: the window still says it is open
  }, 60000);
  // The window is open: Medusa loads ahead of use every tool that fits on the graphics card beside Demi's
  // model, before a picture is even picked.
  send('/models', { do: 'all' }).catch(() => {});
  document.body.appendChild(page);
  document.body.classList.add('ls-viper-open');     // see viper.css: lets the background animation show
  render();
}
