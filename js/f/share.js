// Share pictures (Share.kt): Home's Share screen and a finished workout's Share. Each ticked thing is its own 9:16 picture,
// drawn on a canvas the way the Android app lays it out (sizes below are Android's dp; the canvas is 3 times that), saved or sent as a JPG.
import * as C from '../core.js';
import { DB, TIERS, Units } from '../core.js';
import * as Body from '../bodymap.js';
import { A, Ch, S, act, embedded, esc, gone, isIOS, on, redraw, toast, top, topBar, $$ } from '../ui.js';

const W = 360, H = 640, K = 3, PAD = 16, BG = '#0b0b0d', CARD = '#1c1c1e', CARD2 = '#2c2c2e', SUB = '#8e8e93';
const STARS = { gold: '#c9a94e', blue: '#7fa3c6', ai: '#b48ce8' };
const font = (px, weight = 400) => `${weight} ${px}px system-ui, -apple-system, Roboto, "Segoe UI", sans-serif`;

// ---------- Drawing pieces ----------
const loaded = new Map();
const image = src => loaded.get(src) ?? loaded.set(src, new Promise(ok => { const i = new Image(); i.onload = () => ok(i); i.onerror = () => ok(null); i.src = src; })).get(src);
/** Every picture a share picture can need, fetched once, so the drawing itself never has to wait. */
let art = null;
async function loadArt() {
  if (!art) { const [logo, ...badges] = await Promise.all(['img/share/logo.webp', ...TIERS.map(t => `img/ranks/${t.badge}.webp`)].map(image)); art = { logo, badges }; }
  return art;
}
const badge = (c, t, x, y, size) => { const i = art.badges[t.i]; if (i) c.drawImage(i, x, y, size, size); };
function box(c, x, y, w, h, r, color) { c.fillStyle = color; c.beginPath(); c.roundRect(x, y, w, h, r); c.fill(); }
function lines(c, text, maxW) {
  const out = []; let line = '';
  for (const word of String(text).split(' ')) {
    const next = line ? `${line} ${word}` : word;
    if (line && c.measureText(next).width > maxW) { out.push(line); line = word; } else line = next;
  }
  return [...out, line];
}
/** Wrapped text from the top-left corner; gives its height. [star] adds an exercise's ★ after the last word. */
function text(c, t, x, y, { size = 16, weight = 400, color = '#fff', w = 1e4, lh = Math.round(size * 1.3), star = '' } = {}) {
  c.font = font(size, weight); c.fillStyle = color; c.textBaseline = 'middle'; c.textAlign = 'left';
  const ls = lines(c, t, w - (star ? size : 0));
  ls.forEach((l, i) => c.fillText(l, x, y + lh * i + lh / 2));
  if (star) { const end = x + c.measureText(ls.at(-1)).width; c.font = font(size * .7, weight); c.fillStyle = STARS[star]; c.fillText('  ★', end, y + lh * (ls.length - 1) + lh / 2); }
  return lh * ls.length;
}
/** One line that always fits: it shrinks (down to [min] of its size) instead of wrapping or being cut off. */
function fitted(c, t, x, y, w, { size = 16, weight = 400, color = '#fff', min = .5, h = Math.round(size * 1.3), align = 'left' } = {}) {
  c.font = font(size, weight);
  const k = Math.max(min, Math.min(1, w / c.measureText(t).width));
  c.font = font(size * k, weight); c.fillStyle = color; c.textBaseline = 'middle'; c.textAlign = align;
  c.fillText(t, align === 'right' ? x + w : x, y + h / 2, w); c.textAlign = 'left';
  return h;
}
/** Something drawn on its own see-through sheet first, because its height is only known once it's drawn. */
function layer(w, draw) {
  const cv = document.createElement('canvas'); cv.width = w * K; cv.height = 1500 * K;
  const c = cv.getContext('2d'); c.scale(K, K);
  return { cv, w, h: Math.ceil(draw(c, w)) };
}
function stamp(c, l, x, y, s = 1) { c.drawImage(l.cv, 0, 0, l.w * K, l.h * K, x, y, l.w * s, l.h * s); l.cv.width = 0; }
/** A rounded card as tall as what [draw] puts in it; gives its height. */
function card(c, x, y, w, pad, color, draw, r = 12) {
  const l = layer(w - 2 * pad, draw);
  box(c, x, y, w, l.h + 2 * pad, r, color); stamp(c, l, x + pad, y + pad);
  return l.h + 2 * pad;
}
/** The body picture, fitted inside a box. bodymap.js sizes its drawing from the canvas's width on the page, so it's put there (out of sight) while it draws. */
function body(c, x, y, w, h, levels, colors) {
  const cv = document.createElement('canvas'); cv.style.cssText = 'position:fixed;left:-3000px;top:0;width:962px';
  document.body.append(cv); Body.draw(cv, levels, colors, DB.profile.male); cv.remove();
  const k = Math.min(w / cv.width, h / cv.height);
  if (cv.width > 1) c.drawImage(cv, x + (w - cv.width * k) / 2, y + (h - cv.height * k) / 2, cv.width * k, cv.height * k);
  cv.width = 0;
}
/** The 9:16 picture: [draw] fills it (shrunk to fit if it's too tall, never cut off), with the Loadout logo at the bottom. */
function frame(cv, draw) {
  cv.width = W * K; cv.height = H * K;
  const c = cv.getContext('2d'); c.scale(K, K);
  c.fillStyle = BG; c.fillRect(0, 0, W, H);
  const l = layer(W - 2 * PAD, draw), room = H - 2 * PAD - 12 - 64, s = Math.min(1, room / l.h);
  stamp(c, l, PAD + l.w * (1 - s) / 2, PAD + (room - l.h * s) / 2, s);
  c.font = font(26, 700);
  const tw = c.measureText('Loadout').width, x = (W - 64 - tw) / 2, y = H - PAD - 64;
  if (art.logo) c.drawImage(art.logo, x, y, 64, 64);
  c.fillStyle = '#fff'; c.textBaseline = 'middle'; c.textAlign = 'left'; c.fillText('Loadout', x + 64, y + 32);
}

