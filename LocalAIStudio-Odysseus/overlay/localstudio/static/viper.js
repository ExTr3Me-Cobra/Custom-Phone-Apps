// Viper Vision inside Medusa: Viper Vision's photo editing tools, laid out for a desktop window
// and drawn with Medusa's own theme (colours, font, borders).
//
// The screen opens on one Add button. It takes a single picture from this PC, and only a
// picture. The editor then shows it with the tools around it: tool groups down the left, the
// picture in the middle, the chosen group's controls on the right.
//
// This is the layout only. The picture is shown straight from the file the user picked and is
// never uploaded, copied or changed; no tool does anything yet.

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
  minus: 'M5 12h14',
  dropper: 'M14 4l6 6-3 1-8 8H5v-4l8-8zM13 7l4 4',
};
const ico = (name, size = 20) => `<svg class="vv-ico" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${P[name] || P.info}"/></svg>`;

// ---- the tools, in the phone app's own order ---------------------------------------------------
const TYPES = ['image/jpeg', 'image/png', 'image/webp', 'image/gif', 'image/bmp'];
const ADJUST = [['Brightness', 'sun'], ['Exposure', 'exposure'], ['Contrast', 'contrast'], ['Highlights', 'highlights'], ['Shadows', 'shadows'],
  ['Saturation', 'drop'], ['Warmth', 'thermo'], ['Tint', 'palette'], ['Sharpness', 'triangle'], ['Vignette', 'vignette']];
