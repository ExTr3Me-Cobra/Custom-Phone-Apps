// Ranks: Home's rank card, one exercise's rank screen, how ranks work, the body-fat picker and the rank pop-up's look.
// The maths lives in core.js; this file adds only what the screens need on top of it (the reverse of a percentile,
// the set a rank came from, the wording of who you're compared with).
import * as C from '../core.js';
import { DB, Units, TIERS, exercise } from '../core.js';
import { $$, A, S, act, api, badge, bodyMap, buzz, emit, esc, go, gone, on, panel, plural, put, rankText, redraw, sheet, starred, topBar } from '../ui.js';

// ---------- Small pieces other features can use ----------
const PCT = [5, 20, 50, 80, 95];
const std = id => DB.standards.get(id);
const fmt = C.formatRanked;
const groupName = g => g === C.GRIP ? 'Grip' : esc(C.titleCase(g));
const tierAt = t => typeof t === 'number' ? TIERS[t] ?? null : t ?? null;
/** The "stronger than" %, always 100 minus the Top % so the two add up. */
export const betterThan = pct => 100 - Math.min(100, Math.max(1, Math.trunc(100 - pct)));
/** A rank as its badge and coloured name: "[badge] Gold 2 (Top 41%)". */
export const tierRow = (pct, px = 22) => `<span class="tier-row">${badge(C.tierOf(pct), px)}<b>${rankText(pct)}</b></span>`;
/** One row of a finished workout's rank changes: the exercise (null = overall rank), its rank before (null = new) and after. */
export function rankChangeRow(ex, from, to) {
  from = tierAt(from); to = tierAt(to);
  const name = t => `<b style="color:${t.color}">${t.label}</b>`;
  return `<div class="card row rank-change">${badge(to, 44)}<div class="grow">${ex ? `<button class="blue b" data-a="go" data-s="rank" data-id="${esc(ex.i)}">${starred(ex)}</button>` : '<b>Overall rank</b>'}
    <p>${from ? `${name(from)}<b class="${to.i > from.i ? 'green' : 'red'}">&nbsp; → &nbsp;</b>${name(to)}` : `New: ${name(to)}`}</p></div></div>`;
}

