/* Basilisk 7 page recorder. Injected by recorder.py into the hidden window that opens a page
   yt-dlp can't handle. It finds the video, gets it playing (getting past invisible click-traps and
   pop-ups), and records it in real time with MediaRecorder, pausing the recording while the video
   buffers so the saved file has no frozen stretches. Protected (DRM) video is detected and refused. */
(() => {
  if (window.__vg) return;
  const api = () => (window.pywebview && window.pywebview.api) || null;
  const send = (fn, ...a) => {
    try { const x = api(); if (x && x[fn]) return Promise.resolve(x[fn](...a)).catch(() => null); } catch (e) { /* page gone */ }
    return Promise.resolve(null);
  };
  const log = (lvl, ...m) => send('rec_log', lvl, m.map(String).join(' ').slice(0, 3000));
  window.addEventListener('error', (e) => log('debug', 'page error:', e.message, e.filename + ':' + e.lineno));

  // ---------------------------------------------------------------- traps: pop-ups, new tabs, dialogs
  const blocked = [];
  try {
    const realOpen = window.open;
    window.open = function (u) { blocked.push(String(u)); log('info', 'blocked pop-up', u); return null; };
    window.open.__real = realOpen;
  } catch (e) { /* read-only on some pages */ }
  for (const n of ['alert', 'confirm', 'prompt']) {
    try { window[n] = function (m) { log('info', 'suppressed', n, m); return n === 'confirm' ? true : null; }; } catch (e) { /* ignore */ }
  }
  try { window.onbeforeunload = null; } catch (e) { /* ignore */ }
  const home = location.hostname.split('.').slice(-2).join('.');
  document.addEventListener('click', (e) => {
    const a = e.target && e.target.closest ? e.target.closest('a[href]') : null;
    if (!a) return;
    let host = '';
    try { host = new URL(a.href, location.href).hostname.split('.').slice(-2).join('.'); } catch (x) { /* bad href */ }
    if ((a.target && a.target !== '_self') || (host && host !== home)) {
      e.preventDefault(); e.stopImmediatePropagation();
      blocked.push(a.href);
      log('info', 'blocked click-trap link', a.href);
    }
  }, true);

  // ---------------------------------------------------------------- finding videos
  function allVideos(root = document, out = []) {
    root.querySelectorAll('video').forEach((v) => out.push(v));
    root.querySelectorAll('*').forEach((n) => { if (n.shadowRoot) allVideos(n.shadowRoot, out); });
    return out;
  }
  const area = (n) => { const r = n.getBoundingClientRect(); return Math.max(0, r.width) * Math.max(0, r.height); };
  const playing = (v) => !v.paused && !v.ended && v.readyState > 2 && v.currentTime > 0;
  function main() {
    // The real video: longest known duration (ads are short), then the biggest on screen.
    const vs = allVideos();
    if (!vs.length) return null;
    const score = (v) => (isFinite(v.duration) && v.duration > 0 ? v.duration : (v.duration === Infinity ? 1e7 : 0)) * 1e6 + area(v);
    return vs.slice().sort((a, b) => score(b) - score(a))[0];
  }
  const MEDIA_RE = /\.(m3u8|mpd|mp4|m4v|webm|mov|flv|mkv)(\?|#|$)/i;
  const SEGMENT_RE = /(seg|chunk|frag|init)[-_]?\d|\.m4s|\.ts(\?|$)|range=|bytes=/i;
  function candidates() {
    const urls = new Set();
    try {
      for (const e of performance.getEntriesByType('resource')) {
        if (MEDIA_RE.test(e.name) && !SEGMENT_RE.test(e.name)) urls.add(e.name);
      }
    } catch (e) { /* ignore */ }
    for (const v of allVideos()) {
      for (const s of [v.currentSrc, v.src, ...[...v.querySelectorAll('source')].map((x) => x.src)]) {
        if (s && /^https?:/.test(s)) urls.add(s);
      }
    }
    document.querySelectorAll('meta[property="og:video"], meta[property="og:video:url"], meta[property="og:video:secure_url"]').forEach((m) => {
      if (/^https?:/.test(m.content || '')) urls.add(m.content);
    });
    return [...urls];
  }
  function playerIframes() {
    return [...document.querySelectorAll('iframe')]
      .filter((f) => /^https?:/.test(f.src || '') && area(f) > 200 * 120)
      .sort((a, b) => area(b) - area(a))
      .map((f) => f.src);
  }
  // ---------------------------------------------------------------- subtitles
  // Players load captions as WebVTT/SRT files or put them in the video's text tracks. Both are collected
  // so the saved file can carry them as tracks you can switch on and off.
  const SUB_RE = /\.(vtt|srt)(\?|#|$)/i;
  const langOf = (s) => { const m = /(?:^|[\/_.\-=])([a-z]{2,3}(?:-[A-Za-z]{2,4})?)(?:[_.\-](?:sub|cc|caption)s?)?\.(?:vtt|srt)/i.exec(s || ''); return m ? m[1].toLowerCase() : ''; };
  function wakeTracks() {
    for (const v of allVideos()) {
      for (const t of v.textTracks || []) {
        if ((t.kind === 'subtitles' || t.kind === 'captions') && t.mode === 'disabled') { try { t.mode = 'hidden'; } catch (e) { /* ignore */ } }
      }
    }
  }
  const stamp = (x) => {
    const ms = Math.max(0, Math.round(x * 1000));
    const p = (n, l = 2) => String(n).padStart(l, '0');
    return p(Math.floor(ms / 3600000)) + ':' + p(Math.floor(ms / 60000) % 60) + ':' + p(Math.floor(ms / 1000) % 60) + '.' + p(ms % 1000, 3);
  };
  function subtitles() {
    wakeTracks();
    const out = [];
    const v = main();
    const seen = new Set();
    if (v) {
      for (const t of v.textTracks || []) {
        if (t.kind !== 'subtitles' && t.kind !== 'captions') continue;
        const cues = t.cues ? [...t.cues] : [];
        if (!cues.length) continue;
        let vtt = 'WEBVTT\n\n';
        for (const c of cues) {
          const text = (c.text || '').replace(/\r/g, '').trim();
          if (text && c.endTime > c.startTime) vtt += stamp(c.startTime) + ' --> ' + stamp(c.endTime) + '\n' + text + '\n\n';
        }
        if (vtt.length > 12) { out.push({ lang: t.language || '', label: t.label || '', vtt: vtt.slice(0, 4000000) }); seen.add((t.language || '') + '|' + (t.label || '')); }
      }
    }
    const urls = new Map();
    for (const el of document.querySelectorAll('track[src]')) {
      if (el.kind && el.kind !== 'subtitles' && el.kind !== 'captions') continue;
      if (seen.has((el.srclang || '') + '|' + (el.label || ''))) continue;
      try { urls.set(new URL(el.getAttribute('src'), location.href).href, { lang: el.srclang || '', label: el.label || '' }); } catch (e) { /* bad src */ }
    }
    try {
      for (const e of performance.getEntriesByType('resource')) {
        if (SUB_RE.test(e.name) && !urls.has(e.name)) urls.set(e.name, { lang: langOf(e.name), label: '' });
      }
    } catch (e) { /* ignore */ }
    // If the tracks already gave cues, files fetched by the page are most likely the same ones.
    if (!out.length) for (const [url, m] of urls) if (/^https?:/.test(url)) out.push({ lang: m.lang, label: m.label, url });
    return out.slice(0, 12);
  }

  const drm = (v) => !!(v && (v.mediaKeys || v.__vgEncrypted));
  let frameDrm = false;                     // a player in an embedded frame said its video is protected
  const frames = {};                        // what each embedded frame (at any depth) says about itself
  // A blob/MSE player builds its video inside the page from pieces. Noting which kinds of stream it sets
  // up says that this is such a player; the pieces themselves are seen by recorder.py as they are fetched.
  const mse = [];
  for (const name of ['MediaSource', 'ManagedMediaSource']) {
    try {
      const proto = window[name] && window[name].prototype;
      if (proto && proto.addSourceBuffer && !proto.addSourceBuffer.__vg) {
        const real = proto.addSourceBuffer;
        proto.addSourceBuffer = function (type) { if (mse.length < 6 && !mse.includes(String(type))) mse.push(String(type)); return real.apply(this, arguments); };
        proto.addSourceBuffer.__vg = true;
      }
    } catch (e) { /* ignore */ }
  }
  // What this frame's scripts fetch, noted from inside the page as well: the window's own record of answers
  // can miss ones fetched deep inside nested frames. Only the address, the declared type and whether the
  // text starts like a playlist are kept; the text itself goes nowhere.
  const isFrame = (() => { try { return window.top !== window; } catch (e) { return true; } })();
  const netSeen = new Set();
  const netNew = [];
  function noteNet(url, status, type, len, head) {
    try {
      const u = new URL(String(url), location.href);
      if (!/^https?:$/.test(u.protocol) || status !== 200 || netSeen.has(u.href) || netSeen.size > 400) return;
      const is = /^\uFEFF?\s*#EXTM3U/.test(head) ? 'hls' : /<MPD[\s>]/.test(head) ? 'dash' : '';
      if (!is && !/mpegurl|dash\+xml|^video\/|^audio\/|application\/mp4/.test(type)
          && !/\.(m3u8?|mpd|mp4|m4[svaf]|ts|webm|mov|cmf[va])$/i.test(u.pathname)) return;
      netSeen.add(u.href);
      if (netNew.length < 60) netNew.push({ url: u.href.slice(0, 4000), type: String(type).slice(0, 80), len: len | 0, is, frame: location.href.slice(0, 2000) });
    } catch (e) { /* ignore */ }
  }
  try {
    const realFetch = window.fetch;
    if (realFetch && !realFetch.__vg) {
      const peek = (r) => {
        const type = (r.headers.get('content-type') || '').toLowerCase();
        const len = +r.headers.get('content-length') || 0;
        const texty = !type || /^text\/|json|xml|mpegurl|octet-stream|binary/.test(type);
        if (r.status !== 200 || !texty || len > 2e6 || r.bodyUsed || !r.body) return noteNet(r.url, r.status, type, len, '');
        const reader = r.clone().body.getReader();
        reader.read().then((x) => {
          let head = '';
          try { head = new TextDecoder().decode((x.value || new Uint8Array()).subarray(0, 1200)); } catch (e) { /* ignore */ }
          reader.cancel().catch(() => {});
          noteNet(r.url, r.status, type, len, head);
        }, () => {});
      };
      const f = function () {
        const p = realFetch.apply(this, arguments);
        try { p.then((r) => { try { peek(r); } catch (e) { /* ignore */ } }, () => {}); } catch (e) { /* ignore */ }
        return p;
      };
      f.__vg = true;
      window.fetch = f;
    }
    const xp = window.XMLHttpRequest && XMLHttpRequest.prototype;
    if (xp && xp.open && !xp.open.__vg) {
      const realOpen = xp.open;
      xp.open = function () {
        try {
          this.addEventListener('load', function () {
            try {
              const text = this.responseType === '' || this.responseType === 'text';
              noteNet(this.responseURL, this.status, (this.getResponseHeader('content-type') || '').toLowerCase(),
                +this.getResponseHeader('content-length') || 0, text ? String(this.responseText || '').slice(0, 1200) : '');
            } catch (e) { /* ignore */ }
          });
        } catch (e) { /* ignore */ }
        return realOpen.apply(this, arguments);
      };
      xp.open.__vg = true;
    }
  } catch (e) { /* ignore */ }
  const usesBlob = (v) => !!(v && /^blob:/.test(v.currentSrc || v.src || ''));
  document.addEventListener('encrypted', (e) => { if (e.target) e.target.__vgEncrypted = true; }, true);

  // ---------------------------------------------------------------- getting it to play
  const consentRe = /^(accept( all)?( cookies)?|agree|i agree|allow( all)?|ok(ay)?|got it|continue|yes,? i('| a)m (over )?18|i('| a)m (over )?18|enter)$/i;
  function dismissBanners() {
    let n = 0;
    document.querySelectorAll('button, [role=button], a').forEach((b) => {
      const t = (b.innerText || b.getAttribute('aria-label') || '').trim();
      if (t.length < 40 && consentRe.test(t) && area(b) > 0) {
        const box = b.closest('[id*=cookie i],[class*=cookie i],[id*=consent i],[class*=consent i],[class*=gdpr i],[id*=gdpr i],[class*=age i],[id*=age i],[role=dialog],[class*=modal i]');
        if (box) { b.click(); n++; }
      }
    });
    return n;
  }
  function ancestorOf(a, b) { for (let n = b; n; n = n.parentNode || n.host) if (n === a) return true; return false; }
  function stripOverlays(v) {
    // Anything stacked over the middle of the player that isn't the player itself or its own controls:
    // invisible full-size links, transparent click-catchers, ad iframes. Make clicks pass through them.
    if (!v) return 0;
    const r = v.getBoundingClientRect();
    if (r.width < 10 || r.height < 10) return 0;
    let n = 0;
    const pts = [[0.5, 0.5], [0.3, 0.3], [0.7, 0.7], [0.5, 0.8]];
    for (const [fx, fy] of pts) {
      const x = r.left + r.width * fx, y = r.top + r.height * fy;
      for (const el of document.elementsFromPoint(x, y)) {
        if (el === v || ancestorOf(el, v)) break;  // reached the player: everything below is fine
        const cs = getComputedStyle(el);
        const er = el.getBoundingClientRect();
        const big = er.width * er.height >= r.width * r.height * 0.4;
        const see = parseFloat(cs.opacity) < 0.15 || (cs.backgroundColor === 'rgba(0, 0, 0, 0)' && !el.innerText?.trim() && !el.querySelector('img,svg,video,canvas'));
        const trap = el.tagName === 'IFRAME' || el.tagName === 'A' || (big && see) || (cs.position === 'fixed' && big);
        const control = /play|control|button|vjs|jw-|plyr|ytp|overlay-play/i.test((el.className && el.className.baseVal !== undefined ? el.className.baseVal : el.className) + ' ' + (el.getAttribute('aria-label') || ''));
        if (trap && !(control && el.tagName !== 'A' && el.tagName !== 'IFRAME')) {
          el.style.setProperty('pointer-events', 'none', 'important');
          if (el.tagName === 'IFRAME' || el.tagName === 'A') el.style.setProperty('display', 'none', 'important');
          n++;
        }
      }
    }
    if (n) log('info', 'disabled', n, 'overlay(s) over the player');
    return n;
  }
  const PLAY_SEL = ['.vjs-big-play-button', '.jw-icon-display', '.jw-display-icon-container', '.plyr__control--overlaid',
    '.ytp-large-play-button', '.fp-play', '.mejs__overlay-play', '[data-plyr=play]', 'button[aria-label*="play" i]',
    '[role=button][aria-label*="play" i]', 'button[title*="play" i]', '[class*="play-button" i]', '[class*="playbutton" i]',
    '[class*="big-play" i]', '[id*="play" i][role=button]', 'button[class*="play" i]'].join(',');
  function clickPlay(v) {
    let n = 0;
    document.querySelectorAll(PLAY_SEL).forEach((b) => {
      if (area(b) > 0 && !/pause/i.test(b.getAttribute('aria-label') || '')) { try { b.click(); n++; } catch (e) { /* ignore */ } }
    });
    if (v) {
      // A real-looking click in the middle of the player, aimed at whatever is now on top there.
      const r = v.getBoundingClientRect();
      const x = r.left + r.width / 2, y = r.top + r.height / 2;
      const target = document.elementFromPoint(x, y) || v;
      if (target.tagName !== 'A' && target.tagName !== 'IFRAME') {
        for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup', 'click']) {
          target.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true, view: window, clientX: x, clientY: y }));
        }
        n++;
      }
    }
    return n;
  }
  // ---------------------------------------------------------------- language version: prefer an English dub
  // Pages that offer a video in more than one language show the choice in their own controls: tabs or
  // buttons ("Sub" / "Dub"), a list of sources marked as dubbed, a drop-down, or an audio menu in the player.
  // Before anything is fetched the dubbed English version is chosen the way a person would choose it, and
  // the choice is then checked instead of assumed: the option shows as selected, the player switched to
  // another source, or the English audio track is on. Only the page's own controls are used: nothing here
  // goes around a sign-in, a paywall or copy protection. Option labels stay in the page; only counts and a
  // plain description of what happened are reported.
  const OTHER_LANG = /\b(spanish|espa[nñ]ol|latino|castellano|portugu[eê]se?|french|fran[cç]ais|german|deutsch|italian[oa]?|hindi|tamil|telugu|arabic|russian|turkish|polish|korean|chinese|mandarin|cantonese|thai|vietnamese|indonesian|tagalog|filipino|dutch|swedish|japanese)\b/i;
  const DUB_W = /\bdub(bed|s)?\b/i;
  const ENG_W = /\b(english|eng|en)\b/i;
  const SUBV_W = /\b(sub(bed|s|titled)?|soft-?sub|hard-?sub|original|raw)\b/i;
  const NOT_OPTION = /\b(episodes?|ep|chapters?|seasons?|parts?|movies?|trailers?|next|prev(ious)?|downloads?|share|report|comments?|log ?in|sign|subscribe|settings)\b/i;
  const FILLER = /\b(english|eng|en|dub(bed|s)?|sub(bed|s|titled)?|soft-?sub|hard-?sub|raw|audio|version|server|source|mirror|hd|sd|fhd|track|language|lang|stream|player|default|original|watch|in|the|\d+p?)\b|[^a-z]+/gi;
  const OPT_SEL = 'button,a,[role=tab],[role=button],[role=menuitem],[role=menuitemradio],[role=menuitemcheckbox],[role=option],[role=radio],li,label,option';
  const ON_CLASS = /(^|[\s_-])(active|selected|current|checked|is-active|is-selected)($|[\s_-])/i;
  const attrText = (n) => [n.id, typeof n.className === 'string' ? n.className : '', n.getAttribute('aria-label'),
    n.getAttribute('data-type'), n.getAttribute('data-lang'), n.getAttribute('data-version'), n.getAttribute('data-audio')].filter(Boolean).join(' ');
  function context(n) {
    // what the surrounding menu is about: audio/language, or subtitles (an "English" there means captions)
    let audio = false, subs = false;
    for (let p = n, i = 0; p && p.nodeType === 1 && i < 6; p = p.parentElement, i++) {
      const a = attrText(p);
      if (/audio|dub|voice/i.test(a)) audio = true;
      else if (/subtitle|caption|(^|[\s_-])cc($|[\s_-])|texttrack|text-track/i.test(a)) subs = true;
    }
    return { audio, subs: subs && !audio };
  }
  function optionText(n) {
    if (n.tagName === 'OPTION') return (n.text || '').trim();
    return (n.innerText || n.textContent || n.getAttribute('aria-label') || n.getAttribute('title') || '').replace(/\s+/g, ' ').trim();
  }
  function isOn(n, plain) {
    if (n.tagName === 'OPTION') return n.selected;
    const c = n.closest('li,[role=tab],[role=option],[role=menuitemradio],[role=radio],label') || n;
    const look = new Set([n, c]);
    if (plain) {
      // a plain box: its parents that hold nothing but the same label (the styled wrapper) count too
      const t = (n.textContent || '').trim();
      for (let p = n.parentElement, i = 0; p && i < 3 && (p.textContent || '').trim() === t; p = p.parentElement, i++) look.add(p);
    }
    for (const x of look) {
      for (const k of ['aria-selected', 'aria-pressed', 'aria-checked']) if (x.getAttribute(k) === 'true') return true;
      const cur = x.getAttribute('aria-current');
      if (cur && cur !== 'false') return true;
      const cls = typeof x.className === 'string' ? x.className : '';
      if (ON_CLASS.test(cls) || /(^|\s)on(\s|$)/i.test(cls)) return true;   // (a bare "on" class only)
      const inp = x.tagName === 'LABEL' ? (x.control || x.querySelector('input')) : (x.tagName === 'INPUT' ? x : null);
      if (inp && inp.checked) return true;
    }
    return false;
  }
  function classify(n) {
    const t = optionText(n);
    if (!t || t.length > 40) return null;
    const ctx = context(n);
    if (ctx.subs) return null;
    if (NOT_OPTION.test(t)) return null;
    if (t.replace(FILLER, '').length > 14) return null;   // more than a short server name besides the language words
    const data = attrText(n).toLowerCase();
    if (DUB_W.test(t) || /(^|[\s_-])dub(bed)?($|[\s_-])/.test(data)) {
      if (OTHER_LANG.test(t) && !ENG_W.test(t)) return 'otherdub';
      return 'dub';
    }
    if (ctx.audio && (/^(english|eng|en)(\s*\(.*\))?$/i.test(t) || /\benglish\b/i.test(t))) return 'dub';
    if (SUBV_W.test(t) || /(^|[\s_-])sub(bed|s)?($|[\s_-])/.test(data)) return 'sub';
    if (ctx.audio && OTHER_LANG.test(t)) return 'otheraudio';
    return null;
  }
  // Many pages build their choices from plain boxes (a div or span with a click handler) instead of buttons,
  // links or tabs: a "Soft Sub" / "Dub" toggle, a row of "Server 1" / "Server 2" boxes. Those are found by
  // how they behave: the page shows a pointer over them, or gives them a click handler or a keyboard stop.
  const PLAIN_SEL = 'div,span,p,b,strong,em,small,i';
  function clickable(n) {
    if (n.hasAttribute('onclick') || n.hasAttribute('tabindex')) return true;
    try { return getComputedStyle(n).cursor === 'pointer'; } catch (e) { return false; }
  }
  function plainOptions() {
    // the innermost box that holds the whole label: clicking it reaches the page's handler on its parent too
    const out = [];
    let looked = 0;
    for (const n of document.querySelectorAll(PLAIN_SEL)) {
      if (++looked > 4000) break;
      if (n.childElementCount > 6 || n.closest(OPT_SEL)) continue;
      const t = (n.textContent || '').replace(/\s+/g, ' ').trim();
      if (!t || t.length > 40 || n.querySelector(OPT_SEL)) continue;
      if (!clickable(n)) continue;
      let inner = false;
      for (const c of n.querySelectorAll(PLAIN_SEL)) {
        if ((c.textContent || '').replace(/\s+/g, ' ').trim() === t) { inner = true; break; }
      }
      if (!inner) out.push(n);
    }
    return out;
  }
  const GROUP_DUB = /^(english\s+)?dub(bed)?(\s+version)?\s*:?$/i;
  const GROUP_SUB = /^((soft|hard)[\s-]?)?sub(bed|s|titled)?(\s+version)?\s*:?$|^raw\s*:?$/i;
  function headingKind(text) {
    const t = (text || '').replace(/\s+/g, ' ').trim();
    if (!t || t.length > 20) return null;
    return GROUP_DUB.test(t) ? 'dub' : GROUP_SUB.test(t) ? 'sub' : null;
  }
  function groupKind(n) {
    // a server box that says nothing about the version, listed under a heading ("DUB:") or inside a block
    // the page marks as the dubbed (or subtitled) list
    const t = optionText(n);
    if (!t || t.length > 24 || NOT_OPTION.test(t)) return null;
    let p = n;
    for (let i = 0; i < 4 && p.parentElement && p.parentElement !== document.body; i++) {
      const child = p;
      p = p.parentElement;
      const a = [p.id, typeof p.className === 'string' ? p.className : '', p.getAttribute('data-type'),
        p.getAttribute('data-version'), p.getAttribute('data-lang')].filter(Boolean).join(' ').toLowerCase();
      if (/sub-?menu|sub-?nav/.test(a)) return null;
      if (/(^|[\s_-])dub(bed|s)?($|[\s_-])/.test(a)) return 'dub';
      if (/(^|[\s_-])(sub(bed|s)?|soft-?sub|hard-?sub)($|[\s_-])/.test(a)) return 'sub';
      // the heading: text written straight into the block ("SUB: Alpha Beta"), or an earlier element in it
      let own = '';
      for (const c of p.childNodes) if (c.nodeType === 3) own += c.textContent;
      let k = headingKind(own);
      for (let s = child.previousElementSibling, j = 0; !k && s && j < 3; s = s.previousElementSibling, j++) {
        if (s.matches(OPT_SEL) || s.querySelector(OPT_SEL)) continue;
        k = headingKind(s.textContent);
      }
      if (k) return k;
    }
    return null;
  }
  function scanOptions() {
    const out = [];
    const add = (n, plain) => {
      // a list item or label wrapping a real control is the control's business
      if ((n.tagName === 'LI' || n.tagName === 'LABEL') && n.querySelector('button,a,[role],option,input')) return;
      let kind = classify(n);
      if (!kind && !context(n).subs) kind = groupKind(n);
      if (kind) out.push({ n, kind, eng: ENG_W.test(optionText(n)), on: isOn(n, plain), seen: area(n) > 0 || n.tagName === 'OPTION' });
    };
    document.querySelectorAll(OPT_SEL).forEach((n) => add(n, false));
    for (const n of plainOptions()) add(n, true);
    return out;
  }
  function audioTracks(v) {
    const t = v && v.audioTracks;
    if (!t || !(t.length > 0)) return [];
    const out = [];
    for (let i = 0; i < t.length; i++) out.push(t[i]);
    return out;
  }
  const engTrack = (t) => /^en(g)?(\b|-|_|$)/i.test(t.language || '') || /\benglish\b/i.test(t.label || '');
  function mediaKey() {
    // what the player is playing from: changes when a different version or source is loaded
    const v = main();
    return [v ? (v.currentSrc || v.src || '') : '', ...[...document.querySelectorAll('iframe')].map((f) => f.src || '')].join('|')
      + '#' + candidates().length;
  }
  function choose(o) {
    const n = o.n;
    if (n.tagName === 'OPTION') {
      const s = n.closest('select');
      if (!s) return;
      s.value = n.value;
      n.selected = true;
      s.dispatchEvent(new Event('input', { bubbles: true }));
      s.dispatchEvent(new Event('change', { bubbles: true }));
      return;
    }
    for (const t of ['pointerdown', 'mousedown', 'pointerup', 'mouseup']) {
      try { n.dispatchEvent(new MouseEvent(t, { bubbles: true, cancelable: true, view: window })); } catch (e) { /* ignore */ }
    }
    n.click();
  }
  const L = { clicks: 0, at: 0, before: '', done: null, servers: null, serverAt: 0 };
  function serverStep(on, changed) {
    // Once, after the dubbed option shows as chosen and the player kept its video: the server shown as in use
    // in the list now shown (else its first) is chosen with the page's own control. Returns counts only.
    const vis = serverOptions().filter((o) => o.seen);
    L.servers = { dub: vis.filter((o) => o.version === 'dub').length, sub: vis.filter((o) => o.version === 'sub').length,
      plain: vis.filter((o) => !o.version).length, near: 0, clicked: 0, changed: !!changed };
    if (changed) return L.servers;
    let pool = serverPool();
    if (!pool.length) { pool = listNear(on.n); L.servers.near = pool.length; }
    const pick = pool.find((o) => o.on) || pool[0];
    if (pick) {
      L.servers.clicked = pool.indexOf(pick) + 1;
      L.servers.tries = 1;
      S.tried.add(serverKey(pick));
      L.before = mediaKey();
      L.serverAt = Date.now();
      try { choose(pick); } catch (e) { log('debug', 'choosing the server failed:', e.message); }
      log('info', 'the dubbed option shows as selected but the player stayed the same: chose server',
        L.servers.clicked + ' of ' + pool.length + ' in the list now shown');
    }
    return L.servers;
  }
  function dubPool(on) {
    const pool = serverPool();
    return pool.length ? pool : listNear(on.n);
  }
  function dubServer() {
    // asked for by the app each time its own check of the network finds the dubbed version still hasn't
    // loaded: the first time, the server shown as in use (else the first); after that, each server in the
    // list not yet tried, in order. Some servers in a dubbed list only carry the subtitled version.
    const on = scanOptions().find((o) => o.kind === 'dub' && o.on);
    if (!on) return { state: 'none' };
    if (L.serverAt) {
      const pool = dubPool(on);
      const next = pool.find((o) => !S.tried.has(serverKey(o)));
      if (!next) return { state: 'all-tried', servers: L.servers };
      S.tried.add(serverKey(next));
      L.servers = Object.assign({}, L.servers, { clicked: pool.indexOf(next) + 1, tries: (L.servers.tries || 1) + 1 });
      L.before = mediaKey();
      L.serverAt = Date.now();
      try { choose(next); } catch (e) { log('debug', 'choosing the server failed:', e.message); }
      log('info', 'the dubbed version still had not loaded: chose server', L.servers.clicked + ' of ' + pool.length);
      if (L.done) L.done = Object.assign({}, L.done, { servers: L.servers });
      return { state: 'clicked', servers: L.servers };
    }
    const sv = serverStep(on, false);
    if (L.done && sv.clicked) L.done = Object.assign({}, L.done, { servers: sv, how: 'the dubbed option shows as selected, and a server from its list was chosen' });
    return { state: sv.clicked ? 'clicked' : 'none', servers: sv };
  }
  function preferDub() {
    if (L.done) return L.done;
    const opts = scanOptions();
    const dubs = opts.filter((o) => o.kind === 'dub');
    const v = main();
    const tracks = audioTracks(v);
    const info = { dub: dubs.length, sub: opts.filter((o) => o.kind === 'sub').length,
      other: opts.filter((o) => o.kind === 'otherdub' || o.kind === 'otheraudio').length,
      tracks: tracks.map((t) => String(t.language || '?').slice(0, 12)).slice(0, 8), clicks: L.clicks };
    const finish = (state, how, extra) => {
      L.done = Object.assign({}, info, { state, how }, extra || {});
      log('info', 'language version:', state, '-', how, '(dub options', info.dub + ', sub options', info.sub + ', audio tracks', info.tracks.length + ')');
      return L.done;
    };
    // 1. an audio track list the browser exposes: switch the English one on, then check it is on
    if (tracks.length > 1) {
      const en = tracks.find(engTrack);
      if (en) {
        if (en.enabled) return finish(L.clicks ? 'selected' : 'already', 'English audio track is on', { kind: 'track' });
        try { for (const t of tracks) t.enabled = (t === en); } catch (e) { /* read-only */ }
        L.clicks++;
        if (en.enabled) return finish('selected', 'switched the player to its English audio track', { kind: 'track' });
      }
    }
    // 2. the page's own controls
    const on = dubs.find((o) => o.on);
    if (on && !L.clicks) return finish('already', 'the dubbed version was already selected', { kind: 'option', eng: on.eng });
    if (on) {
      // The option shows as chosen. On many pages that alone changes nothing: the version is a tab that
      // shows its own list of servers, and the player stays on the server it was on until one from the new
      // list is chosen. So when the player hasn't changed, a person's next step is taken: the server shown
      // as in use in the list now shown (else its first) is chosen. Counts and positions only are reported.
      const changed = mediaKey() !== L.before;
      if (!changed && !L.servers && Date.now() - L.at < 2000) return Object.assign({}, info, { state: 'checking', clicks: L.clicks });
      if (!L.servers) serverStep(on, changed);
      if (L.serverAt && Date.now() - L.serverAt < 3000 && mediaKey() === L.before) {
        return Object.assign({}, info, { state: 'checking', clicks: L.clicks, servers: L.servers });
      }
      return finish('selected', L.serverAt ? 'the dubbed option shows as selected, and a server from its list was chosen'
        : 'the dubbed option now shows as selected', { kind: 'option', eng: on.eng, servers: L.servers });
    }
    if (L.clicks) {
      if (mediaKey() !== L.before) return finish('selected', 'the player switched to another source after choosing the dubbed option', { kind: 'source' });
      if (Date.now() - L.at < 5000) return Object.assign({}, info, { state: 'checking' });
      if (L.clicks >= 2 || !dubs.length) return finish('failed', 'chose the dubbed option but nothing on the page changed');
    }
    if (!dubs.length) return Object.assign({}, info, { state: 'none' });
    // prefer one that says English, then one on screen, otherwise the page's own order
    const pick = dubs.slice().sort((a, b) => (b.eng - a.eng) || (b.seen - a.seen))[0];
    L.before = mediaKey();
    L.at = Date.now();
    L.clicks++;
    try { choose(pick); } catch (e) { log('debug', 'choosing the dubbed option failed:', e.message); }
    log('info', 'choosing the dubbed version (attempt', L.clicks + ')');
    return Object.assign({}, info, { state: 'clicking', clicks: L.clicks });
  }
  // ---------------------------------------------------------------- servers: another one when this one is broken
  // Pages often offer the same video from several servers ("Server 1", "Server 2", or a list of short names
  // under a SUB: / DUB: heading). One of them can be down. recorder.py asks for the next one when the video
  // won't play or its addresses won't download; the switch is made with the page's own controls, like a
  // person would, and only within the chosen language version (the dubbed list when there is one). The
  // labels stay in the page: only counts and positions are reported.
  const SERVER_W = /^(server|srv|mirror|source|host|link|stream|player|option|backup|cdn)\s*[#:.-]?\s*\d{1,2}\b/i;
  const SERVER_ANY = /\b(server|mirror|backup)\b/i;
  function serverOptions() {
    const out = [];
    const seen = new Set();
    const add = (n, plain) => {
      if (seen.has(n)) return;
      if ((n.tagName === 'LI' || n.tagName === 'LABEL') && n.querySelector('button,a,[role],option,input')) return;
      if (n.tagName === 'OPTION' || n.tagName === 'SELECT') return;
      const t = optionText(n);
      if (!t || t.length > 30 || NOT_OPTION.test(t) || context(n).subs) return;
      const kind = classify(n);
      let version = kind === 'dub' || kind === 'sub' ? kind : null;
      if (kind === 'otherdub' || kind === 'otheraudio') return;
      let server = SERVER_W.test(t.replace(DUB_W, '').replace(SUBV_W, '').trim()) || (SERVER_ANY.test(t) && t.replace(FILLER, '').length <= 14);
      if (!server && t.replace(FILLER, '').length) {
        // a short name listed under a SUB: / DUB: heading is a server of that version (a bare "Dub" or
        // "Sub" is the version switch itself, not a server)
        const g = groupKind(n);
        if (g) { server = true; version = version || g; }
      }
      if (!server) return;
      if (!version) { const g = groupKind(n); if (g) version = g; }
      seen.add(n);
      out.push({ n, version, on: isOn(n, plain), seen: area(n) > 0, text: t.toLowerCase() });
    };
    document.querySelectorAll(OPT_SEL).forEach((n) => add(n, false));
    for (const n of plainOptions()) add(n, true);
    // one box inside another (a styled wrapper and its label): the inner one is enough
    return out.filter((o) => !out.some((x) => x !== o && o.n.contains(x.n)));
  }
  function serverPool() {
    let all = serverOptions();
    if (all.some((o) => o.seen)) all = all.filter((o) => o.seen);   // a hidden list belongs to the other version
    const dub = all.filter((o) => o.version === 'dub');
    if (dub.length) return dub;
    const plain = all.filter((o) => !o.version);
    if (plain.length) return plain;
    // only a subtitled list: used when the page offers no dubbed version at all
    return scanOptions().some((o) => o.kind === 'dub') ? [] : all;
  }
  function leaves(n) {
    // a link to another page is never a choice in this page's player
    if (n.tagName !== 'A') return false;
    const h = n.getAttribute('href') || '';
    if (!h || h.startsWith('#') || /^javascript:/i.test(h)) return false;
    try { const u = new URL(h, location.href); return u.pathname !== location.pathname || u.origin !== location.origin; } catch (e) { return true; }
  }
  function listNear(tab) {
    // The choices listed next to the version option the page now shows as chosen: a row of boxes that are
    // alike (the same kind of element, side by side), whatever they are called. The nearest such row wins.
    // Version options, captions menus, episode and settings controls, and links away are left out.
    const versions = new Set(scanOptions().map((o) => o.n));
    const plain = plainOptions();
    for (let p = tab.parentElement, i = 0; p && p !== document.documentElement && i < 5; p = p.parentElement, i++) {
      const items = [...p.querySelectorAll(OPT_SEL)].map((n) => [n, false]).concat(plain.filter((n) => p.contains(n)).map((n) => [n, true]));
      const groups = new Map();
      for (const [n, isPlain] of items) {
        if (versions.has(n) || n.contains(tab) || tab.contains(n) || n.tagName === 'OPTION' || leaves(n)) continue;
        if ([...versions].some((v) => v.contains(n) || n.contains(v))) continue;
        if ((n.tagName === 'LI' || n.tagName === 'LABEL') && n.querySelector('button,a,[role],option,input')) continue;
        const t = optionText(n);
        if (!t || t.length > 24 || NOT_OPTION.test(t) || context(n).subs || !(area(n) > 0) || n.querySelector('video,iframe')) continue;
        const g = groups.get(n.parentElement) || [];
        if (g.length && g[0].n.tagName !== n.tagName) continue;
        g.push({ n, on: isOn(n, isPlain), seen: true, version: null, text: t.toLowerCase() });
        groups.set(n.parentElement, g);
      }
      // server rows are short; a long row (an episode grid, say) is never taken for one
      const best = [...groups.values()].filter((g) => g.length >= 2 && g.length <= 8).sort((a, b) => b.length - a.length)[0];
      if (best) return best.filter((o) => !best.some((x) => x !== o && o.n.contains(x.n)));
    }
    return [];
  }
  const S = { tried: new Set() };
  const serverKey = (o) => (o.version || '') + '|' + o.text;
  function servers() {
    const pool = serverPool();
    return { count: pool.length, on: pool.findIndex((o) => o.on), tried: S.tried.size };
  }
  function nextServer(skip) {
    const pool = serverPool();
    if (pool.length < 2) return { state: 'none', count: pool.length };
    // positions already tried before the page was loaded again (a reload forgets them)
    for (const i of skip || []) if (pool[i | 0]) S.tried.add(serverKey(pool[i | 0]));
    // the one in use now counts as tried; with no sign of which it is, the page's first one is its default
    const cur = pool.find((o) => o.on) || (S.tried.size ? null : pool[0]);
    if (cur) S.tried.add(serverKey(cur));
    const next = pool.find((o) => !S.tried.has(serverKey(o)));
    if (!next) return { state: 'all-tried', count: pool.length };
    S.tried.add(serverKey(next));
    try { choose(next); } catch (e) { log('debug', 'choosing another server failed:', e.message); }
    log('info', 'switched to server', (pool.indexOf(next) + 1) + ' of ' + pool.length);
    return { state: 'clicked', index: pool.indexOf(next), count: pool.length };
  }
  function pickServer(i) {
    // back to the server that worked before (a download that starts over opens the page again)
    const pool = serverPool();
    const o = pool[i | 0];
    if (!o) return { state: 'none', count: pool.length };
    S.tried.add(serverKey(o));
    if (o.on || (i | 0) === 0 && !pool.some((x) => x.on)) return { state: 'already', index: i | 0, count: pool.length };
    try { choose(o); } catch (e) { log('debug', 'choosing the server failed:', e.message); }
    return { state: 'clicked', index: i | 0, count: pool.length };
  }
  const mediaError = (v) => (v && v.error ? (v.error.code | 0) || 1 : 0);
  function kick(round) {
    // Called about once a second by recorder.py until the video plays. Escalates gently.
    if (round % 3 === 0) dismissBanners();
    wakeTracks();
    const vs = allVideos();
    const v = main();
    let tried = 0;
    for (const x of vs) {
      if (x.paused && !x.ended) { try { x.play().catch(() => {}); tried++; } catch (e) { /* ignore */ } }
    }
    if (round >= 2 && (!v || !playing(v))) {
      stripOverlays(v || document.querySelector('[class*=player i],[id*=player i]'));
      if (round % 2 === 0) clickPlay(v);
    }
    const st = status();
    if (!isFrame) st.lang = preferDub();
    return st;
  }
  function status() {
    const v = main();
    return {
      url: location.href, title: document.title, videos: allVideos().length, iframes: playerIframes(),
      candidates: candidates(), playing: !!(v && playing(v)), drm: drm(v) || frameDrm, blocked: blocked.length,
      duration: v ? (isFinite(v.duration) ? v.duration : (v.duration === Infinity ? -1 : 0)) : 0,
      time: v ? v.currentTime : 0, width: v ? v.videoWidth : 0, height: v ? v.videoHeight : 0,
      error: mediaError(v),
      referrer: location.href,
      ua: navigator.userAgent,
      blob: usesBlob(v), mse: mse.slice(), frames, net: isFrame ? [] : netNew.splice(0),
    };
  }
  function guardOnly() {
    // Visible "click play" mode: no automatic clicking, just keep the traps out of the user's way.
    const v = main();
    stripOverlays(v || document.querySelector('[class*=player i],[id*=player i]'));
    return status();
  }

  // ---------------------------------------------------------------- recording
  let rec = null;
  async function record() {
    const v = main();
    if (!v) return { ok: false, error: 'no-video' };
    if (drm(v)) return { ok: false, error: 'drm' };
    const capture = () => (v.captureStream ? v.captureStream() : v.mozCaptureStream());
    let stream;
    try { stream = capture(); } catch (e) {
      log('warning', 'captureStream failed:', e.name, e.message);
      return { ok: false, error: e.name === 'SecurityError' || /cross-origin/i.test(e.message) ? 'cross-origin' : 'capture: ' + e.message };
    }
    const types = ['video/mp4;codecs=avc1.640028,mp4a.40.2', 'video/mp4;codecs=avc1,mp4a', 'video/mp4',
      'video/webm;codecs=h264,opus', 'video/webm;codecs=vp9,opus', 'video/webm;codecs=vp8,opus', 'video/webm'];
    const mime = types.find((t) => window.MediaRecorder && MediaRecorder.isTypeSupported(t));
    if (!mime) return { ok: false, error: 'MediaRecorder not available' };
    const h = v.videoHeight || 720;
    const vbps = h >= 2000 ? 25e6 : h >= 1400 ? 14e6 : h >= 1000 ? 8e6 : h >= 700 ? 5e6 : 3e6;
    const duration = isFinite(v.duration) ? v.duration : 0;
    // The video the recording is of. A player that swaps its video for another one part-way (an ad break,
    // most often) gets that stretch left out: the recording closes the piece it was making, waits for the
    // show to come back, and goes on in a new piece; recorder.py joins the pieces. A new source as long as
    // the show is taken to be the show itself (a player that reloads its video) and recording goes on with it.
    let showSrc = v.currentSrc;
    const s = { seq: 0, chain: Promise.resolve(), state: 'starting', stalledAt: 0, lastT: -1, lastMove: Date.now(),
      nudges: 0, bytes: 0, recorded: 0, segStart: 0, done: false, stopping: false, error: null,
      piece: 0, away: 0, left: 0, skipped: 0, leftAt: 0, wentBack: false };
    rec = { v, s, mime };
    log('info', 'recording', v.videoWidth + 'x' + v.videoHeight, 'duration', duration.toFixed(1), 'as', mime, (vbps / 1e6) + 'Mbps');

    // Start from the beginning, with some video buffered, so the file starts clean.
    v.loop = false;
    try { v.pause(); } catch (e) { /* ignore */ }
    if (duration && v.currentTime > 0.5) {
      await new Promise((res) => { v.addEventListener('seeked', res, { once: true }); v.currentTime = 0; setTimeout(res, 8000); });
    }
    const ahead = () => { for (let i = 0; i < v.buffered.length; i++) if (v.buffered.start(i) <= v.currentTime + 0.1) return v.buffered.end(i) - v.currentTime; return 0; };
    for (let i = 0; i < 40 && ahead() < Math.min(8, duration || 8) && v.readyState < 4; i++) await new Promise((r) => setTimeout(r, 250));

    let mr = null;
    const done = async () => {
      await s.chain;
      send('rec_done', { mime, bytes: s.bytes, chunks: s.seq, duration, recorded: s.recorded, error: s.error, partial: !!s.error,
        pieces: s.piece + 1, left_out: s.left, left_out_seconds: Math.round(s.skipped) });
    };
    const newRecorder = () => {
      const m = new MediaRecorder(stream, { mimeType: mime, videoBitsPerSecond: vbps, audioBitsPerSecond: 192000 });
      const piece = s.piece;
      m.ondataavailable = (e) => {
        if (!e.data || !e.data.size) return;
        const seq = s.seq++;
        s.bytes += e.data.size;
        s.chain = s.chain.then(async () => {
          const buf = new Uint8Array(await e.data.arrayBuffer());
          let bin = '';
          for (let i = 0; i < buf.length; i += 0x8000) bin += String.fromCharCode.apply(null, buf.subarray(i, i + 0x8000));
          await send('rec_chunk', seq, btoa(bin), piece);
        });
      };
      m.onerror = (e) => {
        if (m !== mr) return;          // a piece already closed for an ad break: what it had is kept
        if (!s.stopping && /track/i.test((e.error && e.error.message) || '')) {
          // the player loaded its video again in the same place: a new piece starts once it plays
          log('info', 'the player reloaded its video: going on in a new piece');
          awayFrom(true); return;
        }
        s.error = 'recorder error: ' + (e.error && e.error.message); log('error', s.error); finish();
      };
      m.onstop = () => { if (m === mr && s.stopping) done(); };
      rec.mr = mr = m;
      return m;
    };
    newRecorder();

    // A different video playing in the player: the piece so far is closed before the new video's tracks
    // arrive (the recorder can't go on across them), and nothing is recorded until the show is back.
    const awayFrom = (reload) => {
      if (s.away || s.stopping) return;
      s.away = Date.now(); if (!reload) s.left++; s.leftAt = s.lastT > 0 ? s.lastT : v.currentTime; s.wentBack = false;
      if (mr.state === 'recording') s.recorded += (Date.now() - s.segStart) / 1000;
      s.state = 'ad';
      if (!reload) log('warning', 'the player is loading a different video (an ad break?): leaving it out of the recording');
      const old = mr;
      if (old.state !== 'inactive') { try { old.stop(); } catch (e) { /* ignore */ } }
      mr = null; rec.mr = null;
    };
    const backTo = () => {
      if (!s.away || s.stopping || v.seeking) return;
      // a player that comes back to the show earlier than where it left (from the start, say) is taken
      // to where it was, so nothing is recorded twice
      if (!s.wentBack && s.leftAt > 1.5 && v.currentTime < s.leftAt - 1.5 && (!duration || s.leftAt < duration)) {
        s.wentBack = true;
        log('info', 'the show came back at', v.currentTime.toFixed(1), 'but had got to', s.leftAt.toFixed(1) + ': going on from there');
        v.currentTime = s.leftAt;
        return;
      }
      s.skipped += (Date.now() - s.away) / 1000;
      log('info', 'the show is back at', v.currentTime.toFixed(1), 'after', ((Date.now() - s.away) / 1000).toFixed(1) + 's: recording goes on');
      s.away = 0; s.piece++;
      try { stream = capture(); } catch (e) { finish('capture: ' + e.message); return; }
      newRecorder();
      s.state = 'starting';
      if (!v.paused) resumeRec();
    };
    const isShow = () => {
      const src = v.currentSrc;
      if (!src || src === showSrc) return true;
      // the player loaded the show again under a new address (a reload, another server): same length
      if (duration && isFinite(v.duration) && Math.abs(v.duration - duration) <= Math.max(1.5, duration * 0.02)) {
        log('info', 'the player loaded the show again from another source: recording goes on with it');
        showSrc = src;
        if (s.away) s.left = Math.max(0, s.left - 1);    // not a break after all
        return true;
      }
      return false;
    };
    const checkSource = () => {
      if (s.stopping) return;
      if (!isShow()) awayFrom();
      else if (s.away && v.readyState >= 2) backTo();
    };
    v.addEventListener('emptied', () => { if (!s.stopping && v.currentSrc !== showSrc) awayFrom(); });
    v.addEventListener('loadstart', () => { if (!s.stopping && !s.away && v.currentSrc && v.currentSrc !== showSrc) awayFrom(); });
    v.addEventListener('loadedmetadata', checkSource);

    const pauseRec = (why) => {
      if (!mr) return;
      if (mr.state === 'recording') { mr.pause(); s.recorded += (Date.now() - s.segStart) / 1000; log('info', 'recording paused:', why, 'at', v.currentTime.toFixed(1)); }
      s.state = why;
    };
    const resumeRec = () => {
      if (s.stopping || s.away || !mr) return;
      if (mr.state === 'paused') { mr.resume(); s.segStart = Date.now(); log('info', 'recording resumed at', v.currentTime.toFixed(1)); }
      else if (mr.state === 'inactive') { mr.start(1000); s.segStart = Date.now(); log('info', 'recording started'); }
      s.state = 'recording'; s.stalledAt = 0;
    };
    function finish(err) {
      if (s.stopping) return;
      s.stopping = true;
      if (err) s.error = err;
      if (mr && mr.state === 'recording') s.recorded += (Date.now() - s.segStart) / 1000;
      clearInterval(s.timer);
      try { if (mr && mr.state !== 'inactive') mr.stop(); else done(); } catch (e) { log('error', 'stop failed', e.message); done(); }
    }
    rec.finish = finish;

    v.addEventListener('playing', () => { checkSource(); if (!s.stopping) resumeRec(); });
    v.addEventListener('waiting', () => { if (!s.stopping && !s.away && !v.ended) { pauseRec('buffering'); s.stalledAt = s.stalledAt || Date.now(); } });
    v.addEventListener('pause', () => { if (!s.stopping && !s.away && !v.ended && s.state === 'recording') { pauseRec('paused'); s.stalledAt = Date.now(); } });
    v.addEventListener('ended', () => { if (s.away || !isShow()) return; log('info', 'video ended'); finish(); });
    v.addEventListener('error', () => { log('error', 'video element error', v.error && v.error.message); });

    s.timer = setInterval(() => {
      if (s.stopping) return;
      checkSource();
      if (s.away) {
        const gone = (Date.now() - s.away) / 1000;
        if (gone > 600) { log('error', 'the show did not come back for 10 minutes: stopping with what was recorded'); finish('stalled'); return; }
        send('rec_state', { state: 'ad', time: v.currentTime, duration, bytes: s.bytes, recorded: s.recorded, away: Math.round(gone) });
        return;
      }
      const t = v.currentTime;
      const moved = Math.abs(t - s.lastT) > 0.01;
      if (moved) { s.lastT = t; s.lastMove = Date.now(); }
      // A stall the page didn't announce: time stopped moving while "playing".
      if (!moved && s.state === 'recording' && Date.now() - s.lastMove > 1200) { pauseRec('buffering'); s.stalledAt = Date.now(); }
      if (moved && s.state !== 'recording' && !v.paused) resumeRec();
      if (drm(v)) { finish('drm'); return; }
      if (s.stalledAt) {
        const stuck = (Date.now() - s.stalledAt) / 1000;
        if (v.paused && stuck > 1.5) { v.play().catch(() => {}); }
        if (stuck > 10 && s.nudges < 1) { s.nudges++; log('info', 'nudging stalled video (pause/play)'); v.pause(); setTimeout(() => v.play().catch(() => {}), 200); }
        else if (stuck > 25 && s.nudges < 2) { s.nudges++; log('info', 'nudging stalled video (small seek)'); v.currentTime = Math.max(0, t - 0.05); v.play().catch(() => {}); }
        else if (stuck > 120) { log('error', 'stalled for 2 minutes: stopping with what was recorded'); finish('stalled'); return; }
      }
      if (duration && t >= duration - 0.05 && !v.loop) { finish(); return; }
      send('rec_state', { state: s.state, time: t, duration, bytes: s.bytes, recorded: s.recorded + (mr.state === 'recording' ? (Date.now() - s.segStart) / 1000 : 0) });
    }, 500);

    try { await v.play(); } catch (e) { log('warning', 'play() refused:', e.message); }
    if (!v.paused && mr && mr.state === 'inactive') resumeRec();
    return { ok: true, mime };
  }
  function stop(keep) {
    if (!rec || !rec.finish) return false;
    rec.finish(keep ? 'stopped' : 'cancelled');
    try { rec.v.pause(); } catch (e) { /* ignore */ }
    return true;
  }

  window.__vg = { kick, status, guardOnly, record, stop, candidates, subtitles, preferDub, dubServer, servers, nextServer, pickServer };

  // ---------------------------------------------------------------- embedded frames
  // Many pages keep their player in a frame from another address. This script runs in those frames too.
  // Nobody can call kick() in there, so a frame big enough to be a player works on starting its own video;
  // the links it then loads are seen by recorder.py, which watches what the whole window fetches.
  const cleanLang = (x) => ({ state: String(x.state || '').slice(0, 12), how: String(x.how || '').slice(0, 120),
    kind: String(x.kind || '').slice(0, 12), dub: x.dub | 0, sub: x.sub | 0, other: x.other | 0, clicks: x.clicks | 0,
    eng: !!x.eng, tracks: Array.isArray(x.tracks) ? x.tracks.slice(0, 8).map((t) => String(t).slice(0, 12)) : [],
    servers: x.servers && typeof x.servers === 'object' ? { dub: x.servers.dub | 0, sub: x.servers.sub | 0, plain: x.servers.plain | 0,
      near: x.servers.near | 0, clicked: x.servers.clicked | 0, tries: x.servers.tries | 0, changed: !!x.servers.changed } : null });
  window.addEventListener('message', (e) => {
    const d = e.data;
    if (!d || typeof d !== 'object') return;
    if (d.__vg === 'drm') frameDrm = true;
    if (d.__vg === 'frame' && typeof d.href === 'string' && (frames[d.href] || Object.keys(frames).length < 30)) {
      frames[d.href] = { depth: d.depth | 0, videos: d.videos | 0, playing: !!d.playing, blob: !!d.blob, error: d.error | 0,
        mse: Array.isArray(d.mse) ? d.mse.slice(0, 3).map((x) => String(x).slice(0, 80)) : [],
        lang: d.lang && typeof d.lang === 'object' ? cleanLang(d.lang) : null };
      for (const n of (Array.isArray(d.net) ? d.net.slice(0, 60) : [])) {
        if (n && typeof n.url === 'string' && /^https?:/.test(n.url) && netNew.length < 120) {
          netNew.push({ url: n.url.slice(0, 4000), type: String(n.type || '').slice(0, 80), len: n.len | 0,
            is: n.is === 'hls' || n.is === 'dash' ? n.is : '', frame: String(n.frame || d.href).slice(0, 2000) });
        }
      }
    }
  });
  let inFrame = false;
  try { inFrame = window.top !== window; } catch (e) { inFrame = true; }
  if (inFrame) {
    const tell = (m) => { try { window.top.postMessage(m, '*'); } catch (e) { /* ignore */ } };
    document.addEventListener('encrypted', () => tell({ __vg: 'drm' }), true);
    let depth = 0;
    try { for (let w = window; w !== w.parent && depth < 20; w = w.parent) depth++; } catch (e) { /* ignore */ }
    let round = 0;
    // For as long as the frame lives: keeps the top page told what is in here, and, while nothing plays,
    // works on starting a player big enough to be one. A player that loads late or is swapped for another
    // (a server switch, a new source) is picked up the same way, whenever it appears.
    setInterval(() => {
      const v = main();
      const on = !!(v && playing(v));
      if (!on && round < 90 && window.innerWidth * window.innerHeight >= 200 * 120) { try { kick(round); } catch (e) { /* ignore */ } }
      round = on ? 0 : round + 1;
      if (drm(v)) tell({ __vg: 'drm' });
      // a player's own language or audio menu lives in here: the same choice of an English dub is made here
      let lang = null;
      if (round < 120 && window.innerWidth * window.innerHeight >= 200 * 120) { try { lang = preferDub(); } catch (e) { /* ignore */ } }
      tell({ __vg: 'frame', href: location.origin + location.pathname, depth, videos: allVideos().length, playing: on, error: mediaError(v), blob: usesBlob(v), mse: mse.slice(0, 3), net: netNew.splice(0), lang });
    }, 1000);
  }
  log('debug', 'recorder injected into', location.href);
})();