// ---------- Rank pictures ----------
const betterThan = pct => 100 - Math.min(100, Math.max(1, Math.trunc(100 - pct)));
const rankText = pct => `${C.tierOf(pct).label} (${C.topLabel(pct)})`;
const PCT = [5, 20, 50, 80, 95];
/** Tick marks at the five levels along the colour bar: the rank there above it, the plain word (Beginner … Elite) below. */
function levelMarks(c, y, w, above) {
  const gap = 6, texts = PCT.map((p, i) => above ? C.tierOf(p).label : C.LEVEL_NAMES[i]);
  let size = 10.5; c.font = font(size);
  const total = texts.reduce((s, t) => s + c.measureText(t).width, 0) + gap * 4;
  if (total > w) { size *= w / total; c.font = font(size); }
  const tw = texts.map(t => c.measureText(t).width), xs = PCT.map(p => p / 100 * w), left = xs.map((x, i) => x - tw[i] / 2);
  // Each word as close to its mark as it can be, nudged sideways so none touch.
  for (let i = 0; i < 5; i++) left[i] = Math.max(left[i], i ? left[i - 1] + tw[i - 1] + gap : 0);
  for (let i = 4; i >= 0; i--) left[i] = Math.min(left[i], i === 4 ? w - tw[i] : left[i + 1] - gap - tw[i]);
  texts.forEach((t, i) => {
    c.fillStyle = above ? C.tierOf(PCT[i]).color : SUB; c.textBaseline = above ? 'bottom' : 'top'; c.textAlign = 'left';
    c.fillText(t, left[i], y + (above ? 19 : 9));
    // The mark starts at its true spot on the bar and leans over to its word if the word had to move.
    const to = Math.min(Math.max(xs[i], left[i] + 3), left[i] + tw[i] - 3);
    c.strokeStyle = 'rgba(142,142,147,.8)'; c.lineWidth = 1.2; c.beginPath(); c.moveTo(xs[i], y + (above ? 28 : 0)); c.lineTo(to, y + (above ? 20 : 8)); c.stroke();
  });
  return 28;
}
function overallCard(c, w, ranks, overall) {
  const p = DB.profile, groups = C.groupRanks(ranks), t = C.tierOf(overall), levels = {}, colors = {};
  const paint = (m, pct) => { levels[m] = Math.max(.01, pct / 100); colors[m] = C.tierOf(pct).color; };
  for (const [g, v] of Object.entries(groups)) if (g === C.GRIP) paint(C.HANDS, v.pct); else for (const m in C.GROUPS[g]) if (!(p.grip && m === C.HANDS)) paint(m, v.pct);
  return card(c, 0, 0, w, 16, CARD, (c, w) => {
    badge(c, t, 0, 0, 84);
    let y = 7; y += text(c, 'Overall rank', 96, y, { size: 13, color: SUB }); y += text(c, t.label, 96, y, { size: 26, weight: 700, color: t.color }); text(c, C.topLabel(overall), 96, y, { size: 15 });
    y = 92; y += text(c, `(Overall body rank is better than ${betterThan(overall)}% of weight lifters with comparable sex, bodyweight, and age.)`, 0, y, { size: 12, lh: 16, color: SUB, w });
    y += 10; box(c, 0, y, w, 300, 10, '#000'); body(c, 0, y, w, 300, levels, colors); y += 300;
    y += levelMarks(c, y, w, true);
    const bar = c.createLinearGradient(0, 0, w, 0); TIERS.forEach((x, i) => bar.addColorStop(i / 19, x.color));
    box(c, 0, y, w, 12, 6, bar); y += 12;
    return y + levelMarks(c, y, w, false);
  });
}
function groupsCard(c, w, ranks) {
  const list = Object.entries(C.groupRanks(ranks)).sort((a, b) => b[1].pct - a[1].pct);
  return card(c, 0, 0, w, 16, CARD, (c, w) => {
    let y = text(c, 'Muscle ranks', 0, 0, { size: 18, weight: 700 });
    for (const [g, v] of list) {
      const t = C.tierOf(v.pct), label = rankText(v.pct);
      y += 10; box(c, 0, y + 4, 14, 14, 3, t.color);
      c.font = font(14, 700); const lw = c.measureText(label).width;
      // The rank always fits; a long muscle name shrinks a little instead.
      fitted(c, C.titleCase(g), 22, y, w - 22 - 6 - 22 - 4 - lw, { size: 16, weight: 700, min: .6, h: 22 });
      badge(c, t, w - lw - 4 - 22, y, 22); fitted(c, label, w - lw, y, lw, { size: 14, weight: 700, color: t.color, h: 22 });
      y += 22;
    }
    return y;
  });
}
/** "Where you sit": the share of comparable lifters you're stronger than, against the number you lift, with your own spot marked. */
function chart(c, w, h, id, r, lv) {
  const xMax = Math.max(lv[4] * 1.2, r.value * 1.1), left = 34, bottom = h - 22, topY = 6, right = w - 6, color = C.tierOf(r.pct).color;
  const px = x => left + (right - left) * x / xMax, py = pct => bottom - (bottom - topY) * pct / 100, pctAt = x => C.percentile(id, x) ?? 0;
  for (const t of TIERS) { c.globalAlpha = .13; c.fillStyle = t.color; c.fillRect(left, py(t.i * 5 + 5), right - left, py(t.i * 5) - py(t.i * 5 + 5)); }
  c.globalAlpha = 1; c.font = font(10); c.textBaseline = 'alphabetic'; c.textAlign = 'left'; c.lineWidth = 1;
  for (const y of [0, 25, 50, 75, 100]) {
    c.strokeStyle = 'rgba(255,255,255,.08)'; c.beginPath(); c.moveTo(left, py(y)); c.lineTo(right, py(y)); c.stroke();
    c.fillStyle = SUB; c.fillText(`${y}%`, 0, py(y) + 4);
  }
  c.strokeStyle = '#fff'; c.lineWidth = 2; c.lineJoin = 'round'; c.beginPath();
  for (let i = 0; i <= 80; i++) { const x = xMax * i / 80; c.lineTo(px(x), py(pctAt(x))); }
  c.stroke();
  lv.forEach((v, k) => {
    c.fillStyle = '#fff'; c.beginPath(); c.arc(px(v), py(C.percentile(id, v) ?? PCT[k]), 4, 0, 7); c.fill();
    c.fillStyle = SUB; c.fillText(C.formatRanked(id, v).split(' ')[0], px(v) - 10, h - 4);
  });
  c.strokeStyle = color; c.setLineDash([10 / K, 8 / K]); c.beginPath(); c.moveTo(px(r.value), topY); c.lineTo(px(r.value), bottom); c.stroke(); c.setLineDash([]);
  c.fillStyle = color; c.beginPath(); c.arc(px(r.value), py(r.pct), 7, 0, 7); c.fill();
  c.fillStyle = '#000'; c.beginPath(); c.arc(px(r.value), py(r.pct), 3, 0, 7); c.fill();
}
function exerciseCard(c, w, r) {
  const id = r.ex.i, p = DB.profile, s = DB.standards.get(id) ?? {}, t = C.tierOf(r.pct), lv = C.levels(id), reps = C.isReps(id), timed = C.isTimed(id), flat = C.isFlat(id), fmt = v => C.formatRanked(id, v);
  return card(c, 0, 0, w, 16, CARD, (c, w) => {
    let y = text(c, r.ex.n, 0, 0, { size: 18, weight: 700, w, star: C.star(id) }) + 10;
    badge(c, t, 0, y, 64);
    let ty = y; ty += text(c, t.label, 76, ty, { size: 22, weight: 700, color: t.color }); ty += text(c, C.topLabel(r.pct), 76, ty, { size: 16 });
    ty += fitted(c, (reps || timed ? 'Your best: ' : flat ? 'Your best squeeze: ' : s.ul ? 'Your two-leg equivalent: ' : 'Your est. 1-rep max: ') + fmt(r.value), 76, ty, w - 76, { size: 14, color: SUB });
    y = Math.max(y + 64, ty) + 10;
    if (!lv) return y - 10;
    return y + card(c, 0, y, w, 12, CARD, (c, w) => {
      let y = text(c, 'Where you sit', 0, 0, { size: 16, weight: 700 });
      y += text(c, timed ? 'Across: longest hold.' : reps ? 'Across: reps.' : flat ? 'Across: your best squeeze (either hand).' : s.ul ? 'Across: two-leg equivalent load (body weight + 2 × your one-leg est. max).' : 'Across: est. 1-rep max.', 0, y, { size: 12, color: SUB, w });
      y += text(c, flat ? `Up: est. % of ${p.male ? 'men' : 'women'} aged 20–39 that you are stronger than with this particular exercise.`
        : 'Up: est. % of people with your bodyweight, sex, and age who lift weights that you are stronger than with this particular exercise.', 0, y, { size: 12, color: SUB, w });
      y += 8; c.save(); c.translate(0, y); chart(c, w, 222, id, r, lv); c.restore(); y += 222;
      return y + text(c, `● You: ${fmt(r.value)} – stronger than ${betterThan(r.pct)}%`, 0, y, { size: 13, color: t.color, w });
    });
  });
}

