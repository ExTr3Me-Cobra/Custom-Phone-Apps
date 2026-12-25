// App lock: opening Loadout asks for the phone's Face ID, fingerprint or passcode (AppLock.kt), done with a passkey kept on this phone.
// It only keeps casual eyes out: the data isn't encrypted. The lock belongs to this phone (DB.device), so a backup never carries it.
import { DB } from '../core.js';
import { A, closeSheet, confirm, cover, embedded, emit, on, put, toast, $ } from '../ui.js';

const GRACE = 60e3, WAIT = 10 * 60e3, LEFT = 'loadout.leftAt';
const b64 = buf => btoa(String.fromCharCode(...new Uint8Array(buf)));
const bytes = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
const rand = n => crypto.getRandomValues(new Uint8Array(n));
const left = () => { try { return Number(localStorage.getItem(LEFT)) || 0; } catch { return 0; } };
/** Unlocked for this visit. Coming back within a minute (from the camera, a file picker, a reload) doesn't ask again, as on Android. */
let open = false, shown = false, failed = false, can = false;

/** Null when this phone can lock the app; otherwise why not. */
export const lockUnavailable = () => embedded ? "The app lock can't be used in this preview." : !window.PublicKeyCredential || !navigator.credentials ? "This browser can't lock apps with the phone's screen lock."
  : can ? null : "Set up a screen lock (PIN, pattern, password, fingerprint or face) in your phone's settings first.";
export const lockOn = () => !!DB.device.lock;
/** Should the lock screen be up right now? */
export const lockDue = () => lockOn() && !open;
export const lockShowing = () => shown;

/** Shows the phone's own prompt; true only when it checked it was you. */
async function prove() {
  const c = await navigator.credentials.get({ publicKey: { challenge: rand(32), userVerification: 'required', timeout: 60000,
    allowCredentials: [{ type: 'public-key', id: bytes(DB.device.lock.id), transports: ['internal'] }] } });
  return (new Uint8Array(c.response.authenticatorData)[32] & 4) > 0;   // the "user verified" flag
}
const why = e => e?.name === 'NotAllowedError' ? 'Cancelled, or the phone took too long.' : e?.name === 'SecurityError' ? "The app lock needs the hosted site (https)." : "The phone couldn't show its unlock prompt.";

/**
 * Turning it on: the phone makes a passkey, checking it's you as it does (so a phone that can't do that never gets locked).
 * One prompt only: an iPhone wants a fresh tap for every prompt, so a second "now prove it" straight after would be refused there.
 * Gives an error text, or null.
 */
export async function lockEnable() {
  const no = lockUnavailable(); if (no) return no;
  try {
    const c = await navigator.credentials.create({ publicKey: { challenge: rand(32), rp: { name: 'Loadout' }, user: { id: rand(16), name: 'Loadout app lock', displayName: 'Loadout app lock' },
      pubKeyCredParams: [{ type: 'public-key', alg: -7 }, { type: 'public-key', alg: -257 }], timeout: 60000, attestation: 'none',
      authenticatorSelection: { authenticatorAttachment: 'platform', userVerification: 'required', residentKey: 'discouraged' } } });
    DB.device.lock = { id: b64(c.rawId) };
  } catch (e) { return `App lock wasn't turned on. ${why(e)}`; }
  open = true; await put('device'); return null;
}
/** Turning it off asks first, like opening the app does. */
export async function lockDisable() {
  try { if (!await prove()) throw new Error('unverified'); } catch (e) { return `App lock is still on. ${why(e)}`; }
  delete DB.device.lock; delete DB.device.lockResetAt; await put('device'); return null;
}

const waitLeft = () => Math.max(0, (DB.device.lockResetAt ?? 0) - Date.now());
const clock = ms => `${Math.floor(ms / 60e3)}:${String(Math.ceil(ms / 1000) % 60).padStart(2, '0')}`;
function draw(msg = '') {
  const at = DB.device.lockResetAt, ms = waitLeft();
  shown = true; closeSheet();
  cover(`<div class="lock"><div class="big">🔒</div><h2>Loadout is locked</h2><button class="btn go" data-a="unlock">Unlock</button><p class="red small" id="lockmsg">${msg}</p>
    ${at && !ms ? '<button class="btn" data-a="lockOff">Turn off app lock</button>' : at ? `<p class="sub small">You can turn the lock off here in <b id="lockwait">${clock(ms)}</b>. Keep Loadout open.</p>`
    : failed ? '<button class="sub small" data-a="lockLost" style="min-height:44px">Can\'t unlock?</button>' : ''}</div>`);
}
/** Puts the lock screen up and asks straight away (a phone may refuse a prompt that didn't start from a tap: then the button does it). */
export function showLock() { draw(); unlock(true); }
async function unlock(quiet) {
  try {
    if (!await prove()) throw new Error('unverified');
    open = true; shown = failed = false;
    if (DB.device.lockResetAt) { delete DB.device.lockResetAt; put('device'); }
    emit('gate');
  } catch (e) { failed = true; if (shown) draw(quiet === true ? '' : why(e)); }
}
Object.assign(A, {
  unlock,
  // The way back in if the phone's passkey is gone (deleted, or the phone's password saving was turned off): a wait a passer-by won't sit through.
  lockLost: async () => { if (await confirm('If your phone no longer has the passkey it made for Loadout, you can turn the lock off after waiting 10 minutes on this screen. Start the wait?', 'Start the 10 minute wait', 'go')) { DB.device.lockResetAt = Date.now() + WAIT; await put('device'); draw(); } },
  lockOff: async () => { if (!DB.device.lockResetAt || waitLeft()) return; delete DB.device.lock; delete DB.device.lockResetAt; await put('device'); open = true; shown = false; toast('App lock is off.'); emit('gate'); },
});
on('beat', () => { if (!shown || !DB.device.lockResetAt) return; const ms = waitLeft(); if (ms && $('#lockwait')) $('#lockwait').textContent = clock(ms); else if (!ms && !$('[data-a=lockOff]')) draw(); });
on('boot', async () => {
  const t = Date.now() - left(); open = t >= 0 && t < GRACE;
  can = !embedded && !!window.PublicKeyCredential && await PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable?.().catch(() => false) === true;
});
// Only an unlocked app starts the minute: otherwise leaving the lock screen and coming back would open it.
const leave = () => { if (lockOn() && open) try { localStorage.setItem(LEFT, Date.now()); } catch { /* private mode: it just asks every time */ } };
addEventListener('pagehide', leave);
document.addEventListener('visibilitychange', () => {
  if (document.hidden) return leave();
  if (lockOn() && open && Date.now() - left() > GRACE) { open = false; emit('gate'); }
});
