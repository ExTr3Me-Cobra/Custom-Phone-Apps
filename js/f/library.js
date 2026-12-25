// The exercise list (and picker), one exercise's page with its movable panels and progress chart, your own pictures,
// and creating, editing, linking and deleting exercises. Ported from Exercises.kt, Chart.kt, Panels.kt, Pictures.kt and StackChip.kt.
//
// Screens: library ({title, pick, multi, sel, confirm, only, done, cancel}), exercise ({id}), editExercise ({id} | {copyOf} | {}).
// Recycle Bin kinds: 'exercise' {exercise, key}, 'edit' {exercise}, 'picture' {id, key}. A binned picture's file is kept in the
// store as picture id [key] ('bin:' + a random id, so the saved key is 'pic:bin:…') until it is restored.
import * as C from '../core.js';
import { DB, Units, exercise } from '../core.js';
import * as Body from '../bodymap.js';
import { $, $$, A, Ch, I, S, act, api, back, bigPic, bodyMap, buzz, choose, confirm, depth, emit, esc, fileJson, go, gone, isIOS, listed, on, panelsHtml, persist, picBlob, picUrl, pickPhoto, plural, put, redraw, reindex, restorer, setFileJson, setPic, setProfile, sheet, starred, state, thumb, toast, top, topBar, trash } from '../ui.js';

/** How far back progress charts show: the same for every exercise. unit: 0 weeks, 1 months, 2 years. */
persist('chartRange', { count: 3, unit: 1 });

const EQUIPMENT = ['Barbell', 'Dumbbell', 'Cable', 'Machine', 'Kettlebell', 'Bodyweight', 'EZ Bar', 'Bands', 'Medicine Ball', 'Exercise Ball', 'Foam Roll', 'Other'];
export const TYPE_LABEL = { WEIGHT: 'Weight & reps', BODYWEIGHT: 'Bodyweight (reps only)', TIMED: 'Timed hold', CARDIO: 'Cardio (distance & time)', WEIGHT_TIME: 'Weight & time' };
const METRIC_LABEL = k => k === 'MAX_WEIGHT' ? 'Heaviest weight' : C.METRICS[k].label;
const mainMuscle = e => e.p?.[0] ? C.titleCase(e.p[0]) : 'Other';
/** "biceps (long head)" -> "Biceps (Long Head)". */
export const muscleLabel = m => m.split(' ').map(w => { const i = w.search(/[a-z]/i); return i < 0 || w === '&' || w === 'TFL' ? w : w.slice(0, i) + w[i].toUpperCase() + w.slice(i + 1); }).join(' ');
const isEdited = id => DB.edited.some(x => x.i === id);
const groupName = g => g === C.GRIP ? 'Grip' : C.titleCase(g);
/** Whole-number shares of the total that add up to exactly 100 (largest remainder). */
function sharesOf(values) {
  const total = values.reduce((a, b) => a + b, 0); if (!(total > 0)) return values.map(() => 0);
  const raw = values.map(v => v / total * 100), out = raw.map(Math.floor);
  raw.map((v, i) => i).sort((a, b) => (raw[b] - out[b]) - (raw[a] - out[a])).slice(0, 100 - out.reduce((a, b) => a + b, 0)).forEach(i => out[i]++);
  return out;
}
/** A confirmation whose text has paragraphs. */
const confirmLong = (text, yes) => sheet(`<p style="white-space:pre-line">${esc(text)}</p><button class="btn red" data-pick="y">${esc(yes)}</button><button class="btn sub" data-pick="">Cancel</button>`).then(Boolean);

// ---------- Saving exercises ----------
/** The exercise as it is saved: without the marks the app adds while running. */
const plain = e => { const o = { ...e }; delete o.custom; return o; };
/** Saves a changed exercise: your own, or your version of a built-in one. */
async function saveExercise(e) {
  const key = e.custom ? 'custom' : 'edited', o = plain(e), i = DB[key].findIndex(x => x.i === o.i);
  if (i < 0) DB[key].push(o); else DB[key][i] = o;
  reindex(); await put(key);
}
/** Puts a built-in exercise back the way it came; your version goes to the Recycle Bin. */
async function resetExercise(id) {
  const i = DB.edited.findIndex(x => x.i === id); if (i < 0) return;
  const [old] = DB.edited.splice(i, 1);
  reindex(); await put('edited'); await trash('edit', old.n, { exercise: old });
}
const used = (list, id) => list.some(x => x.items.some(i => i.ex === id));
/**
 * Deletes your own exercise; it (and your picture of it) goes to the Recycle Bin. It's taken out of your saved routines.
 * If you've logged it, it stays, hidden from the list, so your history keeps its name and picture.
 */
async function deleteCustom(id) {
  const e = exercise(id), i = DB.custom.findIndex(x => x.i === id); if (!e || i < 0) return;
  const blob = picUrl(id) ? await picBlob(id) : null, key = blob ? `bin:${C.newId()}` : null;
  if (key) await setPic(key, blob);
  await trash('exercise', e.n, { exercise: plain(e), key });
  if (used(DB.routines, id)) { for (const r of DB.routines) r.items = r.items.filter(x => x.ex !== id); put('routines'); }
  if (used(DB.workouts, id)) DB.custom[i] = { ...DB.custom[i], x: 1 };
  else { DB.custom.splice(i, 1); if (blob) { await setPic(id, null); markOwn(id, false); } }
  reindex(); await put('custom');
}
/** Moves everything logged or planned with your exercise [from] onto [to] (workouts, the one in progress, routines, Hevy matches, the 1 Rep Max list), then deletes [from]. */
async function mergeExercise(from, to) {
  if (from === to) return;
  const swap = list => { for (const x of list) for (const i of x.items) if (i.ex === from) i.ex = to; };
  swap(DB.workouts); swap(DB.routines); if (DB.active) swap([DB.active]);
  const hevy = fileJson('hevy_map.json', null), list = fileJson('onerm_list.json', null);
  if (hevy) { for (const k in hevy) if (hevy[k] === from) hevy[k] = to; DB.files['hevy_map.json'] = JSON.stringify(hevy); }
  if (list) DB.files['onerm_list.json'] = JSON.stringify([...new Set(list.map(x => x === from ? to : x))]);
  await put('workouts', 'routines', 'active', 'files');
  await deleteCustom(from); emit('profile');
}
/** Stops a restore, leaving the thing in the bin, and says why. */
function cant(why) { toast(why, 5000); throw new Error(why); }
restorer('exercise', async d => { await saveExercise({ ...d.exercise, x: 0, custom: true }); if (d.key) await pictureBack(d.exercise.i, d.key); });
restorer('edit', d => state.builtIn.some(e => e.i === d.exercise.i) ? saveExercise(d.exercise) : cant('The exercise these changes belong to no longer exists.'));
restorer('picture', async d => {
  const e = exercise(d.id) ?? cant('The exercise this picture belongs to no longer exists.');
  if (picUrl(d.id)) await binPicture(e);   // a picture it has now goes to the bin in its place
  await pictureBack(d.id, d.key);
});