// ---------- Workout pictures ----------
/**
 * Each muscle group's share of the workout's work, in whole percent adding up to 100: every ticked set shares 1 point between the
 * exercise's muscles by how hard each works (the finger flexors count as Grip when the Grip rank is on). Groups under 1% are left out.
 */
export function groupShares(w) {
  const sum = {};
  for (const it of w.items) {
    const n = it.sets.filter(s => s.x).length, e = C.exercise(it.ex), m = e && n ? C.muscles(e) : {}, total = Object.values(m).reduce((a, v) => a + v, 0);
    if (total > 0) for (const [k, v] of Object.entries(m)) { const g = DB.profile.grip && k === C.HANDS ? C.GRIP : C.muscleGroup(k); sum[g] = (sum[g] ?? 0) + n * v / total; }
  }
  const list = Object.entries(sum).sort((a, b) => b[1] - a[1]), all = list.reduce((a, x) => a + x[1], 0);
  if (!(all > 0)) return [];
  const raw = list.map(x => x[1] / all * 100), shares = raw.map(Math.floor);
  // The percent left over after rounding down goes to the groups that lost the most.
  raw.map((_, i) => i).sort((a, b) => (raw[b] - shares[b]) - (raw[a] - shares[a])).slice(0, 100 - shares.reduce((a, v) => a + v, 0)).forEach(i => shares[i]++);
  return list.map((x, i) => [x[0], shares[i]]).filter(x => x[1] >= 1);
}
function workoutCard(c, w, wk, what) {
  let y = text(c, wk.name, 0, 0, { size: 22, weight: 700, w });
  y += text(c, Units.date(wk.start), 0, y, { color: SUB, w }) + 10;
  y += card(c, 0, y, w, 16, CARD, (c, w) => {
    [['Duration', Units.duration((wk.end ?? wk.start) - wk.start)], ['Volume', Units.volume(C.volume(wk))], ['Sets', String(C.doneSets(wk))]].forEach(([l, v], i) => {
      text(c, l, i * w / 3, 0, { size: 13, color: SUB }); fitted(c, v, i * w / 3, 17, w / 3 - 4, { size: 17, weight: 500 });
    });
    return 39;
  }) + 10;
  if (what === 'summary') return y + card(c, 0, y, w, 12, '#000', (c, w) => {
    let y = text(c, 'Muscles worked', 0, 0, { weight: 700 });
    body(c, 0, y, w, 340, C.muscleLoad(wk)); y += 340 + 6;
    c.font = font(12);
    const a = c.measureText('Not worked').width, cell = w * .035, x = (w - (a + 6 + 9 * cell + 6 + c.measureText('Hardest').width)) / 2;
    text(c, 'Not worked', x, y, { size: 12, color: SUB, lh: 16 });
    for (let i = 0; i <= 8; i++) { c.fillStyle = Body.heat(i / 8); c.fillRect(x + a + 6 + i * cell, y + 2, cell + .4, 12); }
    return y + text(c, 'Hardest', x + a + 12 + 9 * cell, y, { size: 12, color: SUB, lh: 16 });
  });
  const shares = groupShares(wk);
  if (!shares.length) return y - 10;
  return y + card(c, 0, y, w, 14, CARD, (c, w) => {
    let y = text(c, 'Muscles worked', 0, 0, { size: 18, weight: 700 });
    const most = Math.max(1, shares[0][1]);
    for (const [g, pct] of shares) {
      y += 8; fitted(c, C.titleCase(g), 0, y, w - 110 - 52 - 6, { weight: 500, min: .6, h: 22 });
      box(c, w - 162, y + 6, 110, 10, 5, CARD2);
      c.save(); c.beginPath(); c.roundRect(w - 162, y + 6, 110, 10, 5); c.clip(); c.fillStyle = Body.heat(pct / most); c.fillRect(w - 162, y + 6, 110 * pct / most, 10); c.restore();
      fitted(c, `${pct}%`, w - 52, y, 52, { weight: 700, h: 22, align: 'right' }); y += 22;
    }
    return y + 10 + text(c, "Each muscle group's share of this routine's sets.", 0, y + 10, { size: 12, color: SUB, w });
  });
}

