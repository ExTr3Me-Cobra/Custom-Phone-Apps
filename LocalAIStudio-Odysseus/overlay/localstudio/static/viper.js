// Viper Vision inside Medusa: the layouts and menus of the Viper Vision phone app, drawn with
// Medusa's own theme (colours, font, borders). This is the shell only. Screens open and menus
// drop down so the layout can be judged, but no tool does anything yet and no photo is read:
// every picture is a placeholder.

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
  dropper: 'M14 4l6 6-3 1-8 8H5v-4l8-8zM13 7l4 4',
};
const ico = (name, size = 20) => `<svg class="vv-ico" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${P[name] || P.info}"/></svg>`;

// ---- what the phone app shows, in its own order ---------------------------------------------
const ADJUST = [['Brightness', 'sun'], ['Exposure', 'exposure'], ['Contrast', 'contrast'], ['Highlights', 'highlights'], ['Shadows', 'shadows'],
  ['Saturation', 'drop'], ['Warmth', 'thermo'], ['Tint', 'palette'], ['Sharpness', 'triangle'], ['Vignette', 'vignette']];
const CROP_TOOLS = [['Rotate left', 'rotateL'], ['Rotate right', 'rotate'], ['Flip', 'flip'], ['Reset crop', 'reset'], ['Advanced', 'sliders']];
const CROP_CHIPS = ['Free', 'Original', '1:1', '4:3', '3:4', '16:9', '9:16'];
// [label, icon, note, screen]. The three Samsung-only tools of the phone app are left out on a PC.
const AI_TOOLS = [
  ['Auto background remover', 'person', '2 choices', 'sheet:bg'], ['Manual background remover', 'scissors', '130 MB', 'studio:cutout'],
  ['Blemish remover', 'eraser', '~200 MB', 'studio:blemish'], ['Portrait blur', 'blur', '99 MB', 'studio:portrait'],
  ['Selective adjust', 'tap', '130 MB', 'studio:selective'], ['Remove text', 'text', '217 MB', 'studio:removetext'],
  ['Relight', 'sun', '99 MB', 'studio:relight'], ['Face retouch', 'face', '54 MB', 'studio:face'], ['Red eye', 'eye', '1 MB', ''],
  ['Restore faces', 'smile', '2 choices', 'sheet:faces'], ['Denoise', 'grain', '2 choices', 'sheet:denoise'], ['Deblur', 'focus', '2 choices', 'sheet:deblur'],
  ['JPEG cleanup', 'blocks', '2 choices', 'sheet:jpeg'], ['Low light', 'moon', '1 MB', 'sheet:lowlight'], ['Fix exposure', 'exposure', '2 MB', 'sheet:exposure'],
  ['AI upscale', 'upscale', '3 choices', 'sheet:upscale'],
];
const SHEETS = {
  bg: ['Auto background remover', [['U2NetP (instant)', 'Ready'], ['BiRefNet (best edges)', '247 MB']]],
  faces: ['Restore faces', [['GFPGAN 1.4 (natural)', '340 MB'], ['CodeFormer (heavy repair)', '376 MB']]],
  denoise: ['Denoise', [['SCUNet Real (natural)', '91 MB'], ['SCUNet Smooth (cleanest)', '91 MB']]],
  deblur: ['Deblur', [['NAFNet (motion blur)', '91 MB'], ['Fatality (soft focus)', '33 MB']]],
  jpeg: ['JPEG cleanup', [['FBCNN (best)', '143 MB'], ['DeJPEG Lite (fast)', '11 MB']]],
  lowlight: ['Low light', [['Zero-DCE++', '1 MB']]],
  exposure: ['Fix exposure', [['Overexposure Correction', '2 MB']]],
  upscale: ['AI upscale', [['UltraSharp V2 Lite 4× (sharpest)', '16 MB'], ['Real-ESRGAN 4× (quick)', '2 MB'], ['Real-ESRGAN 2× (natural)', '35 MB']]],
};
const dials = (names) => names.map((n) => [n, (ADJUST.find((a) => a[0] === n) || [0, 'sliders'])[1]]);
// The full-screen tools: title, hint, pills, dials, buttons in the top bar, and extras.
const STUDIOS = {
  cutout: { title: 'Manual background remover', left: true, top: ['undo'], hint: 'Roughly paint over what to keep — the AI finds its exact edge.', pills: ['Cut out', 'Refine edges', 'Restore'], brush: true },
  blemish: { title: 'Blemish remover', top: ['undo', 'redo'], hint: 'Blemish remover — paint over it. Auto Borders snaps edges.', pills: ['Free', 'Line', 'Polygon', 'Eraser'], actions: ['Cancel', 'Auto Borders', 'Erase'], brush: true },
  portrait: { title: 'Portrait blur', hint: "Tap the photo to choose what's in focus.", pills: ['Lens', 'Smooth', 'Motion', 'Zoom', 'Subject sharp', 'Depth map'], dials: [['Blur', 'blur'], ['Focus', 'focus'], ['Depth', 'layers'], ['Bokeh', 'spark']] },
  selective: { title: 'Selective adjust', hint: 'Tap something to select it.', pills: ['Show red', 'Selection', 'Everything else', 'Clear'], dials: ADJUST.slice(0, 9) },
  removetext: { title: 'Remove text', hint: 'Red text is removed: 0 of 0. Tap any to keep it.', pills: ['Remove all', 'Keep all'] },
  relight: { title: 'Relight', hint: "Tap the photo to move the light. Remove light evens out the photo's own lighting first.", dials: [['Light', 'sun'], ['Face shadow', 'face'], ['Remove light', 'moon'], ['Reach', 'focus'], ['Darken', 'shadows'], ['Warmth', 'thermo']] },
  face: { title: 'Face retouch', dials: [['Skin', 'face'], ['Eyes', 'eye'], ['Teeth', 'smile'], ['Lips', 'heart'], ['Complexion', 'palette'], ['Facial hair', 'grain']] },
  draw: { title: 'Draw', top: ['undo', 'redo', 'eraser'], colours: true, tools: [['Pen', 'pen'], ['Highlighter', 'marker'], ['Neon', 'neon'], ['Line', 'line'], ['Polygon', 'poly'], ['Settings', 'gear']], brush: true },
  markup: { title: 'Text & layers', top: ['undo', 'redo'], snap: true, tools: [['Text', 'text'], ['Picture', 'image'], ['Emoji', 'smile'], ['Shape', 'shape'], ['Layers', 'layers']] },
  advcrop: { title: 'Advanced crop', top: ['undo', 'redo'], options: ['Free Corners', 'Rotation', 'Aspect ratio', 'Crop mask'], actions: ['Crop'] },
};
const VIDEO_TOOLS = [['Trim', 'scissors'], ['Speed', 'speed'], ['Crop', 'crop'], ['Rotate', 'rotate'], ['Stabilize', 'steady'], ['Sound', 'sound']];
const VIDEO_PANELS = {
  Trim: '<div class="vv-strip"><i></i><i></i><i></i><i></i><i></i><i></i><i></i><i></i><i></i><i></i><b class="vv-strip-frame"></b></div><div class="vv-row vv-between vv-dim"><span>0:00.00</span><span>Length 0:12.40</span><span>0:12.40</span></div>',
  Speed: `<div class="vv-row vv-center">${['Whole video', 'Section'].map((p, i) => chip(p, !i)).join('')}</div><div class="vv-row vv-center">${['0.25×', '0.5×', '0.75×', '1×', '1.5×', '2×', '3×', '4×'].map((p) => chip(p, p === '1×')).join('')}</div>`,
  Crop: `<div class="vv-row vv-center">${['Free', 'Original', '1:1', '4:5', '9:16', '16:9', '4:3', '3:4'].map((p, i) => chip(p, !i)).join('')}</div><div class="vv-hint">Drag the corners, the edges or the middle of the frame</div>`,
  Rotate: `<div class="vv-row vv-center">${chip('↺  Left')}<span class="vv-deg">0°</span>${chip('Right  ↻')}</div>`,
  Stabilize: `<div class="vv-row vv-center">${['Off', 'Low', 'Medium', 'High'].map((p, i) => chip(p, !i)).join('')}</div><div class="vv-hint">Steadies shaky video</div>`,
  Sound: `<div class="vv-row vv-center">${chip('Keep sound', true)}${chip('Remove sound')}</div>`,
};
const SETTINGS = [
  ['Viper Vision', ['Group by', 'AI models|Download, check, or find lost models and remove duplicate copies', 'Diagnostic log|What the app was doing when something went wrong, to copy and send', 'Originals kept for "Revert to original"|None kept']],
  ['Look & feel', ['Customize appearance|Viper Vision follows Medusa\'s theme']],
  ['General', ['Change date and time format', 'File loading priority', 'Manage included folders', 'Manage excluded folders', 'Manage hidden folders', 'Show hidden items~', 'Search all files instead of folders on the main screen~']],
  ['Videos', ['Play videos automatically~', 'Remember last video playback position~', 'Loop videos~', 'On video tap']],
  ['Thumbnails', ['Crop thumbnails into squares~', 'Animate GIFs at thumbnails~', 'File thumbnail style', 'Folder thumbnail style']],
  ['Fullscreen media', ['Black background at fullscreen media~', 'Allow instantly changing media by clicking on screen sides~', 'Rotate fullscreen media by']],
  ['Deep zoomable images', ['Allow deep zooming images~', 'Show images in the highest possible quality~', 'Allow 1:1 zooming in with two double taps~']],
  ['Extended details', ['Show extended details over fullscreen media~', 'Manage extended details']],
  ['Security', ['Password protect the whole application~', 'Password protect hidden item visibility~', 'Password protect file deletion and moving~']],
  ['File operations', ['Delete empty folders after deleting their content~', 'Keep old last-modified value at file operations~', 'Always skip delete confirmation dialog~']],
  ['Recycle bin', ['Move deleted items to recycle bin~', 'Show the recycle bin on the folders screen~', 'Empty the recycle bin']],
  ['Migrating', ['Clear cache', 'Export favorites', 'Import favorites', 'Export settings', 'Import settings']],
];
const MODELS = [['GFPGAN v1.4', '340 MB'], ['CodeFormer', '376 MB'], ['SCUNet Color GAN', '91 MB'], ['SCUNet Color PSNR', '91 MB'], ['NAFNET deblurring', '91 MB'], ['Fatality DeBlur', '33 MB'],
  ['FBCNN Color', '143 MB'], ['SBDV DeJPEG', '11 MB'], ['Zero-DCE++', '<1 MB'], ['Overexposure Correction', '2 MB'], ['UltraSharp x4 V2 Lite', '16 MB'], ['RealESRGAN x4v3', '2 MB'],
  ['RealESRGAN x2 Plus', '35 MB'], ['BiRefNet', '247 MB'], ['LaMa (Blemish remover)', '205 MB'], ['Depth Anything V2 (Portrait blur)', '99 MB'], ['YuNet (finds faces)', '1 MB'],
  ['BiSeNet (Face retouch)', '53 MB'], ['RIFE (smooth slow motion)', ''], ['SAM 2.1 (Smart select)', '130 MB'], ['PaddleOCR (reads text, AI search)', '12 MB'], ['SigLIP 2 (AI search)', '']];