// ---------- Your own pictures ----------
/** The Android app's list of which saved pictures are your own photos, kept up to date so backups match. */
const ownName = id => `${id.replace(/[^A-Za-z0-9_-]/g, '_')}.jpg`;
/** Is this exercise's saved picture your own photo (not an AI picture made on this phone)? */
export const isOwn = id => !!picUrl(id) && fileJson('own_photos.json', []).includes(ownName(id));
export function markOwn(id, mine) {
  const name = `${id.replace(/[^A-Za-z0-9_-]/g, '_')}.jpg`, s = new Set(fileJson('own_photos.json', []));
  if (mine === s.has(name)) return;
  if (mine) s.add(name); else s.delete(name);
  setFileJson('own_photos.json', [...s].sort());
}
/** Saved pictures are small, as in the app: the middle square, 512 x 512 at most. */
async function square(blob) {
  const img = await createImageBitmap(blob), side = Math.min(img.width, img.height), size = Math.min(512, side), c = document.createElement('canvas');
  c.width = c.height = size;
  c.getContext('2d').drawImage(img, (img.width - side) / 2, (img.height - side) / 2, side, side, 0, 0, size, size);
  return new Promise(ok => c.toBlob(ok, 'image/jpeg', .82));
}
async function binPicture(e) {
  const key = `bin:${C.newId()}`;
  await setPic(key, await picBlob(e.i)); await trash('picture', e.n, { id: e.i, key }); markOwn(e.i, false);
  // The AI picture it replaced (if one was made on this phone) comes back; otherwise the built-in one shows again.
  const ai = picUrl(`ai:${e.i}`) ? await picBlob(`ai:${e.i}`) : null;
  await setPic(e.i, ai); if (ai) await setPic(`ai:${e.i}`, null);
}
async function pictureBack(id, key) {
  const blob = await picBlob(key); if (!blob) return;
  if (picUrl(id) && !isOwn(id)) await setPic(`ai:${id}`, await picBlob(id));
  await setPic(id, blob); await setPic(key, null); markOwn(id, true);
}

// ---------- Exercise list ----------
const SORTS = [['az', 'Alphabetical (A–Z)'], ['muscle', 'By main muscle group'], ['mine', 'Mine first: routines, then logged']];
/** The ★ filters your rank setting offers: [star kind, label]. */
const starChips = () => { const m = C.rankMode(DB.profile); return m ? [['gold', 'Gold'], ...(m >= 2 ? [['blue', 'Blue']] : []), ...(m === 3 ? [['ai', 'AI']] : []), ['', 'No star']] : []; };
// Browsing, the row itself does nothing: the ⓘ button opens the exercise. Picking, tapping the row picks it.
const exRow = (e, st) => {
  const body = `${thumb(e)}<span><span class="nm">${starred(e)}</span><br><span class="sub mm">${esc(mainMuscle(e))}</span>${e.custom ? '<span class="tag">Custom</span>' : ''}</span>`, id = `data-id="${esc(e.i)}"`;
  return `<div class="exrow ${st.sel?.includes(e.i) ? 'on' : ''}">${st.pick ? `<button class="grow" data-a="pick" ${id}>${body}</button>` : `<div class="grow body">${body}</div>`}${act('exercise', st.pick ? 'ⓘ Info' : 'ⓘ', `info ${st.pick ? '' : 'big'}`, `${id} aria-label="About this exercise"`)}</div>`;
};
function listHtml(st) {
  const words = (st.q ?? '').toLowerCase().split(' ').filter(Boolean), off = st.off ?? [], chips = starChips().map(c => c[0]);
  const hit = listed().filter(e => (!st.only || st.only(e)) && (!st.eq || e.e === st.eq) && (!st.mu || C.shownGroup(e) === st.mu) && !(off.length && off.includes(C.star(e.i)))
    && words.every(w => e.n.toLowerCase().includes(w) || e.p?.some(m => m.includes(w)) || e.e.toLowerCase().includes(w) || Object.entries(C.muscles(e)).some(([m, v]) => v >= .7 && m.toLowerCase().includes(w))))
    .sort((a, b) => a.n.toLowerCase() < b.n.toLowerCase() ? -1 : 1);
  const browsing = !words.length && !st.eq && !st.mu && !off.some(k => chips.includes(k)), rows = l => l.map(e => exRow(e, st)).join('');
  const recent = browsing ? [...new Set(DB.workouts.flatMap(w => w.items.map(i => i.ex)))].slice(0, 12).map(exercise).filter(e => e && !e.x && (!st.only || st.only(e))) : [];
  // Order: A–Z, by main muscle group, or yours first (in routines, then logged before, then the rest).
  const sort = DB.profile.sort, ids = l => new Set(l.flatMap(x => x.items.map(i => i.ex)));
  let sections = [[null, hit]];
  if (sort === 'muscle') sections = [...new Set(hit.map(mainMuscle))].sort().map(m => [m, hit.filter(e => mainMuscle(e) === m)]);
  else if (sort === 'mine') {
    const inR = ids(DB.routines), logged = ids(DB.workouts);
    sections = [['In your routines', hit.filter(e => inR.has(e.i))], ['Logged before', hit.filter(e => !inR.has(e.i) && logged.has(e.i))], ['Everything else', hit.filter(e => !inR.has(e.i) && !logged.has(e.i))]].filter(s => s[1].length);
  }
  return `${recent.length ? `<h4>Recent Exercises</h4>${rows(recent)}` : ''}<h4>${browsing ? `All Exercises (${hit.length})` : `${hit.length} found`}</h4>${sections.map(([t, l]) => `${t ? `<h4 class="sec">${esc(t)} (${l.length})</h4>` : ''}${rows(l)}`).join('')}`;
}
const pickLabel = st => st.confirm ? `${st.confirm} (${st.sel.length})` : `Add ${plural(st.sel.length, 'exercise')}`;
/** Pickers that are open, so one left with Back can tell whoever opened it (st.cancel). */
const pickers = new Set();
S.library = st => {
  const opt = (l, v, all) => `<option value="">${all}</option>${l.map(x => `<option value="${x}" ${x === v ? 'selected' : ''}>${groupName(x)}</option>`).join('')}`;
  const groups = [...Object.keys(C.GROUPS), ...(DB.profile.grip ? [C.GRIP] : [])].sort(), off = st.off ?? [];
  if (st.pick) { st.sel ??= []; st.at = depth(); pickers.add(st); }
  return topBar(st.title ?? 'Exercises', act('createExercise', 'Create')) + `${st.pick ? '<p class="pickhint">Read Proper Form and How to log (tap ⓘ Info) before choosing, to make sure it\'s truly the exercise you\'re looking for and your ranks stay accurate.</p>' : ''}
    <div class="filters lib"><input type="search" id="q" data-in="q" placeholder="🔍  Search exercise" value="${esc(st.q)}" autocomplete="off" aria-label="Search exercise" enterkeyhint="search"><select id="eq" data-ch="filter" class="${st.eq ? 'on' : ''}" aria-label="Equipment">${opt(EQUIPMENT, st.eq, 'All Equipment')}</select><select id="mu" data-ch="filter" class="${st.mu ? 'on' : ''}" aria-label="Muscle">${opt(groups, st.mu, 'All Muscles')}</select>${act('sortMenu', '⇅', `btn ${DB.profile.sort !== 'az' ? 'blue' : ''}`, 'aria-label="Sort order"')}</div>
    <div class="chips stars">${starChips().map(([k, l]) => act('starFilter', `${off.includes(k) ? '' : '✓ '}${k ? `<span class="star ${k}">★</span> ` : ''}${l}`, off.includes(k) ? '' : 'on', `data-v="${k}"`)).join('')}</div>
    <div class="scroll list" id="list">${listHtml(st)}</div>${st.multi ? `<div class="pickbar" id="pickbar" ${st.sel.length ? '' : 'hidden'}>${act('pickDone', pickLabel(st), 'btn go')}</div>` : ''}`;
};
const relist = () => { $('#list').innerHTML = listHtml(top()); $('#list').scrollTop = 0; };
api.pickExercises = ({ title = 'Add Exercises', multi = true, confirm: label, only } = {}) => new Promise(ok => {
  go('library', { title, pick: true, multi, sel: [], confirm: label, only, done: ok, cancel: () => ok(null) });
});
/** Closes the picker and hands over what was picked (after the screen behind it is back). */
const picked = (st, ids) => { pickers.delete(st); back(1, () => queueMicrotask(() => st.done?.(ids))); };

