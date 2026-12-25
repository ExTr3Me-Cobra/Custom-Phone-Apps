// Badges: the Badges screen, a badge's pop-up, the 🏅 on Home, "Badges earned" on the Summary, and the pop-up when a
// ticked set earns one. The rules are in badge-rules.js.
import { DB } from '../core.js';
import * as R from './badge-rules.js';
import { $, A, S, act, buzz, go, on, panel, platform, sheet, toast, topBar } from '../ui.js';

const state = () => R.compute(DB.workouts, DB.profile);

/** A badge: its picture in a ring of its level's colour, numeral underneath. Not earned yet: just its silhouette, greyed. */
function icon(b, earned, size) {
  const src = `img/badges/${b.id}.webp`;
  return `<span class="bicon ${earned ? '' : 'no'}" style="--s:${size}px;--c:${earned ? R.color(b) : '#48484a'}" role="img" aria-label="${b.name}${earned ? '' : ', not earned yet'}">
    <span class="ring">${earned ? `<img src="${src}" alt="">` : `<i style="-webkit-mask-image:url(${src});mask-image:url(${src})"></i>`}</span>${b.family.targets.length > 1 ? `<b>${R.roman(b.tier + 1)}</b>` : ''}</span>`;
}

// ---------- The Badges screen ----------
S.badges = () => {
  const s = state();
  return topBar('Badges', act('badgeExport', 'Export')) + `<div class="scroll"><div class="bgrid"><p class="sub">${s.earned.size} of ${R.ALL.length} earned</p>
    ${R.FAMILIES.map(f => `<h3>${f.name}</h3>${R.ALL.filter(b => b.family === f).map(b => `<button class="${s.earned.has(b.id) ? '' : 'sub'}" data-a="badge" data-id="${b.id}">${icon(b, s.earned.has(b.id), 64)}<span>${b.name}</span></button>`).join('')}`).join('')}</div></div>`;
};

/** A badge's pop-up: what it takes, how far along you are, when you earned it, and the family's other levels. */
function dialog(b) {
  const s = state(), f = b.family, value = f.value(s.progress), at = s.earned.get(b.id), c = R.color(b), levels = R.ALL.filter(x => x.family === f);
  sheet(`${icon(b, at != null, 110)}<h2>${b.name}</h2><p class="sub">${b.requirement}</p>
    <div class="bbar"><i style="width:${Math.min(1, Math.max(0, value / b.target)) * 100}%;background:${at != null ? c : 'var(--blue)'}"></i></div>
    <b>${R.fmt(at != null ? b.target : Math.min(value, b.target))} / ${R.fmt(b.target)} ${f.unit}</b>
    <span style="color:${at != null ? c : 'var(--sub)'}">${at != null ? `Earned ${new Date(at).toLocaleDateString(undefined, { month: 'short', day: 'numeric', year: 'numeric' })}` : 'Not earned yet'}</span>
    ${levels.length > 1 ? `<b style="margin-top:6px">All levels</b><div class="blevels">${levels.map(t => `<div><b style="color:${s.earned.has(t.id) ? R.color(t) : 'var(--sub)'}">${s.earned.has(t.id) ? '✓' : '·'}</b><span>${t.name}</span><span class="sub">${R.fmt(t.target)}</span></div>`).join('')}</div>` : ''}
    <button class="btn" data-pick="">Close</button>`, 'bdlg');
}

Object.assign(A, {
  badges: () => go('badges'),
  badge: d => { const b = R.badge(d.id); if (b) dialog(b); },
  /** Every badge's progress as text, through the phone's share menu (or copied, where there isn't one). */
  badgeExport: async () => {
    const text = R.report(state(), DB.workouts);
    try {
      if (navigator.share) await navigator.share({ title: 'Export badge progress', text });
      else { await navigator.clipboard.writeText(text); toast('Copied your badge progress.'); }
    } catch (e) { if (e.name !== 'AbortError') toast("Couldn't share your badge progress."); }
  },
});