const ALBUMS = [['Camera', 412], ['Screenshots', 96], ['Downloads', 58], ['Pictures', 233], ['Edited', 41], ['Videos', 27], ['Wallpapers', 19], ['Recycle bin', 6]];
const MENUS = {
  albumsSel: ['Delete', 'Merge', 'Properties', 'Pin to the top', 'Move to the top', 'Move to the bottom', 'Rename', 'Move to Locked album', 'Hide folder', 'Copy to album', 'Move to album', 'Create shortcut', 'Exclude', 'Lock folder', 'Change cover image', 'Select all'],
  mediaSel: ['Delete', 'Share', 'Properties', 'Rename', 'Hide', 'Move to Locked album', 'Copy to clipboard', 'Copy to album', 'Move to album', 'Open with', 'Set as album thumbnail', 'Set as wallpaper', 'Edit', 'Compare', 'Fuse frames (HDR, focus, low light)', 'Add to favorites', 'Fix Date Taken value', 'Select all'],
  viewer: ['Rename', 'Copy to clipboard', 'Copy to album', 'Move to album', 'Move to Locked album', 'Open with', 'Set as album thumbnail', 'Set as wallpaper', 'Print'],
  rotate: ['Rotate right', 'Rotate left', 'Rotate by 180º'],
  editor: ['Save as copy', 'Save as… (format, size, details)', 'Revert to original', 'Close'],
};
const SORT = [['Name', 'Path', 'Size', 'Number of items', 'Last modified', 'Date taken', 'Random', 'Custom'], ['Ascending', 'Descending']];

