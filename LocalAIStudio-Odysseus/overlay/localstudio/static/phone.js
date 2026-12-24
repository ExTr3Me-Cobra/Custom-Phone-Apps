// Medusa AI Studio: phone access.
//  * On the PC: the "Phone access" window (switch, pairing code + QR, paired phones).
//  * Inside the Medusa Android app: small hooks so it behaves like a phone app
//    (back gesture, share-to-Medusa, "reply ready" notifications).
const HDR = { 'Content-Type': 'application/json', 'X-LocalStudio': '1' };
export const IS_APP = /MedusaAndroid/i.test(navigator.userAgent);
const PHONE_ICON = '<svg viewBox="0 0 24 24" width="16" height="16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect x="6" y="2" width="12" height="20" rx="2.5"/><path d="M11 18h2"/></svg>';

function esc(s) { return String(s ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c])); }
function toast(msg) {
  const t = document.createElement('div');
  t.className = 'ls-toast'; t.textContent = msg;
  document.body.appendChild(t);
  setTimeout(() => t.remove(), 2600);
}

// ------------------------------------------------------------------ PC: Phone access window

let qrLib = null;
function loadQr() {
  if (qrLib) return qrLib;
  qrLib = new Promise((resolve, reject) => {
    if (window.qrcode) return resolve(window.qrcode);
    const s = document.createElement('script');
    s.src = '/lo/static/vendor/qrcode.js';
    s.onload = () => resolve(window.qrcode); s.onerror = reject;
    document.head.appendChild(s);
  });
  return qrLib;
}
async function qrSvg(text) {
  const make = await loadQr();
  const q = make(0, 'M'); q.addData(text); q.make();
  const n = q.getModuleCount(), pad = 3;
  let d = '';
  for (let r = 0; r < n; r++) for (let c = 0; c < n; c++) if (q.isDark(r, c)) d += `M${c + pad} ${r + pad}h1v1h-1z`;
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${n + pad * 2} ${n + pad * 2}" shape-rendering="crispEdges" role="img" aria-label="Pairing QR code"><rect width="100%" height="100%" fill="#fff"/><path d="${d}" fill="#000"/></svg>`;
}

function ago(ts) {
  if (!ts) return 'never';
  const s = Math.max(0, Date.now() / 1000 - ts);
  if (s < 90) return 'just now';
  if (s < 3600) return `${Math.round(s / 60)} min ago`;
  if (s < 86400 * 2) return `${Math.round(s / 3600)} h ago`;
  return `${Math.round(s / 86400)} days ago`;
}