const TABS = [['ai', 'AI tools', 'spark'], ['crop', 'Rotate and crop', 'crop'], ['adjust', 'Adjust', 'sun'], ['draw', 'Draw and decorate', 'pen']];
const CROP_CHIPS = ['Free', 'Original', '1:1', '4:3', '3:4', '16:9', '9:16'];
// [key, label, icon, note]. The phone app's three Samsung-only tools are left out on a PC.
const AI_TOOLS = [
  ['bg', 'Auto background remover', 'person', '2 choices'], ['cutout', 'Manual background remover', 'scissors', '130 MB'],
  ['blemish', 'Blemish remover', 'eraser', '~200 MB'], ['portrait', 'Portrait blur', 'blur', '99 MB'],
  ['selective', 'Selective adjust', 'tap', '130 MB'], ['removetext', 'Remove text', 'text', '217 MB'],
  ['relight', 'Relight', 'sun', '99 MB'], ['face', 'Face retouch', 'face', '54 MB'], ['redeye', 'Red eye', 'eye', '1 MB'],
  ['faces', 'Restore faces', 'smile', '2 choices'], ['denoise', 'Denoise', 'grain', '2 choices'], ['deblur', 'Deblur', 'focus', '2 choices'],
  ['jpeg', 'JPEG cleanup', 'blocks', '2 choices'], ['lowlight', 'Low light', 'moon', '1 MB'], ['exposure', 'Fix exposure', 'exposure', '2 MB'],
  ['upscale', 'AI upscale', 'upscale', '3 choices'],
];
// Tools that only ask which model to run.
const CHOICES = {
  bg: [['U2NetP (instant)', 'Ready'], ['BiRefNet (best edges)', '247 MB']],
  faces: [['GFPGAN 1.4 (natural)', '340 MB'], ['CodeFormer (heavy repair)', '376 MB']],
  denoise: [['SCUNet Real (natural)', '91 MB'], ['SCUNet Smooth (cleanest)', '91 MB']],
  deblur: [['NAFNet (motion blur)', '91 MB'], ['Fatality (soft focus)', '33 MB']],
  jpeg: [['FBCNN (best)', '143 MB'], ['DeJPEG Lite (fast)', '11 MB']],
  lowlight: [['Zero-DCE++', '1 MB']],
  exposure: [['Overexposure Correction', '2 MB']],
  redeye: [['Red eye fix', '1 MB']],
  upscale: [['UltraSharp V2 Lite 4× (sharpest)', '16 MB'], ['Real-ESRGAN 4× (quick)', '2 MB'], ['Real-ESRGAN 2× (natural)', '35 MB']],
};
// Tools with their own controls.
const STUDIOS = {
  cutout: { hint: 'Roughly paint over what to keep. The AI finds its exact edge.', pills: ['Cut out', 'Refine edges', 'Restore'], sliders: ['Brush size'], actions: ['Undo stroke', 'Apply'] },
  blemish: { hint: 'Paint over what should go. Auto Borders snaps the edges.', pills: ['Free', 'Line', 'Polygon', 'Eraser'], sliders: ['Brush size'], actions: ['Auto Borders', 'Erase'] },
  portrait: { hint: "Click the picture to choose what's in focus.", pills: ['Lens', 'Smooth', 'Motion', 'Zoom'], switches: ['Subject sharp', 'Show depth map'], sliders: ['Blur', 'Focus', 'Depth', 'Bokeh'], actions: ['Apply'] },
  selective: { hint: 'Click something in the picture to select it.', pills: ['Selection', 'Everything else'], switches: ['Show selection in red'], sliders: ADJUST.slice(0, 9).map((a) => a[0]), actions: ['Clear', 'Apply'] },
  removetext: { hint: 'Text marked in red is removed. Click any of it to keep it.', pills: ['Remove all', 'Keep all'], actions: ['Apply'] },
  relight: { hint: 'Click the picture to move the light.', sliders: ['Light', 'Face shadow', 'Remove light', 'Reach', 'Darken', 'Warmth'], actions: ['Apply'] },
  face: { hint: 'Finds the faces in the picture first.', sliders: ['Skin', 'Eyes', 'Teeth', 'Lips', 'Complexion', 'Facial hair'], actions: ['Apply'] },
};
const DRAW_TOOLS = [['Pen', 'pen'], ['Highlighter', 'marker'], ['Neon', 'neon'], ['Line', 'line'], ['Polygon', 'poly'], ['Eraser', 'eraser']];
const LAYER_TOOLS = [['Text', 'text'], ['Picture', 'image'], ['Emoji', 'smile'], ['Shape', 'shape']];
const COLOURS = ['#ffffff', '#000000', '#FF3B30', '#FF9500', '#FFCC00', '#34C759', '#007AFF', '#AF52DE', '#FF2D55'];
const MODELS = [['GFPGAN v1.4', '340 MB'], ['CodeFormer', '376 MB'], ['SCUNet Color GAN', '91 MB'], ['SCUNet Color PSNR', '91 MB'], ['NAFNET deblurring', '91 MB'], ['Fatality DeBlur', '33 MB'],
  ['FBCNN Color', '143 MB'], ['SBDV DeJPEG', '11 MB'], ['Zero-DCE++', '<1 MB'], ['Overexposure Correction', '2 MB'], ['UltraSharp x4 V2 Lite', '16 MB'], ['RealESRGAN x4v3', '2 MB'],
  ['RealESRGAN x2 Plus', '35 MB'], ['BiRefNet', '247 MB'], ['LaMa (Blemish remover)', '205 MB'], ['Depth Anything V2 (Portrait blur)', '99 MB'], ['YuNet (finds faces)', '1 MB'],
  ['BiSeNet (Face retouch)', '53 MB'], ['SAM 2.1 (Smart select)', '130 MB'], ['PaddleOCR (reads text)', '12 MB']];
const MORE = [['Save as copy', ''], ['Save as… (format, size, details)', ''], ['Open another image', 'pick'], ['AI models', 'models'], ['Close image', 'closeimg']];