// ---------- The two screens ----------
const tickRow = (k, on, label) => `<button class="tickrow" data-a="sharePick" data-k="${k}" role="checkbox" aria-checked="${on}"><i class="cbox ${on ? 'on' : ''}">${on ? '✓' : ''}</i>${label}</button>`;
const previews = n => `<h3 class="shareh">${n === 1 ? 'Preview' : `Preview (${n} pictures)`}</h3>${Array.from({ length: n }, (_, i) => `<canvas class="sharepic" data-pic="${i}" role="img" aria-label="Picture ${i + 1}"></canvas>`).join('')}
  <div class="row sharego">${act('shareSave', '⬇  Save', 'btn')}${act('shareSend', 'Share', 'btn go')}</div>${isIOS() ? '<p class="sub small center">To put a picture in Photos, tap Share, then Save Image.</p>' : ''}`;
/** Your ranked exercises (best first) and the ones picked for exercise pictures: at least one, the best by default. */
function rankState(st) {
  const ranks = C.allRanks(), ranked = [...ranks.values()].sort((a, b) => b.pct - a.pct);
  const exList = (st.ex ?? []).map(id => ranked.find(r => r.ex.i === id)).filter(Boolean);
  return { ranks, ranked, overall: C.overall(ranks), exList: exList.length ? exList : ranked.slice(0, 1) };
}
S.share = st => {
  st.pick ??= { overall: true, groups: false, exercise: false };
  const { ranked, overall, exList } = rankState(st), k = st.pick;
  if (!C.rankMode(DB.profile) || overall == null || !ranked.length) return topBar('Share') + `<div class="scroll"><p class="sub">${!C.rankMode(DB.profile) ? 'Ranks are off. Turn them on in Settings to share your ranks.' : 'Nothing to share yet – log an exercise marked ★ to get a rank first.'}</p></div>`;
  st.pics = [...(k.overall ? [['overall']] : []), ...(k.groups ? [['groups']] : []), ...(k.exercise ? exList.map(r => ['exercise', r.ex.i]) : [])];
  return topBar('Share') + `<div class="scroll share"><h3 class="shareh">Pictures to make</h3><p class="sub small">Each one you tick is its own picture.</p>
    ${tickRow('overall', k.overall, 'Overall rank + heatmap')}${tickRow('groups', k.groups, 'Muscle group ranks')}${tickRow('exercise', k.exercise, "An exercise's rank + where you sit chart")}
    ${k.exercise ? `<div class="sharex">${exList.map((r, i) => `<div class="row"><select data-ch="shareEx" data-i="${i}" aria-label="Exercise ${i + 1}">${ranked.map(x => `<option value="${esc(x.ex.i)}" ${x === r ? 'selected' : ''}>${esc(x.ex.n)} · ${C.tierOf(x.pct).label}</option>`).join('')}</select>
      ${exList.length > 1 ? act('shareExDel', '✕', 'dots', `data-i="${i}" aria-label="Remove"`) : ''}</div>`).join('')}${exList.length < ranked.length ? act('shareExAdd', '+  Add another exercise', 'blue b', 'style="min-height:44px"') : ''}</div>` : ''}
    ${previews(st.pics.length)}</div>`;
};
S.shareWorkout = st => {
  const w = DB.workouts.find(x => x.id === st.id); if (!w) return gone();
  st.pick ??= { summary: true, muscles: false };
  st.pics = Object.keys(st.pick).filter(k => st.pick[k]).map(k => [k]);
  return topBar('Share routine') + `<div class="scroll share"><h3 class="shareh">Pictures to make</h3><p class="sub small">Each one you tick is its own picture.</p>
    ${tickRow('summary', st.pick.summary, 'Routine + muscles worked map')}${tickRow('muscles', st.pick.muscles, 'Muscle groups worked (%)')}${previews(st.pics.length)}</div>`;
};