export async function openPhoneAccess() {
  const back = document.createElement('div');
  back.className = 'ls-modal-back';
  back.innerHTML = '<div class="ls-modal ls-phone" role="dialog" aria-modal="true" aria-label="Phone access"><h3>Phone access</h3><div class="ls-phone-body"><p class="ls-sub">Checking...</p></div></div>';
  document.body.appendChild(back);
  const body = back.querySelector('.ls-phone-body');
  let timer = null, data = null, known = new Set(), shownLink = '', problem = null;
  const close = () => { clearInterval(timer); back.remove(); };

  async function load(method, path, payload) {
    const r = await fetch(path, method === 'GET' ? {} : { method, headers: HDR, body: JSON.stringify(payload || {}) });
    const j = await r.json().catch(() => ({}));
    problem = j.problem || null;
    if (!r.ok && !j.tailscale) throw new Error(j.detail || r.status);
    return j;
  }

  async function render() {
    const ts = data.tailscale || {};
    let html = '<p class="ls-sub">Use Medusa from the Medusa app on your own phone. Your PC still does all the work, and only phones you pair here can connect.</p>';
    if (!ts.installed || !ts.running) {
      html += `<div class="ls-phone-note"><b>One thing first.</b> ${esc(ts.note || '')} Tailscale is the free private network that connects your phone to this PC. Run <b>PHONE-ACCESS.bat</b> from the Medusa folder to set it up, then open this window again.</div>`;
    }
    if (problem) {
      html += `<div class="ls-phone-note"><b>Could not turn on.</b> ${esc(problem.note || '')}${problem.link ? ` <button class="ls-btn" data-x="approve">Open the approval page</button><div class="ls-phone-dim">It opens in your ordinary web browser, because this window has no internet. If nothing opens, copy this into a browser: <span style="user-select:all">${esc(problem.link)}</span></div>` : ''}</div>`;
    }
    html += `<div class="ls-phone-row"><div><b>Phone access is ${data.enabled ? 'on' : 'off'}</b><div class="ls-phone-dim">${data.enabled ? `Private address: ${esc(ts.address || 'unknown')}` : 'No phone can connect while this is off.'}</div></div>
      <button class="ls-btn ${data.enabled ? '' : 'ls-primary'}" data-x="toggle" ${!data.enabled && (!ts.installed || !ts.running) ? 'disabled' : ''}>${data.enabled ? 'Turn off' : 'Turn on'}</button></div>`;
    if (data.enabled) {
      if (data.pending && data.pair_link) {
        const code = data.pending.code;
        html += `<div class="ls-phone-pair"><div class="ls-phone-qr" id="ls-phone-qr"></div><div>
          <b>Pair your phone</b>
          <ol><li>Open the Medusa app on your phone.</li><li>Tap <b>Scan code</b> and point it at this square.</li></ol>
          <div class="ls-phone-dim">Or type this code in the app:</div>
          <div class="ls-phone-code">${esc(code.slice(0, 4))} ${esc(code.slice(4))}</div>
          <div class="ls-phone-dim">Works once, for <span id="ls-phone-left">${Math.ceil(data.pending.expires_in / 60)}</span> more min.</div></div></div>`;
      } else {
        html += '<div class="ls-phone-row"><div><b>Add a phone</b><div class="ls-phone-dim">Shows a one-time code for the Medusa app to scan.</div></div><button class="ls-btn ls-primary" data-x="code">Pair a phone</button></div>';
      }
    }
    html += '<h4>Paired phones</h4>';
    if (!data.devices.length) html += '<div class="ls-phone-dim">None yet.</div>';
    for (const d of data.devices) {
      html += `<div class="ls-phone-row"><div>${PHONE_ICON} <b>${esc(d.name)}</b><div class="ls-phone-dim">Paired ${esc(new Date((d.created || 0) * 1000).toLocaleDateString())} · last used ${esc(ago(d.last_seen))}</div></div><button class="ls-btn" data-x="forget" data-id="${esc(d.id)}">Remove</button></div>`;
    }
    html += '<div class="ls-row"><button class="ls-btn" data-x="close">Close</button></div>';
    body.innerHTML = html;
    const box = body.querySelector('#ls-phone-qr');
    if (box && data.pair_link) {
      shownLink = data.pair_link;
      try { box.innerHTML = await qrSvg(data.pair_link); } catch (_) { box.textContent = 'Type the code instead.'; }
    }
  }

  async function refresh(first) {
    try {
      const next = await load('GET', '/lo/api/phone');
      const added = next.devices.filter((d) => !known.has(d.id));
      if (!first && added.length) toast(`Paired: ${added[0].name}`);
      next.devices.forEach((d) => known.add(d.id));
      const changed = !data || JSON.stringify([next.enabled, next.devices, !!next.pending, next.pair_link, next.tailscale])
        !== JSON.stringify([data.enabled, data.devices, !!data.pending, data.pair_link, data.tailscale]);
      data = next;
      if (changed) await render();
      else if (data.pending) { const el = body.querySelector('#ls-phone-left'); if (el) el.textContent = Math.ceil(data.pending.expires_in / 60); }
    } catch (e) { if (first) body.innerHTML = `<p class="ls-sub">Could not load phone access: ${esc(e.message)}</p>`; }
  }

  back.addEventListener('click', async (e) => {
    const btn = e.target.closest('[data-x]');
    if (e.target === back || btn?.dataset.x === 'close') return close();
    if (!btn) return;
    btn.disabled = true;
    try {
      if (btn.dataset.x === 'approve') {
        const r = await fetch('/lo/api/phone/approval', { method: 'POST', headers: HDR, body: '{}' });
        toast(r.ok ? 'Opened in your web browser. Approve there, then click Turn on.' : 'Could not open it. Copy the address below into a browser.');
        btn.disabled = false;
        return;
      }
      if (btn.dataset.x === 'toggle') data = await load('POST', '/lo/api/phone/enable', { on: !data.enabled });
      if (btn.dataset.x === 'code') data = await load('POST', '/lo/api/phone/code');
      if (btn.dataset.x === 'forget') {
        if (!confirm('Remove this phone? It will have to be paired again to connect.')) { btn.disabled = false; return; }
        data = await load('POST', '/lo/api/phone/forget', { id: btn.dataset.id });
      }
      data.devices.forEach((d) => known.add(d.id));
      await render();
    } catch (err) { toast(String(err.message || 'That did not work')); btn.disabled = false; }
  });
  back.addEventListener('keydown', (e) => { if (e.key === 'Escape') close(); });
  await refresh(true);
  timer = setInterval(() => refresh(false), 2500);
}

function addPhoneButton() {
  if (IS_APP || document.getElementById('ls-phone-btn')) return;
  const bar = document.querySelector('.user-bar-actions');
  if (!bar) return;
  const b = document.createElement('button');
  b.type = 'button'; b.id = 'ls-phone-btn'; b.className = 'user-bar-btn'; b.title = 'Phone access';
  b.setAttribute('aria-label', 'Phone access');
  b.innerHTML = PHONE_ICON;
  b.addEventListener('click', openPhoneAccess);
  bar.insertBefore(b, bar.firstChild);
}

// ------------------------------------------------------------------ inside the Android app