// ---------- Home: the 🏅 beside Share in the top bar ----------
// Home's top bar belongs to home.js, so the medal is added once Home is drawn. If the bar can't take it, the row below stays instead.
panel('home', 'badges', 30, () => '<button class="card row bhome" data-a="go" data-s="badges"><span>🏅</span><b class="grow">Badges</b><span class="sub">›</span></button>');
on('rendered', st => {
  const bar = st.s === 'home' && $('#screen .top'), last = bar && bar.lastElementChild;
  if (!last) return;
  if (!bar.querySelector('[data-s=badges], [data-a=badges]')) {
    const medal = Object.assign(document.createElement('button'), { className: 'bmedal', textContent: '🏅', ariaLabel: 'Badges' });
    medal.dataset.a = 'go'; medal.dataset.s = 'badges';
    if (last.tagName === 'BUTTON') { const both = Object.assign(document.createElement('span'), { className: 'row bwrap' }); last.replaceWith(both); both.append(medal, last); } else last.prepend(medal);
  }
  $('.bhome')?.remove();
});

// ---------- Summary: badges this workout earned ----------
panel('summary', 'badges', 10, st => {
  const w = DB.workouts.find(x => x.id === st.id), list = w ? R.earnedBy(w, state()) : [];
  return list.length ? `<h3>Badges earned</h3>${list.map(b => `<button class="card brow" data-a="badge" data-id="${b.id}">${icon(b, true, 48)}<span><b style="color:${R.color(b)}">${b.name}</b><p class="sub small">${b.requirement}</p></span></button>`).join('')}` : '';
});

// ---------- A badge earned mid-workout: it pops in with a burst in its ring colour ----------
// Shown one at a time over everything, after any rank pop-up that is already up. Only Continue closes it.
const pop = document.body.appendChild(Object.assign(document.createElement('div'), { id: 'badgepop' }));
const queue = [];
let before = null;            // badges you had before this workout: { id, n, ids }
let shown = new Set(), shownFor = null, showing = false;

/** Queues every badge workout w (in progress or just finished) earns that you didn't have before it and haven't been shown yet. */
function check(w) {
  if (shownFor !== w.id) { shownFor = w.id; shown = new Set(); }
  const history = DB.workouts.filter(x => x.id !== w.id && x.id !== w.editOf);
  if (before?.id !== w.id || before.n !== history.length) before = { id: w.id, n: history.length, ids: new Set(R.compute(history, DB.profile).earned.keys()) };
  for (const id of R.compute([...history, R.live(w)], DB.profile).earned.keys()) if (!before.ids.has(id) && !shown.has(id)) { shown.add(id); queue.push(R.badge(id)); }
  next();
}
function next() {
  if (showing || !queue.length || $('#sheet').childElementCount || $('#cover').childElementCount || $('#wk-pop')?.childElementCount) return;
  const b = queue.shift(), c = R.color(b);
  // On Android the phone buzzes steadily and Continue appears when the buzz ends, as in the app. Elsewhere it appears once the burst has played.
  const buzzes = platform() === 'android' && !!navigator.vibrate && DB.profile.restVibrate !== false;
  showing = true;
  pop.innerHTML = `<div role="dialog" aria-modal="true" aria-label="Badge earned: ${b.name}"><div class="burst">${Array.from({ length: 20 }, (_, i) => `<i style="--a:${i * 18}deg;--d:${50 + i % 4 * 25}px;--r:${5 - i % 3}px;background:${i % 2 ? '#fff' : c}"></i>`).join('')}</div>
    <b class="title" style="color:${c}">BADGE EARNED!</b>${icon(b, true, 160)}<h2>${b.name}</h2><p class="sub">${b.requirement}</p></div><button data-a="badgeContinue" hidden>Continue</button>`;
  if (buzzes) buzz(4800);
  setTimeout(() => { const c = pop.querySelector('button'); if (c) { c.hidden = false; c.focus({ preventScroll: true }); } }, buzzes ? 4800 : 1300);
}
A.badgeContinue = () => { navigator.vibrate?.(0); pop.innerHTML = ''; showing = false; next(); };
on('beat', next);
on('ticked', (i, n) => { const w = DB.active; if (w && w.items[i]?.sets[n]?.x !== false) check(w); });
// A workout saved without its sets being reported one by one still shows what it earned.
on('finished', w => check(w));