// ---------- One exercise: its panels ----------
// Ranked and unranked exercise pages each keep their own panel order (profile.lay, shared with the Android app).
// The rank panels come from other features as one block (panelsHtml), which sits where Android's first rank panel is.
const RANK_KEYS = ['rank.header', 'rank.chart', 'rank.levels', 'rank.compared', 'rank.source'], MORE = 'more';
const PANEL_KEYS = ['picture', 'name', 'howto', 'muscles', ...RANK_KEYS, 'records', 'progress', 'history', 'form'];
const PANEL_LABEL = { picture: 'Picture', name: 'Name & equipment', howto: 'How to log', muscles: 'Muscles worked', [MORE]: 'Your rank', records: 'Personal Records', progress: 'Progress', history: 'History', form: 'Proper Form' };
const isRanked = e => C.covers(e.i) && C.levels(e.i) != null;
const layoutKey = e => isRanked(e) ? 'detail.ranked' : 'detail.unranked';
/** The panels in the saved order; ones the saved order doesn't know slot in after their default neighbour. */
function orderKeys(saved = []) {
  const out = [...new Set(saved.filter(k => PANEL_KEYS.includes(k)))];
  PANEL_KEYS.forEach((k, i) => {
    if (out.includes(k)) return;
    const prev = PANEL_KEYS.slice(0, i).findLast(x => out.includes(x));
    out.splice(prev == null ? 0 : out.indexOf(prev) + 1, 0, k);
  });
  return out;
}
/** The order as this page shows it: the rank panels as one block. */
const units = e => { const o = orderKeys(DB.profile.lay?.[layoutKey(e)]), first = o.findIndex(k => k.startsWith('rank.')); return o.flatMap((k, i) => k.startsWith('rank.') ? (i === first ? [MORE] : []) : [k]); };
function saveUnits(e, list) {
  const ranks = orderKeys(DB.profile.lay?.[layoutKey(e)]).filter(k => k.startsWith('rank.'));
  return setProfile({ lay: { ...DB.profile.lay, [layoutKey(e)]: list.flatMap(k => k === MORE ? ranks : [k]) } });
}