function visible(el) { return !!el && el.getClientRects().length > 0 && getComputedStyle(el).visibility !== 'hidden'; }

// Android's back gesture: close whatever is open on top. Returns false when there is
// nothing to close, and the app then leaves to the home screen.
function handleBack() {
  const lsModal = [...document.querySelectorAll('.ls-modal-back')].pop();
  if (lsModal) { lsModal.remove(); return true; }
  if (document.body.classList.contains('ls-panel-open')) {
    const x = document.querySelector('.ls-panel [data-act="close"], .ls-panel .ls-close');
    if (x) { x.click(); return true; }
  }
  const open = [...document.querySelectorAll('.modal, [role="dialog"]')].filter((m) => visible(m) && !m.closest('.ls-panel'));
  if (open.length) {
    const top = open.pop();
    const x = top.querySelector('.modal-close, .close-btn, [aria-label="Close"], [data-close], .window-close');
    if (x && visible(x)) { x.click(); return true; }
    document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    return true;
  }
  // The slide-out menu covers the chat on a phone: back closes it.
  const sidebar = document.getElementById('sidebar');
  if (sidebar && window.innerWidth <= 820 && !sidebar.classList.contains('hidden')) {
    const r = sidebar.getBoundingClientRect();
    const toggle = [document.getElementById('hamburger-btn'), document.getElementById('sidebar-toggle-btn'),
      document.getElementById('mobile-menu-btn')].find(visible);
    if (r.width > 0 && r.left < window.innerWidth && r.right > 0 && toggle) { toggle.click(); return true; }
  }
  return false;
}

// "Share" from another app: text goes into the message box, pictures and files are attached.
async function handleShare(payload) {
  const p = payload || {};
  const box = [...document.querySelectorAll('textarea#message')].find(visible) || document.getElementById('message');
  if (p.text && box) {
    box.value = box.value ? `${box.value}\n${p.text}` : p.text;
    box.dispatchEvent(new Event('input', { bubbles: true }));
    box.focus();
  }
  if (Array.isArray(p.files) && p.files.length) {
    const files = p.files.map((f) => {
      const bin = atob(f.b64 || '');
      const bytes = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
      return new File([bytes], f.name || 'shared', { type: f.type || 'application/octet-stream', lastModified: Date.now() });
    });
    try {
      const mod = await import('/static/js/fileHandler.js?v=20260909mobileattachmentedit1');
      const addFiles = mod.addFiles || mod.default?.addFiles;
      await addFiles(files, { skipCrop: true });
    } catch (e) { toast('Could not attach the shared file'); }
  }
  return true;
}

function initApp() {
  document.documentElement.classList.add('ls-app');
  window.__lsBack = () => { try { return !!handleBack(); } catch (_) { return false; } };
  window.__lsShare = (p) => { handleShare(p); return true; };
  // Tell the app when Demi finishes, so it can notify you if you have switched away.
  let busy = false;
  window.addEventListener('odysseus:chat-busy-change', (e) => {
    const active = !!e.detail?.active;
    if (busy && !active) {
      const last = [...document.querySelectorAll('.msg-ai .body')].pop()?.cloneNode(true);
      last?.querySelectorAll('[class*="thinking"], [class*="tool-"], details, pre, button, .ls-art-card').forEach((n) => n.remove());
      const text = (last?.textContent || '').replace(/\s+/g, ' ').trim().slice(0, 140);
      try { window.MedusaApp?.replyDone(text); } catch (_) {}
    }
    busy = active;
  });
  try { window.MedusaApp?.pageReady(getComputedStyle(document.body).backgroundColor); } catch (_) {}
}

// In the app, the button beside the settings gear opens the phone app's own settings.
function addAppSettingsButton() {
  if (!IS_APP || document.getElementById('ls-app-settings-btn')) return;
  const bar = document.querySelector('.user-bar-actions');
  if (!bar) return;
  const b = document.createElement('button');
  b.type = 'button'; b.id = 'ls-app-settings-btn'; b.className = 'user-bar-btn'; b.title = 'Phone app settings';
  b.setAttribute('aria-label', 'Phone app settings');
  b.innerHTML = PHONE_ICON;
  b.addEventListener('click', () => { try { window.MedusaApp?.openSettings(); } catch (_) {} });
  bar.insertBefore(b, bar.firstChild);
}

// The message box hint, on the PC and on the phone.
function fixPlaceholder() {
  for (const box of document.querySelectorAll('textarea#message')) {
    const p = box.getAttribute('placeholder') || '';
    if (/Odysseus|Swipe to toggle plan|^Message\.\.\.$/.test(p)) box.setAttribute('placeholder', 'Message Demi...');
  }
}

export function initPhone() {
  if (IS_APP) initApp();
  const tick = () => { addPhoneButton(); addAppSettingsButton(); fixPlaceholder(); };
  tick();
  new MutationObserver(tick).observe(document.body, { childList: true, subtree: true, attributes: true, attributeFilter: ['placeholder'] });
}
