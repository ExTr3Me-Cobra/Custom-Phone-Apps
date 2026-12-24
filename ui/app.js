'use strict';
/* Basilisk 7 window. Talks to app.py through window.pywebview.api; app.py sends events to window.onBackend. */

const $ = (id) => document.getElementById(id);
const api = () => window.pywebview.api;
const state = { library: [], jobs: new Map(), filter: '' };

// Errors in this window go to the activity log too.
function logJs(level, msg) {
  try { const a = window.pywebview && window.pywebview.api; if (a && a.log_js) a.log_js(level, String(msg)).catch(() => {}); } catch (_) { /* ignore */ }
}
window.addEventListener('error', (ev) => logJs('error', `${ev.message} at ${ev.filename}:${ev.lineno}:${ev.colno}\n${ev.error && ev.error.stack || ''}`));
window.addEventListener('unhandledrejection', (ev) => logJs('error', 'Unhandled promise rejection: ' + (ev.reason && ev.reason.stack || ev.reason)));
for (const lvl of ['error', 'warn']) {
  const orig = console[lvl].bind(console);
  console[lvl] = (...a) => { orig(...a); logJs(lvl, a.map((x) => (x && x.stack) || (typeof x === 'object' ? JSON.stringify(x) : String(x))).join(' ')); };
}

// ------------------------------------------------------------ helpers
function el(tag, cls, text) {
  const e = document.createElement(tag);
  if (cls) e.className = cls;
  if (text != null) e.textContent = text;
  return e;
}
function icon(name, cls = 'ic') {
  const s = document.createElementNS('http://www.w3.org/2000/svg', 'svg');
  s.setAttribute('class', cls);
  const u = document.createElementNS('http://www.w3.org/2000/svg', 'use');
  u.setAttribute('href', '#i-' + name);
  s.appendChild(u);
  return s;
}
function iconButton(name, title, onClick, extra = '') {
  const b = el('button', 'icon ' + extra);
  b.type = 'button';
  b.title = title;
  b.setAttribute('aria-label', title);
  b.appendChild(icon(name));
  b.addEventListener('click', (ev) => { ev.stopPropagation(); onClick(ev); });
  return b;
}
function size(n) {
  if (!n) return '';
  const u = ['B', 'KB', 'MB', 'GB', 'TB'];
  let i = 0;
  while (n >= 1024 && i < u.length - 1) { n /= 1024; i++; }
  return (i < 2 ? Math.round(n) : n.toFixed(n < 10 ? 2 : 1)) + ' ' + u[i];
}
function clock(s) {
  if (!s) return '';
  s = Math.round(s);
  const h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, sec = String(s % 60).padStart(2, '0');
  return h ? `${h}:${String(m).padStart(2, '0')}:${sec}` : `${m}:${sec}`;
}
function niceDate(d) {
  if (!d) return '';
  const t = new Date(d.replace(' ', 'T'));
  if (isNaN(t)) return d;
  const today = new Date();
  const days = Math.round((new Date(today.toDateString()) - new Date(t.toDateString())) / 864e5);
  const time = t.toLocaleTimeString([], { hour: 'numeric', minute: '2-digit' });
  if (days === 0) return 'Today ' + time;
  if (days === 1) return 'Yesterday ' + time;
  return t.toLocaleDateString([], { month: 'short', day: 'numeric', year: t.getFullYear() === today.getFullYear() ? undefined : 'numeric' });
}
let toastTimer;
function toast(msg, bad = false) {
  const t = $('toast');
  t.textContent = msg;
  t.className = 'toast' + (bad ? ' bad' : '');
  t.hidden = false;
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => { t.hidden = true; }, bad ? 6000 : 3500);
}
async function call(name, ...args) {
  try {
    return await api()[name](...args);
  } catch (e) {
    logJs('warning', `api ${name} failed: ${e && e.message || e}`);
    toast(String(e && e.message || e).replace(/^.*?Error:\s*/, ''), true);
    return null;
  }
}

// ------------------------------------------------------------ downloads
function renderJob(job) {
  let card = document.querySelector(`.job[data-id="${job.id}"]`);
  if (!card) {
    card = el('div', 'card job');
    card.dataset.id = job.id;
    const th = el('div', 'thumb');
    th.appendChild(icon('film', ''));
    const body = el('div', 'body');
    body.append(el('div', 'title'), el('div', 'bar'), el('div', 'eta'), el('div', 'meta'));
    body.querySelector('.bar').appendChild(el('i'));
    const acts = el('div', 'acts');
    card.append(th, body, acts);
    $('jobs').appendChild(card);
  }
  // error + retry:false means it was saved, with something worth knowing about
  const st = job.status === 'error' ? (job.retry === false ? 'note' : 'error')
    : job.status === 'queued' ? 'queued' : job.busy ? 'busy' : 'running';
  card.className = 'card job ' + st;
  card.querySelector('.title').textContent = job.title || job.url;
  card.querySelector('.title').title = job.url;

  const th = card.querySelector('.thumb');
  if (job.thumb_url && th.dataset.src !== job.thumb_url) {
    th.dataset.src = job.thumb_url;
    const img = new Image();
    img.onload = () => { th.replaceChildren(img); };
    img.referrerPolicy = 'no-referrer';
    img.src = job.thumb_url;
  }

  const pct = Math.max(0, Math.min(100, Number(job.percent) || 0));
  const bar = card.querySelector('.bar');
  const fill = bar.firstElementChild;
  bar.hidden = st === 'error' || st === 'note';
  // a new step starts from empty at once instead of sliding backwards
  fill.style.transition = pct < (Number(fill.dataset.pct) || 0) ? 'none' : '';
  fill.dataset.pct = pct;
  fill.style.width = (st === 'running' ? pct.toFixed(1) : 0) + '%';
  bar.setAttribute('role', 'progressbar');
  if (st === 'running') bar.setAttribute('aria-valuenow', pct.toFixed(1)); else bar.removeAttribute('aria-valuenow');
  etaSample(job, st, pct);
  etaShow(card);

  const meta = card.querySelector('.meta');
  meta.replaceChildren();
  // how the video is actually being fetched (it can change mid-job, e.g. capture -> direct link)
  // and which language version (an English dub, when the page or stream offered one)
  meta.title = [job.method ? 'Method: ' + job.method : '', job.language ? 'Language: ' + job.language : ''].filter(Boolean).join('\n');
  if (st === 'note' && job.note) {
    // the file is saved: say that first, calmly, and the note after it as plain information
    const ok = el('span', 'saved');
    ok.append(icon('check'), 'Saved to your library');
    meta.replaceChildren(ok, el('span', 'say', job.note));
  } else if (st === 'error' || st === 'note') {
    meta.textContent = job.error || 'Something went wrong.';
  } else {
    meta.append(el('span', 'say', job.detail || ''));
    const bits = [];
    if (job.method && st !== 'queued') bits.push(job.method);
    if (job.language && st !== 'queued') bits.push(shortLang(job.language));
    if (job.steps > 1 && job.step) bits.push(`Step ${job.step} of ${job.steps}`);
    if (st === 'running') bits.push(pct.toFixed(1) + '%');
    if (bits.length) meta.append(el('b', '', bits.join('  ·  ')));
  }

  const acts = card.querySelector('.acts');
  const want = st === 'error' || st === 'note' ? st : 'run';
  if (acts.dataset.kind !== want) {
    acts.dataset.kind = want;
    acts.replaceChildren();
    if (want === 'error') {
      const r = el('button', 'btn-s');
      r.type = 'button';
      r.append(icon('retry'), 'Retry');
      r.onclick = () => call('retry', job.id);
      acts.append(r);
    }
    acts.append(iconButton('x', want === 'run' ? 'Cancel download' : 'Dismiss', () => call('cancel', job.id)));
  }
}
// "At this rate" under the bar. The bar starts again at each step (download, boost, ...), and how long a later
// step takes can't be known ahead, so this times the step that's running: on the last step that's the whole job.
// The rate is the progress made over the last 90 seconds, measured up to now, so a stall makes the time grow.
const etas = new Map();
const ETA_WINDOW = 90000;
function etaSample(job, st, pct) {
  const now = performance.now();
  let e = etas.get(job.id);
  if (st !== 'running') { if (e) e.run = false; return; }
  if (!e || e.step !== job.step || pct < e.pct) {
    e = { step: job.step, pct, list: [{ t: now, p: pct }] };
    etas.set(job.id, e);
  }
  e.run = true;
  e.last = !(job.steps > 1 && job.step < job.steps);
  if (pct > e.pct) e.list.push({ t: now, p: pct });
  e.pct = pct;
  while (e.list.length > 2 && e.list[1].t < now - ETA_WINDOW) e.list.shift();
}
function etaText(id) {
  const e = etas.get(id);
  if (!e || !e.run || e.pct <= 0 || e.pct >= 100) return '';
  const now = performance.now(), base = e.list[0];
  const gained = e.pct - base.p, took = (now - base.t) / 1000;
  if (took < 5 || gained < 0.3) return '';          // too soon to tell
  const secs = (100 - e.pct) / (gained / took);
  const what = e.last ? 'it will be done' : 'this step will be done';
  return `At this rate, ${what} in ${duration(secs)}`;
}
function duration(secs) {
  if (secs < 60) return 'less than a minute';
  const mins = Math.round(secs / 60);
  if (mins < 60) return `about ${mins} minute${mins === 1 ? '' : 's'}`;
  const h = Math.floor(mins / 60), m = mins % 60;
  return `about ${h} hour${h === 1 ? '' : 's'}` + (m ? ` ${m} minute${m === 1 ? '' : 's'}` : '');
}
function etaShow(card) {
  const box = card.querySelector('.eta');
  const text = etaText(card.dataset.id);
  if (box.textContent !== text) box.textContent = text;
  box.hidden = !text;
}
// between updates too, so a step that has stopped moving shows its time growing
setInterval(() => { for (const c of document.querySelectorAll('.job')) etaShow(c); }, 1000);
function removeJob(id) {
  state.jobs.delete(id);
  etas.delete(id);
  for (let i = clashes.length - 1; i >= 0; i--) if (clashes[i].id === id) clashes.splice(i, 1);
  if (openClash === id && !$('modal').hidden) closeDialog();
  const c = document.querySelector(`.job[data-id="${id}"]`);
  if (c) c.remove();
}

