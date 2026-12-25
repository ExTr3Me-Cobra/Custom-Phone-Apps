// Home: your rank, totals, calendar, the Exercises button and your completed routines.
import * as C from '../core.js';
import { DB, Units, exercise } from '../core.js';
import { A, S, act, api, bodyMap, esc, go, listed, panelsHtml, plural, redraw, setProfile, stat, topBar } from '../ui.js';
import { homeRankCard } from './ranks.js';

/** The completed-routines list starts closed every time the app opens, and stays as you left it while it's open. */
let showDone = false, showCal = false, calMonth = 0;
/** A month calendar; days with a logged routine are filled blue, today is ringed. */
function calendar() {
  const now = new Date(), m = new Date(now.getFullYear(), now.getMonth() + calMonth, 1), days = new Date(m.getFullYear(), m.getMonth() + 1, 0).getDate();
  const hit = new Set(DB.workouts.map(w => new Date(w.start).toDateString())), day = i => new Date(m.getFullYear(), m.getMonth(), i + 1).toDateString();
  const cells = Array.from({ length: days }, (_, i) => `<span class="${hit.has(day(i)) ? 'hit' : day(i) === now.toDateString() ? 'today' : ''}">${i + 1}</span>`);
  const count = cells.filter(c => c.includes('hit')).length;
  return `<div class="row cal-head">${act('cal', '‹', '', 'data-v="-1" aria-label="Previous month"')}<b class="grow center">${m.toLocaleDateString(undefined, { month: 'long', year: 'numeric' })}</b>${act('cal', '›', '', 'data-v="1" aria-label="Next month"')}</div>
    <div class="cal">${[...'SMTWTFS'].map(d => `<span class="h">${d}</span>`).join('')}${'<span></span>'.repeat(m.getDay())}${cells.join('')}</div>
    <p class="sub center" style="font-size:12px;margin-top:4px">${plural(count, 'routine day')} this month</p>`;
}
/** A finished workout as a card (also used by the full history list in workout.js). */
export const workoutCard = w => `<button class="card wcard" data-a="workout" data-id="${esc(w.id)}"><div class="row"><div class="grow"><h3>${esc(w.name)}</h3><p class="sub small">${Units.date(w.start)}</p></div><div class="map">${bodyMap(C.muscleLoad(w))}</div></div>
  <div class="stats">${stat('Time', Units.duration((w.end ?? w.start) - w.start))}${stat('Volume', Units.volume(C.volume(w)))}${stat('Sets', C.doneSets(w))}</div>
  ${w.items.slice(0, 4).map(i => `<p class="sub line">${i.sets.length} × ${esc(exercise(i.ex)?.n ?? '?')}</p>`).join('')}${w.items.length > 4 ? `<p class="sub line">+ ${w.items.length - 4} more</p>` : ''}</button>`;

S.home = () => {
  const r = DB.profile.range, midnight = new Date().setHours(0, 0, 0, 0), since = r === 'all' ? -Infinity : r === 'today' ? midnight : Date.now() - 7 * 864e5;
  const shown = DB.workouts.filter(w => w.start >= since), n = DB.workouts.length;
  return topBar('Home', S.share ? act('go', 'Share', '', 'data-s="share"') : '', act('go', '?', 'help', 'data-s="rankHelp" aria-label="How ranks work"')) + `<div class="scroll home">${homeRankCard()}
    <div class="card"><div class="row"><div class="seg">${[['today', 'Today'], ['week', 'This week'], ['all', 'All time']].map(([v, l]) => act('range', l, r === v || (v === 'week' && !['today', 'all'].includes(r)) ? 'on' : '', `data-v="${v}"`)).join('')}</div><span class="grow"></span>${act('calendar', `📅 ${showCal ? '▴' : '▾'}`, 'cal-toggle', `aria-label="Calendar" aria-expanded="${showCal}"`)}</div>
      <div class="stats">${stat('Routines', shown.length)}${stat('Time', Units.duration(shown.reduce((s, w) => s + (w.end ?? w.start) - w.start, 0)))}${stat('Volume', Units.volume(shown.reduce((s, w) => s + C.volume(w), 0)))}</div>${showCal ? calendar() : ''}</div>
    ${panelsHtml('home', {})}${act('library', `💪&nbsp; Exercises (${listed().length})`, 'btn')}
    ${n ? `<button class="btn drop ${showDone ? 'open' : ''}" data-a="done" aria-expanded="${showDone}">✅&nbsp; Completed Routines (${n})<span class="blue">▼</span></button>
      ${showDone ? [...DB.workouts].sort((a, b) => b.start - a.start).slice(0, 10).map(workoutCard).join('') + act('history', 'See All Routines', 'btn') : ''}`
    : `<div class="welcome"><h2>Welcome to Loadout 💪</h2><p class="sub">Build a routine on the Workout tab, start it, and log your sets. Your routines show up here.</p>${act('tab', 'Go to Workout', 'btn go', 'data-v="workout"')}
      <p class="sub small">To look around first, load sample data. It comes off in one tap.</p>${act('sample', 'Load sample data', 'btn')}${act('import', 'Import a Loadout backup', 'btn')}</div>`}</div>`;
};
Object.assign(A, {
  range: d => { setProfile({ range: d.v }); redraw(); }, calendar: () => { showCal = !showCal; calMonth = 0; redraw(); }, cal: d => { calMonth += Number(d.v); redraw(); },
  done: () => { showDone = !showDone; redraw(); }, library: () => go('library'),
});

api.workoutCard = workoutCard;