const ONE_SIDE = /one[- ]arm|single[- ]arm|one[- ]hand|single[- ]hand|alternat|concentration|one[- ]leg|single[- ]leg/;
/** A both-arm cable move you can do on one stack or with a handle on each of two stacks (not pulldowns, rows, crunches). */
const hasStackChoice = e => e.e === 'Cable' && !ONE_SIDE.test(e.n.toLowerCase()) && !/pulldown|row|crunch|pull through|shrug/.test(e.n.toLowerCase());
const defaultStacks = e => /crossover|cable fl|cross over|iron cross|overhead cable curl|rear delt fly/.test(e.n.toLowerCase()) ? 2 : 1;
/** What to put in the weight box for this exercise: one dumbbell / one arm, or the total. */
export function weightHint(e) {
  const n = e.n.toLowerCase(), oneSide = ONE_SIDE.test(n);
  const held2 = /pullover|goblet|halo|pirate ship|plie dumbbell squat|seated triceps press|single dumbbell|standing dumbbell triceps extension|two-arm dumbbell triceps extension|kettlebell overhead triceps|vertical swing|kettlebell swing|plate raise|plate twist|plate curl/.test(n);
  // Leg exercises talk about legs, everything else about arms.
  const legs = ['quadriceps', 'hamstrings', 'glutes', 'calves', 'adductors', 'abductors', 'shins', 'hip flexors'].includes(e.p?.[0]), limb = legs ? 'leg' : 'arm', limbs = legs ? 'both legs together' : 'both arms together';
  if (e.t === 'BODYWEIGHT') return "No weight to log: reps only (you're lifting your body weight).";
  if (e.t === 'TIMED') return 'No weight to log, just the time.';
  if (e.t === 'CARDIO') return 'No weight to log: distance and time.';
  if (e.t === 'WEIGHT_TIME') return /sled|drag/.test(n) ? 'Log the weight loaded on the sled, plus how long you went.'
    : /farmer|suitcase|fat grip|bottoms-up|pinch carry/.test(n) ? 'Log the weight in one hand (one dumbbell, kettlebell or handle), plus how long you held or carried it.'
    : 'Log the total weight (bar or frame plus plates), plus how long you held or carried it.';
  if (n.includes('weighted vest')) return "Log only the vest's weight, not your body weight.";
  if (n.startsWith('weighted') && /pull|dip|chin/.test(n)) return 'Log only the extra weight you add (belt, vest or dumbbell), not your body weight.';
  switch (e.e) {
    case 'Barbell': case 'EZ Bar': return n.includes('smith') ? "Log the total plates on both sides (Smith bars vary; add the bar's weight if it's marked)."
      : oneSide ? `Log the total on the bar (bar + plates), even though you work one ${limb} at a time.`
      : 'Log the total weight: the bar plus all plates on both sides (an Olympic bar is 45 lb / 20 kg; EZ bars are often 15–25 lb).';
    case 'Dumbbell': return held2 ? 'Log the weight of the one dumbbell you hold with both hands.'
      : oneSide ? (legs ? 'Log the weight of ONE dumbbell (the one you hold), even though you work one leg at a time.' : 'Log the weight of the one dumbbell in your working hand.')
      : 'Log the weight of ONE dumbbell, not both added together (two 30 lb dumbbells → 30).';
    case 'Kettlebell': return held2 ? 'Log the weight of the one kettlebell you hold with both hands.' : /two|double/.test(n) ? 'Log the weight of ONE kettlebell, not both added together.' : 'Log the weight of the kettlebell.';
    case 'Cable': return (oneSide ? `Log the stack weight on the one ${legs ? 'ankle strap or handle' : 'handle'} you're using (one ${limb}).`
      : hasStackChoice(e) && defaultStacks(e) === 2 ? "Log the weight on ONE stack (each hand's stack), not both added together. Both handles on one stack? Pick 1 stack."
      : hasStackChoice(e) ? "Log the stack weight (both hands on one handle or bar: the number the pin is in). A handle on each of two stacks? Log one stack's weight and pick 2 stacks."
      : 'Log the stack weight (both hands on one handle or bar: the number the pin is in).') + " If the pulley isn't 1:1 (e.g. 2:1), tap Pulley to pick its ratio.";
    case 'Machine': return oneSide ? `Log the weight for the one ${limb} you're working.`
      : /leverage|leg press|hack squat|t-bar|sled|plate/.test(n) ? `Log the total plates loaded on both sides (not counting the machine's own weight), ${limbs}.`
      : `Log the stack weight (${limbs}: the number the pin is in).`;
    case 'Bands': return "Log the band's resistance if it's marked, otherwise leave the weight blank.";
    case 'Medicine Ball': case 'Exercise Ball': return 'Log the weight of the ball.';
    default: return `Log the total weight you move (${limbs}).`;
  }
}
/** Cable settings, saved per exercise: the pulley ratio (tap to change) and, for a both-arm move, 1 or 2 stacks. Ranks count them. */
function stackChip(e) {
  if (e.e !== 'Cable') return '';
  const p = DB.profile, id = `data-id="${esc(e.i)}"`, r = Math.min(4, Math.max(1, p.pul?.[e.i] ?? 1)), n = Math.min(2, Math.max(1, p.stk?.[e.i] ?? defaultStacks(e)));
  return `<div class="stack">${act('pulley', `Pulley ${r}:1`, r !== 1 ? 'on' : '', `${id} data-v="${r % 4 + 1}"`)}${hasStackChoice(e) ? `<span>${[1, 2].map(k => act('stacks', k === 1 ? '1 stack' : '2 stacks', n === k ? 'on' : '', `${id} data-v="${k}"`)).join('')}</span>` : ''}</div>`;
}
const HEAT_KEY = `<div class="heatkey"><span>Not worked</span>${[0, 1, 2, 3, 4, 5, 6, 7, 8].map(i => `<i style="background:${Body.heat(i / 8)}"></i>`).join('')}<span>Hardest</span></div>`;
let refs = null;
/** Every muscle the exercise works, as its share of the total work, and the research behind it. */
function musclesCard(e, st) {
  const list = Object.entries(C.muscles(e)).sort((a, b) => b[1] - a[1]), shares = sharesOf(list.map(x => x[1])), most = Math.max(1, ...shares), yours = e.custom || isEdited(e.i);
  return `<div class="card"><b>Muscles worked</b>${list.map(([m, v], i) => `<div class="mbar"><span class="grow">${esc(muscleLabel(m))}</span><i><i style="width:${Math.min(100, shares[i] / most * 100)}%;background:${Body.heat(v)}"></i></i><span class="pct">${shares[i]}%</span></div>`).join('')}
    <p class="sub tiny">${yours ? "Your numbers, as each muscle's share of the total work (adds up to 100%)." : "Each muscle's share of the total work (adds up to 100%), estimated from EMG and training studies of this kind of movement."}</p>
    ${e.r?.length && !yours ? `${act('sources', st.src ? 'Hide sources' : `Sources (${e.r.length})`, 'link')}${st.src ? e.r.map(r => `<p class="sub tiny">• ${esc(refs?.[r] ?? r)}</p>`).join('') : ''}` : ''}</div>`;
}
/** One workout's sets of the exercise: tap to open the whole workout. */
function sessionCard(e, s) {
  let n = 0;
  return `<button class="card ses" data-a="workout" data-id="${esc(s.w.id)}"><span class="row"><span class="grow b5">${Units.date(s.w.start)}</span><span class="sub small one">${s.w.test ? '1 Rep Max test' : esc(s.w.name)}</span></span>
    ${s.sets.map(x => `<span class="${x.wu ? 'wu' : x.f ? 'red' : 'sub'}">${x.wu ? 'W' : (n++, x.f ? 'F' : n)}&nbsp;&nbsp; ${Units.set(e.t, x)}</span>`).join('')}</button>`;
}
/** The progress chart for the chosen stretch of time (default: the last 3 months). Tap a point to see its value. */
function chart(st, e) {
  const keys = C.metricsFor(e.t), key = keys.includes(st.metric) ? st.metric : keys[0], m = C.METRICS[key], { count, unit } = DB.chartRange, d = new Date();
  d.setHours(0, 0, 0, 0);
  if (unit === 0) d.setDate(d.getDate() - 7 * count); else if (unit === 2) d.setFullYear(d.getFullYear() - count); else d.setMonth(d.getMonth() - count);
  const all = C.sessions(e.i).map(s => [s.w.start, m.of(s.sets)]).filter(p => p[1] > 0), pts = all.filter(p => p[0] >= d.getTime());
  if (!all.length) return '<p class="sub">No data yet. Log this exercise to see your progress.</p>';
  const at = Math.min(st.at ?? pts.length - 1, pts.length - 1), sel = pts[at];
  const head = `<div class="row chead"><div class="grow">${sel ? `<b class="val">${m.show(sel[1])}</b><p class="sub small">${Units.date(sel[0])}</p>` : '<p class="sub">Nothing logged in this time.</p>'}</div><span class="sub small">Last</span>
    <select id="crCount" data-ch="chartRange" aria-label="How many">${Array.from({ length: 99 }, (_, i) => `<option ${i + 1 === count ? 'selected' : ''}>${i + 1}</option>`).join('')}</select>
    <select id="crUnit" data-ch="chartRange" aria-label="Weeks, months or years">${['Week', 'Month', 'Year'].map((u, i) => `<option value="${i}" ${i === unit ? 'selected' : ''}>${u}${count === 1 ? '' : 's'}</option>`).join('')}</select></div>`;
  if (!pts.length) return head;
  const W = Math.min(innerWidth, 640) - 32, L = 44, T = 18, B = 180, w = W - L - 8, vs = pts.map(p => p[1]), lo0 = Math.min(...vs), hi0 = Math.max(...vs), span = hi0 - lo0 || Math.max(1, hi0 * .2), lo = lo0 - span * .15, hi = hi0 + span * .15;
  const x = i => L + (pts.length === 1 ? w / 2 : w * i / (pts.length - 1)), y = v => B - (v - lo) / (hi - lo) * (B - T);
  // The numbers up the side are in the units you chose (the app shows the saved pounds here).
  const axis = v => ['E1RM', 'MAX_WEIGHT', 'VOLUME'].includes(key) ? Math.round(Units.toShown(v)) : key === 'TIME' ? Units.time(v) : Math.round((key === 'DISTANCE' ? Units.distShown(v) : v) * 10) / 10;
  return `${head}<svg class="chart" viewBox="0 0 ${W} 200" data-a="chart" data-xs="${pts.map((p, i) => Math.round(x(i))).join()}" role="img" aria-label="Progress chart">${[0, 1, 2, 3].map(g => { const v = lo + (hi - lo) * g / 3; return `<line x1="${L}" x2="${W}" y1="${y(v)}" y2="${y(v)}" stroke="#2c2c2e"/><text x="0" y="${y(v) + 4}">${axis(Math.max(0, v))}</text>`; }).join('')}
    <text x="${L}" y="198">${Units.shortDate(pts[0][0])}</text>${pts.length > 1 ? `<text x="${W}" y="198" text-anchor="end">${Units.shortDate(pts.at(-1)[0])}</text>` : ''}<polyline fill="none" stroke="#2d8cff" stroke-width="3" stroke-linejoin="round" points="${pts.map((p, i) => `${x(i)},${y(p[1])}`).join(' ')}"/>${pts.map((p, i) => `<circle cx="${x(i)}" cy="${y(p[1])}" r="${i === at ? 6 : 4}" fill="${i === at ? '#fff' : '#2d8cff'}"/>`).join('')}</svg>`;
}
/** Each panel's html ('' = nothing to show for this exercise). */
const PANEL = {
  picture: e => {
    const src = bigPic(e);
    return `${src ? `<div class="heropic" data-hero><img src="${src}" alt="${esc(e.n)}">${isOwn(e.i) ? '' : '<span>AI generated image.<br>May be inaccurate</span>'}</div>` : ''}<div class="mapbox">${bodyMap(C.muscles(e))}${HEAT_KEY}</div><div class="pad">${act('exPicture', '📷 Your picture', 'btn')}${api.aiButton?.(e) ?? ''}</div>${api.aiStatus?.(e) ?? ''}`;
  },
  name: e => `<div class="pad tight"><h2>${starred(e)}</h2><p>Primary: ${esc(groupName(C.shownGroup(e) || 'other'))}</p><p class="sub">${esc(e.e)} · ${TYPE_LABEL[e.t]}</p></div>`,
  howto: e => `<div class="pad"><div class="card row howto"><span aria-hidden="true">⚖</span><div class="grow"><b>How to log</b><p class="sub">${weightHint(e)}</p>${stackChip(e)}</div></div></div>`,
  muscles: (e, st) => `<div class="pad">${musclesCard(e, st)}</div>`,
  [MORE]: (e, st) => { const h = panelsHtml('exercise', st); return h.trim() ? `<div class="pad more">${h}</div>` : ''; },
  records: (e, st, ses) => ses.length ? `<h4>Personal Records</h4>${C.metricsFor(e.t).map(k => { const best = Math.max(0, ...ses.map(s => C.METRICS[k].of(s.sets))); return best > 0 ? `<div class="rec"><span class="grow">${METRIC_LABEL(k)}</span><b>${C.METRICS[k].show(best)}</b></div>` : ''; }).join('')}` : '',
  progress: (e, st) => { const keys = C.metricsFor(e.t), key = keys.includes(st.metric) ? st.metric : keys[0]; return `<h4>Progress</h4><div class="chips scrollx">${keys.map(k => act('metric', `${k === key ? '✓ ' : ''}${METRIC_LABEL(k)}`, k === key ? 'on' : '', `data-v="${k}"`)).join('')}</div><div id="chart" class="pad">${chart(st, e)}</div>`; },
  // Like Completed Routines on Home: your 10 most recent, then the full list.
  history: (e, st, ses) => ses.length ? `<div class="pad">${act('exHistory', `🕘&nbsp; History (${ses.length})<span class="blue arrow ${st.hist ? 'open' : ''}">▼</span>`, 'btn drop')}${st.hist ? ses.slice(-10).reverse().map(s => sessionCard(e, s)).join('') + (S.exhistory ? act('go', 'See All History', 'btn', `data-s="exhistory" data-id="${esc(e.i)}"`) : '') : ''}</div>` : '',
  form: (e, st) => e.h?.length ? `<div class="pad">${act('exForm', `<b class="grow">Proper Form</b><span class="blue">${st.form ? '▴' : '▾'}</span>`, 'card row formbtn')}${st.form ? e.h.map((s, i) => `<p>${i + 1}. ${esc(s)}</p>`).join('') : ''}</div>` : '',
};
S.exercise = st => {
  const e = exercise(st.id); if (!e) return gone();
  const ses = C.sessions(e.i);
  return topBar('Exercise', act('exMenu', '⋮', 'dotsbtn', 'aria-label="More"')) + `<div class="scroll expage" id="expage">${units(e).map(k => { const h = PANEL[k](e, st, ses); return h ? `<section class="pn" data-k="${k}">${h}</section>` : ''; }).join('')}
    <p class="sub tiny tip">Tip: hold any panel to pick it up and move it. Every ${isRanked(e) ? 'ranked' : 'unranked'} exercise follows. ⋮ → Restore default panel layout undoes it.</p></div>`;
};
const drawChart = () => { $('#chart').innerHTML = chart(top(), exercise(top().id)); };

