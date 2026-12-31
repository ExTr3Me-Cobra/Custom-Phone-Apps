// Every sound is made here, so there are no sound files. Nothing plays before the first tap: browsers do not allow it.
let ctx = null, out = null, hiss = null;
export let muted = false; try { muted = localStorage.cannonMute === '1'; } catch (e) {}
export function setMuted(on) { muted = on; try { localStorage.cannonMute = on ? '1' : ''; } catch (e) {} if (out) out.gain.value = on ? 0 : 0.7; }
export function wake() {
  try {
    if (!ctx) { ctx = new (window.AudioContext || window.webkitAudioContext)(); out = ctx.createGain(); out.gain.value = muted ? 0 : 0.7; const c = ctx.createDynamicsCompressor(); out.connect(c); c.connect(ctx.destination);
      hiss = ctx.createBuffer(1, ctx.sampleRate * 2, ctx.sampleRate); const d = hiss.getChannelData(0); for (let i = 0; i < d.length; i++) d[i] = Math.random() * 2 - 1; }
    if (ctx.state !== 'running') ctx.resume();
  } catch (e) {}
}
function noise(long, loud, from, to, kind = 'lowpass') { if (!ctx || muted) return; const s = ctx.createBufferSource(), f = ctx.createBiquadFilter(), g = ctx.createGain(), t = ctx.currentTime; s.buffer = hiss; f.type = kind; f.frequency.setValueAtTime(from, t); f.frequency.exponentialRampToValueAtTime(to, t + long); g.gain.setValueAtTime(loud, t); g.gain.exponentialRampToValueAtTime(0.001, t + long); s.connect(f); f.connect(g); g.connect(out); s.start(t, Math.random()); s.stop(t + long); }
function tone(from, to, long, loud, shape = 'sine', wait = 0) { if (!ctx || muted) return; const o = ctx.createOscillator(), g = ctx.createGain(), t = ctx.currentTime + wait; o.type = shape; o.frequency.setValueAtTime(from, t); o.frequency.exponentialRampToValueAtTime(to, t + long); g.gain.setValueAtTime(0.0001, t); g.gain.exponentialRampToValueAtTime(loud, t + 0.01); g.gain.exponentialRampToValueAtTime(0.001, t + long); o.connect(g); g.connect(out); o.start(t); o.stop(t + long + 0.02); }
export const play = {
  shot() { noise(0.5, 0.9, 2400, 120); tone(150, 38, 0.4, 0.9); },
  boom(r) { noise(0.6 + r * 0.1, 1, 1400, 50); tone(95, 26, 0.5 + r * 0.06, 1); },
  splash() { noise(0.7, 0.5, 3500, 500, 'bandpass'); tone(420, 120, 0.2, 0.2); },
  puff() { noise(0.35, 0.3, 900, 200); tone(260, 620, 0.25, 0.2, 'triangle'); },
  coin() { [880, 1175, 1568].forEach((f, i) => tone(f, f, 0.22, 0.22, 'triangle', i * 0.07)); },
  lost() { [392, 330, 262, 196].forEach((f, i) => tone(f, f * 0.97, 0.3, 0.25, 'sawtooth', i * 0.14)); },
  turn() { tone(523, 523, 0.16, 0.3, 'triangle'); tone(784, 784, 0.3, 0.3, 'triangle', 0.13); },
  win() { [523, 659, 784, 1047, 784, 1047].forEach((f, i) => tone(f, f, 0.28, 0.3, 'triangle', i * 0.13)); },
  tick() { tone(1200, 900, 0.03, 0.08, 'square'); },
};
