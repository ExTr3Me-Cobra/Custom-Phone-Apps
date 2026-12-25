// Home: your rank, totals, calendar and recent workouts.
import * as C from '../core.js';
import { DB, Units, TIERS, exercise } from '../core.js';
import { A, api, S, act, badge, bodyMap, esc, go, listed, panelsHtml, plural, rankText, redraw, setProfile, starred, stat, top, topBar } from '../ui.js';

// ---------- Home ----------
let showGroups = false, showCal = false, calMonth = 0;
const REVERSED = [...TIERS].reverse();
function rankCard() {
  const p = DB.profile;
  if (!C.rankMode(p)) return '';
  const ranks = C.allRanks(), groups = C.groupRanks(ranks), all = C.overall(ranks);
  if (all == null) return `<div class="card"><h3>Your rank</h3><p class="sub small">${p.bw == null
    ? 'Add your body weight and age in Settings, then log an exercise marked ★ to see how you rank against other lifters.'
    : 'Log an exercise marked ★ to get ranked against other lifters your size, age and sex.'}</p>${p.bw == null ? act('tab', 'Open Settings', 'btn', 'data-v="settings" style="margin-top:10px"') : ''}</div>`;
  const t = C.tierOf(all), levels = {}, colors = {}, list = Object.entries(groups).sort((a, b) => b[1].pct - a[1].pct);
  const paint = (m, pct) => { levels[m] = Math.max(.01, pct / 100); colors[m] = C.tierOf(pct).color; };
  for (const [g, v] of list) if (g === C.GRIP) paint(C.HANDS, v.pct); else for (const m in C.GROUPS[g]) if (!(p.grip && m === C.HANDS)) paint(m, v.pct);
  return `<div class="card"><div class="row">${badge(t, 84)}<div><p class="sub small">Current overall rank</p><h2 style="color:${t.color}">${t.label}</h2><p>${C.topLabel(all)}</p><p class="sub small">Average of your ${plural(list.length, 'muscle group')}</p></div></div>
    ${bodyMap(levels, colors)}<div class="bar" style="background:linear-gradient(90deg,${TIERS.map(x => x.color)})"></div><div class="row small sub"><span class="grow">Wood</span><span>Legend</span></div>
    ${act('groups', showGroups ? 'Hide Muscle Group Rankings ▴' : 'Show Muscle Group Rankings ▾', 'blue', 'style="min-height:44px"')}
    ${showGroups ? list.map(([g, v]) => `<div class="group"><div class="row"><b class="grow">${C.titleCase(g)}</b>${badge(C.tierOf(v.pct), 24)}<b class="small">${rankText(v.pct)}</b></div>${v.top.map(r => `<button class="ex" style="border-color:${C.tierOf(r.pct).color}" data-a="exercise" data-id="${esc(r.ex.i)}"><span class="grow">${starred(r.ex)}</span>${rankText(r.pct)}</button>`).join('')}</div>`).join('')
      + `<h3 style="margin:14px 0 6px">Rank Guide</h3>${REVERSED.map(x => `<div class="row small" style="padding:2px 0">${badge(x, 26)}<span>${x.label} (Top ${100 - x.i * 5}%)</span></div>`).join('')}` : ''}</div>`;
}
function calendar() {
  const now = new Date(), m = new Date(now.getFullYear(), now.getMonth() + calMonth, 1), days = new Date(m.getFullYear(), m.getMonth() + 1, 0).getDate();
  const hit = new Set(DB.workouts.map(w => new Date(w.start).toDateString()));
  const cells = Array.from({ length: days }, (_, i) => { const d = new Date(m.getFullYear(), m.getMonth(), i + 1).toDateString(); return `<span class="${hit.has(d) ? 'hit' : d === now.toDateString() ? 'today' : ''}">${i + 1}</span>`; });
  return `<div class="row" style="margin-top:12px">${act('cal', '‹', 'dots', 'data-v="-1" aria-label="Previous month"')}<b class="grow center">${m.toLocaleDateString(undefined, { month: 'long', year: 'numeric' })}</b>${act('cal', '›', 'dots', 'data-v="1" aria-label="Next month"')}</div>
    <div class="cal">${[...'SMTWTFS'].map(d => `<span class="h">${d}</span>`).join('')}${'<span></span>'.repeat(m.getDay())}${cells.join('')}</div>`;
}
/** A finished workout as a card (also used by the full history list in workout.js). */
export const workoutCard = w => `<button class="card" data-a="workout" data-id="${esc(w.id)}"><div class="row"><div class="grow"><h3>${esc(w.name)}</h3><p class="sub small">${Units.date(w.start)}</p></div><div style="width:82px">${bodyMap(C.muscleLoad(w))}</div></div>
  <div class="stats" style="margin:8px 0">${stat('Time', Units.duration((w.end ?? w.start) - w.start))}${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', C.doneSets(w))}</div>
  <p class="sub small">${w.items.slice(0, 4).map(i => `${i.sets.length} × ${esc(exercise(i.ex)?.n ?? '?')}`).join('<br>')}${w.items.length > 4 ? `<br>+ ${w.items.length - 4} more` : ''}</p></button>`;

S.home = () => {
  const r = DB.profile.range, midnight = new Date().setHours(0, 0, 0, 0), since = r === 'all' ? -Infinity : r === 'today' ? midnight : Date.now() - 7 * 864e5;
  const shown = DB.workouts.filter(w => w.start >= since);
  return topBar('Home') + `<div class="scroll">${rankCard()}<div class="card"><div class="row" style="margin-bottom:12px"><div class="seg">${[['today', 'Today'], ['week', 'This week'], ['all', 'All time']].map(([v, l]) => act('range', l, r === v ? 'on' : '', `data-v="${v}"`)).join('')}</div><span class="grow"></span>${act('calendar', `📅 ${showCal ? '▴' : '▾'}`, 'dots', 'aria-label="Calendar"')}</div>
    <div class="stats">${stat('Routines', shown.length)}${stat('Time', Units.duration(shown.reduce((s, w) => s + (w.end - w.start), 0)))}${stat('Volume', Units.volume(shown.reduce((s, w) => s + C.volume(w), 0)))}</div>${showCal ? calendar() : ''}</div>
    ${panelsHtml('home', {})}${act('library', `Exercises (${listed().length})`, 'btn')}
    ${DB.workouts.length ? `<h3 style="margin-top:6px">Completed Routines (${DB.workouts.length})</h3>${DB.workouts.slice(0, 5).map(workoutCard).join('')}${DB.workouts.length > 5 ? act('history', 'See All Routines', 'btn') : ''}`
    : `<div class="card"><h3>Welcome to Loadout</h3><p class="sub" style="margin:6px 0 12px">Build a routine on the Workout tab, start it, and log your sets. To look around first, load sample data; it comes off in one tap.</p>${act('tab', 'Go to Workout', 'btn go', 'data-v="workout"')}<div style="height:8px"></div>${act('sample', 'Load sample data', 'btn')}${act('import', 'Import a Loadout backup', 'btn', 'style="margin-top:8px"')}</div>`}</div>`;
};
Object.assign(A, {
  range: d => { setProfile({ range: d.v }); redraw(); }, groups: () => { showGroups = !showGroups; redraw(); }, calendar: () => { showCal = !showCal; redraw(); }, cal: d => { calMonth += Number(d.v); redraw(); },
  library: () => go('library'),
});

api.workoutCard = workoutCard;
