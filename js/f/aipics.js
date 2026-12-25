// AI pictures: asks OpenAI for an exercise's picture with your own API key (the Android app's Pictures.kt, Gen.kt
// and GenUi.kt). The key stays in this phone's browser: it is never in a backup, and never in the site's code.
import * as C from '../core.js';
import { DB, exercise } from '../core.js';
import * as Store from '../store.js';
import { $, A, Ch, act, api, bigPic, emit, esc, on, panel, persist, picBlob, picUrl, redraw, setPic, setProfile, sheet, state, toast, top } from '../ui.js';
import { markOwn } from './library.js';

persist('ai', { key: '', queue: null }, false);
const save = patch => { Object.assign(DB.ai, patch); return Store.save({ ai: DB.ai }); };
const key = () => DB.ai.key.trim();
const DEFAULT_MODEL = 'gpt-image-1';
const model = () => DB.profile.model?.trim() || DEFAULT_MODEL, quality = () => DB.profile.quality || 'medium';
/** OpenAI's approximate price per 1024×1024 picture, in US dollars. */
const price = () => ({ low: .011, high: .167 })[quality()] ?? .042;
const cost = n => `about $${(n * price()).toFixed(2)}`;
const hasImage = e => !!picUrl(e.i) || (!e.custom && state.thumbAt.has(e.i.replace(/[^A-Za-z0-9_-]/g, '_')));

const muscleName = m => ({ 'forearms (finger flexors)': 'finger flexors of the forearm (grip)', 'serratus (serratus anterior)': 'serratus anterior' })[m] ?? m;
export function prompt(e) {
  const ms = Object.entries(C.muscles(e)).sort((a, b) => b[1] - a[1]), list = m => m.map(x => muscleName(x[0])).join(', ');
  let main = ms.filter(x => x[1] >= .7); if (!main.length) main = ms.slice(0, 1);
  const helpers = ms.filter(x => x[1] >= .25 && x[1] <= .7 && !main.includes(x));
  const sec = helpers.length ? ` Shade the ${list(helpers)} in light red.` : '';
  const eq = e.e === 'Bodyweight' || e.e === 'Other' ? '' : ` Show the ${e.e.toLowerCase()} and any bench or machine in matte black and dark grey.`;
  return 'A single, clean, highly detailed 3D anatomical fitness illustration on a pure white background, '
    + 'showing exactly ONE person: a fit, muscular man with short dark hair, wearing only black athletic shorts, barefoot, '
    + `performing the exercise "${e.n}" with correct form, shown at the most recognisable point of the movement. `
    + 'His body is rendered in light grey monochrome with clearly defined individual muscles and fine muscle-fibre detail, '
    + `like a medical anatomy drawing. Highlight the ${list(main)} in dark red.${sec}${eq} `
    + 'One figure in one scene only: no second person, no extra views of him, no close-up or inset of a body part, '
    + 'no split panels, no collage, no diagrams. '
    + 'Square 1:1 image, full body visible, three-quarter view, centred, soft shadow, no text, no labels, no watermark.';
}

