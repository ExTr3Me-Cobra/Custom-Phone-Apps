// What covers the app until it's ready to use: the lock, the first pop-up (Android or iPhone?), the Add to Home Screen guide
// for iPhones, and the first-run welcome (Onboarding.kt). gate() decides which one is up.
import * as C from '../core.js';
import { DB, TIERS } from '../core.js';
import { A, I, act, badge, cover, depth, embedded, on, panel, platform, put, redraw, setPlatform, setProfile, standalone, toast, uncover, $ } from '../ui.js';
import { lockDue, lockShowing, showLock } from './lock.js';
import { chip, installBlock, keepStorage, rankChoice, saveYou, youBoxes } from './settings.js';

const UA = navigator.userAgent;
/** A guess for the first pop-up only; the person chooses. (An iPad says it's a Mac but has a touch screen.) */
const guess = /iPhone|iPad|iPod/.test(UA) || (/Macintosh/.test(UA) && navigator.maxTouchPoints > 1) ? 'ios' : /Android/.test(UA) ? 'android' : null;
/** On an iPhone, only Safari puts a website on the Home Screen properly; other browsers and in-app browsers name themselves. */
const notSafari = /CriOS|FxiOS|EdgiOS|OPiOS|OPT\/|GSA\/|DuckDuckGo|FBAN|FBAV|Instagram|Line\//.test(UA);
const hasData = () => DB.workouts.length > 0 || DB.routines.length > 0;
/** What the cover shows now: 'phone' | 'guide' | 'welcome' | null. */
/** [guide]: 'first' (straight after choosing iPhone in a browser tab) | 'asked' (opened from Home or Settings) | null. */
let step = null, pick = guess, guide = null, hintGone = false, page = 0, importing = null;

function gate() {
  if (lockDue()) { if (!lockShowing()) showLock(); return; }
  if (!platform()) return showPhone();
  if (guide) return showGuide();
  // Data that was here before the welcome existed, or came in with a backup: no questions.
  if (!DB.profile.onb && hasData()) setProfile({ onb: true });
  if (!DB.profile.onb) return showWelcome();
  step = null; uncover();
}

// ---------- The first pop-up ----------
const PHONE = { ios: '<rect x="14" y="3" width="28" height="50" rx="7"/><rect x="23" y="7" width="10" height="3.5" rx="1.75" class="f"/><path d="M24 49h8"/>', android: '<rect x="14" y="3" width="28" height="50" rx="4"/><circle cx="28" cy="9" r="1.8" class="f"/><path d="M20 47l3 3m5-3v3m8-3l-3 3" stroke-width="1.6"/>' };
function showPhone() {
  step = 'phone';
  const one = (v, label) => `<button class="phone ${pick === v ? 'on' : ''}" data-a="osPick" data-v="${v}" aria-pressed="${pick === v}"><svg viewBox="0 0 56 56" aria-hidden="true">${PHONE[v]}</svg><b>${label}</b></button>`;
  cover(`<div class="pop" role="dialog" aria-modal="true" aria-labelledby="poph"><img src="img/icon-192.png" width="64" height="64" alt=""><h2 id="poph">Android or iPhone?</h2>
    <p class="sub">Loadout sets itself up for the phone you're using. You can change this later in Settings.</p>
    <div class="phones">${one('android', 'Android')}${one('ios', 'iPhone')}</div>
    <button class="btn ${pick ? 'go' : 'off'}" data-a="osGo">Continue</button>${pick ? '' : '<p class="sub small">Choose one to continue.</p>'}</div>`);
}