// ---------- On top of core.js ----------
/** The body weight the standards are read at for your body fat (the same sum core.js does inside fit and levels). */
export function compareWeight(p, bw, reps) {
  if (!(p.bf >= 1 && p.bf <= 5)) return bw;
  const mid = p.male ? [.09, .15, .21, .28, .35] : [.17, .225, .28, .35, .42], l = (1 - mid[p.bf - 1]) / (1 - mid[2]);
  return bw * Math.min(1.35, Math.max(.75, reps ? 1 / l : Math.sqrt(l)));
}
export const bodyFatLabel = p => C.BODY_FAT[p.male ? 'm' : 'f'][p.bf - 1] ?? null;
/** The number you'd need for a percentile (the reverse of C.percentile). */
export function valueFor(id, pct, p = DB.profile) {
  const lv = C.levels(id, p); if (!lv) return null;
  if (pct <= 5) return lv[0] * pct / 5;
  if (pct >= 95) return lv[4] - Math.log(1 - Math.min(.999, (pct - 95) / 4.9)) * Math.max(1, lv[4] - lv[3]);
  const i = [0, 1, 2, 3].find(k => pct < PCT[k + 1]);
  return lv[i] + (lv[i + 1] - lv[i]) * (pct - PCT[i]) / (PCT[i + 1] - PCT[i]);
}
/** The finished workout and set a rank's number came from (the latest one, if several match). */
export function source(id, value) {
  for (const w of DB.workouts.filter(x => x.end != null).sort((a, b) => b.start - a.start)) {
    const sets = w.items.filter(i => i.ex === id).flatMap(i => i.sets).filter(s => s.x && !s.wu);
    const set = C.isFlat(id) ? (Math.abs(C.bestValue(id, sets) - value) < .01 ? sets.reduce((a, s) => (s.w ?? 0) > (a?.w ?? -1) ? s : a, null) : null)
      : sets.find(s => Math.abs(C.bestValue(id, [s], w.test) - value) < .01);
    if (set) return { w, set };
  }
  return null;
}
/** The muscle groups an exercise ranks on Home (Grip in place of Forearms for grip exercises while the Grip rank is on). */
export function groupsOf(e, p = DB.profile) {
  const main = [C.mainGroup(e)].filter(g => !C.NOT_ON_HOME.has(g));
  if (!p.grip || !C.isGrip(e)) return main;
  return C.isFlat(e.i) ? [C.GRIP] : [...main.filter(g => g !== 'forearms'), C.GRIP];
}
/** Each muscle group -> every ranked exercise where it's the main muscle, best first. */
function candidates(ranks) {
  const by = {};
  for (const r of ranks.values()) for (const g of groupsOf(r.ex)) (by[g] ??= []).push(r);
  for (const g in by) by[g].sort((a, b) => b.pct - a.pct);
  return by;
}
/** Where a group's picks are kept in profile.gp: the Android app's own key, and the one core.js reads. */
const pickKey = g => `${DB.profile.rankMode}/lifters|${g}`;
const picksOf = g => DB.profile.gp?.[pickKey(g)] ?? [];
/** The standards name the AI databases they were built from; the site just calls them AI-generated. */
const plain = t => t.replace(/the (?:[A-Z]\w+, )+[A-Z]\w+ and [A-Z]\w+ databases/g, 'four AI-generated databases');
/** Exactly who you're compared with, and why a rank is only an estimate, in the Android app's words. */
function fitText(id, p) {
  const s = std(id), f = C.fit(id, p); if (!s || !f) return null;
  if (s.u) return { problems: [], compared: `Compared with ${p.male ? 'men' : 'women'} aged 20–39 – everyone, not just people who lift. Body weight and age aren't used. Source: international grip-strength norms from 2.4 million adults in 69 countries (Tomkinson et al. 2025), hand dynamometer. Your number is your best squeeze with either hand, as in the norms (each person's strongest reading).${s.note ? ` ${plain(s.note)}` : ''}` };
  const bw0 = p.bw, bw = compareWeight(p, bw0, s.r || s.t), ws = f.rows.map(r => r[0]), lo = ws[0], hi = ws.at(-1), problems = [];
  const below = ws.findLast(w => w <= bw), above = ws.find(w => w >= bw);
  if (bw0 < lo || bw0 > hi || bw < lo * .9 || bw > hi * 1.1) problems.push(`Your body weight (${Units.weightU(bw0)}${bw !== bw0 ? `, compared as ${Units.estU(bw)} for body fat` : ''}) is outside the body weights the standard covers (${Units.weightU(lo)}–${Units.weightU(hi)}), so it's stretched beyond the data.`);
  else if (bw >= lo && bw <= hi && above - below > 50) problems.push(`The nearest rows (${Units.weightU(below)} and ${Units.weightU(above)}) are far apart, so your exact body weight is blended across a wide gap.`);
  if (p.age == null) problems.push("Your age isn't set, so no age adjustment is made.");
  else if (p.age < 14 || p.age > 75) problems.push(`The adjustment for age ${p.age} is less certain: few lifters that age are in the data it comes from.`);
  const approx = p.male ? s.a : 'af' in s ? s.af : s.a, note = p.male ? s.note : 'nf' in s ? s.nf : s.note;
  if (approx) problems.push(plain(approx));
  const near = below == null || above == null ? `nearest row ${Units.weightU(below == null ? lo : hi)}, extended` : below === above ? `the ${Units.weightU(below)} row` : `blended from the ${Units.weightU(below)} and ${Units.weightU(above)} rows`;
  const k = C.ageFactor(p.age, p.male), age = p.age == null ? 'age not set (no adjustment)' : k >= .995 ? `age ${p.age} (no adjustment needed)` : `age ${p.age} (standards × ${k.toFixed(2)})`;
  const weight = bw === bw0 ? `your body weight of ${Units.weightU(bw)}` : `a body weight of ${Units.estU(bw)} (your ${Units.weightU(bw0)}, adjusted for body fat ${bodyFatLabel(p)})`;
  return { problems, compared: `Compared with ${p.male ? 'men who lift' : 'women who lift'} at ${weight} (${near}), ${age}.${note ? ` ${plain(note)}` : ''}` };
}