const result = (ok, code, message) => ({
  ok, code, message,
  rateLimited: code === 429 && !/quota/i.test(message ?? ''),
  /** Wrong key, no credit, model not allowed: no point trying more pictures. */
  get fatal() { return code === 401 || code === 403 || (code === 429 && !this.rateLimited) || /billing/i.test(message ?? ''); },
});
/** Makes a picture with OpenAI and saves it as the exercise's picture ([reference]: send the current picture along). */
export async function generate(e, promptText = prompt(e), reference = false) {
  if (!key()) return result(false, 401, 'Add your OpenAI API key in Settings first.');
  const text = promptText.trim() || prompt(e), gpt = model().startsWith('gpt-image');
  try {
    let req;
    if (reference) {
      const cur = picUrl(e.i) ? await picBlob(e.i) : e.custom ? null : await fetch(bigPic(e)).then(r => r.ok ? r.blob() : null).catch(() => null);
      if (!cur) return result(false, 0, 'This exercise has no picture to use as a reference.');
      const f = new FormData();
      f.append('model', model()); f.append('prompt', text); f.append('size', '1024x1024'); f.append('n', '1'); f.append('quality', quality());
      f.append('image', new Blob([cur], { type: 'image/jpeg' }), 'reference.jpg');
      req = { url: 'https://api.openai.com/v1/images/edits', body: f, headers: {} };
    } else {
      // A compressed JPEG is a much smaller download (gpt-image models only).
      req = { url: 'https://api.openai.com/v1/images/generations', headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ model: model(), prompt: text, size: '1024x1024', n: 1, quality: quality(), ...(gpt ? { output_format: 'jpeg', output_compression: 80 } : {}) }) };
    }
    const r = await fetch(req.url, { method: 'POST', headers: { Authorization: `Bearer ${key()}`, ...req.headers }, body: req.body, signal: AbortSignal.timeout(270000) });
    const j = await r.json().catch(() => null);
    if (!r.ok) return result(false, r.status, `OpenAI said: ${j?.error?.message ?? `error ${r.status}`}`);
    const item = j?.data?.[0];
    const raw = item?.b64_json ? await fetch(`data:image/jpeg;base64,${item.b64_json}`).then(x => x.blob()) : item?.url ? await fetch(item.url).then(x => x.blob()) : null;
    if (!raw) return result(false, r.status, "OpenAI didn't send a picture back.");
    let blob;
    try { blob = await shrink(raw); } catch { return result(false, r.status, "Couldn't read the picture."); }
    // Your own photo, if this replaces one, is not kept: the AI picture becomes the exercise's picture.
    await setPic(`ai:${e.i}`, null); await setPic(e.i, blob); markOwn(e.i, false);
    return result(true, r.status, null);
  } catch (err) {
    return result(false, 0, `Couldn't reach OpenAI (${err?.message ?? err}).`);
  }
}
/** Saved at 1024 x 1024 at most, as a JPEG. */
async function shrink(blob) {
  const img = await createImageBitmap(blob), size = Math.min(1024, img.width, img.height), c = document.createElement('canvas');
  c.width = c.height = size; c.getContext('2d').drawImage(img, 0, 0, size, size);
  return new Promise((ok, no) => c.toBlob(b => b ? ok(b) : no(new Error('no picture')), 'image/jpeg', .85));
}

// ---------- One exercise ----------
const busy = new Set(), status = new Map();
/** The button and status line under an exercise's picture. Nothing without a key. */
api.aiButton = e => key() ? act('aiOne', busy.has(e.i) ? 'Generating…' : '✨ AI picture', 'btn blue', `data-id="${esc(e.i)}"`) : '';
api.aiStatus = e => status.has(e.i) ? `<p class="sub small ai-status">${esc(status.get(e.i))}</p>` : '';
A.aiOne = async d => {
  const e = exercise(d.id); if (!e || busy.has(e.i)) return;
  // Starts from the standard prompt every time; your edits apply to this picture only.
  const original = prompt(e), has = hasImage(e);
  const p = sheet(`<h3>Make an AI picture?</h3><p class="sub small">One picture of "${esc(e.n)}" at ${quality()} quality costs about $${price().toFixed(3)}, taken from your OpenAI API credit.${has ? '<br><br>It replaces this exercise\'s current picture.' : ''}</p>
    <label class="sub small" for="ai-prompt">Prompt (edit for this picture)</label><textarea id="ai-prompt" rows="7" class="ai-prompt">${esc(original)}</textarea>
    <button class="link" id="ai-reset" hidden>Reset to original prompt</button>
    ${has ? '<label class="row ai-ref"><input type="checkbox" id="ai-ref"><span class="small">Send the current picture as a reference (ChatGPT edits it to match the prompt)</span></label>' : ''}
    <button class="btn go" data-pick="y">Yes, make it</button><button class="btn sub" data-pick="">Cancel</button>`);
  const box = $('#ai-prompt'), reset = $('#ai-reset'); let text = original, ref = false;
  box.oninput = () => { text = box.value; reset.hidden = text === original; };
  reset.onclick = () => { box.value = text = original; reset.hidden = true; };
  if ($('#ai-ref')) $('#ai-ref').onchange = ev => { ref = ev.target.checked; };
  if (!await p) return;
  busy.add(e.i); status.set(e.i, 'Asking OpenAI for a picture: this takes up to a minute…'); redraw();
  const r = await generate(e, text, ref && has);
  busy.delete(e.i); status.set(e.i, r.ok ? 'Done! Saved as this exercise\'s picture.' : r.message);
  if (top().id === e.i) redraw(); else toast(r.ok ? `AI picture made for ${e.n}.` : r.message, 6000);
};