// ------------------------------------------------------------ the picker
// Every pasted link opens this first: what the site has, with the best choice already ticked.
const pick = { queue: [], total: 0, index: 0, token: 0, url: '', res: null, sel: null, wantBoost: false, sending: false, edit: null };

async function grab(text) {
  text = (text || '').trim();
  if (!text) { $('url').focus(); return; }
  const urls = await call('links', text);
  if (!urls) return;
  if (!urls.length) { toast('That doesn\'t look like a link.', true); return; }
  $('url').value = '';
  const open = !$('picker').hidden;
  let added = 0;
  for (const u of urls) {
    if (u === pick.url && open || pick.queue.includes(u)) continue;
    pick.queue.push(u);
    added++;
  }
  if (open) { pick.total += added; pickCount(); prefetchAhead(); return; }
  pick.total = pick.queue.length;
  pick.index = 0;
  nextPick();
}
function pickCount() {
  $('pickCount').textContent = pick.total > 1 ? `Link ${pick.index} of ${pick.total}` : '';
  $('pickCancel').textContent = pick.res && pick.res.kind === 'error' ? (pick.queue.length ? 'Next link' : 'Close')
    : pick.queue.length ? 'Skip' : 'Cancel';
}
function closePicker() {
  if (pick.sending) return;
  stopLook();
  pick.token++;
  pick.queue.length = 0;
  pick.url = '';
  pick.res = null;
  pick.edit = null;
  $('picker').hidden = true;
  $('url').focus();
}
// The links waiting their turn are checked in the background while the current one is in the picker, so the
// next one is usually ready at once. The backend runs only the quick check there, at most two at a time.
function prefetchAhead() {
  for (const u of pick.queue.slice(0, 2)) {
    try { const r = api().prefetch(u); if (r && r.catch) r.catch(() => {}); } catch (_) { /* an older backend */ }
  }
}
function stopLook() {
  if (pick.url && !pick.res) { try { const r = api().inspect_stop(pick.url); if (r && r.catch) r.catch(() => {}); } catch (_) { /* ignore */ } }
}
async function nextPick() {
  stopLook();   // a link skipped while it was still being checked
  const url = pick.queue.shift();
  if (!url) { closePicker(); return; }
  prefetchAhead();
  pick.index++;
  pick.url = url;
  pick.edit = null;
  pick.res = null;
  pick.sending = false;
  const token = ++pick.token;
  $('pickLoading').hidden = false;
  $('pickBody').hidden = true;
  $('pickOk').hidden = true;
  $('pickRecord').hidden = true;
  $('pickLoadText').textContent = 'Asking the site which sizes and frame rates it has for ' + shortUrl(url) + '.';
  pickCount();
  $('picker').hidden = false;
  $('pickCancel').focus();
  let res = null;
  // a check that hasn't answered in 90 seconds isn't going to: stop waiting and offer the fallback
  const slow = setTimeout(() => {
    if (token === pick.token && !pick.looking) $('pickLoadText').textContent = 'Still asking ' + shortUrl(url) + '. This is taking longer than usual.';
  }, 20000);
  // While the hidden browser is looking at the page (see onBackend 'inspect'), each step it reports moves the
  // deadline on: it stops looking by itself after a few minutes at most.
  pick.deadline = Date.now() + 90000;
  pick.looking = false;
  let tick = null;
  const gaveUp = new Promise((done) => { tick = setInterval(() => {
    if (Date.now() < pick.deadline) return;
    clearInterval(tick);
    if (token === pick.token) stopLook();   // given up on: the hidden browser stops looking too
    done({
      kind: 'error', url, can_record: true,
      error: 'The site didn\'t answer the check within 90 seconds. You can try again, or record it as it plays.',
    });
  }, 1000); });
  try { res = await Promise.race([api().inspect(url), gaveUp]); } catch (e) { logJs('warning', 'inspect failed: ' + (e && e.message || e)); }
  clearInterval(tick);
  clearTimeout(slow);
  if (res && res.kind === 'error' && /within 90 seconds/.test(res.error || '')) logJs('warning', 'the link check gave no answer in 90 seconds: ' + shortUrl(url));
  if (token !== pick.token) return;  // cancelled, or on to another link, while it was checking
  showPick(res && res.kind ? res : {
    kind: 'error', url, can_record: true,
    error: 'The app couldn\'t check this link. The activity log has the details.',
  });
}
function shortUrl(u) {
  try { const x = new URL(u); return x.hostname.replace(/^www\./, '') + (x.pathname.length > 1 ? '/…' : ''); } catch (_) { return 'this link'; }
}
function showPick(res) {
  pick.res = res;
  pick.sel = null;
  const pf = res.prefs || {};
  pick.wantBoost = !!pf.boost;
  // what you ticked last time, remembered even when a video can't use it
  pick.want = { anime: !!pf.anime, whisper: !!pf.whisper, whisper_mode: pf.whisper_mode || 'same', vocals: !!pf.vocals };
  $('pickAnime').checked = pick.want.anime;
  $('pickWhisperMode').value = pick.want.whisper_mode;
  $('pickLoading').hidden = true;
  $('pickBody').hidden = false;
  const th = $('pickThumb');
  th.replaceChildren(icon(res.kind === 'video' ? 'film' : 'screen', ''));
  const msg = $('pickMsg'), opts = $('pickOptions');
  opts.replaceChildren();
  $('pickSubs').replaceChildren();
  $('pickSubsWrap').hidden = true;
  msg.hidden = true;
  msg.className = 'pickmsg';

  if (res.kind === 'video') {
    if (res.thumb) {
      const img = new Image();
      img.onload = () => { if (pick.res === res) th.replaceChildren(img); };
      img.referrerPolicy = 'no-referrer';
      img.src = res.thumb;
    }
    $('pickTitle').textContent = res.title || res.url;
    $('pickMeta').textContent = res.edit ? ['On this PC', sizeText(res), res.fps ? fpsText(res.fps) + ' fps' : '', clock(res.duration),
      'Saved as a new copy: the original stays as it is'].filter(Boolean).join('  ·  ')
      : [res.uploader, res.site, res.language, res.live ? 'Live' : clock(res.duration),
      res.sub_files ? res.sub_files + (res.sub_files === 1 ? ' subtitle file' : ' subtitle files') + ' (added to the video)' : '']
      .filter(Boolean).join('  ·  ');
    for (const o of pickOptions()) opts.appendChild(optRow(o));
    const want = new Set((res.prefs && res.prefs.subs) || []);
    for (const s of res.subs || []) {
      const l = el('label', 'opt');
      const cb = el('input');
      cb.type = 'checkbox';
      cb.dataset.code = s.code;
      cb.dataset.auto = s.auto ? '1' : '';
      cb.checked = want.has(s.code);
      l.append(cb, el('span', 'oname', s.name));
      $('pickSubs').appendChild(l);
    }
    $('pickOk').lastChild.textContent = res.edit ? 'Save copy' : 'Download';
    $('pickOk').hidden = false;
    pickSelect(res.options.some((o) => o.id === res.default) ? res.default : res.options[0].id, true);
  } else if (res.kind === 'record') {
    $('pickTitle').textContent = shortUrl(res.url);
    $('pickMeta').textContent = res.url;
    msg.textContent = (res.looked ? 'Neither the downloader nor the hidden browser found an address to download this one from, '
      + 'so the app plays it in a hidden window and records it in real time. '
      : 'The downloader can\'t take this one, so the app plays it in a hidden window and records it in real time. ')
      + 'Subtitles the player offers are saved with it when the page hands them over.';
    msg.hidden = false;
    for (const o of pickOptions()) opts.appendChild(optRow(o));
    $('pickOk').lastChild.textContent = 'Record';
    $('pickOk').hidden = false;
    pickSelect('record', true);
  } else {
    $('pickTitle').textContent = 'This link can\'t be downloaded';
    $('pickMeta').textContent = res.url || pick.url;
    msg.textContent = res.error || 'Something went wrong.';
    msg.className = 'pickmsg bad';
    msg.hidden = false;
    $('pickToolsWrap').hidden = true;
    $('pickOk').hidden = true;
    $('pickRecord').hidden = !res.can_record;
    (res.can_record ? $('pickRecord') : $('pickCancel')).focus();
  }
  $('pickOk').disabled = false;
  pickCount();
}
function optRow(o) {
  const l = el('label', 'opt' + (o.upscale_to ? ' up' : ''));
  const cb = el('input');
  cb.type = 'checkbox';
  cb.dataset.id = o.id;
  cb.addEventListener('change', () => pickSelect(cb.checked ? o.id : null));
  const name = el('span', 'oname', o.label);
  if (o.upscale_to) name.dataset.up = String(o.upscale_to);
  l.append(cb, name);
  if (o.fps_text) l.append(el('span', 'ofps', o.fps_text));
  if (o.hdr) l.append(el('span', 'otag', 'HDR'));
  const note = el('span', 'osize', o.upscale_to ? '' : (o.size ? '≈ ' + size(o.size) : ''));
  if (o.upscale_to) note.dataset.from = o.from || '';
  l.append(note);
  return l;
}
const bigName = (h) => (h === 2160 ? '4K' : h + 'p');
function upModel() {
  const names = (pick.res && pick.res.tools && pick.res.tools.upscalers) || {};
  return pick.want && pick.want.anime ? (names.anime || 'AnimeJaNai HD V3') : (names.live || '2xLiveActionV1');
}
// The sizes on offer. The AI-upscaled ones sit above the site's own, named for the model that draws them:
// the best size the site has is downloaded, then redrawn bigger on this PC.
function pickOptions() {
  const r = pick.res;
  if (!r) return [];
  if (r.kind === 'record') {
    const rec = { id: 'record', kind: 'record', label: 'Not Basilisk 7 compatible. Screen cap fallback', fps_text: '', boost: true };
    return [rec, ...[2160, 1440, 1080].map((to) => ({ ...rec, id: 'up-' + to, upscale_to: to, label: `${bigName(to)} (${upModel()})`, from: 'the recording' }))];
  }
  if (r.kind !== 'video') return [];
  const vids = r.options.filter((o) => o.kind === 'video' && o.height);
  const base = vids.reduce((best, o) => (!best || o.height > best.height ? o : best), null);
  const ups = !base ? [] : [2160, 1440, 1080].filter((to) => base.height < to * 0.95 && base.height * 4 >= to * 0.95)
    .map((to) => ({ ...base, id: 'up-' + to, upscale_to: to, label: `${bigName(to)} (${upModel()})`, from: base.height + 'p', size: 0, hdr: false }));
  return [...ups, ...r.options];
}
function pickCurrent() { return pickOptions().find((o) => o.id === pick.sel) || null; }
// One size at a time: ticking a box unticks the rest. Unticking it leaves nothing chosen until another is ticked.
function pickSelect(id, focus = false) {
  pick.sel = id;
  for (const cb of $('pickOptions').querySelectorAll('input')) {
    cb.checked = cb.dataset.id === id;
    cb.parentElement.classList.toggle('on', cb.checked);
    if (cb.checked && focus) { cb.focus(); cb.parentElement.scrollIntoView({ block: 'nearest' }); }
  }
  pickTools();
  const o = pickCurrent(), r = pick.res;
  $('pickOk').disabled = !o;
  $('pickSubsWrap').hidden = !(o && r.kind === 'video' && o.kind === 'video' && (r.subs || []).length);
}
// The extras under the sizes. Each row is greyed out, with the reason, when the chosen size can't use it.
function setTool(row, box, note, why, on, text) {
  const b = $(box);
  b.disabled = !!why;
  b.checked = !why && on;
  $(row).classList.toggle('off', !!why);
  $(row).classList.toggle('on', b.checked);
  $(note).textContent = why || text;
  for (const sel of $(row).querySelectorAll('select')) sel.disabled = !!why;
}
function firstUse(bytes, otherwise) {
  return bytes > 0 ? `First use downloads ${size(bytes)}, once` : otherwise;
}
function pickTools() {
  const o = pickCurrent(), r = pick.res, w = pick.want;
  if (!r || !w) return;
  const t = r.tools || {}, first = t.first || {};
  const none = !o ? 'Pick a size first' : '';
  const audio = none || (o.kind === 'audio' ? 'Not for audio' : '');
  const smooth = o && !o.boost ? `Already ${o.fps_text || 'smooth'}` : '';
  const after = o && o.kind === 'record' ? 'recording' : r.edit ? 'copying' : 'the download';
  $('pickToolsWhen').textContent = r.edit ? 'run on this PC while it makes the copy' : `run on this PC after ${o && o.kind === 'record' ? 'the recording' : 'the download'}`;
  // the Anime box swaps both models: the one named on the upscaled sizes, and the FPS booster's
  const model = upModel(), need = first[w.anime ? 'up_anime' : 'up_live'];
  for (const name of $('pickOptions').querySelectorAll('.oname[data-up]')) name.textContent = `${bigName(+name.dataset.up)} (${model})`;
  for (const note of $('pickOptions').querySelectorAll('.osize[data-from]')) {
    note.textContent = `AI upscaled from ${note.dataset.from}` + (need > 0 ? ` · first use downloads ${size(need)}` : '');
  }
  $('pickAnimeRow').classList.toggle('on', w.anime);
  $('pickBoostName').textContent = w.anime ? 'Fortuna FPS Booster (Anime)' : 'RIFE FPS Booster';
  const how = !o || o.kind === 'record' || !o.fps ? 'Makes it 60 fps if it turns out slower' : `Turns ${o.fps} fps into 60 fps after ${after}`;
  setTool('pickBoostRow', 'pickBoost', 'pickBoostNote', (w.anime ? '' : r.booster) || audio || smooth, pick.wantBoost,
    w.anime ? firstUse(first.fortuna, how + (o && o.upscale_to ? ', before upscaling' : '')) : how + (o && o.upscale_to ? ', before upscaling' : ''));
  setTool('pickWhisperRow', 'pickWhisper', 'pickWhisperNote', t.whisper || audio, w.whisper,
    firstUse(first['whisper_' + w.whisper_mode], w.whisper_mode === 'english' ? 'Translates what is said' : 'Writes down what is said'));
  setTool('pickVocalsRow', 'pickVocals', 'pickVocalsNote', none, w.vocals,
    firstUse(first.vocals, 'Also saves vocals and instrumental MP3s'));
  // the note names only the models this choice uses
  const canBoost = !!o && o.kind !== 'audio' && (o.kind === 'record' || !!o.boost);
  const boostOn = canBoost && $('pickBoost').checked;
  const animeUses = [o && o.upscale_to ? model : '', boostOn ? 'the Fortuna FPS Booster' : ''].filter(Boolean);
  const animeFor = [o && o.upscale_to ? 'upscaler' : '', boostOn || (canBoost && !animeUses.length) ? 'FPS booster' : ''].filter(Boolean);
  const animeIdle = !!o && (o.kind === 'audio' || (!o.upscale_to && !canBoost));
  $('pickAnimeNote').textContent = animeIdle ? 'Not used for the size you picked'
    : w.anime && animeUses.length ? `Using the anime models: ${animeUses.join(' and ')}`
    : `Tick for anime: swaps in the ${animeFor.join(' and ') || 'upscaler and FPS booster'} made for it`;
  // What can't apply to the chosen size is taken away, not just greyed out. A row stays greyed, with the
  // reason, only when the size could use it but this copy of the app can't run it.
  const vis = toolsShown(o, r, w);
  $('pickToolsWrap').hidden = !vis.extras;
  $('pickBoostRow').hidden = !vis.boost;
  $('pickAnimeRow').hidden = !vis.anime;
  $('pickWhisperRow').hidden = !vis.whisper;
  $('pickWhisperMode').hidden = !vis.whisperMode;
  $('pickVocalsRow').hidden = !vis.extras;
}
// Which extras the chosen size can use. The Anime switch sits at the top, above the sizes, so it doesn't come and
// go as sizes are picked (the list would jump): it shows when any size of this video could use the upscaler
// or the FPS booster, and its note says when the chosen one doesn't.
function toolsShown(o, r, w) {
  const video = !!o && o.kind !== 'audio';
  const boost = video && (o.kind === 'record' || !!o.boost);
  const whisper = video;
  return {
    extras: !!o, boost, whisper,
    anime: pickOptions().some((x) => x.kind !== 'audio' && (!!x.upscale_to || x.kind === 'record' || !!x.boost)),
    whisperMode: whisper && !$('pickWhisper').disabled && $('pickWhisper').checked,
  };
}
$('pickBoost').addEventListener('change', () => { pick.wantBoost = $('pickBoost').checked; pickTools(); });
$('pickAnime').addEventListener('change', () => { pick.want.anime = $('pickAnime').checked; pickTools(); });
$('pickWhisper').addEventListener('change', () => { pick.want.whisper = $('pickWhisper').checked; pickTools(); });
$('pickWhisperMode').addEventListener('change', () => { pick.want.whisper_mode = $('pickWhisperMode').value; pick.want.whisper = true; pickTools(); });
$('pickVocals').addEventListener('change', () => { pick.want.vocals = $('pickVocals').checked; pickTools(); });
async function pickSubmit() {
  const o = pickCurrent(), r = pick.res;
  if (!o || !r || pick.sending || $('pickOk').hidden) return;
  const ticked = (id) => $(id).checked && !$(id).disabled;
  const extras = {
    boost: ticked('pickBoost'), engine: pick.want.anime ? 'fortuna' : 'rife',
    upscale: o.upscale_to ? (pick.want.anime ? 'anime' : 'live') : null, upscale_to: o.upscale_to || 0,
    whisper: ticked('pickWhisper') ? $('pickWhisperMode').value : null,
    vocals: ticked('pickVocals'), want_boost: pick.wantBoost, want: { ...pick.want },
  };
  const choice = o.kind === 'record' ? { kind: 'record', ...extras, label: 'Screen capture' } : {
    kind: o.kind, height: o.height, fps: o.fps, two: o.two, ...extras,
    offered_subs: !$('pickSubsWrap').hidden,
    label: [o.label, o.fps_text].filter(Boolean).join(' '),
    subs: $('pickSubsWrap').hidden ? [] : [...$('pickSubs').querySelectorAll('input:checked')]
      .map((c) => ({ code: c.dataset.code, auto: !!c.dataset.auto })),
  };
  pick.sending = true;
  $('pickOk').disabled = true;
  const token = pick.token;
  const id = r.edit ? await call('edit', r.edit, choice)
    : await call('download', pick.url, choice, r.kind === 'video' ? r.title : null, r.kind === 'video' ? r.thumb : null);
  if (token !== pick.token) return;  // skipped or closed while it was being added
  pick.sending = false;
  $('pickOk').disabled = false;
  if (id) nextPick();
}
$('pickBox').addEventListener('submit', (ev) => { ev.preventDefault(); pickSubmit(); });
// Edit: the same picker, for a video already on this PC. What it makes is always a new copy, "Title (2)".
async function openEdit(e) {
  if (!$('picker').hidden) { toast('Finish with the links in the picker first.', true); return; }
  pick.queue.length = 0;
  pick.total = 1;
  pick.index = 1;
  pick.url = '';
  pick.res = null;
  pick.sending = false;
  pick.edit = e.id;
  const token = ++pick.token;
  $('pickLoading').hidden = false;
  $('pickBody').hidden = true;
  $('pickOk').hidden = true;
  $('pickRecord').hidden = true;
  $('pickLoadText').textContent = 'Measuring the video\'s size and frame rate.';
  pickCount();
  $('picker').hidden = false;
  $('pickCancel').focus();
  let res = null;
  try { res = await api().edit_info(e.id); } catch (err) { logJs('warning', 'edit_info failed: ' + (err && err.message || err)); }
  if (token !== pick.token) return;
  pick.edit = res && res.edit ? res.edit : null;
  showPick(res && res.kind ? res : { kind: 'error', url: '', error: 'The video couldn\'t be read. The activity log has the details.' });
}
$('pickCancel').onclick = () => { if (!pick.sending) nextPick(); };  // skips this link; closes when it was the last
$('pickRecord').onclick = () => { if (pick.res) showPick({ ...pick.res, kind: 'record', reason: pick.res.error }); };
$('pickBox').addEventListener('keydown', (ev) => {
  if (ev.key === 'Enter' && ev.target.tagName !== 'BUTTON' && ev.target.tagName !== 'SELECT') { ev.preventDefault(); pickSubmit(); return; }
  if ((ev.key === 'ArrowDown' || ev.key === 'ArrowUp') && !$('pickSubs').contains(ev.target) && !$('pickTools').contains(ev.target)) {
    const ids = pickOptions().map((o) => o.id);
    const i = ids.indexOf(pick.sel);
    if (i < 0 || ids.length < 2) return;
    ev.preventDefault();
    pickSelect(ids[Math.max(0, Math.min(ids.length - 1, i + (ev.key === 'ArrowDown' ? 1 : -1)))], true);
  }
});

