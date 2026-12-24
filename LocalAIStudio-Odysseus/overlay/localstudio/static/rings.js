// Medusa AI Studio: the three rings (CPU, RAM, GPU).
//
// What Medusa and its AI engine are using on the PC right now, not the whole PC. Large at the
// top right of the home screen, small on the line under the message box while in a chat.
// The numbers are only asked for while this window is showing.

const C = 2 * Math.PI * 18;
const NAMES = ['CPU', 'RAM', 'GPU'];
const TIP = 'What Medusa and its AI engine are using on this PC right now (not the whole PC). GPU is the graphics memory holding the AI model.';

function ringHtml(name) {
  return `<div class="ls-ring" data-ring="${name}" title="${name}: ${TIP}"><svg viewBox="0 0 46 46" aria-hidden="true"><circle class="ls-ring-track" cx="23" cy="23" r="18"/>`
    + `<circle class="ls-ring-val" cx="23" cy="23" r="18" stroke-dasharray="${C}" stroke-dashoffset="${C}"/></svg>`
    + `<div class="ls-ring-lab"><b>\u2013</b><small>${name}</small></div></div>`;
}

function make(id) {
  const box = document.createElement('div');
  box.id = id; box.className = 'ls-rings'; box.title = TIP;
  box.setAttribute('role', 'img'); box.setAttribute('aria-label', 'Medusa usage');
  box.innerHTML = NAMES.map(ringHtml).join('');
  return box;
}

function show(load) {
  for (const name of NAMES) {
    const value = load ? load[name.toLowerCase()] : null;
    const v = value == null ? 0 : Math.max(0, Math.min(100, value));
    for (const ring of document.querySelectorAll(`.ls-ring[data-ring="${name}"]`)) {
      const arc = ring.querySelector('.ls-ring-val');
      arc.style.strokeDashoffset = String(C * (1 - v / 100));
      arc.classList.toggle('ls-ring-warm', v >= 70 && v < 90);
      arc.classList.toggle('ls-ring-hot', v >= 90);
      ring.querySelector('b').textContent = value == null ? '\u2013' : v + '%';
    }
  }
  const label = `Medusa usage: ${NAMES.map((n) => `${n} ${load && load[n.toLowerCase()] != null ? load[n.toLowerCase()] + '%' : 'unknown'}`).join(', ')}`;
  document.querySelectorAll('.ls-rings').forEach((b) => b.setAttribute('aria-label', label));
}

function place() {
  const chat = document.getElementById('chat-container');
  if (chat && !document.getElementById('ls-rings-home')) chat.appendChild(make('ls-rings-home'));
  const under = document.querySelector('#ls-under-bar .ls-under-right');
  if (under && !document.getElementById('ls-rings-mini')) under.prepend(make('ls-rings-mini'));
}

export function initRings() {
  let timer = 0, busy = false;
  const tick = async () => {
    place();
    if (document.hidden || busy) return;
    busy = true;
    try {
      const r = await fetch('/lo/api/load', { cache: 'no-store' });
      show(r.ok ? await r.json() : null);
    } catch (_) { show(null); }
    busy = false;
  };
  const start = () => { if (!timer) { tick(); timer = setInterval(tick, 2000); } };
  const stop = () => { clearInterval(timer); timer = 0; };
  document.addEventListener('visibilitychange', () => (document.hidden ? stop() : start()));
  start();
}