// ---------- Many exercises ----------
// The list is saved, so a reload can carry on where it stopped. A website only works while it is open.
const WORKERS = 2;
let run = { running: false, done: 0, total: 0, failed: 0, current: '', label: '', message: null }, stopping = false, wake = null;
const panelHtml = () => {
  const q = DB.ai.queue;
  if (run.running) return `<div class="card ai-run"><b>Making AI pictures: ${run.done} of ${run.total}</b>${run.current ? `<p class="sub">Now: ${esc(run.current)}</p>` : ''}<progress max="${Math.max(1, run.total)}" value="${run.done}"></progress>${run.message ? `<p class="sub small">${esc(run.message)}</p>` : ''}<p class="sub small">Keep Loadout open and on screen until it finishes. A website stops when it is closed.</p>${act('aiStop', 'Stop', 'btn red')}</div>`;
  if (q?.ids.length) return `<div class="card ai-run"><b>AI pictures paused</b><p class="sub small">${esc(q.label)}: ${q.ids.length} still to make.</p>${run.message ? `<p class="sub small">${esc(run.message)}</p>` : ''}${act('aiResume', 'Carry on', 'btn go')}${act('aiForget', 'Forget the rest', 'btn')}</div>`;
  return run.message ? `<div class="card ai-run"><p class="sub">${esc(run.message)}</p></div>` : '';
};
api.aiPanel = () => `<div id="ai-panel">${panelHtml()}</div>`;
const update = patch => { run = { ...run, ...patch }; const el = $('#ai-panel'); if (el) el.innerHTML = panelHtml(); };
const sleep = ms => new Promise(ok => setTimeout(ok, ms));

