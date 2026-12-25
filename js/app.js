// Loadout on the web. Starts everything: the kit (ui.js), the logic (core.js) and each feature (js/f).
import { DB } from './core.js';
import * as Body from './bodymap.js';
import { state, start, embedded, $ } from './ui.js';
import './f/home.js';
import './f/workout.js';
import './f/library.js';
import './f/settings.js';
import './f/ranks.js';
import './f/badges.js';
import './f/onerm.js';
import './f/tools.js';
import './f/welcome.js';
import './f/share.js';
import './f/bin.js';
import './f/sync.js';
import './f/hevy.js';
import './f/aipics.js';

async function boot() {
  const json = f => fetch(f).then(r => { if (!r.ok) throw new Error(f); return r.json(); });
  const [ex, st, body, th] = await Promise.all(['data/exercises.json', 'data/standards.json', 'data/body.json', 'data/thumbs.json'].map(json));
  // PERSONAL-USE (removable): the Android app's default rank table (tools/build_standards.py). Anything it leaves out
  // keeps its V1 standard, and without the file the site ranks with V1 alone.
  const newest = await json('data/personal/standards.json').catch(() => []);
  state.builtIn = ex; state.thumbs = th; state.thumbAt = new Map(th.names.map((n, i) => [n, i])); DB.standards = new Map([...st, ...newest].map(s => [s.i, s]));
  await Body.init(body);
  await start();
  if (!embedded && 'serviceWorker' in navigator) navigator.serviceWorker.register('sw.js').catch(() => {});
}
boot().catch(e => { console.error(e); $('#screen').innerHTML = '<p class="boot">Loadout couldn\'t load. Check your connection and reopen it.</p>'; });