function chip(label, on) { return `<button type="button" class="vv-chip${on ? ' vv-on' : ''}">${esc(label)}</button>`; }
function iconBtn(icon, label, attrs = '') { return `<button type="button" class="vv-ibtn" title="${esc(label)}" aria-label="${esc(label)}" ${attrs}>${ico(icon)}</button>`; }
function bubble([label, icon], i, opts = {}) {
  return `<button type="button" class="vv-bubble${opts.on === i ? ' vv-on' : ''}" ${opts.attr ? opts.attr(i) : ''}>
    <span class="vv-bubble-c">${ico(icon, 24)}</span>${opts.nolabel ? '' : `<span class="vv-bubble-l">${esc(label)}</span>`}${opts.note ? `<span class="vv-bubble-n">${esc(opts.note(i) || '')}</span>` : ''}</button>`;
}
const wheel = '<div class="vv-wheel" aria-hidden="true"><b></b></div>';
const photo = (cls = '') => `<div class="vv-photo ${cls}"><div class="vv-photo-pic"></div></div>`;

// ---- the page ---------------------------------------------------------------------------------
let page = null;
const state = { stack: [{ view: 'albums' }], tab: 'adjust', dial: 0, vtool: 'Trim' };
const cur = () => state.stack[state.stack.length - 1];
function go(view, extra = {}) { state.stack.push({ view, ...extra }); render(); }
function back() { if (state.stack.length > 1) { state.stack.pop(); render(); } else close(); }
function close() { if (page) { page.remove(); page = null; } document.removeEventListener('keydown', onKey, true); }
function onKey(e) {
  if (e.key !== 'Escape') return;
  e.stopPropagation();
  const open = page && page.querySelector('.vv-menu, .vv-sheet-wrap');
  if (open) open.remove(); else back();
}

