// Gym tools: the calculator (plate maths, percentages) and Reference Mode (photos of your gym's kit with their weights).
import { DB, Units } from '../core.js';
import { $, A, I, S, act, api, back, confirm, esc, go, gone, on, panel, persist, picBlob, pickPhoto, picUrl, put, redraw, restorer, setPic, sheet, state, top, topBar, trash, BIN_DAYS } from '../ui.js';

// ---------- Pictures for the buttons ----------
/** A small dumbbell, drawn (there's no dumbbell emoji). */
export const dumbbell = (px = 24, color = '#fff') => `<svg width="${px}" height="${px}" viewBox="0 0 100 100" fill="${color}" aria-hidden="true"><rect x="30" y="45" width="40" height="10" rx="4"/><rect x="16" y="22" width="12" height="56" rx="4"/><rect x="72" y="22" width="12" height="56" rx="4"/><rect x="4" y="32" width="10" height="36" rx="4"/><rect x="86" y="32" width="10" height="36" rx="4"/></svg>`;
/** A small calculator, in white like the dumbbell next to it. */
export const calcIcon = () => `<svg width="22" height="26" viewBox="0 0 22 26" aria-hidden="true"><rect x="1" y="1" width="20" height="24" rx="4" fill="none" stroke="#fff" stroke-width="2"/><rect x="4.5" y="4.5" width="13" height="5" rx="1" fill="var(--blue)"/>${[0, 1, 2].map(r => [0, 1, 2].map(c => `<circle cx="${4.5 + c * 6.5}" cy="${12.5 + r * 4.5}" r="1.4" fill="#fff"/>`).join('')).join('')}</svg>`;

// ---------- Calculator sums ----------
// Exact decimal numbers, as [whole number, how many of its digits come after the point], so 0.1 + 0.2 is 0.3.
// Like the Android app's, answers keep 20 significant digits, rounded half up.
const DIGITS = 20, ten = n => 10n ** BigInt(n), abs = m => m < 0n ? -m : m, len = m => abs(m).toString().length;
/** Whole-number division rounded half up (away from zero); d must be above zero. */
const divRound = (m, d) => { const q = m / d; return 2n * abs(m % d) >= d ? q + (m < 0n ? -1n : 1n) : q; };
const fit = ([m, e]) => { const cut = len(m) - DIGITS; return cut > 0 ? [divRound(m, ten(cut)), e - cut] : [m, e]; };
const num = s => { const [a, b = ''] = s.split('.'); return [BigInt(a + b), b.length]; };
const plus = ([a, x], [b, y]) => { const e = Math.max(x, y); return fit([a * ten(e - x) + b * ten(e - y), e]); };
const times = ([a, x], [b, y]) => fit([a * b, x + y]);
function over([a, x], [b, y]) {
  if (b === 0n) throw new Error('÷0');
  if (b < 0n) { a = -a; b = -b; }
  const k = Math.max(0, DIGITS + 2 + len(b) - len(a));
  return fit([divRound(a * ten(k), b), x - y + k]);
}
const OPS = '+−×÷';
/** Does the expression hold a sum yet (not just one number)? */
const hasOp = e => [...e.slice(1)].some(c => OPS.includes(c) || c === '%' || c === '(');

/** What a key does to the expression. The expression uses the keys' own symbols (× ÷ − +, % after a number, brackets). */
export function press(e, k) {
  const last = e.at(-1) ?? '', digit = c => c >= '0' && c <= '9', ends = s => last !== '' && (digit(last) || s.includes(last));
  const number = e.match(/[\d.]*$/)[0];
  switch (k) {
    case 'C': return '';
    case '⌫': return e.slice(0, -1);
    case '.': return number.includes('.') ? e : number ? `${e}.` : `${e}${')%'.includes(last) && last ? '×' : ''}0.`;
    case '%': return ends(')') ? `${e}%` : e;
    case '( )': {
      const open = e.split('(').length - e.split(')').length;
      return open > 0 && ends(')%') ? `${e})` : ends(')%.') ? `${e}×(` : `${e}(`;
    }
    case '+': case '−': case '×': case '÷':
      if (!e) return k === '−' ? '−' : e;
      if (last === '(') return k === '−' ? `${e}−` : e;
      if (OPS.includes(last)) return e.length === 1 ? (k === '−' ? e : '') : e.slice(0, -1) + k;
      return last === '.' ? e.slice(0, -1) + k : e + k;
    default: // a digit
      return number.replace('.', '').length >= 15 ? e : ')%'.includes(last) && last ? `${e}×${k}` : number === '0' ? e.slice(0, -1) + k : e + k;
  }
}