// ---------- iPhone: Add to Home Screen ----------
const SHARE_ICON = '<svg class="ico" viewBox="0 0 24 24" aria-label="Share" role="img"><path d="M12 15V3m0 0L8 7m4-4 4 4M7 10H6a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2v-7a2 2 0 0 0-2-2h-1"/></svg>';
const ADD_ICON = '<svg class="ico" viewBox="0 0 24 24" aria-hidden="true"><rect x="4" y="4" width="16" height="16" rx="4"/><path d="M12 8v8m-4-4h8"/></svg>';
function showGuide() {
  step = 'guide';
  cover(`<div class="guide"><img src="img/icon-192.png" width="64" height="64" alt=""><h2>Add Loadout to your Home Screen</h2>
    <p>Do this <b>before you log anything</b>. Safari and the Home Screen app keep separate data, so what you log in one never shows in the other. After that, always open Loadout from its icon.</p>
    ${notSafari ? `<div class="card warn"><b>Open this page in Safari first.</b><p class="small">This browser can't add Loadout to the Home Screen properly. Copy the link, open Safari, and paste it there.</p>${act('copyLink', 'Copy the link', 'btn')}</div>` : ''}
    <ol class="steps"><li><i>1</i><span>Tap the <b>Share</b> button ${SHARE_ICON} in Safari's toolbar. On newer iPhones it can sit inside the <b>•••</b> menu.</span></li>
      <li><i>2</i><span>Scroll down and tap <b>Add to Home Screen</b> ${ADD_ICON}.</span></li>
      <li><i>3</i><span>Tap <b>Add</b>. Then leave Safari and open Loadout from the new icon.</span></li></ol>
    ${hasData() ? '<p class="sub small">Already logged something here? Save a backup in Settings first, then import it in the Home Screen app.</p>' : ''}
    <span class="grow"></span>${guide === 'asked' ? act('guideDone', 'Close', 'btn') : `${act('guideDone', 'Continue in Safari for now', 'btn')}<p class="sub small center">A reminder stays on Home until you open Loadout from its icon.</p>`}</div>`);
}

// ---------- The welcome ----------
const PAGES = ['welcome', 'start', 'you', 'data', 'ranks', 'ready'];
/** What still needs filling in before Next works, or null. */
function missing() {
  const p = DB.profile;
  if (PAGES[page] === 'start') return importing == null ? 'Choose one to continue.' : null;
  if (PAGES[page] !== 'you') return null;
  return p.bw == null ? 'Enter your body weight to continue.' : p.bw < 60 || p.bw > 700 ? "That body weight doesn't look right."
    : p.age == null ? 'Enter your age to continue.' : p.age < 13 || p.age > 100 ? 'Age must be between 13 and 100.' : null;
}
const title = t => `<h2 class="wt">${t}</h2>`, body = t => `<p class="wb">${t}</p>`;
const PAGE = {
  welcome: () => `<div class="hello">${badge(TIERS[19], 130)}<h2>Welcome to Loadout</h2><p class="sub">Log your lifts. See how you rank.</p></div>`,
  start: () => {
    const choice = (v, icon, t, text) => `<button class="choice ${importing === v ? 'on' : ''}" data-a="welStart" data-v="${v}" aria-pressed="${importing === v}"><span class="em">${icon}</span><span class="grow"><b>${t}</b><span class="sub small">${text}</span></span><i class="tickdot">${importing === v ? '✓' : ''}</i></button>`;
    return `${title('Are you new to Loadout?')}${choice(false, '👋', "I'm new to Loadout", 'Set up from scratch.')}${choice(true, '📦', 'I have data to import', 'A Loadout backup (from this website or the Android app, e.g. moving to a new phone), or your Hevy history.')}
      ${importing ? `${act('import', 'Import a Loadout backup (.zip or .json)', 'btn go')}${A.syncSetup ? act('syncSetup', 'Restore from my private backup', 'btn') : ''}
        ${A.hevyImport ? '<p class="sub small">Hevy history: finish the setup first, then use Settings → Import from the Hevy app.</p>' : ''}` : ''}`;
  },
  you: () => {
    const p = DB.profile, s = p.male ? 'm' : 'f';
    return `${title('About you')}${body('Used to rank your exercises against established data from other people with very similar biometrics. You can change it later in Settings.')}
      <div class="chips">${chip('male', true, 'Male', p.male)}${chip('male', false, 'Female', !p.male)}<span class="grow"></span>${chip('kg', false, 'lbs', !p.kg)}${chip('kg', true, 'kg', !!p.kg)}</div>
      ${youBoxes('in', ' (optional)')}<b>Body fat</b><p class="sub small">Choose by picture, or by body fat percentage if you know it. Ranks allow for it, since strength comes from lean muscle.</p>
      ${C.BODY_FAT[s].map((l, i) => `<button class="bfrow ${p.bf === i + 1 ? 'on' : ''}" data-a="setP" data-k="bf" data-v="${p.bf === i + 1 ? 'null' : i + 1}" aria-pressed="${p.bf === i + 1}"><img src="img/welcome/bf_${s}${i + 1}.webp" width="96" height="76" alt=""><span>Body fat ${l}</span></button>`).join('')}`;
  },
  data: () => `${title('Your data')}${body("Loadout keeps everything in this phone's browser. Nothing is uploaded and there's no account.")}
    ${body(`If the browser's website data is cleared, or the phone is lost, your logs go with it. To keep a copy safe, use <b>Settings → Your data → Save backup now</b> every so often${A.syncSetup ? ', or set up the automatic backup to your own private repo there' : ''}.`)}
    ${installBlock() ? `<div class="card info"><b>On your Home Screen</b>${installBlock()}</div>` : ''}<p class="sub small">You can set this up or change it any time in Settings.</p>`,
  ranks: () => `${title('Ranks')}${body('Exercises with strength data get a rank against people your size, sex and age – from Wood to Legend. The star after a name shows how solid that data is.')}
    <div class="card info"><div class="ladder">${[0, 4, 7, 10, 13, 16, 18, 19].map((t, i) => badge(TIERS[t], 26 + i * 3)).join('')}</div>
      <div class="row">${badge(TIERS[10], 44)}<div><b>Bench Press <span class="star gold">★</span></b><p style="color:${TIERS[10].color};font-size:14px">Gold 2 (top 42%)</p></div></div><p class="sub small">Top 42% = stronger than 58% of them.</p></div>
    <b style="font-weight:500">A star after the name means it's ranked:</b>
    <p class="wb small"><b class="cgold">★ Gold</b> – Ranked from published research that measured that exercise in your sex, fitting your biometrics.</p>
    <p class="wb small"><b class="cblue">★ Blue</b> – Ranked from an estimate: worked out from a similar researched lift, a strength model (bodyweight moves), or data that doesn't fully fit your biometrics.</p>
    <p class="wb small"><b class="cai">★ Purple</b> – Ranked from a rough estimate from AI-generated databases.</p>
    <b style="font-weight:500">Show ranks</b>${rankChoice()}<p class="sub small">You can change this any time in Settings.</p>`,
  ready: () => '<div class="hello"><div class="big">💪</div><h2>You\'re all set</h2><p class="sub">Start a routine from the Workout tab.</p></div>',
};
function showWelcome(keep = step === 'welcome') {
  const y = keep ? $('#cover .pg')?.scrollTop : 0, miss = missing();
  step = 'welcome';
  cover(`<div class="wel"><div class="wdots">${PAGES.map((_, i) => `<i class="${i <= page ? 'on' : ''} ${i === page ? 'now' : ''}"></i>`).join('')}</div>
    <div class="pg" data-pg="${PAGES[page]}">${PAGE[PAGES[page]]()}</div>
    <div class="foot"><p class="sub small center" id="welmiss">${miss ?? ''}</p><div class="row">${page > 0 ? act('welBack', 'Back', 'btn') : ''}${act('welNext', page === 0 ? 'Get started' : page === PAGES.length - 1 ? 'Start lifting' : 'Next', `btn ${miss ? 'off' : 'go'}`, 'id="welnext"')}</div></div></div>`);
  if (y) $('#cover .pg').scrollTop = y;
}
/** After typing in a box: only the hint and the Next button change, so the keyboard stays up. */
function hint() {
  const miss = missing(); if (step !== 'welcome' || !$('#welmiss')) return;
  $('#welmiss').textContent = miss ?? ''; $('#welnext').className = `btn ${miss ? 'off' : 'go'}`;
}
const turn = n => { page = Math.max(0, Math.min(PAGES.length - 1, page + n)); showWelcome(false); };

I.you = el => { saveYou(el, false); hint(); };
Object.assign(A, {
  osPick: d => { pick = d.v; showPhone(); },
  osGo: async () => { if (!pick) return; await setPlatform(pick); if (pick === 'ios' && !standalone() && !embedded) guide = 'first'; gate(); redraw(); },
  a2hs: () => { guide = 'asked'; gate(); },
  guideDone: () => { guide = null; gate(); },
  copyLink: async () => { try { await navigator.clipboard.writeText(location.href); toast('Link copied. Now paste it in Safari.'); } catch { toast(`Type this address in Safari: ${location.host}${location.pathname}`, 8000); } },
  installLater: () => { hintGone = true; if (platform() === 'android') { DB.device.noInstallHint = true; put('device'); } redraw(); },
  welStart: d => { importing = d.v === 'true'; showWelcome(); },
  welBack: () => turn(-1),
  welNext: async () => {
    if (missing()) return;
    if (PAGES[page] === 'data') keepStorage();
    if (page < PAGES.length - 1) return turn(1);
    page = 0; importing = null; await setProfile({ onb: true }); keepStorage(); gate(); redraw();
  },
});

// A reminder on Home until Loadout is opened from its icon. On an iPhone it comes back each time the site is opened in Safari,
// because logging there by mistake strands the data; on Android (where the browser and the icon share data) closing it is for good.
panel('home', 'install', -100, () => {
  if (embedded || standalone() || hintGone || !platform() || (platform() === 'android' && DB.device.noInstallHint)) return '';
  const ios = platform() === 'ios';
  return `<div class="card nudge"><div class="row"><b class="grow">${ios ? 'Add Loadout to your Home Screen' : 'Install Loadout'}</b>${act('installLater', '✕', 'dots', 'aria-label="Close"')}</div>
    <p class="sub small">${ios ? 'Do it before you log anything: Safari and the Home Screen app keep separate data. Then always open Loadout from its icon.' : 'It opens full screen from your Home screen, like an app.'}</p>${ios ? act('a2hs', 'Show me how', 'btn go') : act('install', 'Install Loadout', 'btn go')}</div>`;
});

on('boot', gate);
on('gate', gate);
on('restored', () => { if (step) gate(); });
// A screen opened from the welcome (restoring from the private backup, say) shows over it; back on a tab, the cover returns.
on('rendered', () => { if (!step || lockDue()) return; if (depth() > 1) uncover(); else gate(); });