// ------------------------------------------------------------ library
// Built cards are kept by entry, so a filter keystroke or one changed entry doesn't rebuild (and re-decode the
// thumbnails of) the whole library. A card is rebuilt only when its entry's content changed.
const cards = new Map();   // id -> {key, card, hay}
// Thumbnails come only for the cards in (or near) sight, a few at a time, and are kept by their version, so
// a big library opens fast and scrolling back up doesn't fetch a picture again.
const thumbPics = new Map();   // id -> {v, uri}
const thumbWant = new Map();   // id -> the .thumb boxes waiting for that picture
let thumbAsking = false;
const thumbSeen = 'IntersectionObserver' in window
  ? new IntersectionObserver((seen) => {
    for (const s of seen) {
      if (!s.isIntersecting) continue;
      thumbSeen.unobserve(s.target);
      wantThumb(s.target);
    }
  }, { rootMargin: '600px 0px' })
  : null;
function putThumb(th, uri) {
  const img = new Image(); img.decoding = 'async'; img.src = uri; img.alt = '';
  const ph = th.querySelector('.ph');
  if (ph) ph.replaceWith(img); else th.prepend(img);
}
function wantThumb(th) {
  const id = th.dataset.thumbId, v = th.dataset.thumbV;
  const got = thumbPics.get(id);
  if (got && got.v === v) { putThumb(th, got.uri); return; }
  if (!thumbWant.has(id)) thumbWant.set(id, []);
  thumbWant.get(id).push(th);
  askThumbs();
}
async function askThumbs() {
  if (thumbAsking || !thumbWant.size) return;
  thumbAsking = true;
  try {
    while (thumbWant.size) {
      const ids = [...thumbWant.keys()].slice(0, 24);
      const got = (await call('thumbs', ids)) || {};
      for (const id of ids) {
        const boxes = thumbWant.get(id) || [];
        thumbWant.delete(id);
        if (!got[id]) continue;
        const v = boxes.length ? boxes[0].dataset.thumbV : '';
        thumbPics.set(id, { v, uri: got[id] });
        for (const th of boxes) if (th.dataset.thumbV === v) putThumb(th, got[id]);
      }
    }
  } finally { thumbAsking = false; }
}
function cardFor(e) {
  const key = JSON.stringify(e);
  let c = cards.get(e.id);
  if (!c || c.key !== key) {
    c = { key, card: libCard(e), hay: [e.title, e.uploader, e.site, e.name, e.folder].join(' ').toLowerCase() };
    cards.set(e.id, c);
  }
  return c;
}
function renderLibrary() {
  const box = $('library');
  const words = state.filter ? state.filter.split(/\s+/) : [];
  const shown = [];
  for (const e of state.library) {
    const c = cardFor(e);
    if (words.every((w) => c.hay.includes(w))) shown.push(c.card);
  }
  if (cards.size > state.library.length) {
    const ids = new Set(state.library.map((e) => e.id));
    for (const id of cards.keys()) if (!ids.has(id)) cards.delete(id);
  }
  // only touch the page where the list of cards actually changed
  const now = box.children;
  if (now.length !== shown.length || shown.some((c, i) => now[i] !== c)) box.replaceChildren(...shown);
  const n = state.library.length;
  $('count').textContent = n ? String(n) : '';
  $('empty').hidden = n > 0;
  $('nomatch').hidden = !(n > 0 && shown.length === 0);
}
// "1080p", "4K", from the picture's short side (a phone's upright 1080 x 1920 video is 1080p too)
function sizeText(e) {
  const w = +e.width || 0, h = +e.height || 0;
  const s = w && h ? Math.min(w, h) : h;
  if (!s) return '';
  return s >= 2100 && s <= 2200 ? '4K' : s >= 4300 ? '8K' : s + 'p';
}
// 24 -> "24", 23.976 -> "23.98", like the picker
function fpsText(f) {
  f = +f;
  return Math.abs(f - Math.round(f)) < 0.005 ? String(Math.round(f)) : f.toFixed(2).replace(/0+$/, '').replace(/\.$/, '');
}
const VIDEO_FILE = /\.(mp4|m4v|mov|mkv|webm|avi|flv|ogv|ts|wmv)$/i;
// "English dub (chosen on the page)" -> "English dub": the whole of it is in the tooltip
const shortLang = (t) => String(t).replace(/\s*\(.*$/, '').replace(/^Default audio: .*/, 'Default audio');
function libCard(e) {
  const card = el('div', 'card lib' + (e.exists ? '' : ' missing'));
  card.dataset.id = e.id;
  const th = el('div', 'thumb');
  if (e.thumb_v) {
    th.dataset.thumbId = e.id; th.dataset.thumbV = e.thumb_v;
    th.appendChild(el('div', 'ph'));                    // the picture's place, until it's in sight and fetched
    const got = thumbPics.get(e.id);
    if (got && got.v === e.thumb_v) putThumb(th, got.uri);
    else if (thumbSeen) thumbSeen.observe(th);
    else wantThumb(th);
  } else th.appendChild(icon('film', ''));
  if (e.duration) th.appendChild(el('span', 'dur', clock(e.duration)));
  th.title = 'Play';
  th.onclick = () => play(e);

  const body = el('div', 'body');
  const t = el('div', 'title', e.title);
  t.title = e.title;
  // a video shows its picture size and frame rate; a sound file has neither, so shows neither
  const bits = [e.uploader || e.site, sizeText(e), e.fps ? fpsText(e.fps) + ' fps' : '', e.language ? shortLang(e.language) : '',
    size(e.size), niceDate(e.added)].filter(Boolean);
  const where = el('div', 'where', e.exists ? e.folder : 'File not found — it was moved, renamed or deleted');
  where.title = e.exists ? e.folder + '\\' + e.name : '';
  const m = el('div', 'meta', bits.join('  ·  '));
  m.title = [e.width && e.height ? `Picture: ${e.width} × ${e.height}` : '', e.fps ? `Frame rate: ${fpsText(e.fps)} fps` : '',
    e.language ? 'Language: ' + e.language : ''].filter(Boolean).join('\n');
  body.append(t, m, where);

  const acts = el('div', 'acts');
  if (e.exists) {
    acts.append(iconButton('play', 'Play', () => play(e), 'play'),
                iconButton('folder', 'Show in folder', () => showIn(e)));
  } else {
    const b = el('button', 'btn-s');
    b.type = 'button';
    b.append(icon('locate'), 'Locate…');
    b.onclick = (ev) => { ev.stopPropagation(); locate(e); };
    acts.append(b);
  }
  acts.append(iconButton('more', 'More', (ev) => openMenu(e, ev.currentTarget)));
  card.append(th, body, acts);
  card.addEventListener('contextmenu', (ev) => { ev.preventDefault(); openMenu(e, null, ev.clientX, ev.clientY); });
  card.addEventListener('dblclick', () => play(e));
  return card;
}
function upsert(entry, top = false) {
  const i = state.library.findIndex((x) => x.id === entry.id);
  if (i >= 0) state.library.splice(i, 1);
  // a re-download of the same file replaces the old entry
  if (top) state.library = state.library.filter((x) => x.path !== entry.path);
  if (top || i < 0) state.library.unshift(entry); else state.library.splice(i, 0, entry);
  renderLibrary();
}
function find(id) { return state.library.find((x) => x.id === id); }

async function showIn(e) {
  const r = await call('show', e.id);
  if (r && r.error) toast(r.error, true);
}
async function play(e) {
  const r = await call('play', e.id);
  if (r && r.error) toast(r.error, true);
}
async function locate(e) {
  const r = await call('locate', e.id);
  if (r && r.ok) upsert(r.entry);
}

// ------------------------------------------------------------ the ⋯ menu
function openMenu(e, anchor, x, y) {
  const m = $('menu');
  m.replaceChildren();
  const item = (ic, label, fn, cls = '') => {
    const b = el('button', cls);
    b.type = 'button';
    b.setAttribute('role', 'menuitem');
    b.append(icon(ic), label);
    b.onclick = () => { closeMenu(); fn(); };
    m.appendChild(b);
  };
  if (e.exists) {
    item('play', 'Play', () => play(e));
    item('folder', 'Show in folder', () => showIn(e));
    if (VIDEO_FILE.test(e.name || e.path || '')) item('grow', 'Edit (save a copy)…', () => openEdit(e));
    m.appendChild(el('hr'));
    item('edit', 'Rename…', () => renameDialog(e));
    item('image', 'Change thumbnail…', () => changeThumb(e));
    item('move', 'Move to another folder…', () => move(e));
  } else {
    item('locate', 'Locate file…', () => locate(e));
    item('edit', 'Rename…', () => renameDialog(e));
    item('image', 'Change thumbnail…', () => changeThumb(e));
  }
  if (e.url) item('link', 'Open original page', () => call('open_link', e.id));
  m.appendChild(el('hr'));
  item('remove', 'Remove from library', () => remove(e, false));
  if (e.exists) item('trash', 'Delete file…', () => deleteDialog(e), 'danger');

  placeMenu(m, anchor, x, y);
  document.querySelectorAll('.card.sel').forEach((c) => c.classList.remove('sel'));
  const card = document.querySelector(`.lib[data-id="${e.id}"]`);
  if (card) card.classList.add('sel');
  m.querySelector('button').focus();
}
function placeMenu(m, anchor, x, y) {
  m.hidden = false;
  const r = anchor ? anchor.getBoundingClientRect() : { left: x, right: x, top: y, bottom: y };
  const w = m.offsetWidth, h = m.offsetHeight;
  let left = anchor ? r.right - w : r.left, top = r.bottom + 4;
  if (top + h > innerHeight - 8) top = Math.max(8, (anchor ? r.top : r.top) - h - 4);
  left = Math.min(Math.max(8, left), innerWidth - w - 8);
  m.style.left = left + 'px';
  m.style.top = top + 'px';
}
let menuOpener = null;
function closeMenu() {
  $('menu').hidden = true;
  menuOpener = null;
  document.querySelectorAll('.card.sel').forEach((c) => c.classList.remove('sel'));
  for (const c of cards.values()) c.card.classList.remove('sel');   // also cards the filter has hidden
}
document.addEventListener('mousedown', (ev) => {
  // a click on the button that opened the menu is left to that button, which closes it
  if (!$('menu').hidden && !$('menu').contains(ev.target) && !(menuOpener && menuOpener.contains(ev.target))) closeMenu();
});
window.addEventListener('blur', closeMenu);
window.addEventListener('resize', closeMenu);
$('menu').addEventListener('keydown', (ev) => {
  const items = [...$('menu').querySelectorAll('button')];
  const i = items.indexOf(document.activeElement);
  if (ev.key === 'ArrowDown') { ev.preventDefault(); items[(i + 1) % items.length].focus(); }
  if (ev.key === 'ArrowUp') { ev.preventDefault(); items[(i - 1 + items.length) % items.length].focus(); }
});

async function changeThumb(e) {
  const r = await call('set_thumbnail', e.id);
  if (r && r.ok) {
    upsert(r.entry);
    toast(r.note || 'Thumbnail changed. Windows Explorer shows it too.', !!r.note);
  } else if (r && r.error) toast(r.error, true);
}
async function move(e) {
  const r = await call('move', e.id);
  if (r && r.ok) { upsert(r.entry); toast('Moved to ' + r.entry.folder); }
  else if (r && r.error) toast(r.error, true);
}
async function remove(e, deleteFile) {
  const r = await call('remove', e.id, deleteFile);
  if (r && r.ok) {
    state.library = state.library.filter((x) => x.id !== e.id);
    renderLibrary();
    toast(deleteFile ? 'Sent to the Recycle Bin.' : 'Removed from the library. The file is still in its folder.');
    return true;
  }
  if (r && r.error) return r.error;
  return false;
}

// ------------------------------------------------------------ dialogs
let modalSubmit = null;
let modalCancelled = null;
let modalAlt = null;
let modalOpener = null;
function dialog({ title, text = '', value = null, ok, danger = false, submit, alt = null, cancel = 'Cancel', onCancel = null }) {
  if ($('modal').hidden) modalOpener = document.activeElement;
  modalCancelled = onCancel;
  modalAlt = alt && alt.run;
  $('modalAlt').hidden = !alt;
  $('modalAlt').textContent = alt ? alt.label : '';
  $('modalCancel').textContent = cancel;
  $('modalTitle').textContent = title;
  $('modalText').textContent = text;
  $('modalText').hidden = !text;
  $('modalInput').hidden = value === null;
  $('modalInput').value = value || '';
  $('modalError').textContent = '';
  $('modalOk').textContent = ok;
  $('modalOk').className = 'primary' + (danger ? ' danger' : '');
  $('modalOk').disabled = false;
  modalSubmit = submit;
  $('modal').hidden = false;
  if (value !== null) { $('modalInput').focus(); $('modalInput').select(); } else $('modalOk').focus();
}
function closeDialog() {
  $('modal').hidden = true; modalSubmit = null; modalCancelled = null; modalAlt = null; openClash = null;
  const back = modalOpener; modalOpener = null;
  if (back && back.isConnected && !back.closest('[hidden]')) back.focus();   // back where you were
  setTimeout(nextClash, 0);  // a name question that waited for this dialog
}
function cancelDialog() { const f = modalCancelled; modalCancelled = null; if (f) f(); closeDialog(); }
$('modalCancel').onclick = cancelDialog;
$('modalAlt').onclick = () => { const f = modalAlt; modalCancelled = null; if (f) f(); closeDialog(); };
$('modal').addEventListener('mousedown', (ev) => { if (ev.target === $('modal')) cancelDialog(); });

// A download is about to be saved under a name that a file in the folder already has: ask for another one.
const clashes = [];
let openClash = null;   // the job whose name question is open
async function answerName(id, action, name) {
  const r = await call('answer_name', id, action, name);
  if (r === false) toast('That download has already finished or stopped, so the answer wasn\'t needed.', true);
}
function nextClash() {
  if (!$('modal').hidden || !clashes.length) return;
  const c = clashes.shift();
  openClash = c.id;
  dialog({
    title: 'A file with this name already exists',
    text: `"${c.existing}" is already in your download folder. Type a new name for this download, or replace the old file.`,
    value: c.suggest, ok: 'Save with this name', cancel: 'Keep both',
    alt: { label: 'Replace it', run: () => answerName(c.id, 'replace', '') },
    onCancel: () => answerName(c.id, 'keep', ''),
    submit: async (v) => {
      if (!v.trim()) return 'Type a name.';
      await answerName(c.id, 'rename', v.trim());
      return null;
    },
  });
}
$('modalBox').addEventListener('submit', async (ev) => {
  ev.preventDefault();
  if (!modalSubmit) return;
  $('modalOk').disabled = true;
  const err = await modalSubmit($('modalInput').value);
  $('modalOk').disabled = false;
  if (err) $('modalError').textContent = err; else closeDialog();
});
function renameDialog(e) {
  dialog({
    title: 'Rename', text: 'This changes the file name in Windows too.', value: e.title, ok: 'Rename',
    submit: async (v) => {
      if (!v.trim()) return 'Type a name.';
      const r = await call('rename', e.id, v);
      if (!r) return 'Couldn\'t rename it.';
      if (!r.ok) return r.error || null;
      upsert(r.entry);
      return null;
    },
  });
}
function deleteDialog(e) {
  dialog({
    title: 'Delete this file?', text: `"${e.name}" goes to the Recycle Bin and leaves the library.`,
    ok: 'Delete', danger: true,
    submit: async () => { const r = await remove(e, true); return r === true ? null : (r || 'Couldn\'t delete it.'); },
  });
}

// ------------------------------------------------------------ top bar
$('grab').addEventListener('submit', (ev) => { ev.preventDefault(); grab($('url').value); });
$('paste').onclick = async () => {
  let text = await call('clipboard');
  if (!text) { try { text = await navigator.clipboard.readText(); } catch (_) { text = ''; } }
  text = (text || '').trim();
  if (!text) { toast('The clipboard is empty.'); return; }
  $('url').value = text;
  grab(text);
};
// right-clicking the link box pastes what's on the clipboard into it
$('url').addEventListener('contextmenu', async (ev) => {
  ev.preventDefault();
  let text = await call('clipboard');
  if (!text) { try { text = await navigator.clipboard.readText(); } catch (_) { text = ''; } }
  text = (text || '').trim();
  if (!text) { toast('The clipboard is empty.'); return; }
  const box = $('url');
  box.value = text;
  box.focus();
  box.setSelectionRange(text.length, text.length);
});
$('changeFolder').onclick = async () => { const f = await call('choose_folder'); if (f) setFolder(f); };
$('openFolder').onclick = () => call('open_download_folder');

// ------------------------------------------------------------ themes
const THEMES = [
  ['midnight', 'Midnight', '#3b82f6'],
  ['dark', 'Dark', '#2a2a2a'],
  ['forest', 'Forest (animated)', '#7cb871'],
  ['violet', 'Violet', '#8b5cf6'],
  ['light', 'Light', '#e6ebf0'],
];
function applyTheme(name) {
  if (!THEMES.some((t) => t[0] === name)) name = 'midnight';
  document.documentElement.dataset.theme = name;
  try { localStorage.setItem('theme', name); } catch (_) { /* not needed */ }
  petals(name === 'forest');
}
$('themeBtn').addEventListener('click', (ev) => {
  ev.stopPropagation();
  const m = $('menu');
  if (!m.hidden) { closeMenu(); return; }
  m.replaceChildren();
  const now = document.documentElement.dataset.theme;
  for (const [key, label, color] of THEMES) {
    const b = el('button');
    b.type = 'button';
    b.setAttribute('role', 'menuitemradio');
    b.setAttribute('aria-checked', String(key === now));
    const sw = el('span', 'swatch');
    sw.style.background = color;
    b.append(sw, label);
    if (key === now) b.appendChild(icon('check', 'ic check'));
    b.onclick = () => { closeMenu(); applyTheme(key); call('set_theme', key); };
    m.appendChild(b);
  }
  placeMenu(m, $('themeBtn'));
  menuOpener = $('themeBtn');
  m.querySelector('[aria-checked="true"]').focus();
});

// Forest: soft petals drifting down behind the window's contents.
const petalState = { on: false, raf: 0, list: [], w: 0, h: 0, last: 0 };
function petals(on) {
  const c = $('petals');
  petalState.on = on;
  c.hidden = !on;
  cancelAnimationFrame(petalState.raf);
  if (!on) return;
  const ctx = c.getContext('2d');
  const still = matchMedia('(prefers-reduced-motion: reduce)').matches;
  // Same look as Medusa's Forest: 30 petals, 3-8px, falling 0.3-0.9px a frame with a gentle sideways sway.
  const make = (anyY) => ({
    x: Math.random() * petalState.w, y: anyY ? Math.random() * petalState.h : -10 - Math.random() * 40,
    s: 3 + Math.random() * 5, rot: Math.random() * Math.PI * 2, spin: (Math.random() - 0.5) * 0.03,
    fall: 0.3 + Math.random() * 0.6, sway: Math.random() * Math.PI * 2, swaySpeed: 0.008 + Math.random() * 0.012,
    swayBy: 0.3 + Math.random() * 0.8,
  });
  const size = () => {
    const d = Math.min(devicePixelRatio || 1, 2);
    petalState.w = innerWidth; petalState.h = innerHeight;
    c.width = petalState.w * d; c.height = petalState.h * d;
    ctx.setTransform(d, 0, 0, d, 0, 0);
    if (!petalState.list.length) petalState.list = Array.from({ length: 30 }, () => make(true));
  };
  size();
  window.onresize = () => { if (petalState.on) { size(); if (still) frame(0); } };
  const frame = (t) => {
    const k = petalState.last ? Math.min(3, (t - petalState.last) / 16.7) : 1;
    petalState.last = t;
    ctx.clearRect(0, 0, petalState.w, petalState.h);
    ctx.fillStyle = '#a8d5a2';
    for (const p of petalState.list) {
      if (!still) {
        p.y += p.fall * k; p.rot += p.spin * k; p.sway += p.swaySpeed * k;
        p.x += Math.sin(p.sway) * p.swayBy * k;
        if (p.y > petalState.h + 15) Object.assign(p, make(false));
      }
      ctx.save();
      ctx.translate(p.x, p.y);
      ctx.rotate(p.rot);
      ctx.globalAlpha = 0.2;
      ctx.beginPath(); ctx.ellipse(-p.s * 0.2, 0, p.s * 0.6, p.s * 0.3, 0.3, 0, Math.PI * 2); ctx.fill();
      ctx.globalAlpha = 0.15;
      ctx.beginPath(); ctx.ellipse(p.s * 0.2, 0, p.s * 0.6, p.s * 0.3, -0.3, 0, Math.PI * 2); ctx.fill();
      ctx.restore();
    }
    if (!still && petalState.on) petalState.raf = requestAnimationFrame(frame);
  };
  petalState.last = 0;
  if (still) frame(0); else petalState.raf = requestAnimationFrame(frame);
}
try { applyTheme(localStorage.getItem('theme') || 'midnight'); } catch (_) { applyTheme('midnight'); }

function setFolder(f) { $('openFolder').textContent = f; $('openFolder').title = 'Open ' + f; }
// the filter waits for a short pause in typing, so a long library isn't searched once per letter
let filterTimer = 0;
$('filter').addEventListener('input', () => {
  clearTimeout(filterTimer);
  filterTimer = setTimeout(() => { state.filter = $('filter').value.trim().toLowerCase(); renderLibrary(); }, 120);
});

// ------------------------------------------------------------ activity log
async function loadLog() {
  const r = await call('recent_log');
  const pre = $('logText');
  pre.textContent = '';
  const frag = document.createDocumentFragment();
  for (const line of ((r && r.text) || '(empty)').split('\n')) {
    const cls = / (ERROR|CRITICAL) /.test(line) ? 'e' : / WARNING /.test(line) ? 'w' : '';
    const s = el('span', cls);
    s.textContent = line + '\n';
    frag.appendChild(s);
  }
  pre.appendChild(frag);
  pre.scrollTop = pre.scrollHeight;
}
function closeLog() { $('logModal').hidden = true; }
$('logBtn').addEventListener('click', () => { $('logModal').hidden = false; loadLog(); });
$('logClose').onclick = closeLog;
$('logRefresh').onclick = loadLog;
$('logFolder').onclick = () => call('open_log_folder');
$('logClear').onclick = async () => { await call('clear_log'); loadLog(); toast('Log cleared'); };
$('logExport').onclick = async () => {
  const r = await call('export_log');
  if (r && r.ok) toast('Saved ' + String(r.path || 'the log').split(/[\\/]/).pop());
};
$('logModal').addEventListener('mousedown', (ev) => { if (ev.target === $('logModal')) closeLog(); });

document.addEventListener('keydown', (ev) => {
  if (ev.key === 'Escape') {
    if (!$('models').hidden) { if (!models.running) $('modelsLater').click(); }
    else if (!$('logModal').hidden) closeLog();
    else if (!$('modal').hidden) cancelDialog();
    else if (!$('picker').hidden) closePicker();
    else if (!$('menu').hidden) closeMenu();
  }
  // Ctrl+V anywhere outside a text box pastes the link and starts it
  if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === 'v' && !/^(text|search)$/.test(document.activeElement.type || '') && $('modal').hidden && $('logModal').hidden && $('models').hidden) {
    ev.preventDefault();
    $('paste').click();
  }
  if ((ev.ctrlKey || ev.metaKey) && ev.key.toLowerCase() === 'f' && !coveredUp()) {
    ev.preventDefault();
    $('filter').focus();
  }
});