function bar(left, right, title = '') {
  return `<div class="vv-bar"><div class="vv-bar-l">${left}</div><div class="vv-bar-t">${title}</div><div class="vv-bar-r">${right}</div></div>`;
}
const backBtn = (label) => `<button type="button" class="vv-pill" data-act="back">${ico('back', 16)}<span>${esc(label)}</span></button>`;

const VIEWS = {
  albums() {
    const tiles = ALBUMS.map(([n, c], i) => `<button type="button" class="vv-tile" data-act="album" data-name="${esc(n)}" style="--h:${(i * 47) % 360}">
      ${i === 0 ? `<span class="vv-tile-pin">${ico('pin', 14)}</span>` : ''}<span class="vv-tile-name">${esc(n)}<small>${c}</small></span><span class="vv-tile-sel" data-act="menu" data-menu="albumsSel"></span></button>`).join('')
      + `<button type="button" class="vv-tile vv-locked"><span class="vv-tile-lock">${ico('lock', 34)}</span><span class="vv-tile-name">Locked</span></button>`;
    return bar(`${backBtn('Back to chat')}<span class="vv-brand">Viper Vision</span><button type="button" class="vv-pill vv-pill-2" data-act="grid">${ico('grid', 18)}<span><small>Go to</small>grid view</span></button>`,
      iconBtn('search', 'AI search', 'data-act="search"') + iconBtn('plus', 'Create new folder') + iconBtn('more', 'Settings', 'data-act="settings"'))
      + `<div class="vv-scroll"><div class="vv-albums">${tiles}</div></div>`;
  },
  grid(s) {
    const cells = Array.from({ length: 48 }, (_, i) => `<button type="button" class="vv-cell" data-act="${i % 7 === 3 ? 'video' : 'viewer'}" style="--h:${(i * 31) % 360}">
      ${i % 7 === 3 ? '<span class="vv-cell-dur">0:12</span>' : ''}${i % 9 === 1 ? `<span class="vv-cell-fav">${ico('star', 13)}</span>` : ''}<span class="vv-cell-sel" data-act="menu" data-menu="mediaSel"></span></button>`).join('');
    const left = s.album
      ? `<button type="button" class="vv-pill" data-act="back">${ico('back', 16)}<span>${esc(s.album)}</span></button>`
      : `${backBtn('Back to chat')}<span class="vv-brand">Viper Vision</span><button type="button" class="vv-pill vv-pill-2" data-act="back">${ico('albums', 18)}<span><small>Go to</small>album view</span></button>`;
    return bar(left, iconBtn('search', 'AI search', 'data-act="search"') + iconBtn('sort', 'Sort', 'data-act="sort"') + (s.album ? '' : iconBtn('more', 'Settings', 'data-act="settings"')))
      + `<div class="vv-scroll"><div class="vv-grid">${cells}</div></div>`;
  },
  viewer() {
    return bar(iconBtn('back', 'Back', 'data-act="back"'),
      iconBtn('rotate', 'Rotate', 'data-act="menu" data-menu="rotate"') + iconBtn('info', 'Properties') + iconBtn('hide', 'Hide') + iconBtn('more', 'More', 'data-act="menu" data-menu="viewer"'))
      + photo('vv-photo-full')
      + `<div class="vv-actions">${iconBtn('star', 'Favorite')}${iconBtn('pencil', 'Edit', 'data-act="editor"')}${iconBtn('share', 'Share')}${iconBtn('trash', 'Delete')}</div>`;
  },
  editor() {
    const tabs = [['ai', 'AI tools', 'spark'], ['crop', 'Rotate and crop', 'crop'], ['adjust', 'Adjust', 'sun'], ['draw', 'Draw and decorate', 'pen']];
    let panel = '';
    if (state.tab === 'adjust') {
      panel = `<div class="vv-bubbles">${ADJUST.map((a, i) => bubble(a, i, { on: state.dial, attr: (k) => `data-act="dial" data-i="${k}"` })).join('')}</div>${wheel}`;
    } else if (state.tab === 'crop') {
      panel = `<div class="vv-bubbles">${CROP_TOOLS.map((a, i) => bubble(a, i, { attr: (k) => (CROP_TOOLS[k][0] === 'Advanced' ? 'data-act="studio" data-id="advcrop"' : '') })).join('')}</div>
        <div class="vv-row vv-center">${CROP_CHIPS.map((c, i) => chip(c, !i)).join('')}</div>`;
    } else if (state.tab === 'ai') {
      panel = `<div class="vv-bubbles vv-wide">${AI_TOOLS.map((a, i) => bubble(a, i, { note: (k) => AI_TOOLS[k][2], attr: (k) => { const [kind, id] = AI_TOOLS[k][3].split(':'); return kind ? `data-act="${kind}" data-id="${id}"` : ''; } })).join('')}</div>`;
    } else {
      panel = `<div class="vv-bubbles">${[['Draw', 'pen', 'draw'], ['Text & layers', 'layers', 'markup']].map((a, i) => bubble(a, i, { attr: (k) => `data-act="studio" data-id="${k ? 'markup' : 'draw'}"` })).join('')}</div>`;
    }
    return bar(`<div class="vv-group">${iconBtn('undo', 'Undo')}${iconBtn('redo', 'Redo')}</div>`,
      `<div class="vv-group"><button type="button" class="vv-tbtn">Revert</button><button type="button" class="vv-tbtn vv-strong">Save</button>${iconBtn('more', 'More', 'data-act="menu" data-menu="editor"')}</div>`)
      + photo(state.tab === 'crop' ? 'vv-cropping' : '')
      + `<div class="vv-panel">${panel}</div>`
      + `<div class="vv-tabs">${tabs.map(([id, label, icon]) => `<button type="button" class="vv-tab${id === 'ai' ? ' vv-tab-ai' : ''}${state.tab === id ? ' vv-on' : ''}" data-act="tab" data-id="${id}" title="${esc(label)}" aria-label="${esc(label)}">${ico(icon, id === 'ai' ? 26 : 24)}</button>`).join('')}</div>`;
  },
  studio(s) {
    const d = STUDIOS[s.id];
    const t = d.top || [];
    const right = t.map((x) => iconBtn(x, x[0].toUpperCase() + x.slice(1))).join('') + iconBtn('check', 'Done', 'data-act="back"');
    let body = '';
    if (d.hint) body += `<div class="vv-hint">${esc(d.hint)}</div>`;
    if (d.snap) body += `<div class="vv-row vv-center">${chip('Snap', true)}</div>`;
    if (d.pills) body += `<div class="vv-row vv-center">${d.pills.map((p, i) => chip(p, !i)).join('')}</div>`;
    if (d.colours) body += `<div class="vv-row vv-center">${['#ffffff', '#000000', '#FF3B30', '#FF9500', '#FFCC00', '#34C759', '#007AFF', '#AF52DE', '#FF2D55'].map((c, i) => `<button type="button" class="vv-dot${i === 2 ? ' vv-on' : ''}" style="background:${c}" aria-label="Colour ${c}"></button>`).join('')}<button type="button" class="vv-dot vv-dot-add" aria-label="More colours">+</button></div>`;
    if (d.tools) body += `<div class="vv-bubbles vv-small">${d.tools.map((a, i) => bubble(a, i, { on: 0 })).join('')}</div>`;
    if (d.dials) body += `<div class="vv-bubbles">${d.dials.map((a, i) => bubble(a, i, { on: 0 })).join('')}</div>${wheel}`;
    if (d.options) body += `<div class="vv-options">${d.options.map((o, i) => `<div class="vv-opt"><span>${esc(o)}</span>${i === 0 ? '<span class="vv-switch"></span>' : i === 1 ? '<span class="vv-slider"><b></b></span>' : `<span class="vv-dim">${ico('back', 14)}</span>`}</div>`).join('')}</div>`;
    if (d.actions) body += `<div class="vv-row vv-center">${d.actions.map((a, i) => `<button type="button" class="vv-chip vv-big${i === d.actions.length - 1 ? ' vv-on' : ''}"${a === 'Cancel' ? ' data-act="back"' : ''}>${esc(a)}</button>`).join('')}</div>`;
    return bar(iconBtn('close', 'Close', 'data-act="back"') + (d.left ? `<span class="vv-brand">${esc(d.title)}</span>` : ''), right, d.left ? '' : esc(d.title))
      + photo(d.brush ? 'vv-brush' : '') + `<div class="vv-panel vv-panel-auto">${body}</div>`;
  },
  video() {
    const isDial = ADJUST.some((a) => a[0] === state.vtool);
    return bar(iconBtn('close', 'Close', 'data-act="back"'), '<button type="button" class="vv-tbtn vv-dim">Save</button>', 'Edit video')
      + photo('vv-video')
      + `<div class="vv-time">0:00.00 / 0:12.40</div><div class="vv-toolname">${esc(state.vtool)}</div>`
      + `<div class="vv-panel vv-panel-auto"><div class="vv-bubbles">${VIDEO_TOOLS.map((a, i) => bubble(a, i, { nolabel: true, on: VIDEO_TOOLS.findIndex((v) => v[0] === state.vtool), attr: (k) => `data-act="vtool" data-id="${VIDEO_TOOLS[k][0]}" title="${VIDEO_TOOLS[k][0]}"` })).join('')}
        <span class="vv-sep"></span>${ADJUST.map((a, i) => bubble(a, i, { on: ADJUST.findIndex((v) => v[0] === state.vtool), attr: (k) => `data-act="vtool" data-id="${ADJUST[k][0]}"` })).join('')}</div>
        <div class="vv-vpanel">${isDial ? wheel : VIDEO_PANELS[state.vtool]}</div></div>`;
  },
  search() {
    return bar(iconBtn('back', 'Back', 'data-act="back"'), '', 'AI search')
      + `<div class="vv-scroll"><div class="vv-search"><div class="vv-searchbox">${ico('search', 18)}<span>Ai Search: "dog", "receipt", "bike"</span>${ico('close', 16)}</div>
        <div class="vv-hint">Getting photos ready: 0 of 0. Search works on these already.</div><div class="vv-progress"><b></b></div>
        <div class="vv-grid vv-grid-3">${Array.from({ length: 12 }, (_, i) => `<span class="vv-cell" style="--h:${(i * 53) % 360}"></span>`).join('')}</div></div></div>`;
  },
  settings() {
    const rows = SETTINGS.map(([head, items]) => `<div class="vv-set-head">${esc(head)}</div>` + items.map((raw) => {
      const sw = raw.endsWith('~'); const [name, sub] = raw.replace(/~$/, '').split('|');
      const act = name === 'AI models' ? ' data-act="models"' : '';
      return `<button type="button" class="vv-set-row"${act}><span><b>${esc(name)}</b>${sub ? `<small>${esc(sub)}</small>` : ''}</span>${sw ? '<span class="vv-switch"></span>' : ''}</button>`;
    }).join('')).join('');
    return bar(iconBtn('back', 'Back', 'data-act="back"'), '', 'Settings') + `<div class="vv-scroll"><div class="vv-set">${rows}</div></div>`;
  },
  models() {
    return bar(iconBtn('back', 'Back', 'data-act="back"'), '', 'AI models')
      + `<div class="vv-scroll"><div class="vv-set"><div class="vv-hint vv-left">The AI tools and AI search use these. Each one downloads once, then works without the internet.</div>
        <div class="vv-hint vv-left">0 GB of 2.1 GB here.</div><button type="button" class="vv-chip vv-big vv-on vv-full">Download (2.1 GB)</button>
        <button type="button" class="vv-tbtn vv-full">Find models on this PC</button>
        ${MODELS.map(([n, sz]) => `<div class="vv-set-row vv-static"><span><b>${esc(n)}</b></span><span class="vv-dim">${esc(sz)}</span></div>`).join('')}</div></div>`;
  },
};

