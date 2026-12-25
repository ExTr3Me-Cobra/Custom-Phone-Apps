// The rest timer. The beeps are booked ahead with the audio clock, so they're on time even if the page is slowed down.
// A locked iPhone stops the page completely, so nothing can sound then: the app says so when you come back.
export const rest = { endsAt: 0, total: 0 };
let ctx, beeps = [], onChange = () => {};
export const setup = f => { onChange = f; };
/** Phones only allow sound that starts from a tap, so this runs on the first one. */
export function unlock() {
  const A = window.AudioContext || window.webkitAudioContext;
  if (A && !ctx) ctx = new A();
  if (ctx && ctx.state !== 'running') ctx.resume().catch(() => {});
}
function quiet() { for (const o of beeps) try { o.stop(); } catch { /* already stopped */ } beeps = []; }
function tone(at, freq, len) {
  const o = ctx.createOscillator(), g = ctx.createGain();
  o.frequency.value = freq; o.connect(g).connect(ctx.destination);
  g.gain.setValueAtTime(0, at); g.gain.linearRampToValueAtTime(.5, at + .02); g.gain.setValueAtTime(.5, at + len - .05); g.gain.linearRampToValueAtTime(0, at + len);
  o.start(at); o.stop(at + len); beeps.push(o);
}
function book(sound) {
  quiet();
  const left = (rest.endsAt - Date.now()) / 1000;
  if (!ctx || !sound || left <= 0) return;
  [[0, 880], [.28, 880], [.56, 1320]].forEach(([d, f], i) => tone(ctx.currentTime + left + d, f, i === 2 ? .5 : .2));
}
export function start(sec, sound) { unlock(); rest.total = sec; rest.endsAt = Date.now() + sec * 1000; book(sound); onChange(); }
export function add(sec, sound) {
  if (!rest.endsAt) return;
  rest.endsAt += sec * 1000; rest.total = Math.max(1, rest.total + sec);
  if (rest.endsAt <= Date.now()) return stop();
  book(sound); onChange();
}
export function stop() { quiet(); rest.endsAt = 0; onChange(); }
/** The time is up: the booked beeps are playing, so leave them be. */
export function finished() { rest.endsAt = 0; onChange(); }
/** Passing last time's hold on a stopwatch. */
export function chime() { if (ctx) [[0, 1047], [.12, 1319], [.24, 1568]].forEach(([d, f]) => tone(ctx.currentTime + d, f, .16)); }