// true while a dialog or popup covers the window (its shortcuts are for the page behind)
function coveredUp() { return ['modal', 'picker', 'logModal', 'models'].some((id) => !$(id).hidden); }
// Tab stays inside the dialog on top, so the keyboard can't reach the page behind it.
document.addEventListener('keydown', (ev) => {
  if (ev.key !== 'Tab') return;
  const top = ['modal', 'models', 'logModal', 'picker'].map($).find((m) => !m.hidden);
  if (!top) return;
  const can = [...top.querySelectorAll('button, input, select, textarea, a[href], [tabindex]:not([tabindex="-1"])')]
    .filter((x) => !x.disabled && x.offsetParent !== null);
  if (!can.length) return;
  const i = can.indexOf(document.activeElement);
  if (i < 0 || (ev.shiftKey && i === 0) || (!ev.shiftKey && i === can.length - 1)) {
    ev.preventDefault();
    can[ev.shiftKey ? can.length - 1 : 0].focus();
  }
});

// drag a link from a browser onto the window
let dragDepth = 0;
const isLink = (ev) => [...ev.dataTransfer.types].some((t) => t === 'text/uri-list' || t === 'text/plain');
document.addEventListener('dragenter', (ev) => { if (isLink(ev)) { dragDepth++; $('drop').hidden = false; } });
document.addEventListener('dragleave', () => { if (--dragDepth <= 0) { dragDepth = 0; $('drop').hidden = true; } });
document.addEventListener('dragover', (ev) => {
  ev.preventDefault();   // always: otherwise a dropped file opens in the window in place of the app
  if (!isLink(ev)) ev.dataTransfer.dropEffect = 'none';
});
document.addEventListener('drop', (ev) => {
  ev.preventDefault();
  dragDepth = 0;
  $('drop').hidden = true;
  const t = ev.dataTransfer.getData('text/uri-list') || ev.dataTransfer.getData('text/plain');
  if (t) grab(t.split('\n').filter((l) => !l.startsWith('#')).join(' '));
});