// ---- small pieces --------------------------------------------------------------------------------
const iconBtn = (icon, label, attrs = '') => `<button type="button" class="vv-ibtn" title="${esc(label)}" aria-label="${esc(label)}" ${attrs}>${ico(icon)}</button>`;
const chips = (list, on = 0) => `<div class="vv-row" data-group>${list.map((c, i) => `<button type="button" class="vv-chip${i === on ? ' vv-on' : ''}">${esc(c)}</button>`).join('')}</div>`;
const head = (t) => `<div class="vv-sec">${esc(t)}</div>`;
const toggle = (label, on = false) => `<button type="button" class="vv-line" data-switch><span>${esc(label)}</span><span class="vv-switch${on ? ' vv-on' : ''}"></span></button>`;
function slider(label, key, icon, min = -100) {
  const v = state.vals[key] ?? (min < 0 ? 0 : 50);
  return `<label class="vv-slide">${icon ? ico(icon, 18) : ''}<span class="vv-slide-n">${esc(label)}</span>
    <input type="range" min="${min}" max="100" value="${v}" data-k="${esc(key)}" aria-label="${esc(label)}"><output>${v}</output></label>`;
}
const tiles = (list, on = -1) => `<div class="vv-tiles" data-group>${list.map(([l, i], k) => `<button type="button" class="vv-tool${k === on ? ' vv-on' : ''}">${ico(i, 22)}<span>${esc(l)}</span></button>`).join('')}</div>`;
const actions = (list) => `<div class="vv-row vv-end">${list.map((a, i) => `<button type="button" class="vv-btn${i === list.length - 1 ? ' vv-primary' : ''}">${esc(a)}</button>`).join('')}</div>`;

// ---- the page --------------------------------------------------------------------------------------
let page = null;
let picker = null;
const state = { img: null, tab: 'adjust', tool: null, draw: 'draw', vals: {}, msg: '' };

function size(n) { return n > 1048576 ? (n / 1048576).toFixed(1) + ' MB' : Math.max(1, Math.round(n / 1024)) + ' KB'; }

function take(files) {
  const list = Array.from(files || []);
  if (!list.length) return;
  if (list.length > 1) { state.msg = 'One picture at a time. Pick a single file.'; return render(); }
  const f = list[0];
  if (!TYPES.includes(f.type)) { state.msg = 'That file is not a picture this editor can open. Pick a JPG, PNG, WebP, GIF or BMP.'; return render(); }
  const url = URL.createObjectURL(f);
  const probe = new Image();
  probe.onload = () => {
    dropImage();
    state.img = { name: f.name, url, w: probe.naturalWidth, h: probe.naturalHeight, bytes: f.size };
    state.msg = ''; state.tab = 'adjust'; state.tool = null; state.vals = {};
    render();
  };
  probe.onerror = () => { URL.revokeObjectURL(url); state.msg = 'That picture could not be opened. It may be damaged.'; render(); };
  probe.src = url;
}
function dropImage() { if (state.img) { URL.revokeObjectURL(state.img.url); state.img = null; } }
function pick() { picker.value = ''; picker.click(); }
function close() {
  dropImage();
  if (page) { page.remove(); page = null; }
  document.removeEventListener('keydown', onKey, true);
  document.body.classList.remove('ls-viper-open');
}
function onKey(e) {
  if (e.key !== 'Escape' || !page) return;
  e.stopPropagation();
  const open = page.querySelector('.vv-menu, .vv-sheet-wrap');
  if (open) open.remove();
  else if (state.tool) { state.tool = null; render(); }
  else if (!state.img) close();
}