async function work() {
  const q = DB.ai.queue; if (!q?.ids.length || run.running) return;
  stopping = false;
  const total = q.total ?? q.ids.length; let fatal = null, next = 0; const todo = [...q.ids];
  update({ running: true, done: total - todo.length, total, failed: 0, current: '', label: q.label, message: null });
  try { wake = await navigator.wakeLock?.request('screen') ?? null; } catch { wake = null; }
  const left = id => save({ queue: { ...DB.ai.queue, ids: DB.ai.queue.ids.filter(x => x !== id) } });
  await Promise.all(Array.from({ length: WORKERS }, async () => {
    while (!stopping && !fatal) {
      const id = todo[next++]; if (id == null) break;
      const e = exercise(id); if (!e) { await left(id); continue; }
      update({ current: e.n });
      for (let tries = 0; ;) {
        const r = await generate(e);
        if (r.ok) { await left(id); update({ done: run.done + 1 }); break; }
        if (r.fatal) { fatal = r.message; break; }
        if (stopping) break;
        if ((r.rateLimited || r.code === 0 || r.code >= 500) && tries < 6) {
          tries++; update({ message: 'Waiting a moment (OpenAI busy or rate limit)…' });
          await sleep((api.aiWaitMs ?? 20000) * tries); continue;
        }
        await left(id); update({ failed: run.failed + 1, message: `Skipped ${e.n}: ${r.message}` }); break;
      }
    }
  }));
  wake?.release().catch(() => {}); wake = null;
  const finished = !fatal && !stopping;
  if (finished) await save({ queue: null });
  update({ running: false, current: '', message: fatal ? `Stopped: ${fatal}` : stopping ? `Stopped. ${run.done} pictures made.`
    : `Finished: ${run.done} of ${run.total} pictures${run.failed ? ` (${run.failed} couldn't be made: run it again to retry them).` : '.'}` });
  redraw();
}
async function startBatch(ids, label) {
  if (!ids.length) return;
  await save({ queue: { ids, total: ids.length, label } });
  work();
}
/** Asks: only exercises without a picture, or replace them all (with rough cost), then starts. */
async function batchDialog(title, ids) {
  if (run.running) return toast('AI pictures are already being made. Stop them first.');
  const all = ids.map(exercise).filter(Boolean), missing = all.filter(e => !hasImage(e));
  const v = await sheet(`<h3>${esc(title)}</h3>${key()
    ? `<p>${all.length} exercises, ${all.length - missing.length} already have a picture. Quality: ${quality()} (${cost(1)} each at OpenAI's listed price: check your account).</p>
      <p class="sub small">Pictures are only made while Loadout is open and on screen. Big batches take hours.</p>
      <button class="btn" data-pick="missing" ${missing.length ? '' : 'disabled'}>Only ones without a picture (${missing.length}) · ${cost(missing.length)}</button>
      <button class="btn red" data-pick="all">New pictures for all ${all.length} (replaces) · ${cost(all.length)}</button>`
    : '<p class="red">First add your OpenAI API key in Settings.</p>'}<button class="btn sub" data-pick="">Cancel</button>`);
  if (v) startBatch((v === 'missing' ? missing : all).map(e => e.i), title);
}
api.aiRoutine = r => key() ? act('aiRoutine', '✨ Make AI pictures for this routine', 'btn blue', `data-id="${esc(r.id)}"`) : '';
Object.assign(A, {
  aiRoutine: d => { const r = DB.routines.find(x => x.id === d.id); if (r) batchDialog(`AI pictures: ${r.name?.trim() || 'Routine'}`, [...new Set(r.items.map(it => it.ex))]); },
  aiAll: () => batchDialog('AI pictures: every exercise', [...DB.exercises.values()].filter(e => !e.x).sort((a, b) => a.n.localeCompare(b.n)).map(e => e.i)),
  aiStop: () => { stopping = true; update({ message: 'Stopping after the pictures being made now…' }); },
  aiResume: () => work(),
  aiForget: async () => { await save({ queue: null }); update({ message: null }); redraw(); },
  aiQuality: d => { setProfile({ quality: d.v }); emit('profile', 'quality'); redraw(); },
  aiKeyClear: async () => { await save({ key: '' }); redraw(); },
});
Ch.aiKey = async el => { await save({ key: el.value.trim() }); redraw(); };
Ch.aiModel = el => { setProfile({ model: el.value.trim() || DEFAULT_MODEL }); };
on('beat', () => { if (run.running && document.visibilityState === 'visible' && !wake) navigator.wakeLock?.request('screen').then(w => { wake = w; w.addEventListener('release', () => { wake = null; }); }).catch(() => {}); });

panel('settings', 'ai', 55, () => `<div class="card"><h3>AI pictures</h3>
  <p class="sub small">Make an exercise's picture with OpenAI, using your own OpenAI API key and credit. The key is kept only in this browser on this phone: it is never in a backup and never leaves the phone except to OpenAI.</p>
  <label class="sub small" for="ai-key">OpenAI API key</label><input id="ai-key" type="password" autocomplete="off" autocapitalize="off" spellcheck="false" placeholder="sk-…" value="${esc(DB.ai.key)}" data-ch="aiKey">
  ${key() ? `<label class="sub small" for="ai-model">Picture model</label><input id="ai-model" type="text" autocomplete="off" autocapitalize="off" spellcheck="false" value="${esc(model())}" data-ch="aiModel">
  <p class="sub small">Quality (${cost(1)} a picture)</p><div class="chips">${['low', 'medium', 'high'].map(q => act('aiQuality', C.titleCase(q), `chip ${quality() === q ? 'on' : ''}`, `data-v="${q}" aria-pressed="${quality() === q}"`)).join('')}</div>
  <p class="sub small">With a key set, each exercise's page and each routine has an AI picture button.</p>
  ${act('aiAll', '✨ Make AI pictures for every exercise', 'btn blue')}${act('aiKeyClear', 'Remove the key from this phone', 'btn')}` : ''}
  ${api.aiPanel()}</div>`);