// ---------- Home: overall rank, rank heatmap, muscle groups and the guide ----------
let groupsOpen = false;
/** Every muscle of a ranked group coloured with that group's rank (the hands only by the Grip rank when it's on), over the Wood to Legend bar. */
export function rankMap(ranks, p = DB.profile) {
  const levels = {}, colors = {};
  const paint = (m, pct) => { levels[m] = Math.max(.01, pct / 100); colors[m] = C.tierOf(pct).color; };
  for (const [g, v] of Object.entries(C.groupRanks(ranks, p))) {
    if (g === C.GRIP) { if (p.grip) paint(C.HANDS, v.pct); } else for (const m in C.GROUPS[g]) if (!(p.grip && m === C.HANDS)) paint(m, v.pct);
  }
  return `<div class="rank-map">${bodyMap(levels, colors)}</div><div class="bar rank-bar" style="background:linear-gradient(90deg,${TIERS.map(x => x.color)})"></div><div class="row small sub"><span class="grow">Wood</span><span>Legend</span></div>`;
}
const flatId = () => [...DB.standards.values()].find(s => s.u)?.i;
/** Under Grip, until you've logged a squeeze: straight into a dynamometer test (1 Rep Max mode, if this build has it). */
function gripTest() {
  const id = flatId();
  if (!id || !exercise(id) || DB.workouts.some(w => w.items.some(i => i.ex === id && i.sets.some(s => s.x && !s.wu)))) return '';
  return act('gripTest', api.oneRmTest ? '🏆 Test your grip (1 Rep Max mode) ›' : '🏆 Grip Dynamometer Test ›', 'grip-test', `data-id="${esc(id)}"`);
}
const greyGroup = (name, state, note, edit = '') => `<div class="group"><div class="row"><i class="sq"></i><b class="grow sub">${name}${edit}</b><span class="sub small">${state}</span></div><p class="sub note">${note}</p>`;
const editBtn = g => `<button class="blue edit" data-a="groupPick" data-g="${esc(g)}" aria-label="Choose exercises for ${groupName(g)}">✎</button>`;
function groupList(ranks, p) {
  const groups = C.groupRanks(ranks, p), cands = candidates(ranks), left = Object.keys(cands).filter(g => picksOf(g).length === 1 && picksOf(g)[0] === '-');
  let h = '<p class="sub small">Each muscle group\'s rank is the average of two ranked exercises; your top two unless you choose (tap ✎). These directly influence your overall rank.</p>';
  for (const [g, v] of Object.entries(groups).sort((a, b) => b[1].pct - a[1].pct)) {
    const t = C.tierOf(v.pct);
    h += `<div class="group"><div class="row"><i class="sq" style="background:${t.color}"></i><span class="grow name"><b>${groupName(g)}</b>${editBtn(g)}</span>${badge(t, 22)}<b class="small">${rankText(v.pct)}</b></div>
      ${v.top.map(r => `<button class="ex" style="border-color:${C.tierOf(r.pct).color}99" data-a="go" data-s="rank" data-id="${esc(r.ex.i)}"><span class="grow">${starred(r.ex)}</span>${rankText(r.pct)}<span>›</span></button>`).join('')}
      ${g === C.GRIP ? gripTest() : v.top.length === 1 ? '<p class="sub note">Rank one more exercise for this muscle to average two.</p>' : ''}</div>`;
  }
  for (const g of left) h += `${greyGroup(groupName(g), 'Left out', "You unticked every exercise, so this muscle doesn't count toward your overall rank. Tap ✎ to pick again.", editBtn(g))}</div>`;
  // Muscle groups with exercises you could rank in your mode but haven't yet.
  const known = new Set([...Object.keys(groups), ...left]), could = {};
  for (const s of DB.standards.values()) { const e = exercise(s.i); if (e && !e.x && C.covers(e.i, p)) for (const g of groupsOf(e, p)) (could[g] ??= []).push(e); }
  const names = l => l.slice(0, 3).map(e => esc(e.n)).join(', ');
  for (const g of Object.keys(C.GROUPS)) if (!known.has(g) && !C.NOT_ON_HOME.has(g) && could[g])
    h += `${greyGroup(groupName(g), 'Not ranked yet', `Log ${names(could[g])}${could[g].length > 3 ? ' or another ★ exercise' : ''} to rank it.`)}</div>`;
  if (p.grip && !known.has(C.GRIP)) {
    const grip = (could[C.GRIP] ?? []).filter(e => !C.isFlat(e.i));
    h += `${greyGroup('Grip', 'Not ranked yet', `${grip.length ? `Log ${names(grip)}, another ★ grip exercise, or do a Grip Dynamometer Test` : 'Do a Grip Dynamometer Test'} to rank your grip and color your hands. (Turn the Grip rank off in Settings.)`)}${gripTest()}</div>`;
  }
  return `${h}<h3 class="guide">Rank Guide</h3>${[...TIERS].reverse().map(x => `<div class="row guide-row"><i class="sq" style="background:${x.color}"></i>${badge(x, 26)}<span>${x.label} (Top ${100 - x.i * 5}%)</span></div>`).join('')}
    <p class="sub small" style="margin-top:6px">Uncolored muscles have no ranked exercise yet.</p>`;
}
/** Home's first card. Nothing at all while ranks are off. */
export function homeRankCard() {
  const p = DB.profile;
  if (!C.rankMode(p)) return '';
  const ranks = C.allRanks(), all = C.overall(ranks);
  if (all == null) {
    const text = p.bw == null ? 'Add your body weight (and age) in Settings, then log an exercise marked ★ to get ranked against other lifters.'
      : C.rankMode(p) === 1 && ![...DB.standards.keys()].some(id => C.covers(id, p)) ? 'The research data doesn\'t cover your exact body weight/age closely enough for Accurate-only ranks. Switch Ranks to "All on" in Settings to rank anyway.'
        : 'Log an exercise marked ★ to get ranked against other lifters your size, age and sex.';
    return `<div class="card"><h3>Your rank</h3><p class="sub" style="font-size:14px">${text}</p>${p.bw == null ? act('tab', 'Open Profile', 'btn', 'data-v="settings" style="margin-top:8px"') : ''}</div>`;
  }
  const t = C.tierOf(all), n = Object.keys(C.groupRanks(ranks, p)).length;
  return `<div class="card rank-card"><div class="row">${badge(t, 84)}<div><p class="sub small">Current overall rank</p><h2 style="color:${t.color}">${t.label}</h2><p style="font-size:15px">${C.topLabel(all)}</p><p class="sub" style="font-size:12px">Average of your ${plural(n, 'muscle group')}</p></div></div>
    ${rankMap(ranks, p)}${act('groups', groupsOpen ? 'Hide Muscle Group Rankings ▴' : 'Show Muscle Group Rankings ▾', 'blue toggle')}${groupsOpen ? groupList(ranks, p) : ''}</div>`;
}

