// The exercise list (and picker) and one exercise's page.
import * as C from '../core.js';
import { DB, Units, exercise } from '../core.js';
import { $, $$, A, Ch, I, S, act, api, back, badge, bigPic, bodyMap, esc, go, gone, listed, on, panelsHtml, plural, rankText, starred, thumb, top, topBar } from '../ui.js';

// ---------- Exercise list ----------
const EQUIPMENT = ['Barbell', 'Dumbbell', 'Cable', 'Machine', 'Kettlebell', 'Bodyweight', 'EZ Bar', 'Bands', 'Medicine Ball', 'Exercise Ball', 'Foam Roll', 'Other'];
const exRow = (e, st) => `<div class="exrow ${st.sel?.includes(e.i) ? 'on' : ''}"><button class="grow" data-a="${st.pick ? 'pick' : 'exercise'}" data-id="${esc(e.i)}">${thumb(e)}<span><span style="font-size:17px">${starred(e)}</span><br><span class="sub small">${C.titleCase(e.p?.[0] ?? 'Other')} · ${esc(e.e)}</span></span></button>${st.pick ? act('exercise', 'Info', 'info', `data-id="${esc(e.i)}"`) : ''}</div>`;
function listHtml(st) {
  const words = (st.q ?? '').toLowerCase().split(' ').filter(Boolean);
  const hit = listed().filter(e => (!st.eq || e.e === st.eq) && (!st.mu || C.shownGroup(e) === st.mu) && words.every(w => e.n.toLowerCase().includes(w) || e.p?.some(m => m.includes(w)) || e.e.toLowerCase().includes(w) || Object.entries(C.muscles(e)).some(([m, v]) => v >= .7 && m.toLowerCase().includes(w))))
    .sort((a, b) => a.n.toLowerCase() < b.n.toLowerCase() ? -1 : 1);
  const plain = !words.length && !st.eq && !st.mu, recent = plain ? [...new Set(DB.workouts.flatMap(w => w.items.map(i => i.ex)))].slice(0, 8).map(exercise).filter(Boolean) : [];
  return `${recent.length ? `<h4>Recent Exercises</h4>${recent.map(e => exRow(e, st)).join('')}` : ''}<h4>${plain ? `All Exercises (${hit.length})` : `${hit.length} found`}</h4>${hit.map(e => exRow(e, st)).join('')}`;
}
const pickLabel = st => st.confirm ? `${st.confirm} (${st.sel.length})` : `Add ${plural(st.sel.length, 'exercise')}`;
S.library = st => {
  const opt = (l, v, all) => `<option value="">${all}</option>${l.map(x => `<option value="${x}" ${x === v ? 'selected' : ''}>${C.titleCase(x)}</option>`).join('')}`;
  return topBar(st.title ?? 'Exercises') + `<div class="filters"><input type="search" id="q" data-in="q" placeholder="Search exercise" value="${esc(st.q)}" autocomplete="off" aria-label="Search exercise" enterkeyhint="search"><select id="eq" data-ch="filter" class="${st.eq ? 'on' : ''}" aria-label="Equipment">${opt(EQUIPMENT, st.eq, 'All Equipment')}</select><select id="mu" data-ch="filter" class="${st.mu ? 'on' : ''}" aria-label="Muscle">${opt([...Object.keys(C.GROUPS), C.GRIP].sort(), st.mu, 'All Muscles')}</select></div>
    <div class="scroll list" id="list">${listHtml(st)}</div>${st.multi ? `<div style="padding:10px 16px calc(var(--bot) + 10px)" id="pickbar" ${st.sel.length ? '' : 'hidden'}>${act('pickDone', pickLabel(st), 'btn go')}</div>` : ''}`;
};