function render() {
  if (!page) return;
  const s = cur();
  page.dataset.view = s.view;
  page.querySelector('.vv-root').innerHTML = VIEWS[s.view](s);
}

function menu(anchor, items) {
  page.querySelectorAll('.vv-menu').forEach((m) => m.remove());
  const m = $(`<div class="vv-menu" role="menu">${items.map((i) => `<button type="button" role="menuitem">${esc(i)}</button>`).join('')}</div>`);
  page.appendChild(m);
  const r = anchor.getBoundingClientRect();
  m.style.top = Math.min(r.bottom + 6, window.innerHeight - m.offsetHeight - 8) + 'px';
  m.style.left = Math.max(8, Math.min(r.right - m.offsetWidth, window.innerWidth - m.offsetWidth - 8)) + 'px';
}
function sheet(inner) {
  const w = $(`<div class="vv-sheet-wrap"><div class="vv-sheet">${inner}</div></div>`);
  w.addEventListener('mousedown', (e) => { if (e.target === w) w.remove(); });
  page.appendChild(w);
}
function modelSheet(id) {
  const [title, list] = SHEETS[id];
  sheet(`<h3>${esc(title)}</h3><div class="vv-hint vv-left">Pick a model. Each one downloads once, then works offline.</div>
    ${list.length > 1 ? `<button type="button" class="vv-card vv-card-on"><b>Try all ${list.length}</b><small>Runs every model, then compare them and keep the best</small></button>` : ''}
    ${list.map(([n, sz]) => `<div class="vv-card"><div class="vv-row vv-between"><b>${esc(n)}</b><span class="vv-dim">${sz === 'Ready' ? 'Ready ✓' : esc(sz)}</span></div>
      <button type="button" class="vv-chip vv-on">${sz === 'Ready' ? 'Use this' : 'Download and use (one time, then works offline)'}</button></div>`).join('')}`);
}
function sortSheet() {
  sheet(`<h3>Sort by</h3>${SORT.map((g) => `<div class="vv-radio">${g.map((x, i) => `<label><span class="vv-rdot${i === 4 || (g.length === 2 && i === 1) ? ' vv-on' : ''}"></span>${esc(x)}</label>`).join('')}</div>`).join('<hr>')}
    <hr><label class="vv-checkrow"><span class="vv-box"></span>Sort numeric parts by actual value</label><label class="vv-checkrow"><span class="vv-box"></span>Use for this folder only</label>
    <div class="vv-row vv-end"><button type="button" class="vv-tbtn" data-close>Cancel</button><button type="button" class="vv-tbtn vv-strong" data-close>OK</button></div>`);
}