function landing() {
  return `<div class="vv-bar"><div class="vv-bar-l"><button type="button" class="vv-pill" data-act="close">${ico('back', 16)}<span>Back to chat</span></button><span class="vv-brand">Viper Vision</span></div>
      <div class="vv-bar-r"><button type="button" class="vv-btn" data-act="models">AI models</button></div></div>
    <div class="vv-land" data-drop>
      <div class="vv-land-card">
        <button type="button" class="vv-add" data-act="pick" aria-label="Add an image">${ico('plus', 44)}</button>
        <h2>Add an image</h2>
        <p>${ON_TOUCH ? 'Pick one picture from this phone to edit.' : 'Pick one picture from this PC to edit, or drop it here.'}<br>JPG, PNG, WebP, GIF or BMP.</p>
        ${state.msg ? `<p class="vv-warn" role="alert">${esc(state.msg)}</p>` : ''}
        <p class="vv-fine">${ON_TOUCH ? 'Medusa on your PC does the work. Your original file is never changed.' : 'The picture stays on this PC. Your original file is never changed.'}</p>
      </div>
    </div>`;
}

function panel() {
  if (state.tab === 'adjust') {
    return `<h3>Adjust</h3>${ADJUST.map(([n, i]) => slider(n, 'adjust.' + n, i)).join('')}
      <div class="vv-row vv-end"><button type="button" class="vv-btn" data-act="reset">Reset all</button></div>`;
  }
  if (state.tab === 'crop') {
    return `<h3>Rotate and crop</h3>${head('Rotate and flip')}
      ${tiles([['Rotate left', 'rotateL'], ['Rotate right', 'rotate'], ['Flip sideways', 'flip'], ['Flip upside down', 'flip']])}
      ${slider('Straighten', 'crop.straighten', 'rotate')}
      ${head('Shape')}${chips(CROP_CHIPS)}
      ${head('Advanced')}${toggle('Free corners (fix perspective)')}${toggle('Show thirds grid', true)}
      ${actions(['Reset crop', 'Crop'])}`;
  }
  if (state.tab === 'draw') {
    const d = state.draw === 'draw';
    return `<h3>Draw and decorate</h3>
      <div class="vv-seg"><button type="button" class="${d ? 'vv-on' : ''}" data-act="draw" data-id="draw">Draw</button><button type="button" class="${d ? '' : 'vv-on'}" data-act="draw" data-id="layers">Text and layers</button></div>
      ${d ? `${head('Tool')}${tiles(DRAW_TOOLS, 0)}
          ${head('Colour')}<div class="vv-row" data-group>${COLOURS.map((c, i) => `<button type="button" class="vv-dot${i === 2 ? ' vv-on' : ''}" style="background:${c}" aria-label="Colour ${c}"></button>`).join('')}<button type="button" class="vv-dot vv-dot-add" aria-label="More colours">+</button></div>
          ${slider('Size', 'draw.size', '', 0)}${slider('Opacity', 'draw.opacity', '', 0)}
          ${actions(['Clear drawing'])}`
        : `${head('Add')}${tiles(LAYER_TOOLS)}${toggle('Snap to edges and centre', true)}
          ${head('Layers')}<div class="vv-empty">No layers yet. Add text, a picture, an emoji or a shape.</div>`}`;
  }
  // AI tools
  if (!state.tool) {
    return `<h3>AI tools</h3><p class="vv-note">Each tool downloads its model once, then works without the internet.</p>
      <div class="vv-list">${AI_TOOLS.map(([k, l, i, n]) => `<button type="button" class="vv-item" data-act="tool" data-id="${k}">${ico(i, 20)}<span>${esc(l)}</span><small>${esc(n)}</small></button>`).join('')}</div>`;
  }
  const [k, label, icon] = AI_TOOLS.find((t) => t[0] === state.tool);
  let body = '';
  if (CHOICES[k]) {
    const list = CHOICES[k];
    body = `<p class="vv-note">Pick a model. Each one downloads once, then works offline.</p>
      ${list.length > 1 ? `<button type="button" class="vv-card vv-card-on"><b>Try all ${list.length}</b><small>Runs every model, then compare them and keep the best</small></button>` : ''}
      ${list.map(([n, sz]) => `<div class="vv-card"><div class="vv-row vv-between"><b>${esc(n)}</b><small>${sz === 'Ready' ? 'Ready ✓' : esc(sz)}</small></div>
        <button type="button" class="vv-btn vv-primary">${sz === 'Ready' ? 'Use this' : 'Download and use'}</button></div>`).join('')}`;
  } else {
    const s = STUDIOS[k];
    body = `<p class="vv-note">${esc(s.hint)}</p>${s.pills ? chips(s.pills) : ''}${(s.switches || []).map((x) => toggle(x)).join('')}
      ${(s.sliders || []).map((n) => slider(n, k + '.' + n, '', n === 'Brush size' ? 0 : -100)).join('')}${actions(s.actions)}`;
  }
  return `<button type="button" class="vv-crumb" data-act="tool" data-id="">${ico('back', 14)}<span>AI tools</span></button>
    <h3>${ico(icon, 20)} ${esc(label)}</h3>${body}`;
}