// ---------- One exercise ----------
const RANGES = [['1M', 1], ['3M', 3], ['1Y', 12], ['All', 0]];
function chart(st, e) {
  const keys = C.metricsFor(e.t), key = st.metric ?? keys[0], m = C.METRICS[key], months = st.months ?? 3;
  const since = months ? new Date(new Date().setMonth(new Date().getMonth() - months)).setHours(0, 0, 0, 0) : -Infinity;
  const all = C.sessions(e.i).map(s => [s.w.start, m.of(s.sets)]).filter(p => p[1] > 0), pts = all.filter(p => p[0] >= since);
  const seg = (list, on, a) => `<div class="seg wide" style="margin-top:8px">${list.map(([l, v]) => act(a, l, v === on ? 'on' : '', `data-v="${v}"`)).join('')}</div>`;
  if (!all.length) return '<p class="sub">No data yet. Log this exercise to see your progress.</p>';
  let g = '<p class="sub" style="padding:40px 0;text-align:center">Nothing logged in this time.</p>';
  if (pts.length) {
    const at = Math.min(st.at ?? pts.length - 1, pts.length - 1), W = Math.min(innerWidth, 640) - 64, H = 200, L = 44, vs = pts.map(p => p[1]), lo0 = Math.min(...vs), hi0 = Math.max(...vs), pad = (hi0 - lo0 || Math.max(1, hi0 * .2)) * .15, lo = lo0 - pad, hi = hi0 + pad;
    const x = i => pts.length === 1 ? L + (W - L) / 2 : L + (W - L - 8) * i / (pts.length - 1), y = v => 176 - (v - lo) / (hi - lo) * 166, isW = ['E1RM', 'MAX_WEIGHT', 'VOLUME'].includes(key), axis = v => isW ? Math.round(Units.toShown(v)) : key === 'TIME' ? Units.time(v) : Math.round((key === 'DISTANCE' ? Units.distShown(v) : v) * 10) / 10;
    g = `<h2>${m.show(pts[at][1])}</h2><p class="sub small">${Units.date(pts[at][0])}</p><svg class="chart" viewBox="0 0 ${W} ${H}" data-a="chart" data-n="${pts.length}">${[0, 1, 2, 3].map(k => { const v = lo + (hi - lo) * k / 3; return `<line x1="${L}" x2="${W}" y1="${y(v)}" y2="${y(v)}" stroke="#2c2c2e"/><text x="0" y="${y(v) + 4}">${axis(Math.max(0, v))}</text>`; }).join('')}
      <text x="${L}" y="197">${Units.shortDate(pts[0][0])}</text>${pts.length > 1 ? `<text x="${W}" y="197" text-anchor="end">${Units.shortDate(pts.at(-1)[0])}</text>` : ''}<polyline fill="none" stroke="#2d8cff" stroke-width="3" stroke-linejoin="round" points="${pts.map((p, i) => `${x(i)},${y(p[1])}`).join(' ')}"/>${pts.map((p, i) => `<circle cx="${x(i)}" cy="${y(p[1])}" r="${i === at ? 6 : 4}" fill="${i === at ? '#fff' : '#2d8cff'}"/>`).join('')}</svg>`;
  }
  return g + (keys.length > 1 ? seg(keys.map(k => [C.METRICS[k].label.replace('Est. 1-rep max', 'Est. 1RM'), k]), key, 'metric') : '') + seg(RANGES, months, 'months');
}
S.exercise = st => {
  const e = exercise(st.id); if (!e) return gone();
  const lv = C.covers(e.i) ? C.levels(e.i) : null, r = lv && C.allRanks().get(e.i), f = lv && C.fit(e.i), ses = C.sessions(e.i).reverse();
  const pic = bigPic(e) ? `<img class="hero" src="${bigPic(e)}" alt="" data-hero>` : '';
  const ms = Object.entries(C.muscles(e)).sort((a, b) => b[1] - a[1]);
  return topBar('Exercise') + `<div class="scroll">${pic}<div><h2>${starred(e)}</h2><p class="sub">${esc(e.e)} · ${C.titleCase(e.p?.[0] ?? 'Other')}</p></div>
    <div class="card"><h3 style="margin-bottom:8px">Progress</h3><div id="chart">${chart(st, e)}</div></div>
    ${lv ? `<div class="card"><h3>Your rank</h3>${r ? `<div class="row" style="margin:8px 0">${badge(C.tierOf(r.pct), 64)}<div><b>${rankText(r.pct)}</b><p class="sub small">From ${C.formatRanked(e.i, r.value)}</p></div></div>` : '<p class="sub small" style="margin:6px 0">Log this exercise to get ranked.</p>'}
      <div class="levels">${C.LEVEL_NAMES.map((n, i) => `<div><span>${n} <span class="sub small">stronger than ${[5, 20, 50, 80, 95][i]}%</span></span><b>${C.formatRanked(e.i, lv[i])}</b></div>`).join('')}</div><p class="sub small" style="margin-top:6px">${C.isReps(e.i) ? 'Reps' : C.isTimed(e.i) ? 'Seconds held' : 'Estimated 1-rep max'} for lifters of your sex${C.isFlat(e.i) ? '' : ', body weight and age'}.${f.problems.length ? ' Blue ★: an estimate.' : ''}</p></div>` : ''}
    <div class="card"><h3>Muscles</h3><div class="card black">${bodyMap(C.muscles(e))}</div><p class="sub small">${ms.slice(0, 6).map(([m, v]) => `${esc(C.titleCase(m))} ${Math.round(v * 100)}%`).join(' · ')}</p></div>
    ${panelsHtml('exercise', st)}${e.h?.length ? `<div class="card"><h3>Proper form</h3><ol>${e.h.map(x => `<li>${esc(x)}</li>`).join('')}</ol></div>` : ''}
    ${ses.length ? `<div class="card"><h3>History</h3>${ses.slice(0, 10).map(s => `<button data-a="workout" data-id="${esc(s.w.id)}" style="display:block;width:100%;padding:10px 0;border-top:1px solid var(--card2)"><span class="sub small">${Units.date(s.w.start)}</span><br>${s.sets.map(x => Units.set(e.t, x)).join(', ')}</button>`).join('')}</div>` : ''}</div>`;
};
const drawChart = () => { $('#chart').innerHTML = chart(top(), exercise(top().id)); };
api.pickExercises = ({ title = 'Add Exercises', multi = true, confirm: label } = {}) => new Promise(ok => {
  let done = false;
  go('library', { title, pick: true, multi, sel: [], confirm: label, done: ids => { done = true; ok(ids); }, cancel: () => { if (!done) ok(null); } });
});
on('rendered', st => { $$('[data-hero]').forEach(i => { i.onerror = () => i.remove(); }); });
Object.assign(A, {
  pick: (d, el) => {
    const st = top();
    if (!st.multi) return back(1, () => queueMicrotask(() => st.done([d.id])));
    const i = st.sel.indexOf(d.id); if (i < 0) st.sel.push(d.id); else st.sel.splice(i, 1);
    $$('[data-a="pick"]').forEach(b => b.dataset.id === d.id && b.parentElement.classList.toggle('on', i < 0));
    $('#pickbar').hidden = !st.sel.length; $('#pickbar button').textContent = pickLabel(st);
  },
  pickDone: () => { const st = top(); back(1, () => queueMicrotask(() => st.done(st.sel))); },
  metric: d => { Object.assign(top(), { metric: d.v, at: undefined }); drawChart(); }, months: d => { Object.assign(top(), { months: Number(d.v), at: undefined }); drawChart(); },
  chart: (d, el, ev) => { const b = el.getBoundingClientRect(), n = Number(d.n); top().at = n < 2 ? 0 : Math.min(n - 1, Math.max(0, Math.round((ev.clientX - b.left - 44) / (b.width - 52) * (n - 1)))); drawChart(); },
});
let searchTimer;
I.q = el => { top().q = el.value; clearTimeout(searchTimer); searchTimer = setTimeout(() => { if (top().s === 'library') { $('#list').innerHTML = listHtml(top()); $('#list').scrollTop = 0; } }, 120); };
Ch.filter = el => { top()[el.id] = el.value; el.classList.toggle('on', !!el.value); $('#list').innerHTML = listHtml(top()); $('#list').scrollTop = 0; };