function onClick(e) {
  const closer = e.target.closest('[data-close]');
  if (closer) { closer.closest('.vv-sheet-wrap').remove(); return; }
  const openMenu = page.querySelector('.vv-menu');
  const el = e.target.closest('[data-act]');
  if (openMenu && !(el && el.dataset.act === 'menu')) { openMenu.remove(); if (!el) return; }
  if (!el) return;
  const a = el.dataset.act;
  if (a === 'menu') { e.stopPropagation(); menu(el, MENUS[el.dataset.menu]); return; }
  if (a === 'back') return back();
  if (a === 'album') return go('grid', { album: el.dataset.name });
  if (a === 'grid') return go('grid');
  if (a === 'viewer' || a === 'editor' || a === 'video' || a === 'search' || a === 'settings' || a === 'models') return go(a);
  if (a === 'studio') return go('studio', { id: el.dataset.id });
  if (a === 'sheet') return modelSheet(el.dataset.id);
  if (a === 'sort') return sortSheet();
  if (a === 'tab') { state.tab = el.dataset.id; return render(); }
  if (a === 'dial') { state.dial = +el.dataset.i; return render(); }
  if (a === 'vtool') { state.vtool = el.dataset.id; return render(); }
}

export function openViperVision() {
  if (page) return;
  state.stack = [{ view: 'albums' }]; state.tab = 'adjust'; state.dial = 0; state.vtool = 'Trim';
  if (!document.getElementById('ls-viper-css')) {
    const link = document.createElement('link');
    link.id = 'ls-viper-css'; link.rel = 'stylesheet'; link.href = new URL('./viper.css?v=1', import.meta.url).href;
    document.head.appendChild(link);
  }
  page = $('<div id="ls-viper-page" role="dialog" aria-modal="true" aria-label="Viper Vision"><div class="vv-root"></div></div>');
  page.addEventListener('click', onClick);
  document.addEventListener('keydown', onKey, true);
  document.body.appendChild(page);
  render();
}