// ---------- Moving panels ----------
/** Puts the panel at [from] in [to]'s place among the ones on screen, and saves the order for every exercise of this kind. */
function movePanel(from, to) {
  const e = exercise(top().id), shown = $$('#expage > .pn').map(p => p.dataset.k), moved = [...shown];
  moved.splice(to, 0, moved.splice(from, 1)[0]);
  // Panels this exercise doesn't show keep their place in the order.
  let i = 0; return saveUnits(e, units(e).map(k => shown.includes(k) ? moved[i++] : k));
}
/** The same move without holding and dragging, for anyone who finds that hard: ⋮ → Move panels. */
function moveSheet() {
  const keys = $$('#expage > .pn').map(p => p.dataset.k);
  sheet(`<p><b>Move panels</b></p>${keys.map((k, i) => `<div class="row"><span class="grow">${PANEL_LABEL[k]}</span>${act('panelMove', '▲', 'btn mv', `data-i="${i}" data-v="-1" aria-label="Move ${PANEL_LABEL[k]} up" ${i ? '' : 'disabled'}`)}${act('panelMove', '▼', 'btn mv', `data-i="${i}" data-v="1" aria-label="Move ${PANEL_LABEL[k]} down" ${i < keys.length - 1 ? '' : 'disabled'}`)}</div>`).join('')}<button class="btn go" data-pick="">Done</button>`);
}
// Hold still on a panel for 0.8 seconds (twice a normal long press, so it only starts on purpose), then drag it. A tap, a
// scroll or a chart tap before then works as usual; once the hold is recognised the page stops scrolling under the finger.
let hold = null, drag = null, swallowUntil = 0;
function dragMove() {
  const d = drag, sc = $('#expage'), dy = d.y - d.y0 + sc.scrollTop - d.s0, mid = j => d.tops[j] + d.hs[j] / 2, c = mid(d.from) + dy;
  let t = d.from;
  for (let j = d.from + 1; j < d.els.length; j++) if (c > mid(j)) t = j;
  for (let j = d.from - 1; j >= 0; j--) if (c < mid(j)) t = j;
  if (t !== d.to) { d.to = t; buzz(8); }
  d.els.forEach((el, j) => { el.style.transform = j === d.from ? `translateY(${dy}px) scale(1.035)` : j > d.from && j <= t ? `translateY(${-d.hs[d.from]}px)` : j < d.from && j >= t ? `translateY(${d.hs[d.from]}px)` : ''; });
}
/** Near the top or bottom edge the page scrolls, faster the closer you get. */
function dragScroll() {
  if (!drag) return;
  const sc = $('#expage'), b = sc.getBoundingClientRect(), zone = 110, y = drag.y - b.top, depthIn = Math.max(-1, Math.min(1, y < zone ? -(zone - y) / zone : y > b.height - zone ? (y - (b.height - zone)) / zone : 0));
  if (depthIn) { sc.scrollTop += 9 * depthIn * Math.abs(depthIn); dragMove(); }
  requestAnimationFrame(dragScroll);
}
function holdEnd() { clearTimeout(hold?.timer); hold = null; }
function dragEnd() {
  const d = drag; if (!d) return;
  drag = null; swallowUntil = Date.now() + 400; $('#expage')?.classList.remove('dragging'); buzz(8);
  if (d.to !== d.from) movePanel(d.from, d.to);
  redraw();
}
document.addEventListener('pointerdown', ev => {
  const el = ev.target.closest?.('#expage > .pn'); holdEnd();
  if (!el || !ev.isPrimary || drag || ev.target.closest('select, input')) return;
  hold = { x: ev.clientX, y: ev.clientY, timer: setTimeout(() => {
    const els = $$('#expage > .pn'), sc = $('#expage'), { y } = hold;
    hold = null; if (!sc || !els.includes(el)) return;
    drag = { els, from: els.indexOf(el), to: els.indexOf(el), y, y0: y, s0: sc.scrollTop, tops: els.map(p => p.offsetTop), hs: els.map(p => p.offsetHeight) };
    sc.classList.add('dragging'); el.classList.add('held'); buzz(20); dragMove(); requestAnimationFrame(dragScroll);
  }, 800) };
});
document.addEventListener('pointermove', ev => {
  if (hold && Math.hypot(ev.clientX - hold.x, ev.clientY - hold.y) > 10) holdEnd();
  if (drag && ev.isPrimary) { drag.y = ev.clientY; dragMove(); }
});
for (const n of ['pointerup', 'pointercancel']) document.addEventListener(n, () => { holdEnd(); dragEnd(); });
// While a panel is held the page must not scroll, open the phone's long-press menu, or count the lift as a tap.
document.addEventListener('touchmove', ev => { if (drag) ev.preventDefault(); }, { passive: false });
document.addEventListener('contextmenu', ev => { if (drag || (hold && ev.target.closest?.('#expage'))) ev.preventDefault(); });
document.addEventListener('click', ev => { if (Date.now() < swallowUntil) { swallowUntil = 0; ev.stopPropagation(); ev.preventDefault(); } }, true);