function editor() {
  const m = state.img;
  return `<div class="vv-bar"><div class="vv-bar-l"><button type="button" class="vv-pill" data-act="close" title="Back to chat">${ico('back', 16)}<span>Back to chat</span></button><span class="vv-brand">Viper Vision</span>
        <span class="vv-file" title="${esc(m.name)}"><b>${esc(m.name)}</b><small>${m.w} × ${m.h} · ${size(m.bytes)}</small></span></div>
      <div class="vv-bar-r"><div class="vv-group">${iconBtn('undo', 'Undo')}${iconBtn('redo', 'Redo')}</div>
        <div class="vv-group"><button type="button" class="vv-tbtn">Revert</button><button type="button" class="vv-tbtn vv-strong">Save</button>${iconBtn('more', 'More', 'data-act="more"')}</div></div></div>
    <div class="vv-work">
      <nav class="vv-rail" aria-label="Tool groups">${TABS.map(([id, label, icon]) => `<button type="button" class="vv-rail-b${id === 'ai' ? ' vv-rail-ai' : ''}${state.tab === id ? ' vv-on' : ''}" data-act="tab" data-id="${id}">${ico(icon, 24)}<span>${esc(label)}</span></button>`).join('')}</nav>
      <div class="vv-stage${state.tab === 'crop' ? ' vv-cropping' : ''}" data-drop>
        <div class="vv-frame"><img src="${m.url}" alt="${esc(m.name)}" draggable="false"></div>
        <div class="vv-zoom vv-group">${iconBtn('minus', 'Zoom out')}<span>Fit</span>${iconBtn('plus', 'Zoom in')}<button type="button" class="vv-tbtn">100%</button></div>
      </div>
      <aside class="vv-side" aria-label="Tool settings">${panel()}</aside>
    </div>`;
}

function render() {
  if (!page) return;
  const side = page.querySelector('.vv-side');
  const scroll = side ? side.scrollTop : 0;
  page.dataset.view = state.img ? 'editor' : 'landing';
  page.querySelector('.vv-root').innerHTML = state.img ? editor() : landing();
  const now = page.querySelector('.vv-side');
  if (now && render.keep) now.scrollTop = scroll;
  render.keep = false;
}

function menu(anchor) {
  page.querySelectorAll('.vv-menu').forEach((m) => m.remove());
  const m = $(`<div class="vv-menu" role="menu">${MORE.map(([l, a]) => `<button type="button" role="menuitem"${a ? ` data-act="${a}"` : ''}>${esc(l)}</button>`).join('')}</div>`);
  page.appendChild(m);
  const r = anchor.getBoundingClientRect();
  m.style.top = Math.min(r.bottom + 6, window.innerHeight - m.offsetHeight - 8) + 'px';
  m.style.left = Math.max(8, Math.min(r.right - m.offsetWidth, window.innerWidth - m.offsetWidth - 8)) + 'px';
}
function modelsSheet() {
  const w = $(`<div class="vv-sheet-wrap"><div class="vv-sheet"><h3>AI models</h3>
    <p class="vv-note">The AI tools use these. Each one downloads once, then works without the internet.</p>
    <p class="vv-note">0 GB of 2.1 GB here.</p>
    <div class="vv-row"><button type="button" class="vv-btn vv-primary">Download all (2.1 GB)</button><button type="button" class="vv-btn">Find models on this PC</button></div>
    <div class="vv-models">${MODELS.map(([n, sz]) => `<div class="vv-model"><span>${esc(n)}</span><small>${esc(sz)}</small></div>`).join('')}</div>
    <div class="vv-row vv-end"><button type="button" class="vv-btn" data-close>Close</button></div></div></div>`);
  w.addEventListener('mousedown', (e) => { if (e.target === w) w.remove(); });
  page.appendChild(w);
}