/** Draws each preview (the preview is the picture), then keeps the JPGs ready so Share can open straight from the tap, which phones insist on. */
async function drawPics(st) {
  const pics = st.pics, canvases = $$('canvas.sharepic'), stampAt = Date.now();
  await loadArt();
  if (top() !== st || st.pics !== pics) return [];
  const w = DB.workouts.find(x => x.id === st.id), { ranks, overall, ranked } = st.s === 'share' ? rankState(st) : {};
  pics.forEach(([what, id], i) => frame(canvases[i], (c, cw) => what === 'overall' ? overallCard(c, cw, ranks, overall) : what === 'groups' ? groupsCard(c, cw, ranks)
    : what === 'exercise' ? exerciseCard(c, cw, ranked.find(r => r.ex.i === id)) : workoutCard(c, cw, w, what)));
  return Promise.all(canvases.map((cv, i) => new Promise(ok => cv.toBlob(b => ok(b && new File([b], `Loadout_${stampAt}_${i + 1}.jpg`, { type: 'image/jpeg' })), 'image/jpeg', .95))));
}
on('rendered', st => { if ((st.s === 'share' || st.s === 'shareWorkout') && st.pics) st.files = drawPics(st).catch(e => { console.error(e); return []; }); });

async function files() {
  const list = (await top().files ?? []).filter(Boolean);
  if (!list.length) toast("Couldn't make the picture.");
  return list;
}
function download(list) {
  for (const f of list) { const a = document.createElement('a'); a.href = URL.createObjectURL(f); a.download = f.name; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 60e3); }
  toast(list.length === 1 ? 'Saved to your downloads.' : `Saved ${list.length} pictures to your downloads.`);
}
const blocked = () => embedded && (toast("Saving and sharing pictures isn't possible in this preview. It works on the hosted site.", 5000), true);
Object.assign(A, {
  // At least one always stays ticked.
  sharePick: d => { const k = top().pick; if (!k[d.k] || Object.values(k).filter(Boolean).length > 1) { k[d.k] = !k[d.k]; redraw(); } },
  shareExAdd: () => { const st = top(), { ranked, exList } = rankState(st), have = exList.map(r => r.ex.i), next = ranked.find(r => !have.includes(r.ex.i)); if (next) { st.ex = [...have, next.ex.i]; redraw(); } },
  shareExDel: d => { const st = top(); st.ex = rankState(st).exList.map(r => r.ex.i).filter((_, i) => i !== Number(d.i)); redraw(); },
  shareSave: async () => { if (blocked()) return; const list = await files(); if (list.length) download(list); },
  shareSend: async () => {
    if (blocked()) return;
    const list = await files(); if (!list.length) return;
    if (!navigator.canShare?.({ files: list })) return download(list);
    try { await navigator.share({ files: list, title: top().s === 'share' ? 'Share your ranks' : 'Share your routine' }); }
    catch (e) { if (e.name !== 'AbortError') toast("The share menu didn't open. Use Save instead."); }
  },
});
Ch.shareEx = el => { const st = top(), ids = rankState(st).exList.map(r => r.ex.i); ids[Number(el.dataset.i)] = el.value; st.ex = ids; redraw(); };