// ------------------------------------------------------------ backend events
window.onBackend = (ev) => {
  if (ev.type === 'job') { state.jobs.set(ev.job.id, ev.job); renderJob(ev.job); }
  else if (ev.type === 'job_done') removeJob(ev.id);
  else if (ev.type === 'added') upsert(ev.entry, true);
  else if (ev.type === 'updated') { if (find(ev.entry.id)) upsert(ev.entry, false); }
  else if (ev.type === 'models') modelsProgress(ev);
  else if (ev.type === 'models_done') modelsDone(ev);
  else if (ev.type === 'removed') { state.library = state.library.filter((x) => x.id !== ev.id); renderLibrary(); }
  else if (ev.type === 'name_clash') { clashes.push(ev); nextClash(); }
  else if (ev.type === 'inspect') {
    // the hidden browser is still looking at the link the picker waits for: show what it's doing
    if (ev.url === pick.url && !pick.res) {
      $('pickLoadText').textContent = ev.text;
      pick.looking = true;
      pick.deadline = Math.max(pick.deadline || 0, Date.now() + 120000);
    }
  }
};

// ------------------------------------------------------------ the AI models popup
// Shown at start-up while any of the one-time downloads is missing: one button fetches them all.
const models = { running: false };
function modelsShow(m) {
  $('modelsList').replaceChildren(...m.missing.map((x) => {
    const li = el('li');
    li.append(el('span', '', x.name), el('span', 'msize', size(x.bytes)));
    return li;
  }));
  const tight = m.free && m.free < m.total * 2.5;
  $('modelsText').textContent = `The upscalers, the Fortuna booster, Whisper and Split vocals need these files. Get them all now (${size(m.total)} in total) `
    + 'and nothing has to be downloaded later. They are kept through app updates.';
  $('modelsError').textContent = tight ? `The drive has ${size(m.free)} free, which may not be enough once they are unpacked.` : '';
  $('modelsNever').checked = !!m.never;
  modelsMode(m.running);
  $('models').hidden = false;
  $('modelsGo').focus();
}
function modelsMode(running) {
  models.running = running;
  $('modelsProgress').hidden = !running;
  $('modelsList').hidden = running;
  $('modelsNeverRow').hidden = running;
  $('modelsGo').hidden = running;
  $('modelsLater').textContent = running ? 'Stop' : 'Not now';
  if (running && !$('modelsNow').textContent) $('modelsNow').textContent = 'Starting.';
}
function modelsProgress(ev) {
  if (!models.running) modelsMode(true);
  $('modelsBar').style.width = Math.max(0, Math.min(100, ev.percent)).toFixed(1) + '%';
  $('modelsNow').textContent = `${ev.item} of ${ev.items} · ${ev.text}`;
}
async function modelsDone(ev) {
  modelsMode(false);
  $('modelsNow').textContent = '';
  $('modelsBar').style.width = '0';
  const m = await call('models');
  if (ev.stopped) { $('models').hidden = true; toast('Stopped. What was downloaded is kept, and the rest carries on from there next time.'); return; }
  if (!ev.failed.length && m && !m.missing.length) { $('models').hidden = true; toast('All the AI models are downloaded.'); return; }
  if (m && m.missing.length) modelsShow(m);
  $('modelsError').textContent = ev.failed.map((f) => `${f.name} couldn't be downloaded (${f.why}).`).join(' ') || $('modelsError').textContent;
  $('modelsGo').lastChild.textContent = 'Try again';
}
$('modelsGo').onclick = async () => { $('modelsError').textContent = ''; modelsMode(true); await call('models_download'); };
$('modelsLater').onclick = async () => {
  if (models.running) { $('modelsLater').textContent = 'Stopping…'; await call('models_cancel'); return; }
  await call('models_never', $('modelsNever').checked);
  $('models').hidden = true;
};
async function modelsCheck() {
  const m = await call('models');
  if (m && m.missing.length && (!m.never || m.running)) modelsShow(m);
}