/** Choosing which two ranked exercises stand for a muscle group (default: your top two). Nothing ticked leaves the group out. */
let picking = [];
async function pickGroup(g) {
  const ranks = C.allRanks(), list = candidates(ranks)[g] ?? [];
  picking = (C.groupRanks(ranks)[g]?.top ?? []).map(r => r.ex.i);
  const how = await sheet(`<h3>${groupName(g)}</h3><p class="sub small">Pick up to two exercises to average for this muscle.</p>
    ${list.map(r => `<button class="gp-row" data-a="groupTick" data-id="${esc(r.ex.i)}" role="checkbox" aria-checked="${picking.includes(r.ex.i)}"><i></i><span class="grow">${starred(r.ex)}</span><span class="small">${rankText(r.pct)}</span></button>`).join('')}
    <button class="btn go" data-pick="save">Save</button><button class="btn" data-pick="top">Use my top two</button>`);
  if (!how) return;
  const gp = { ...DB.profile.gp };
  if (how === 'top') delete gp[pickKey(g)]; else gp[pickKey(g)] = picking.length ? picking : ['-'];
  DB.profile.gp = gp; await put('profile'); emit('profile'); redraw();
}
Object.assign(A, {
  groups: () => { groupsOpen = !groupsOpen; redraw(); },
  groupPick: d => pickGroup(d.g),
  groupTick: d => {
    const i = picking.indexOf(d.id);
    if (i >= 0) picking.splice(i, 1); else { if (picking.length >= 2) picking.shift(); picking.push(d.id); }
    $$('.gp-row').forEach(b => b.setAttribute('aria-checked', picking.includes(b.dataset.id)));
  },
  gripTest: d => api.oneRmTest ? api.oneRmTest(d.id) : go('exercise', { id: d.id }),
});

// ---------- One exercise's rank: where you sit, the levels, who you're compared with, the set that earned it ----------
const W = 340, H = 230, L = 34, R = W - 6, T = 8, B = H - 22;
/** % of comparable lifters you're stronger than, against the number you lift. Drag sideways to read any point. */
function chart(id, p, lv, r) {
  const s = std(id), xMax = Math.max(lv[4] * 1.2, (r?.value ?? 0) * 1.1), px = x => L + (R - L) * x / xMax, py = pct => B - (B - T) * pct / 100;
  const pts = Array.from({ length: 81 }, (_, i) => { const x = xMax * i / 80; return `${px(x).toFixed(1)},${py(C.percentile(id, x, p) ?? 0).toFixed(1)}`; }).join(' ');
  const mine = r ? C.tierOf(r.pct).color : '#c9a94e', yx = px(r?.value ?? 0), yy = py(r?.pct ?? 0);
  const across = s.t ? 'longest hold' : s.r ? 'reps' : s.u ? 'your best squeeze (either hand)' : 'est. 1-rep max';
  const up = s.u ? `${p.male ? 'men' : 'women'} aged 20–39` : 'people with your bodyweight, sex, and age who lift weights';
  // Whole numbers under the chart (in kg the exact levels would run into each other).
  const axis = v => s.t ? fmt(id, v) : s.r ? Math.trunc(v) : Math.round(Units.toShown(v));
  const you = r ? `● You: ${fmt(id, r.value)} – stronger than ${betterThan(r.pct)}%` : '● You: No record on file';
  return `<div class="card rank-chart"><h3>Where you sit</h3><p class="sub note">Across: ${across}.</p><p class="sub note">Up: est. % of ${up} that you are stronger than with this particular exercise.</p>
    <svg viewBox="0 0 ${W} ${H}" data-id="${esc(id)}" data-max="${xMax}" role="img" aria-label="${esc(you.slice(2))}">
      ${TIERS.map(t => `<rect x="${L}" y="${py(t.i * 5 + 5)}" width="${R - L}" height="${(B - T) / 20}" fill="${t.color}" opacity=".13"/>`).join('')}
      ${[0, 25, 50, 75, 100].map(y => `<line x1="${L}" x2="${R}" y1="${py(y)}" y2="${py(y)}" stroke="#fff" opacity=".08"/><text x="2" y="${py(y) + 4}">${y}%</text>`).join('')}
      <polyline points="${pts}" fill="none" stroke="#fff" stroke-width="2" stroke-linejoin="round"/>
      ${lv.map((v, k) => `<circle cx="${px(v)}" cy="${py(C.percentile(id, v, p) ?? PCT[k])}" r="4" fill="#fff"/><text x="${px(v)}" y="${H - 4}" text-anchor="middle">${axis(v)}</text>`).join('')}
      <g class="you"><line x1="${yx}" x2="${yx}" y1="${T}" y2="${B}" stroke="${mine}" stroke-width="2" stroke-dasharray="5 4"/><circle cx="${yx}" cy="${yy}" r="7" fill="${mine}"/><circle cx="${yx}" cy="${yy}" r="3" fill="#000"/></g>
      <g class="probe" hidden><line y1="${T}" y2="${B}" stroke-width="2"/><circle r="7"/><circle r="3" fill="#000"/></g></svg>
    <p class="cap" style="color:${mine}" data-you="${esc(you)}">${esc(you)}</p><p class="sub" style="font-size:11px">Drag sideways on the chart to check any point.</p></div>`;
}
/** Moves the chart's reading line under the finger (x = null puts it back on you). */
function probe(svg, clientX) {
  const g = svg.querySelector('.probe'), cap = svg.parentElement.querySelector('.cap'), id = svg.dataset.id;
  g.toggleAttribute('hidden', clientX == null); svg.querySelector('.you').style.opacity = clientX == null ? 1 : .35;
  if (clientX == null) { cap.textContent = cap.dataset.you; cap.style.color = svg.querySelector('.you circle').getAttribute('fill'); return; }
  const b = svg.getBoundingClientRect(), xMax = Number(svg.dataset.max), x = Math.min(xMax, Math.max(0, ((clientX - b.left) / b.width * W - L) / (R - L) * xMax));
  const pct = C.percentile(id, x) ?? 0, t = C.tierOf(pct), cx = L + (R - L) * x / xMax, cy = B - (B - T) * pct / 100, [line, dot, hole] = g.children;
  line.setAttribute('x1', cx); line.setAttribute('x2', cx); line.setAttribute('stroke', t.color);
  for (const c of [dot, hole]) { c.setAttribute('cx', cx); c.setAttribute('cy', cy); }
  dot.setAttribute('fill', t.color);
  cap.textContent = `● ${fmt(id, x)} – stronger than ${betterThan(pct)}% · ${t.label}`; cap.style.color = t.color;
}
on('rendered', () => $$('.rank-chart svg').forEach(svg => {
  let down = false;
  svg.onpointerdown = e => { down = true; svg.setPointerCapture(e.pointerId); probe(svg, e.clientX); };
  svg.onpointermove = e => { if (down) probe(svg, e.clientX); };
  svg.onpointerup = svg.onpointercancel = () => { down = false; probe(svg, null); };
}));