// ---------- Create / edit an exercise ----------
/** The editor's working copy lives on the screen's entry, so it survives opening the muscle list and redraws. */
function startEdit(st) {
  const existing = st.id ? exercise(st.id) : null, start = existing ?? (st.copyOf ? exercise(st.copyOf) : null);
  const list = Object.entries(start ? C.muscles(start) : {}).sort((a, b) => b[1] - a[1]), shares = sharesOf(list.map(x => x[1]));
  // One Main: the muscle doing the most work.
  Object.assign(st, { name: existing?.n ?? (start ? `${start.n} (copy)` : ''), eq: start?.e ?? 'Barbell', type: start?.t ?? 'WEIGHT', dir: (start?.h ?? []).join('\n'), rows: list.map(([m], i) => ({ m, main: i === 0, share: shares[i] })), err: '' });
}
const credits = st => 100 - st.rows.reduce((a, r) => a + r.share, 0);
/** How hard each muscle works compared with the busiest one (what the body map and ranks use). */
function editLevels(st) {
  const most = Math.max(1, ...st.rows.map(r => r.share));
  return Object.fromEntries(st.rows.filter(r => r.share > 0).map(r => [r.m, Math.round(r.share / most * 1000) / 1000]));
}
const creditsHtml = st => { const c = credits(st); return `<b id="xcredits" class="${c > 0 ? 'green' : 'sub'}">${c > 0 ? `Credits: ${c}% left to give` : 'All 100% given out ✓'}</b>`; };
S.editExercise = st => {
  if (st.id && !exercise(st.id)) return gone();
  if (!st.rows) startEdit(st);
  const chips = (a, list, on) => `<div class="chips wrap">${list.map(([v, l]) => act(a, `${v === on ? '✓ ' : ''}${l}`, v === on ? 'on' : '', `data-v="${v}"`)).join('')}</div>`;
  return topBar(st.id ? 'Edit Exercise' : st.copyOf ? 'Duplicate Exercise' : 'Create Exercise', act('saveExercise', 'Save')) + `<div class="scroll xedit"><label class="field"><span>Name</span><input id="xname" data-in="xfield" value="${esc(st.name)}" maxlength="80" autocomplete="off" enterkeyhint="done"></label>
    <p class="red" id="xerr">${esc(st.err)}</p><div class="card black" id="xmap">${bodyMap(editLevels(st))}</div>
    <b>Muscles worked</b><p class="sub small">Share out 100% between the muscles by how much of the work each one does. Lowering a slider gives you credits; raising one spends them. Mark the Main muscle (the one doing the most work): its group shows under the name, in the list filters, and is the muscle group it ranks for.</p>${creditsHtml(st)}
    ${st.rows.map((r, i) => `<div class="card mrow"><div class="row"><span class="grow b5">${esc(muscleLabel(r.m))}</span>${act('xmain', `${r.main ? '✓ ' : ''}Main`, `chip ${r.main ? 'on' : ''}`, `data-i="${i}"`)}<b class="pct">${r.share}%</b>${act('xremove', '✕', 'x', `data-i="${i}" aria-label="Remove ${esc(muscleLabel(r.m))}"`)}</div><input type="range" min="0" max="100" step="1" value="${r.share}" data-in="xshare" data-i="${i}" aria-label="${esc(muscleLabel(r.m))} share"></div>`).join('')}
    ${act('xadd', '+ Add a muscle', 'btn blue')}<b>Directions (one step per line)</b><textarea id="xdir" data-in="xfield" rows="6" aria-label="Directions">${esc(st.dir)}</textarea>
    <p class="sub">Equipment</p>${chips('xeq', EQUIPMENT.map(x => [x, x]), st.eq)}<p class="sub">Logged as</p>${chips('xtype', Object.entries(TYPE_LABEL), st.type)}
    ${st.id && isEdited(st.id) ? act('xreset', 'Reset to original', 'btn red') : ''}</div>`;
};
function saveEdited() {
  const st = top(), rows = st.rows, main = rows.find(r => r.main), fail = t => { st.err = t; redraw(); $('.xedit').scrollTop = 0; };
  if (!st.name.trim()) return fail('Give it a name.');
  if (credits(st) > 0) return fail(`You have ${credits(st)}% credits left. Give them to muscles so the total is 100%.`);
  if (rows.filter(r => r.main).length !== 1) return fail('Mark one muscle as Main.');
  if (rows.some(r => !r.main && C.muscleGroup(r.m) !== C.muscleGroup(main.m) && r.share >= main.share)) return fail('Your Main muscle needs the highest share. Give it more than any muscle in another group.');
  // Groups (for the list filters and the line under the name) follow from the muscles.
  const levels = editLevels(st), primary = [C.muscleGroup(main.m)], sec = {};
  for (const [m, v] of Object.entries(levels)) { const g = C.muscleGroup(m); if (g !== primary[0]) sec[g] = Math.max(sec[g] ?? 0, v); }
  const others = Object.entries(sec).sort((a, b) => b[1] - a[1]), existing = st.id ? exercise(st.id) : null;
  const e = { ...(existing ?? { i: `custom_${C.newId()}`, c: 'strength', r: [], x: 0, custom: true }), n: st.name.trim(), e: st.eq, t: st.type, p: primary, s: others.map(x => x[0]), w: others.map(x => x[1]), m: levels, h: st.dir.split('\n').map(s => s.trim()).filter(Boolean) };
  saveExercise(e); emit('profile');
  back(1, existing ? undefined : () => queueMicrotask(() => go('exercise', { id: e.i })));
}
/** After a slider moves: the numbers and the body map follow without redrawing the sliders (which would stop the drag). */
function liveEdit(st) {
  $$('.mrow').forEach((el, i) => { el.querySelector('.pct').textContent = `${st.rows[i].share}%`; });
  $('#xcredits').outerHTML = creditsHtml(st);
  $('#xerr').textContent = st.err = '';
  Body.draw($('#xmap canvas'), editLevels(st), undefined, DB.profile.male);
}