/** The answer, or null while the expression isn't a complete sum (or divides by zero). Open brackets close themselves. */
export function evaluate(e) {
  const s = e.replace(/[+−×÷(.]+$/, ''); if (!s) return null;
  let i = 0;
  const expr = () => { let v = term(); for (;;) { if (s[i] === '+') { i++; v = plus(v, term()); } else if (s[i] === '−') { i++; const [m, x] = term(); v = plus(v, [-m, x]); } else return v; } };
  const term = () => { let v = factor(); for (;;) { if (s[i] === '×') { i++; v = times(v, factor()); } else if (s[i] === '÷') { i++; v = over(v, factor()); } else if (s[i] === '(') v = times(v, factor()); else return v; } };
  function factor() {
    if (s[i] === '−') { i++; const [m, x] = factor(); return [-m, x]; }
    let v;
    if (s[i] === '(') { i++; v = expr(); if (s[i] === ')') i++; }
    else { const m = /^\d[\d.]*/.exec(s.slice(i)); if (!m || m[0].split('.').length > 2) throw new Error('number'); i += m[0].length; v = num(m[0]); }
    while (s[i] === '%') { i++; v = over(v, [100n, 0]); }
    return v;
  }
  try { const v = expr(); return i < s.length ? null : v; } catch { return null; }
}
const group = whole => whole.replace(/\B(?=(\d{3})+$)/g, ',');
/** An answer for showing: up to 10 decimals, no trailing zeros, thousands separated. */
export function format([m, e]) {
  if (e > 10) { m = divRound(m, ten(e - 10)); e = 10; } else if (e < 0) { m *= ten(-e); e = 0; }
  const d = abs(m).toString().padStart(e + 1, '0'), frac = d.slice(d.length - e).replace(/0+$/, '');
  return (m < 0n ? '−' : '') + group(d.slice(0, d.length - e)) + (frac ? `.${frac}` : '');
}
/** The expression as typed, with thousands separators in long numbers (not in digits after a decimal point). */
export const pretty = e => e.replace(/\d+/g, (m, at) => e[at - 1] === '.' ? m : group(m));

// ---------- Calculator ----------
const KEYS = ['C', '⌫', '%', '÷', '7', '8', '9', '×', '4', '5', '6', '−', '1', '2', '3', '+', '( )', '0', '.', '='];
// After "=", a digit starts a new sum; an operator carries on from the answer.
let sum = '', answered = false;
function showSum() {
  const live = evaluate(sum), x = $('#cexpr'); if (!x) return;
  x.textContent = pretty(sum) || '0'; x.classList.toggle('long', sum.length > 14);
  $('#clive').textContent = live && hasOp(sum) ? format(live) : '';
}
/** Opens the calculator (it starts empty each time, as on Android). A tap outside closes it. */
function openCalculator() {
  sum = ''; answered = false;
  sheet(`<div class="row"><span class="sub grow" style="font-size:14px">Calculator</span><button class="dots" data-pick="" aria-label="Close">✕</button></div><div id="cexpr" aria-live="polite">0</div><div id="clive" class="sub"></div>
    <div class="c-keys">${KEYS.map(k => `<button data-a="calcKey" data-k="${k}" class="${k === '=' ? 'eq' : k === 'C' ? 'clr' : '⌫%÷×−+( )'.includes(k) ? 'op' : ''}" aria-label="${{ C: 'Clear', '⌫': 'Delete', '÷': 'Divide', '×': 'Times', '−': 'Minus', '+': 'Plus', '( )': 'Brackets', '=': 'Equals', '.': 'Point', '%': 'Percent' }[k] ?? k}">${k}</button>`).join('')}</div>`, 'calc');
}
A.calc = openCalculator;
A.calcKey = d => {
  const k = d.k;
  if (k === '=') { const live = evaluate(sum); if (live) { sum = format(live).replaceAll(',', ''); answered = true; } }
  else { if (answered && /[\d.]/.test(k)) sum = ''; answered = false; sum = press(sum, k); }
  showSum();
};
api.openCalculator = openCalculator;
/** The calculator and Reference Mode buttons as two small pictures, for the top bar of a workout in progress. */
api.toolButtons = () => act('calc', calcIcon(), 't-icon', 'aria-label="Calculator"') + act('reference', dumbbell(26), 't-icon', 'aria-label="Reference Mode"');

// ---------- Reference Mode ----------
// [{id, name, w}] (w in pounds, or null), the same shape as the Android app's reference.json. Each photo is kept as the
// picture 'ref:<id>'; while an item waits in the Recycle Bin its photo is kept as 'refbin:<id>'.
persist('reference', []);
const refPic = (id, px, cls = '') => { const u = picUrl(`ref:${id}`); return `<span class="t-pic ${cls}" style="--s:${px}px">${u ? `<img src="${u}" alt="">` : dumbbell(px > 100 ? 48 : 32, 'var(--sub)')}</span>`; };
A.reference = () => go('reference');
S.reference = () => topBar('Reference Mode', act('refEdit', '+ Add')) + `<div class="scroll"><p class="sub small">Take a photo of each bar, dumbbell or attachment and note its weight. Tap one to change it.</p>
  ${DB.reference.length ? '' : '<p class="sub">Nothing yet. Tap + Add to photograph your first bar or dumbbell.</p>'}
  ${DB.reference.map(it => `<button class="card t-ref" data-a="refEdit" data-id="${esc(it.id)}">${refPic(it.id, 84)}<span class="grow"><span style="font-size:17px;font-weight:500">${esc(it.name || 'Unnamed')}</span><b class="${it.w != null ? 'blue' : 'sub'}">${it.w != null ? Units.weightU(it.w) : 'No weight set'}</b></span></button>`).join('')}</div>`;
A.refEdit = d => {
  const it = DB.reference.find(x => x.id === d.id);
  go('refEdit', { id: it?.id ?? `r${Date.now()}`, isNew: !it, name: it?.name ?? '', weight: it?.w != null ? Units.weight(it.w) : '' });
};
/** One item being added or changed. Nothing (the photo included) is saved until you tap Save, so going back loses nothing you had. */
S.refEdit = st => {
  if (!st.isNew && !DB.reference.some(x => x.id === st.id)) return gone();
  const url = st.photo?.url ?? picUrl(`ref:${st.id}`);
  return topBar(st.isNew ? 'Add to Reference Mode' : 'Edit', act('refSave', 'Save'), act('back', 'Cancel')) + `<div class="scroll"><div class="t-big">${url ? `<img src="${url}" alt="">` : dumbbell(48, 'var(--sub)')}</div>
    <div class="row">${act('refPhoto', '📷 Take photo', 'btn', 'data-v="1"')}${act('refPhoto', '🖼 Choose', 'btn')}</div>
    <label class="field"><span>Name (e.g. Black EZ bar)</span><input data-in="refText" data-k="name" value="${esc(st.name)}" maxlength="80" autocomplete="off" enterkeyhint="done"></label>
    <label class="field"><span>Weight (${Units.w})</span><input data-in="refText" data-k="weight" value="${esc(st.weight)}" inputmode="decimal" autocomplete="off" enterkeyhint="done"></label>
    ${act('refSave', 'Save', 'btn go')}${st.isNew ? '' : act('refDelete', 'Delete', 'btn red')}</div>`;
};
I.refText = el => { top()[el.dataset.k] = el.value; };
Object.assign(A, {
  refPhoto: async d => {
    const st = top(), blob = await pickPhoto(1280, !!d.v); if (!blob || top() !== st) return;
    if (st.photo) URL.revokeObjectURL(st.photo.url);
    st.photo = { blob, url: URL.createObjectURL(blob) }; redraw();
  },
  refSave: async () => {
    const st = top(), n = Number(st.weight.trim().replace(',', '.')), i = DB.reference.findIndex(x => x.id === st.id);
    const it = { id: st.id, name: st.name.trim(), w: st.weight.trim() && Number.isFinite(n) && n >= 0 ? Units.fromShown(n) : null };
    if (i >= 0) DB.reference[i] = it; else DB.reference.push(it);
    if (st.photo) { await setPic(`ref:${st.id}`, st.photo.blob); URL.revokeObjectURL(st.photo.url); }
    await put('reference'); back();
  },
  refDelete: async () => {
    const st = top(), it = DB.reference.find(x => x.id === st.id);
    if (!it || !await confirm(`Delete ${it.name || 'this'} from Reference Mode? It stays in the Recycle Bin for ${BIN_DAYS} days.`, 'Delete')) return;
    await movePic(`ref:${it.id}`, `refbin:${it.id}`);
    DB.reference = DB.reference.filter(x => x.id !== it.id);
    await trash('reference', it.name || 'Unnamed', it); await put('reference'); back();
  },
});
async function movePic(from, to) { const b = await picBlob(from); if (b) { await setPic(to, b); await setPic(from, null); } }
restorer('reference', async it => {
  if (!DB.reference.some(x => x.id === it.id)) DB.reference.push({ id: it.id, name: it.name ?? '', w: it.w ?? null });
  await movePic(`refbin:${it.id}`, `ref:${it.id}`); return put('reference');
});
/** Photos of deleted items whose 30 days in the Recycle Bin are over. */
const sweep = () => { for (const k of [...state.pics.keys()]) if (k.startsWith('refbin:') && !DB.bin.some(x => x.kind === 'reference' && `refbin:${x.data?.id}` === k)) setPic(k, null); };
on('boot', sweep);

// ---------- Where they're opened from ----------
panel('workoutTab', 'tools', 20, () => `<div class="row t-tools">${act('calc', `${calcIcon()}Calculator`, 'btn')}${act('reference', `${dumbbell(26)}Reference Mode`, 'btn')}</div>`);
// The same two buttons sit in the bar of a routine in progress, where Android has them.
panel('activeBar', 'tools', 10, () => api.toolButtons());
panel('settings', 'reference', 60, () => `<button class="card row" data-a="reference">${dumbbell(28)}<span class="grow"><b>Reference Mode</b><br><span class="sub small">Photos of your bars and dumbbells with their weights, so you remember which is which.</span></span><span class="sub" style="font-size:24px">›</span></button>`);