function onClick(e) {
  const closer = e.target.closest('[data-close]');
  if (closer) { closer.closest('.vv-sheet-wrap').remove(); return; }
  const openMenu = page.querySelector('.vv-menu');
  const el = e.target.closest('[data-act]');
  if (openMenu && !(el && el.dataset.act === 'more')) openMenu.remove();
  // Looks only: a switch flips, and one chip, tile or colour in a group shows as chosen.
  const sw = e.target.closest('[data-switch]');
  if (sw) { sw.querySelector('.vv-switch').classList.toggle('vv-on'); return; }
  const one = e.target.closest('[data-group] > button');
  if (one && !one.dataset.act) { one.parentNode.querySelectorAll('.vv-on').forEach((x) => x.classList.remove('vv-on')); one.classList.add('vv-on'); return; }
  if (!el) return;
  const a = el.dataset.act;
  if (a === 'close') return close();
  if (a === 'pick') return pick();
  if (a === 'models') return modelsSheet();
  if (a === 'more') { e.stopPropagation(); return menu(el); }
  if (a === 'closeimg') { dropImage(); state.msg = ''; return render(); }
  if (a === 'tab') { state.tab = el.dataset.id; state.tool = null; return render(); }
  if (a === 'tool') { state.tool = el.dataset.id || null; return render(); }
  if (a === 'draw') { state.draw = el.dataset.id; return render(); }
  if (a === 'reset') { Object.keys(state.vals).forEach((k) => { if (k.startsWith('adjust.')) delete state.vals[k]; }); render.keep = true; return render(); }
}
function onInput(e) {
  const r = e.target.closest('input[type="range"][data-k]');
  if (!r) return;
  state.vals[r.dataset.k] = +r.value;
  r.parentNode.querySelector('output').textContent = r.value;
}
function onDrop(e) {
  if (!e.target.closest('[data-drop]')) return;
  e.preventDefault();
  if (e.type === 'drop') take(e.dataTransfer && e.dataTransfer.files);
}

export function openViperVision() {
  if (page) return;
  Object.assign(state, { img: null, tab: 'adjust', tool: null, draw: 'draw', vals: {}, msg: '' });
  if (!document.getElementById('ls-viper-css')) {
    const link = document.createElement('link');
    link.id = 'ls-viper-css'; link.rel = 'stylesheet'; link.href = new URL('./viper.css?v=3', import.meta.url).href;
    document.head.appendChild(link);
  }
  page = $('<div id="ls-viper-page" role="dialog" aria-modal="true" aria-label="Viper Vision"><div class="vv-root"></div></div>');
  // One file, pictures only. The list of types is checked again once a file comes back.
  picker = $(`<input type="file" accept="${TYPES.join(',')}" hidden>`);
  picker.addEventListener('change', () => take(picker.files));
  page.appendChild(picker);
  page.addEventListener('click', onClick);
  page.addEventListener('input', onInput);
  page.addEventListener('dragover', onDrop);
  page.addEventListener('drop', onDrop);
  document.addEventListener('keydown', onKey, true);
  document.body.appendChild(page);
  document.body.classList.add('ls-viper-open');     // see viper.css: lets the background animation show
  render();
}