// ---------- Taps and typing ----------
on('rendered', st => {
  // A built-in picture that isn't there (or can't load offline) leaves no gap.
  $$('[data-hero] img').forEach(i => { i.onerror = () => i.parentElement.remove(); });
  for (const p of pickers) if (depth() < p.at || (depth() === p.at && st !== p)) { pickers.delete(p); p.cancel?.(); }
});
Object.assign(A, {
  pick: (d, el) => {
    const st = top();
    if (!st.multi) return picked(st, [d.id]);
    const i = st.sel.indexOf(d.id); if (i < 0) st.sel.push(d.id); else st.sel.splice(i, 1);
    $$('[data-a="pick"]').forEach(b => b.dataset.id === d.id && b.parentElement.classList.toggle('on', i < 0));
    $('#pickbar').hidden = !st.sel.length; $('#pickbar button').textContent = pickLabel(st);
  },
  pickDone: () => picked(top(), [...top().sel]),
  sortMenu: async () => { const v = await choose('', SORTS.map(([k, l]) => [k, `${l}${DB.profile.sort === k ? '  ✓' : ''}`]), 'Close'); if (v) { await setProfile({ sort: v }); redraw(); } },
  starFilter: d => { const st = top(), off = st.off ??= [], i = off.indexOf(d.v); if (i < 0) off.push(d.v); else off.splice(i, 1); redraw(); },
  // Create: a new exercise from scratch, or a copy of an existing one to edit.
  createExercise: async () => {
    const v = await choose('Create exercise', [['new', '✚  New exercise from scratch'], ['dup', '⧉  Duplicate and edit an existing one']]);
    if (v === 'new') go('editExercise');
    if (v === 'dup') go('library', { title: 'Duplicate which exercise?', pick: true, multi: false, sel: [], done: ([id]) => id && go('editExercise', { copyOf: id }) });
  },
  metric: d => { Object.assign(top(), { metric: d.v, at: undefined }); redraw(); },
  chart: (d, el, ev) => { const b = el.getBoundingClientRect(), px = (ev.clientX - b.left) * el.viewBox.baseVal.width / b.width, xs = d.xs.split(',').map(Number); top().at = xs.reduce((best, v, i) => Math.abs(v - px) < Math.abs(xs[best] - px) ? i : best, 0); drawChart(); },
  exHistory: () => { top().hist = !top().hist; redraw(); }, exForm: () => { top().form = !top().form; redraw(); },
  sources: async () => { top().src = !top().src; refs ??= await fetch('data/refs.json').then(r => r.json()).catch(() => null); redraw(); },
  exPicture: async () => {
    const e = exercise(top().id), own = isOwn(e.i);
    // An iPhone offers the camera and the photo library itself; Android needs to be told which.
    const v = isIOS() && !own ? 'pick' : await choose('', [...(isIOS() ? [['pick', 'Choose or take a photo']] : [['pick', 'Choose from gallery'], ['cam', 'Take a photo']]), ...(own ? [['del', 'Remove picture', 'red']] : [])]);
    if (v === 'del') { await binPicture(e); return redraw(); }
    if (!v) return;
    const blob = await pickPhoto(1024, v === 'cam'); if (!blob) return;
    try {
      const mine = await square(blob);
      // Before your photo replaces an AI picture made on this phone, keep that picture: removing your photo brings it back.
      if (picUrl(e.i) && !own) await setPic(`ai:${e.i}`, await picBlob(e.i));
      await setPic(e.i, mine); markOwn(e.i, true);
    } catch { toast("Couldn't use that picture."); }
    if (top().id === e.i) redraw();
  },
  exMenu: async () => {
    const e = exercise(top().id), name = `"${e.n}"`;
    const v = await choose('', [['edit', 'Edit name, muscles & directions'], ...(isEdited(e.i) ? [['reset', 'Reset to original']] : []), ...(e.custom ? [['link', 'Link to a ranked exercise…']] : []), ['move', 'Move panels'], ['layout', 'Restore default panel layout'], ...(e.custom && !e.x ? [['del', 'Delete exercise', 'red']] : [])]);
    if (v === 'edit') go('editExercise', { id: e.i });
    if (v === 'reset') { await resetExercise(e.i); emit('profile'); redraw(); }
    if (v === 'move') moveSheet();
    if (v === 'layout') { const lay = { ...DB.profile.lay }; delete lay[layoutKey(e)]; await setProfile({ lay }); redraw(); }
    if (v === 'del' && await confirm(`Delete ${name}? It's taken out of your saved routines. Your logged routines keep it, and its sets still count toward badges. It goes to the Recycle Bin (Settings) for 30 days.`, 'Delete')) { await deleteCustom(e.i); emit('profile'); back(); }
    if (v === 'link') go('library', { title: `Link ${name} to`, pick: true, multi: false, sel: [], done: async ([to]) => {
      const target = exercise(to); if (!target || to === e.i) return;
      const count = DB.workouts.reduce((n, w) => n + w.items.filter(i => i.ex === e.i).reduce((k, i) => k + i.sets.filter(s => s.x).length, 0), 0), tn = `"${target.n}"`;
      if (!await confirmLong(`Move all ${plural(count, 'logged set')} of ${name} to ${tn}? Routines that use it switch over too, and ${name} is deleted. This can't be undone.`
        + (target.t !== e.t ? `\n\nCareful: ${tn} is logged differently (${TYPE_LABEL[target.t]}), so some numbers may not carry over.` : '') + (C.covers(to) ? '' : `\n\nNote: ${tn} isn't a ranked exercise.`), 'Link')) return;
      await mergeExercise(e.i, to);
      back(1, () => queueMicrotask(() => go('exercise', { id: to })));
    } });
  },
  panelMove: async d => { const i = Number(d.i); await movePanel(i, i + Number(d.v)); redraw(); moveSheet(); },
  saveExercise: saveEdited,
  xmain: d => { const rows = top().rows, r = rows[d.i], was = r.main; for (const x of rows) x.main = false; r.main = !was; redraw(); },   // only one Main: choosing one clears the others
  xremove: d => { top().rows.splice(d.i, 1); redraw(); },
  xeq: d => { top().eq = d.v; redraw(); }, xtype: d => { top().type = d.v; redraw(); },
  xreset: async () => { await resetExercise(top().id); emit('profile'); back(); },
  xadd: async () => {
    const st = top(), have = new Set(st.rows.map(r => r.m));
    const m = await sheet(`<p><b>Add a muscle</b></p>${Object.entries(C.GROUPS).map(([g, ms]) => { const free = Object.keys(ms).filter(x => !have.has(x)); return free.length ? `<p class="sub small grp">${C.titleCase(g)}</p>${free.map(x => `<button class="pickrow" data-pick="${esc(x)}">${esc(muscleLabel(x))}</button>`).join('')}` : ''; }).join('')}<button class="btn sub" data-pick="">Close</button>`);
    // A new muscle starts at 0% (or all of it, if it's the first): give it credits with its slider.
    if (m) { st.rows.push({ m, main: !st.rows.some(r => r.main), share: st.rows.length ? 0 : 100 }); redraw(); }
  },
});
let searchTimer;
I.q = el => { top().q = el.value; clearTimeout(searchTimer); searchTimer = setTimeout(() => { if (top().s === 'library') relist(); }, 120); };
I.xfield = el => { top()[el.id === 'xname' ? 'name' : 'dir'] = el.value; };
// Can't go past the credits you have, so the total never tops 100%.
I.xshare = el => { const st = top(), r = st.rows[el.dataset.i]; r.share = Math.max(0, Math.min(Math.round(Number(el.value)), r.share + credits(st))); el.value = r.share; liveEdit(st); };
Ch.filter = el => { top()[el.id] = el.value; el.classList.toggle('on', !!el.value); relist(); };
Ch.chartRange = () => { DB.chartRange = { count: Number($('#crCount').value), unit: Number($('#crUnit').value) }; put('chartRange'); top().at = undefined; drawChart(); };