// ------------------------------------------------------------ usage rings (top right)
// This app's share of the whole PC: processor, memory, graphics card. Asked for once a second while the window shows.
const RING = 2 * Math.PI * 18;
function setRing(key, value, what) {
  const r = $('ring-' + key);
  const known = typeof value === 'number' && isFinite(value);
  const pct = known ? Math.max(0, Math.min(100, value)) : 0;
  r.querySelector('.rv').style.strokeDasharray = `${(RING * pct / 100).toFixed(2)} ${RING.toFixed(2)}`;
  r.querySelector('.rp').textContent = known ? (pct >= 9.95 || pct === 0 ? Math.round(pct) : pct.toFixed(1)) + '%' : '–';
  r.classList.toggle('hot', known && pct >= 85);
  r.title = known ? `Basilisk 7 is using ${pct.toFixed(1)}% of this PC's ${what}` : `This PC doesn't report ${what} use per app`;
}
async function pollUsage() {
  try {
    if (!document.hidden && api().usage) {
      const u = await api().usage();
      if (u) { setRing('cpu', u.cpu, 'processor'); setRing('ram', u.ram, 'memory'); setRing('gpu', u.gpu, 'graphics card'); }
    }
  } catch (_) { /* the next reading will do */ }
  setTimeout(pollUsage, 1000);
}

async function start() {
  const s = await call('state');
  if (!s) return;
  setFolder(s.folder);
  if (s.theme && s.theme !== document.documentElement.dataset.theme) applyTheme(s.theme);
  if (s.build) $('logTitle').textContent = 'Activity log  ·  build ' + s.build;
  state.library = s.library;
  renderLibrary();
  for (const j of s.jobs) { state.jobs.set(j.id, j); renderJob(j); }
  $('url').focus();
  pollUsage();
  modelsCheck();
}
if (window.pywebview && window.pywebview.api && window.pywebview.api.state) start();
else window.addEventListener('pywebviewready', start, { once: true });