/** The rank sections of an exercise, in order: on the rank screen and (with a title and a link to it) on the exercise's page. */
function rankPanels(id, onPage) {
  const p = DB.profile, s = std(id), fit = fitText(id, p), lv = C.levels(id, p);
  if (!s || !fit || !lv) return [{ key: 'header', html: '<p class="sub">No rank data for this exercise with your current profile.</p>' }];
  const r = C.allRanks().get(id), src = r && source(id, r.value), e = exercise(id), reps = s.r || s.t;
  const best = reps ? 'Your best: ' : s.u ? 'Your best squeeze: ' : 'Your est. 1-rep max: ';
  const head = r ? `<div class="row">${badge(C.tierOf(r.pct), 64)}<div><h2 style="font-size:22px;color:${C.tierOf(r.pct).color}">${C.tierOf(r.pct).label}</h2><p>${C.topLabel(r.pct)}</p><p class="sub" style="font-size:14px">${best}${fmt(id, r.value)}</p></div></div>` : '<p class="sub">Log this exercise to see where you sit.</p>';
  const next = r && TIERS[C.tierOf(r.pct).i + 1], line = (k, v) => `<div class="who"><span class="sub">${k}</span><span>${v}</span></div>`;
  const ai = p.male ? s.ai : 'aif' in s ? s.aif : s.ai, approx = p.male ? s.a : 'af' in s ? s.af : s.a, k = C.ageFactor(p.age, p.male), cw = p.bw == null ? null : compareWeight(p, p.bw, reps);
  const who = s.u ? line('People', `${p.male ? 'Men' : 'Women'} aged 20–39, everyone (not just lifters)`) + line('Body weight', 'not used') + line('Age', 'not used') + line('Data', 'International grip-strength norms, 2.4 million adults (Tomkinson et al. 2025)')
    : line('People', `${p.male ? 'Men' : 'Women'} who lift`) + line('Body weight', p.bw == null ? 'not set' : Units.weightU(p.bw))
      + line('Body fat', bodyFatLabel(p) ? bodyFatLabel(p) + (cw == null || cw === p.bw ? '' : ` (compared as ${Units.estU(cw)})`) : 'not set (no adjustment)')
      + line('Age', p.age == null ? 'not set' : `${p.age}${k >= .995 ? ' (no adjustment)' : ` (levels × ${k.toFixed(2)})`}`)
      + line('Data', ai ? 'Rough estimate from AI-generated databases' : approx ? 'Estimate (see Details)' : 'Published research')
      + (s.d ? line('Weight', e?.e === 'Kettlebell' ? 'per kettlebell' : 'per dumbbell') : '');
  return [
    { key: 'header', html: onPage ? `<div class="card"><div class="row" style="margin-bottom:8px"><h3 class="grow">Your rank</h3>${act('go', 'Rank screen ›', 'blue link', `data-s="rank" data-id="${esc(id)}"`)}</div>${head}</div>` : head },
    { key: 'chart', html: chart(id, p, lv, r) },
    { key: 'levels', html: `<div class="card rank-levels"><h3>The levels for you</h3>${C.LEVEL_NAMES.map((name, i) => {
      const pct = C.percentile(id, lv[i], p) ?? PCT[i], t = C.tierOf(pct), reached = r && r.value >= lv[i];
      return `<div class="row"><div class="grow"><span class="${reached ? '' : 'sub'}"><i class="tick">${reached ? '✓' : ''}</i>${name}</span><span class="row tier" style="color:${t.color}">${badge(t, 18)}${t.label}</span></div><span class="sub small beats">beats ${betterThan(pct)}%</span><b class="val">${fmt(id, lv[i])}</b></div>`;
    }).join('')}${next ? `<p style="color:${next.color};font-size:14px;margin-top:4px">Next rank (${next.label}): ${fmt(id, valueFor(id, next.i * 5, p))}${reps || s.u ? '' : ' est. 1-rep max'}</p>` : ''}</div>` },
    { key: 'compared', html: `<div class="card rank-who"><h3>Who you're compared with</h3>${who}<details><summary class="blue">Details:</summary><p class="sub note">${esc(fit.compared)}</p>${fit.problems.length ? `<p class="small b">Why it's an estimate:</p>${fit.problems.map(x => `<p class="sub note">• ${esc(x)}</p>`).join('')}` : ''}</details></div>` },
    ...(src ? [{ key: 'source', html: `<div class="card"><h3>The set that earned this rank</h3><p class="earned">👑 <b>${e ? Units.set(e.t, src.set) : ''}</b>${src.set.f ? '<span class="red small">&nbsp; (to failure)</span>' : ''}</p>
      <p class="sub small">${src.w.test ? '1 Rep Max test' : esc(src.w.name || 'Routine')} · ${Units.date(src.w.start)} · ${new Date(src.w.start).toLocaleTimeString(undefined, { hour: 'numeric', minute: '2-digit' })}</p>
      ${!reps && !s.u && (src.set.r ?? 1) > 1 ? `<p class="sub small">Est. 1-rep max from this set: ${fmt(id, r.value)}</p>` : ''}</div>` }] : []),
  ];
}
/** The order saved by the Android app (profile.lay.rank, set there by dragging panels); new panels slot in after their usual neighbour. */
function ordered(panels) {
  const out = [...new Set(DB.profile.lay?.rank ?? [])].filter(k => panels.some(x => x.key === k));
  panels.forEach((pn, i) => { if (!out.includes(pn.key)) { const prev = panels.slice(0, i).findLast(x => out.includes(x.key)); out.splice(prev ? out.indexOf(prev.key) + 1 : 0, 0, pn.key); } });
  return out.map(k => panels.find(x => x.key === k));
}
S.rank = st => {
  const e = exercise(st.id); if (!e) return gone();
  return topBar(e.n) + `<div class="scroll rank"><h3>${starred(e)}</h3>${ordered(rankPanels(e.i)).map(x => x.html).join('')}</div>`;
};
panel('exercise', 'rank', 20, st => (C.covers(st.id) && C.levels(st.id) ? rankPanels(st.id, true).map(x => x.html).join('') : ''));

// ---------- The rank pop-up's look ----------
/**
 * A rank going up (the old badge rises and fades, the new one comes up under a green arrow, with turning rays and gold
 * sparks), a first rank, or a rank going down. exercise null = your overall rank. tier and wasTier are tiers or their
 * numbers; wasTier null = first rank. Show it with sheet(html): only its Continue button closes it.
 */
export function rankUpHtml(ex, tier, pct, wasTier) {
  const t = tierAt(tier), was = tierAt(wasTier), down = !!was && t.i < was.i, overall = !ex;
  const title = overall ? (down ? 'OVERALL RANK DOWN' : 'OVERALL RANK UP!') : down ? 'RANK DOWN' : was ? 'RANK UP!' : 'RANKED!';
  const sparks = down ? '' : `<div class="ru-sparks">${Array.from({ length: 24 }, (_, i) => `<i style="--a:${i * 15 + i % 3 * 11.5}deg;--r:${100 + i % 5 * 22}px;--s:${(5 - i % 3) * 2}px;background:${i % 2 ? '#fff' : '#ffd54f'}"></i>`).join('')}</div>`;
  return `<div class="rankup ${down ? 'down' : ''} ${overall ? 'overall' : ''}" style="--c:${t.color}">${down ? '' : '<div class="ru-rays"></div>'}${sparks}
    <b class="ru-title">${title}</b><div class="ru-badges">${overall ? '' : `<span class="ru-arrow">${down ? '▼' : '▲'}</span>`}${was && !overall ? `<span class="ru-old">${badge(was, 150)}</span>` : ''}<span class="ru-new">${badge(t, overall ? 230 : 150)}</span></div>
    <h2>${was && !overall ? `<span class="sub">${was.label} &nbsp;→&nbsp; </span>` : ''}${t.label}</h2><p class="ru-top">${C.topLabel(pct)}</p><p class="sub ru-name">${overall ? 'Your overall rank across all your lifts' : esc(ex.n)}</p>
    ${down && !overall ? '<p class="sub small ru-name">Your best set from your latest routine is now lower than your old record.</p>' : ''}<button class="ru-go" data-pick="">Continue</button></div>`;
}
/** Shows the pop-up (with a buzz where the phone can); resolves when Continue is tapped. */
export function rankUp(ex, tier, pct, wasTier) {
  const html = rankUpHtml(ex, tier, pct, wasTier);
  buzz(html.includes('rankup down') ? [500] : ex ? [80, 60, 80, 60, 300] : [80, 60, 80, 60, 80, 60, 600]);
  return sheet(html);
}

// ---------- How ranks work (Home's "?") ----------
const card = (title, ...rows) => `<div class="card help"><h3>${title}</h3>${rows.join('')}</div>`;
const para = t => `<p>${t}</p>`;
const point = (label, t, color = '') => `<div><b ${color && `style="color:${color}"`}>${label}</b><p class="sub">${t}</p></div>`;
S.rankHelp = () => topBar('How ranks work') + `<div class="scroll"><p class="sub" style="font-size:14px">Every ranked exercise gets a rank from Wood 1 to Legend, based on how strong you are compared with other people who lift. Your muscle ranks and your overall rank are built from those.</p>
  ${card('1. The ranks', para('There are 20 ranks. Each one is a 5% slice of people: Wood 1 is the bottom 5%, Legend is the top 5%.'),
    `<div class="row help-badges">${[0, 3, 6, 9, 12, 15, 18, 19].map(i => badge(TIERS[i], 30)).join('')}</div>`,
    para('Wood → Bronze → Silver → Gold → Platinum → Diamond (each 1, 2, 3), then Champion (top 10%) and Legend (top 5%).'),
    para('"Top 42%" means you\'re stronger than 58% of the people you\'re compared with.'))}
  ${card("2. Who you're compared with",
    point('People who lift', 'Standards for people who train, built from published research and open lifting data (see Sources below), so the bar is higher than for the general public.'),
    point('Your sex and body weight', "You're compared with people of your sex at your body weight (blended between the nearest rows, every 10 lb)."),
    point('Your age', 'Strength peaks from the early 20s to mid 30s. Younger or older, the levels are scaled by how strength changes with age among competition lifters.'),
    point('Grip Dynamometer', "The exception: compared with everyone aged 20–39 of your sex (not just lifters); body weight and age aren't used."),
    point('Body fat', "Optional, picked from five pictures. Strength comes mostly from lean mass, so with more body fat than the typical lifter (picture 3) you're compared as if you weighed a little less, and leaner as if a little more – half the lean-mass difference, as extra weight also helps some lifts. Bodyweight moves go the other way: fat is extra weight to move, so fewer reps are expected. A rough allowance, not research on body fat itself."),
    para('Set your body weight, age, sex and body fat in Settings – ranks need them to be accurate.'), act('go', 'Choose your body fat ›', 'blue link', 'data-s="bodyFat"'))}
  ${card('3. The stars',
    point('★ Gold', "Ranked from published research that measured that exact exercise's 1-rep max in people of your sex, with data that closely fits you.", '#c9a94e'),
    point('★ Blue', "An estimate: an exercise worked out from a similar researched lift (using AI-generated databases checked against the research), a bodyweight move worked out from a strength model, or data that doesn't fully fit you (e.g. your body weight or age is outside the range covered).", '#7fa3c6'),
    point('★ Purple', "A rough estimate from AI-generated databases alone: they disagree, only one covers the exercise, or it's a move the strength model can't work out (e.g. sit-ups). The least accurate of the three colored stars.", '#b48ce8'),
    point('No star', 'Not ranked.'),
    para('Settings → Ranks picks which of these count: Off, Accurate only (gold), All on (gold + blue) or All on + AI (adds purple).'))}
  ${card('4. How a set becomes a number',
    point('Weight & reps', 'Your estimated 1-rep max, using the Wathen formula. Reps above 20 count as 20. A heavier set with fewer reps gives the most accurate estimate.'),
    point('Bodyweight moves', 'The most reps in one set (push-ups, pull-ups, dips, sit-ups…).'),
    point('Dynamometer', 'Your best squeeze with either hand, as in the grip norms. Squeezes take turns, right then left.'),
    point('Never counted', 'Warm-up sets (W). A set logged at 0 lb counts as 1 lb so it still gets a rank.'),
    para("Read each exercise's How to log so you enter the weight the way the data expects (total bar weight, per dumbbell, stack weight…)."))}
  ${card('5. Which number sets your rank',
    point('From routines', 'Your best set in the 24 hours up to the last time you did the exercise. If your best set in a routine more than 24 hours later is weaker, it lowers it; skipping an exercise never does.'),
    point('1 Rep Max tests', 'Your latest test sets the rank. Routines after it can only raise it. Only a weaker test 24 hours or more after a better one lowers it.'),
    point('Rank changes', 'Show as a pop-up the moment you tick the set that causes them, with a 👑 on the set that set a new best.'))}
  ${card('6. Muscle groups and your overall rank',
    point('Muscle group rank', 'The average of two ranked exercises for that muscle – your top two, or the two you pick with ✎.'),
    point('Grip', "With Separate Grip rank on, Grip is its own muscle group that colors your hands: it's ranked from the Grip Dynamometer Test and from exercises whose main muscle is the finger flexors (hangs, carries, holds, pinches, grippers, finger curls), which then count for Grip instead of Forearms. Off, they're all part of Forearms."),
    point('Overall rank', "The average of all your ranked muscle groups. A group with no ranked exercise doesn't count yet."),
    point('Heatmap', 'Each ranked group is colored with its rank, front and back. Grey means not ranked yet.'))}
  ${card('7. The levels', para('Each rank screen lists five levels with the weight you need for each:'),
    C.LEVEL_NAMES.map((n, i) => { const t = C.tierOf(PCT[i]); return `<div class="row help-level"><span>${n}</span><span class="sub small">beats ${betterThan(PCT[i])}%</span>${badge(t, 18)}<span class="small" style="color:${t.color}">${t.label}</span></div>`; }).join(''))}
  ${card('8. Getting accurate ranks', para('• Match imported or new exercises to exactly the same movement – read Proper Form and How to log first.'), para('• Keep your body weight up to date in Settings.'),
    para('• For the truest rank, use 1 Rep Max mode, or log heavy sets of 1–5 reps.'), para("• Tap any rank to see the chart, the levels and exactly who you're compared with."))}
  ${card('9. Sources',
    point('Levels', 'Isenmann et al. 2026, Scientific Reports (CC BY 4.0), 393 people from beginners to elite: squat and deadlift, the spread between levels, and (averaged with Tiggemann et al. 2011 and Rodríguez-Ridao et al. 2020) the gym-goer bench press. Ratios between lifts: Seo et al. 2012, Nieto-Acevedo et al. 2023, Larsen et al. 2021, Massini et al. 2022, Ribeiro et al. 2024, Swinton et al. 2011, Camara et al. 2016, Saeterbakken et al. 2011, Cotterman et al. 2005, Szyszka & Czaplicki 2021, Czaplicki et al. 2019, Piper et al. 2021–2022 (10-rep maxes) and other published studies. Only measured values are used.'),
    point('Body weight and age', 'OpenPowerlifting and OpenWeightlifting competition results (public domain).'),
    point('Bodyweight moves', 'Reps at each share of your max: Nuzzo et al. 2024, Sports Medicine (CC BY 4.0).'),
    point('Estimates', 'Exercises without their own research are estimated from four AI-generated databases, each checked against the research lifts.'),
    point('Grip', 'Tomkinson et al. 2025, Journal of Sport and Health Science (CC BY 4.0): grip norms from 2.4 million adults in 69 countries.'),
    point('Exercises', 'Names, equipment and muscles: Free Exercise DB (Unlicense). Directions: written for Loadout, some adapted from wger.de contributors (CC BY-SA 3.0/4.0 or CC0).'))}</div>`;

// ---------- Body fat: five pictures, tap the one that looks most like you ----------
S.bodyFat = () => {
  const p = DB.profile, sex = p.male ? 'm' : 'f', lift = p.bw == null ? null : compareWeight(p, p.bw, false), reps = p.bw == null ? null : compareWeight(p, p.bw, true);
  return topBar('Body fat') + `<div class="scroll"><p class="sub small">Choose by picture, or by body fat percentage if you know it. Ranks allow for it, since strength comes from lean muscle.</p>
    ${C.BODY_FAT[sex].map((range, i) => `<button class="bf ${p.bf === i + 1 ? 'on' : ''}" data-a="bodyFat" data-v="${i + 1}" aria-pressed="${p.bf === i + 1}"><img src="img/bodyfat/${sex}${i + 1}.webp" alt="Body shape ${i + 1} of 5" width="96" height="76"><b>Body fat ${range}</b></button>`).join('')}
    <button class="bf ${bodyFatLabel(p) ? '' : 'on'}" data-a="bodyFat" data-v="" aria-pressed="${!bodyFatLabel(p)}"><b>Not set (no adjustment)</b></button>
    <p class="sub small">${lift != null && lift !== p.bw ? `With this choice, at ${Units.weightU(p.bw)} your lifts are ranked as if you weighed ${Units.estU(lift)}, and bodyweight moves as if ${Units.estU(reps)}. ` : ''}Picture 3 is the typical lifter and changes nothing. With more body fat you're compared as if you weighed a little less, and leaner as if a little more. Bodyweight moves go the other way: fat is extra weight to move, so fewer reps are expected.</p></div>`;
};
/** Tapping your current picture clears it, as in the app. Saved as profile.bf (1 to 5), or no bf at all. */
A.bodyFat = async d => {
  const n = Number(d.v);
  if (n && DB.profile.bf !== n) DB.profile.bf = n; else delete DB.profile.bf;
  await put('profile'); emit('profile'); redraw();
};

Object.assign(api, { rankUpHtml, rankUp, tierRow, rankChangeRow, rankMap, valueFor, rankSource: source, betterThan });
