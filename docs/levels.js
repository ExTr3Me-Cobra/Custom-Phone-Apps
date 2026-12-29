/*
 * Cobra Keys level maker for the browser: a line-by-line port of the Android app's
 * AudioAnalyzer.kt, LevelGenerator.kt, Levels.kt (make, encode) and Theme.kt (clear, fromText).
 *
 * The Kotlin works in 32-bit floats nearly everywhere, and one flipped threshold changes a tile, so every
 * float step here is rounded to 32 bits (Math.fround, Float32Array) exactly where Kotlin rounds, and the
 * odd-looking order of operations is the Kotlin's own. Do not "tidy" the arithmetic: checked note for
 * note against the app by docs/tools/parity.js.
 *
 *   CobraLevels.analyze(samples, onProgress)          samples: Float32Array, mono, 22050 Hz
 *   CobraLevels.makeDoc(analysis, durationMs, text)   the saved level document, as a plain object
 *   CobraLevels.generate(analysis, "EXPERT", durationMs)
 */
(function (root) {
  'use strict';

  var f = Math.fround;
  var max = Math.max, min = Math.min, abs = Math.abs, trunc = Math.trunc, log = Math.log;

  // Float constants that are not exact in binary, as Kotlin's 1.1f, 0.3f... hold them.
  var F0_004 = f(0.004), F0_02 = f(0.02), F0_04 = f(0.04), F0_05 = f(0.05), F0_06 = f(0.06), F0_09 = f(0.09), F0_1 = f(0.1);
  var F0_11 = f(0.11), F0_13 = f(0.13), F0_15 = f(0.15), F0_19 = f(0.19), F0_2 = f(0.2), F0_22 = f(0.22);
  var F0_3 = f(0.3), F0_4 = f(0.4), F0_45 = f(0.45), F0_6 = f(0.6), F0_72 = f(0.72), F0_8 = f(0.8);
  var F0_85 = f(0.85), F0_9 = f(0.9), F1_03 = f(1.03), F1_09 = f(1.09), F1_1 = f(1.1), F1_15 = f(1.15);
  var F1_3 = f(1.3), F1_6 = f(1.6), F0_001 = f(0.001), F1E_9 = f(1e-9);

  /** Kotlin's Float.roundToInt(): halves go up. */
  function roundToInt(x) { return Math.round(x) | 0; }
  /** Kotlin's Float.toInt(): cut off toward zero, kept inside the Int range. */
  function toInt(x) {
    if (x !== x) return 0;
    if (x >= 2147483647) return 2147483647;
    if (x <= -2147483648) return -2147483648;
    return trunc(x) | 0;
  }
  /** Kotlin's Float.compareTo(): like <, but -0 sorts before 0 and NaN after everything. */
  function compareFloat(a, b) {
    if (a < b) return -1;
    if (a > b) return 1;
    if (a === b) {
      if (a !== 0) return 0;
      var na = 1 / a < 0, nb = 1 / b < 0;
      return na === nb ? 0 : (na ? -1 : 1);
    }
    var an = a !== a, bn = b !== b;
    return an === bn ? 0 : (an ? 1 : -1);
  }
  /** java.util.Arrays.binarySearch(float[], key) and Kotlin's List<Float>.binarySearch: the same walk. */
  function binarySearch(arr, key) {
    var low = 0, high = arr.length - 1;
    while (low <= high) {
      var mid = (low + high) >>> 1;
      var c = compareFloat(arr[mid], key);
      if (c < 0) low = mid + 1;
      else if (c > 0) high = mid - 1;
      else return mid;
    }
    return -(low + 1);
  }
  function clampF(x, lo, hi) { return x < lo ? lo : (x > hi ? hi : x); }
  function sortedFloats(values) { return Float32Array.from(values).sort(); }

  // ------------------------------------------------------------------ AudioAnalyzer.kt

  var FRAME = 1024, HOP = 256, BANDS = 36, LAG = 3;
  var SAMPLE_RATE = 22050;
  // Following notes to their end (see "How long each note rings"): how many steps a note is followed for at
  // most (2.5 s), how many notes may start on one step, the steps that set a note's level (its first 116 ms),
  // and how far it may dip (about 150 ms) before it counts as over.
  var RING_STEPS = 216, RING_NOTES = 3, RING_START = 10, RING_DIP = 13, RING_SLOTS = RING_STEPS * RING_NOTES;

  /** Fft.transform: in place, the length a power of two. */
  function fft(re, im) {
    var n = re.length;
    var j = 0, i, bit, t;
    for (i = 1; i < n; i++) {
      bit = n >> 1;
      while ((j & bit) !== 0) { j ^= bit; bit >>= 1; }
      j ^= bit;
      if (i < j) {
        t = re[i]; re[i] = re[j]; re[j] = t;
        t = im[i]; im[i] = im[j]; im[j] = t;
      }
    }
    var len = 2;
    while (len <= n) {
      var ang = -2.0 * Math.PI / len;
      var wr = f(Math.cos(ang));
      var wi = f(Math.sin(ang));
      var half = len >> 1;
      i = 0;
      while (i < n) {
        var cr = 1, ci = 0;
        for (var k = 0; k < half; k++) {
          var a = i + k;
          var b = a + half;
          var xr = f(f(re[b] * cr) - f(im[b] * ci));
          var xi = f(f(re[b] * ci) + f(im[b] * cr));
          re[b] = re[a] - xr; im[b] = im[a] - xi;
          re[a] = re[a] + xr; im[a] = im[a] + xi;
          var nr = f(f(cr * wr) - f(ci * wi));
          ci = f(f(cr * wi) + f(ci * wr));
          cr = nr;
        }
        i += len;
      }
      len <<= 1;
    }
  }

  /**
   * Listens to a whole song (mono samples at 22050 Hz) and measures where new sounds start.
   * The app feeds its analyzer in pieces; a frame is cut every 256 samples once 1024 are in, which is
   * the same as frame number k covering samples k*256 .. k*256+1023.
   */
  function analyze(samples, onProgress) {
    var sampleRate = SAMPLE_RATE;
    var window = new Float32Array(FRAME);
    var i, b, k, p;
    for (i = 0; i < FRAME; i++) window[i] = 0.5 - 0.5 * Math.cos(2.0 * Math.PI * i / FRAME);
    var re = new Float32Array(FRAME), im = new Float32Array(FRAME);
    var bandOfBin = new Int32Array(FRAME / 2);
    var history = [], logHistory = [];
    for (i = 0; i <= LAG; i++) { history.push(new Float32Array(BANDS)); logHistory.push(new Float32Array(FRAME / 2)); }
    var diff = new Float32Array(BANDS), sorted = new Float32Array(BANDS);
    var tuneFrom = max(10, trunc(200.0 * FRAME / sampleRate));
    var tuneTo = min(FRAME / 2 - 12, trunc(4500.0 * FRAME / sampleRate));
    var magSum = new Float32Array(FRAME / 2 + 1);
    var lnFrom = f(log(tuneFrom));
    var lnSpan = max(F0_1, f(f(log(tuneTo)) - f(log(tuneFrom))));
    // The notes being followed: up to RING_NOTES that started on each of the last RING_STEPS steps.
    var noteBin = new Int32Array(RING_NOTES), noteRise = new Float32Array(RING_NOTES);
    var ringBin = new Int32Array(RING_SLOTS).fill(-1), ringTop = new Float32Array(RING_SLOTS);
    var ringGone = new Int32Array(RING_SLOTS), ringLast = new Int32Array(RING_SLOTS);
    var magHistory = [];
    for (i = 0; i <= LAG; i++) magHistory.push(new Float32Array(FRAME / 2));

    // Bands are spaced like piano keys (evenly in pitch) from 60 Hz to 10 kHz.
    var lo = 60.0;
    var hi = min(10000.0, sampleRate / 2.0 * 0.95);
    for (var bin = 0; bin < FRAME / 2; bin++) {
      var hz = bin * sampleRate / FRAME;
      bandOfBin[bin] = (hz < lo || hz > hi) ? -1 : min(BANDS - 1, trunc(log(hz / lo) / log(hi / lo) * BANDS));
    }
    var lowBands = min(BANDS - 1, max(0, trunc(log(160.0 / lo) / log(hi / lo) * BANDS)));

    var count = samples.length;
    var total = count >= FRAME ? Math.floor((count - FRAME) / HOP) + 1 : 0;
    var flux = [new Float32Array(total), new Float32Array(total), new Float32Array(total)];
    var bright = [new Float32Array(total), new Float32Array(total), new Float32Array(total)];
    var energy = new Float32Array(total);
    var ring = bright[1];

    var oldMag, q;
    /** Keeps the spike at bin k (now m high) if it is one of the RING_NOTES that grew the most on this step. */
    function note(k, m) {
      var grown = f(m - max(oldMag[k], max(oldMag[k - 1], oldMag[k + 1])));
      // Only a spike that is mostly new: at least half of it was not there three steps ago.
      if (grown <= noteRise[RING_NOTES - 1] || grown < f(m * 0.5) || k + (k >> 6) + 11 > FRAME / 2) return;
      q = RING_NOTES - 1;
      while (q > 0 && grown > noteRise[q - 1]) { noteRise[q] = noteRise[q - 1]; noteBin[q] = noteBin[q - 1]; q--; }
      noteRise[q] = grown; noteBin[q] = k;
    }
    for (var frames = 0; frames < total; frames++) {
      var base = frames * HOP;
      for (i = 0; i < FRAME; i++) {
        re[i] = samples[base + i] * window[i];
        im[i] = 0;
      }
      fft(re, im);
      var cur = history[frames % (LAG + 1)];
      cur.fill(0);
      var curLog = logHistory[frames % (LAG + 1)];
      var mag = magHistory[frames % (LAG + 1)];
      magSum[0] = 0;
      var m;
      for (bin = 0; bin < FRAME / 2; bin++) {
        m = f(Math.sqrt(f(f(re[bin] * re[bin]) + f(im[bin] * im[bin]))));
        mag[bin] = m;
        magSum[bin + 1] = magSum[bin] + m;
        curLog[bin] = log(f(1 + f(0.5 * m)));
        b = bandOfBin[bin];
        if (b >= 0 && bin > 0) cur[b] = cur[b] + m;
      }
      var sum = 0;
      for (b = 0; b < BANDS; b++) {
        cur[b] = log(f(1 + f(0.5 * cur[b])));
        sum = f(sum + cur[b]);
      }
      var rise = 0, weighted = 0, beat = 0, tune = 0, tuneWeighted = 0;
      for (q = 0; q < RING_NOTES; q++) { noteBin[q] = -1; noteRise[q] = 0; }
      if (frames >= LAG) {
        var old = history[(frames - LAG) % (LAG + 1)];
        for (b = 0; b < BANDS; b++) {
          diff[b] = cur[b] - old[b];
          sorted[b] = diff[b];
          if (diff[b] > 0) {
            rise = f(rise + diff[b]);
            weighted = f(weighted + f(diff[b] * b));
          }
        }
        // A drum hit makes every band jump at once; a sung or played note lifts only a few.
        sorted.sort();
        var shared = max(0, sorted[trunc(BANDS * 35 / 100)]);
        beat = f(shared * BANDS);
        for (b = 0; b < lowBands; b++) beat = f(beat + max(0, f(diff[b] - shared)));

        // The "tune" share counts only sharp spikes in the spectrum that have just risen.
        var oldLog = logHistory[(frames - LAG) % (LAG + 1)];
        oldMag = magHistory[(frames - LAG) % (LAG + 1)];
        for (k = tuneFrom; k <= tuneTo; k++) {
          m = mag[k];
          if (m < mag[k - 1] || m < mag[k + 1]) continue;
          note(k, m);
          var around = f(f(f(f(magSum[k + 11] - magSum[k + 3]) + magSum[k - 2]) - magSum[k - 10]) / 16);
          if (m < f(around * 3)) continue;
          var before = max(oldLog[k], max(oldLog[k - 1], oldLog[k + 1]));
          var d = f(curLog[k] - before);
          if (d > 0) {
            tune = f(tune + d);
            tuneWeighted = f(tuneWeighted + f(d * f(log(k))));
          }
        }
      }
      flux[0][frames] = rise;
      bright[0][frames] = rise > 0 ? f(f(weighted / rise) / (BANDS - 1)) : 0.5;
      flux[1][frames] = beat;

      // How long each note rings. The peaks of the spectrum that grew the most on this step (up to
      // RING_NOTES of them) are taken as the notes that start here, and from now on each one's own narrow
      // strip of the spectrum is watched (a little wider for high notes, whose pitch wavers across more
      // bins). A note is over once its strip no longer stands clear of the spectrum either side of it, or
      // has sunk to a quarter of its level in its first RING_START steps, for RING_DIP steps more than not
      // (so a drum hit or a short dip does not end it). Drums and other instruments play elsewhere in the
      // spectrum and leave the strip alone. ring[step] ends up as -1 when no note started on that step,
      // otherwise -1 - (the steps the longest of its notes lasted). (Before, bright[1] was a copy of
      // bright[0], which is never negative: that is how an analysis without this is told apart.)
      var slot = (frames % RING_STEPS) * RING_NOTES;
      ring[frames] = -1;
      if (frames >= RING_STEPS) {
        for (q = 0; q < RING_NOTES; q++) if (ringBin[slot + q] >= 0) ring[frames - RING_STEPS] = min(ring[frames - RING_STEPS], -2 - ringLast[slot + q]);
      }
      for (q = 0; q < RING_NOTES; q++) { ringBin[slot + q] = noteBin[q]; ringTop[slot + q] = 0; ringGone[slot + q] = 0; ringLast[slot + q] = 0; }
      for (var s = 0; s < RING_STEPS * RING_NOTES; s++) {
        k = ringBin[s];
        if (k < 0) continue;
        var age = (frames - trunc(s / RING_NOTES) + RING_STEPS) % RING_STEPS;
        var w = 1 + (k >> 6);
        var level = mag[k - w];
        for (b = k - w + 1; b <= k + w; b++) if (mag[b] > level) level = mag[b];
        if (age < RING_START) {
          if (level > ringTop[s]) ringTop[s] = level;
          ringLast[s] = age;
          continue;
        }
        var beside = f(f(f(f(magSum[k + w + 10] - magSum[k + w + 2]) + magSum[k - w - 1]) - magSum[k - w - 9]) / 16);
        if (level >= f(ringTop[s] * 0.25) && level >= f(beside * 2.5)) {
          if (ringGone[s] > 0) ringGone[s]--;
          if (ringGone[s] === 0) ringLast[s] = age;
        } else if (++ringGone[s] >= RING_DIP) {
          ring[frames - age] = min(ring[frames - age], -2 - ringLast[s]);
          ringBin[s] = -1;
        }
      }
      flux[2][frames] = tune;
      bright[2][frames] = tune > 0 ? f(f(f(tuneWeighted / tune) - lnFrom) / lnSpan) : 0.5;
      energy[frames] = sum;
      if (onProgress && (frames & 127) === 127) onProgress(frames / total);
    }
    // The notes still being followed when the song ends lasted until their last good step.
    for (var s2 = 0; s2 < RING_STEPS * RING_NOTES; s2++) {
      if (ringBin[s2] < 0) continue;
      var born = total - 1 - (total - 1 - trunc(s2 / RING_NOTES) + RING_STEPS) % RING_STEPS;
      ring[born] = min(ring[born], -2 - ringLast[s2]);
    }
    var sung = tuneOf(samples, flux[0], total);
    if (onProgress) onProgress(1);
    // (bright[1] holds how long each note rings, not a brightness: see above.)
    return { hopMs: f(f(HOP * 1000) / sampleRate), flux: flux, bright: bright, energy: energy, size: total, tune: sung.tune, clear: sung.clear };
  }

  // ------------------------------------------------------------------ LevelGenerator.kt

  var LANES = 4;
  var DIFFICULTIES = ['EASY', 'NORMAL', 'HARD', 'EXPERT', 'EXTREME'];      // Extreme has a fifth lane in the middle, numbered 1.5: see fiveLanes

  /**
   * Which note starts at each new sound (generator 2.0): the spectrum just after it, less what was already sounding just before, is matched with the
   * overtones of every note from E2 to E6. tune[step] is that note (as a MIDI number, in half semitones) and clear[step] how far it stands out from the
   * rest: about 1 for a drum, 3 and more for a clean note. Both are 0 where no sound starts.
   */
  function tuneOf(samples, rise, total) {
    var LONG = 3072, SIZE = 4096, FROM = 40, STEPS = 97, HARM = 12;
    var tune = new Float32Array(total), clear = new Float32Array(total);
    var re = new Float32Array(SIZE), im = new Float32Array(SIZE), win = new Float32Array(LONG), up = new Float32Array(SIZE / 2), was = new Float32Array(SIZE / 2);
    var i, k, j, h;
    for (i = 0; i < LONG; i++) win[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * (i + 0.5) / LONG);
    var bins = [];
    for (j = 0; j < STEPS; j++) { var hz = 440 * Math.pow(2, (FROM + j / 2 - 69) / 12), row = []; for (h = 1; h <= HARM; h++) row.push(hz * h * SIZE / SAMPLE_RATE); bins.push(row); }
    var fits = new Float32Array(STEPS);
    for (var x = 3; x < total - 3; x++) {
      var v = rise[x - 1] + 2 * rise[x] + rise[x + 1];
      if (v <= 0 || v < rise[x - 2] + 2 * rise[x - 1] + rise[x] || v <= rise[x] + 2 * rise[x + 1] + rise[x + 2]) continue;
      var at = x * HOP + FRAME / 2, a0 = at, b0 = at - 384 - LONG;
      re.fill(0); im.fill(0);
      for (i = 0; i < LONG; i++) { re[i] = a0 + i < samples.length ? samples[a0 + i] * win[i] : 0; im[i] = b0 + i >= 0 ? samples[b0 + i] * win[i] : 0; }
      fft(re, im);      // two sounds in one go: their spectra come apart by symmetry
      for (k = 1; k < SIZE / 2; k++) {
        var r2 = re[SIZE - k], i2 = im[SIZE - k];
        up[k] = Math.sqrt(Math.sqrt((re[k] + r2) * (re[k] + r2) + (im[k] - i2) * (im[k] - i2)));
        was[k] = Math.sqrt(Math.sqrt((im[k] + i2) * (im[k] + i2) + (re[k] - r2) * (re[k] - r2)));
      }
      var top = 0, best = -1, sum = 0;
      for (j = 0; j < STEPS; j++) {
        var fit = 0, w = 1;
        for (h = 0; h < HARM; h++) {
          k = Math.round(bins[j][h]); if (k > SIZE / 2 - 12) break;
          var peak = Math.max(up[k - 1], up[k], up[k + 1]), old = Math.max(was[k - 1], was[k], was[k + 1]);
          var floor = (up[k - 8] + up[k - 6] + up[k + 6] + up[k + 8]) / 4;      // a drum fills the spectrum evenly: only what stands out from its surroundings counts
          fit += w * Math.max(0, Math.min(peak - old * 0.9, peak - floor * 1.15)); w *= 0.88;
        }
        fits[j] = fit; sum += fit; if (fit > top) { top = fit; best = j; }
      }
      if (best < 0 || sum <= 0) continue;
      tune[x] = FROM + best / 2; clear[x] = Math.min(20, top / (sum / STEPS));
    }
    return { tune: tune, clear: clear };
  }

  // tempo, beats and bar depend only on the analysis; generate asks for them once per difficulty (and once
  // more for Expert's slides), so the answers are kept. This changes no result, only the time taken.
  var memo = typeof WeakMap !== 'undefined' ? new WeakMap() : null;
  function kept(a, name, make) {
    if (!memo) return make();
    var m = memo.get(a);
    if (!m) { m = {}; memo.set(a, m); }
    if (!(name in m)) m[name] = make();
    return m[name];
  }

  /** Beats per minute, or 0 when the song has no steady beat to find. */
  function tempo(a) { return kept(a, 'tempo', function () { return tempoOf(a); }); }
  function tempoOf(a) {
    var n = a.size;
    if (n < 400) return 0;
    var env = a.flux[0];
    var hopMs = a.hopMs;
    var C = 281;
    var speeds = new Float32Array(C);
    var c;
    for (c = 0; c < C; c++) speeds[c] = 60 + c * 0.5;
    var fit = new Float64Array(C);
    for (c = 0; c < C; c++) {
      var lag = f(f(60000 / speeds[c]) / hopMs);
      var lag2 = f(lag * 2);
      var sum = 0.0;
      var i = 0;
      while (f(i + lag2) < n) {
        sum += f(env[i] * f(env[toInt(f(i + lag))] + f(0.5 * env[toInt(f(i + lag2))])));
        i += 2;
      }
      fit[c] = sum;
    }
    var out = inThrees(a, env, 0, n, 2, speeds, fit);
    var best = 0;
    var bestScore = 0.0;
    for (c = 0; c < C; c++) {
      if (out[c]) continue;
      // Most songs sit near 120 beats a minute, so a tie goes to the speed nearer that.
      var octaves = log(speeds[c] / 120.0) / log(2.0);
      var score = fit[c] * Math.exp(-0.5 * (octaves / 0.7) * (octaves / 0.7));
      if (score > bestScore) {
        bestScore = score;
        best = speeds[c];
      }
    }
    return best;
  }

  /** Which of the speeds are no beat at all, but two thirds of the real one (see the Kotlin for the why). */
  function inThrees(a, env, from, to, step, speeds, fit) {
    var hopMs = a.hopMs;
    var C = speeds.length;
    /** How strongly the music comes back after a wait of lag steps. */
    function echo(lag) {
      var sum = 0.0;
      var i = from;
      while (f(i + lag) < to) { sum += f(env[i] * env[toInt(f(i + lag))]); i += step; }
      return sum;
    }
    var out = new Array(C);
    for (var c = 0; c < C; c++) {
      // The best fit among the speeds one and a half times as fast, and half of that.
      var other = 0.0;
      for (var k = 0; k < C; k++) {
        var ratio = f(speeds[k] / speeds[c]);
        if (abs(f(ratio - 1.5)) <= F0_04 || abs(f(ratio - 0.75)) <= F0_02) other = max(other, fit[k]);
      }
      if (other < fit[c] * 0.8) { out[c] = false; continue; }
      var lag = f(f(60000 / speeds[c]) / hopMs);
      var half = echo(f(lag / 2));
      out[c] = half < echo(f(lag / 3)) && half < echo(f(f(lag * 2) / 3));
    }
    return out;
  }

  /** The length of a beat at every step of the song, in analysis steps. */
  function beatLengths(a, env, overall) {
    var n = a.size;
    var hopMs = a.hopMs;
    var whole = f(f(60000 / overall) / hopMs);
    var win = toInt(f(8000 / hopMs));
    var hopW = toInt(f(2000 / hopMs));
    var out = new Float32Array(n);
    var i, c, w, p;
    if (n < win * 2) { out.fill(whole); return out; }
    var starts = [];
    var s0 = 0;
    while (s0 + win <= n) { starts.push(s0); s0 += hopW; }
    var S = starts.length;
    var C = 141;
    var speeds = new Float32Array(C);
    for (c = 0; c < C; c++) speeds[c] = 60 + c;
    var score = [];
    var fit = new Float64Array(C);
    for (w = 0; w < S; w++) {
      var from = starts[w];
      var row = new Float32Array(C);
      var top = F1E_9;
      for (c = 0; c < C; c++) {
        var lag = f(f(60000 / speeds[c]) / hopMs);
        var lag2 = f(lag * 2);
        var sum = 0.0;
        i = from;
        while (f(i + lag2) < from + win) {
          sum += f(env[i] * f(env[toInt(f(i + lag))] + f(0.5 * env[toInt(f(i + lag2))])));
          i++;
        }
        fit[c] = sum;
      }
      var threes = inThrees(a, env, from, from + win, 1, speeds, fit);
      for (c = 0; c < C; c++) {
        // The same leaning as for the whole song: a tie goes to the speed nearer 120.
        var octaves = log(speeds[c] / 120.0) / log(2.0);
        row[c] = threes[c] ? 0 : fit[c] * Math.exp(-0.5 * (octaves / 0.7) * (octaves / 0.7));
        if (row[c] > top) top = row[c];
      }
      for (c = 0; c < C; c++) row[c] = row[c] / top;
      score.push(row);
    }
    // The best run of speeds: each stretch's own fit, less a charge for changing speed between stretches.
    var best = [], back = [];
    for (w = 0; w < S; w++) { best.push(new Float32Array(C)); back.push(new Int32Array(C)); }
    var logs = new Float32Array(C);
    for (c = 0; c < C; c++) logs[c] = log(speeds[c]) / log(2.0);
    for (c = 0; c < C; c++) best[0][c] = score[0][c];
    for (w = 1; w < S; w++) {
      var prev = best[w - 1];
      for (c = 0; c < C; c++) {
        var topV = -Infinity;
        var at = 0;
        for (p = 0; p < C; p++) {
          var jump = f(logs[c] - logs[p]);
          var v = f(prev[p] - f(f(6 * jump) * jump));
          if (v > topV) { topV = v; at = p; }
        }
        best[w][c] = score[w][c] + topV;
        back[w][c] = at;
      }
    }
    var pick = new Int32Array(S);
    c = 0;
    for (var k = 0; k < C; k++) if (best[S - 1][k] > best[S - 1][c]) c = k;
    for (w = S - 1; w >= 0; w--) { pick[w] = c; c = back[w][c]; }
    // Between the middles of two stretches the beat length slides evenly from one to the other.
    var length = new Float32Array(S);
    for (w = 0; w < S; w++) length[w] = f(60000 / speeds[pick[w]]) / hopMs;
    var halfWin = f(win / 2);
    for (i = 0; i < n; i++) {
      var x = f(f(i - halfWin) / hopW);
      var w0 = min(max(toInt(x), 0), S - 1);
      var w1 = min(w0 + 1, S - 1);
      var fr = clampF(f(x - w0), 0, 1);
      out[i] = f(length[w0] * f(1 - fr)) + f(length[w1] * fr);
    }
    return out;
  }

  /** When each beat of the song falls, in ms (Float32Array). Empty when the song has no steady beat. */
  function beats(a) { return kept(a, 'beats', function () { return beatsOf(a); }); }
  function beatsOf(a) {
    if (a.given && a.given.length > 7) return Float32Array.from(a.given);      // beats found by a better ear than this one (tools/relevel)
    var bpm = tempo(a);
    var n = a.size;
    if (bpm <= 0) return new Float32Array(0);
    var hop = a.hopMs;
    var raw = a.flux[0];
    var e = new Float32Array(n);
    var mean = 0.0;
    var i, d, j;
    for (i = 0; i < n; i++) {
      e[i] = f(f(f(0.25 * raw[max(0, i - 1)]) + f(0.5 * raw[i])) + f(0.25 * raw[min(n - 1, i + 1)]));
      mean += e[i];
    }
    mean /= n;
    var spread = 0.0;
    for (i = 0; i < n; i++) spread += (e[i] - mean) * (e[i] - mean);
    spread = Math.sqrt(spread / n);
    if (spread <= 0.0) return new Float32Array(0);
    for (i = 0; i < n; i++) e[i] = e[i] / spread;

    // The chain of beats that lands on the most new sounds while staying evenly spaced.
    var lengths = beatLengths(a, raw, bpm);
    var longest = lengths[0];
    for (i = 1; i < n; i++) longest = max(longest, lengths[i]);
    var hi = roundToInt(f(longest * 2));
    var logOf = new Float32Array(hi + 2);
    for (i = 1; i < hi + 2; i++) logOf[i] = log(i);
    var total = new Float32Array(n);
    var from = new Int32Array(n);
    for (i = 0; i < n; i++) {
      var best = -Infinity;
      var at = -1;
      var here = lengths[i];
      var logHere = f(log(here));
      d = max(1, roundToInt(f(here / 2)));
      var far = min(hi, roundToInt(f(here * 2)));
      while (d <= far && i - d >= 0) {
        var x = f(logOf[d] - logHere);
        var v = f(total[i - d] - f(f(100 * x) * x));
        if (v > best) { best = v; at = i - d; }
        d++;
      }
      total[i] = e[i] + (at >= 0 ? best : 0);
      from[i] = at;
    }
    var end = n - 1;
    for (i = max(0, n - roundToInt(f(lengths[n - 1] * 2))); i < n; i++) if (total[i] > total[end]) end = i;
    var chain = [];
    i = end;
    while (i >= 0) { chain.push(i); i = from[i]; }
    chain.reverse();
    var m = chain.length;
    if (m < 8) return new Float32Array(0);

    // Is there really a beat? The music should do far more on the beats than in between.
    var onBeat = 0.0;
    for (j = 0; j < m; j++) {
      var b = chain[j];
      onBeat += max(e[b], max(e[max(0, b - 1)], e[min(n - 1, b + 1)]));
    }
    if (onBeat / m < 1.6 * (mean / spread)) return new Float32Array(0);

    // A straight line through the few beats around each one gives its time more finely, and steadier.
    var halfFrameMs = f(f(f(hop * FRAME) / HOP) / 2);
    var out = new Float32Array(m);
    for (var k = 0; k < m; k++) {
      var a0 = max(0, k - 4);
      var b0 = min(m - 1, k + 4);
      var c = b0 - a0 + 1;
      var sx = 0.0, sy = 0.0, sxx = 0.0, sxy = 0.0;
      for (j = a0; j <= b0; j++) { sx += j; sy += chain[j]; sxx += j * j; sxy += j * chain[j]; }
      var slope = (c * sxy - sx * sy) / (c * sxx - sx * sx);
      var frame = (sy - slope * sx) / c + slope * k;
      out[k] = frame * hop + halfFrameMs;
    }
    return out;
  }

  /** How many beats make a bar (3 or 4) and which beat starts one: [beatsInBar, firstBeat]. */
  function bar(a, beatTimes) {
    if (beatTimes.length < 24) return [4, 0];
    var all = a.flux[0];
    var low = a.flux[1];
    var count = beatTimes.length;
    var accent = new Float32Array(count);
    var k, i;
    var total = 0.0;
    for (k = 0; k < count; k++) {
      var frame = toInt(f(beatTimes[k] / a.hopMs));
      var v = 0;
      for (i = max(0, frame - 3); i <= min(a.size - 1, frame + 3); i++) v = max(v, f(all[i] + low[i]));
      accent[k] = v;
      total += accent[k];
    }
    var mean = max(F1E_9, f(total / count));
    function lean(n) {
      var best = 0;
      var at = 0;
      for (var p = 0; p < n; p++) {
        var sum = 0;
        var c = 0;
        var q = p;
        while (q < count) { sum = f(sum + accent[q]); c++; q += n; }
        var v = f(f(sum / c) / mean);
        if (v > best) { best = v; at = p; }
      }
      return [best, at];
    }
    var three = lean(3);
    var four = lean(4);
    return (three[0] > f(four[0] * F1_1) && three[0] > F1_15) ? [3, three[1]] : [4, four[1]];
  }

  /** The even step (a beat, or one of the three steps between two beats) nearest to t, and the step's length; null without beats. */
  function tickNear(t, grid) {
    var m = grid.length;
    if (m < 2) return null;
    var k = binarySearch(grid, t);
    if (k < 0) k = -k - 2;
    var start, step;
    if (k < 0) { step = f(f(grid[1] - grid[0]) / 4); start = grid[0]; }
    else if (k >= m - 1) { step = f(f(grid[m - 1] - grid[m - 2]) / 4); start = grid[m - 1]; }
    else { step = f(f(grid[k + 1] - grid[k]) / 4); start = grid[k]; }
    if (step <= 0) return null;
    return [f(start + f(roundToInt(f(f(t - start) / step)) * step)), step];
  }

  /** Where t (ms, whole) sits in its beat: 0 on the beat, 2 halfway, 1 or 3 on the quarter steps; -1 when near none. */
  function stepOf(t, grid) {
    var m = grid.length;
    if (m < 2) return -1;
    var k = binarySearch(grid, t);
    if (k < 0) k = -k - 2;
    var start, step;
    if (k < 0) { step = f(f(grid[1] - grid[0]) / 4); start = grid[0]; }
    else if (k >= m - 1) { step = f(f(grid[m - 1] - grid[m - 2]) / 4); start = grid[m - 1]; }
    else { step = f(f(grid[k + 1] - grid[k]) / 4); start = grid[k]; }
    if (step <= 0) return -1;
    var index = roundToInt(f(f(t - start) / step));
    if (abs(f(f(start + f(index * step)) - t)) > min(35, f(step * F0_3))) return -1;
    return ((index % 4) + 4) % 4;
  }

  /** Which quarter-of-a-beat step t sits on, counted from the song's first beat; -1 when near none. */
  function gridPos(t, grid) {
    var m = grid.length;
    if (m < 2) return -1;
    var k = binarySearch(grid, t);
    if (k < 0) k = -k - 2;
    if (k < 0) k = 0;
    if (k > m - 2) k = m - 2;
    var step = f(f(grid[k + 1] - grid[k]) / 4);
    if (step <= 0) return -1;
    var index = roundToInt(f(f(t - grid[k]) / step));
    if (abs(f(f(grid[k] + f(index * step)) - t)) > min(35, f(step * F0_3))) return -1;
    var pos = k * 4 + index;
    return pos < 0 ? -1 : pos;
  }

  // What was settled by trying it on the whole library against two outside judges (see archive/level-generator-1/README.md for how, and for the way back).
  var SET = { cut: -0.7, cutX: -1.2, calmTop: 0.5, calmGap: 0.6, sure: 5, spread: 9, near: 18, fill: 1, drop: 2, holds: [0.035, 0.045, 0.055, 0.07, 0.075], evenMs: 20,
    // The two hardest, made busier in versions 172 and 174: how soft a sound may be (cut; even: where it lands evenly on the beat), how far it has to stand out
    // (least, loud) and how much calm parts thin out (top, gap). Then the beat is filled up to so many tiles a second in a full part of the song (rate), no finer
    // than step ms, and calm parts get less by up to thin. Now and then a big hit is for both thumbs at once: up to this share of the tiles (twins), this far from the rest (twinMs) and never two in a row.
    EXPERT: { cut: -2.1, even: -6, least: 0.9, loud: 0.03, top: 0, gap: 0.25, rate: 6.6, step: 104, thin: 0.45, twins: 0.015, twinMs: 150 },
    EXTREME: { cut: -2.1, even: -6, least: 0.9, loud: 0.03, top: 0, gap: 0, rate: 8.4, step: 78, thin: 0.25, twins: 0.02, twinMs: 150 } };

  /** What can be measured about a new sound at step i: how far it stands out in all, in the bass and in the notes, against its surroundings and the song. */
  function traitsOf(a, i) {
    var m = kept(a, 'means', function () {
      var out = [];
      for (var c = 0; c < 3; c++) { var sums = new Float64Array(a.size + 1); for (var x = 0; x < a.size; x++) sums[x + 1] = sums[x] + a.flux[c][x]; out.push(sums); }
      return out;
    });
    var n = a.size, near = trunc(350 / a.hopMs), out = [], c, x, v = [0, 0, 0], q = a.energy;
    function mean(c, side) { var lo = max(0, i - side), hi = min(n, i + side + 1); return (m[c][hi] - m[c][lo]) / (hi - lo); }
    for (c = 0; c < 3; c++) for (x = max(0, i - 1); x <= min(n - 1, i + 1); x++) v[c] = max(v[c], a.flux[c][x]);
    for (c = 0; c < 3; c++) { var whole = m[c][n] / n + 1e-6; out.push(log((v[c] + 0.05 * whole) / (mean(c, near) + 0.05 * whole)), log((v[c] + 0.05 * whole) / whole)); }
    var beside = 0; for (x = 3; x <= 8; x++) beside = max(beside, max(i >= x ? a.flux[0][i - x] : 0, i + x < n ? a.flux[0][i + x] : 0));
    out.push(log((v[0] + 1e-6) / (beside + 1e-6)));
    var before = 0, after = 0; for (x = 2; x <= 5; x++) { before += i >= x ? q[i - x] : 0; after += i + x - 2 < n ? q[i + x - 2] : 0; }
    out.push(log((after + 1e-6) / (before + 1e-6)));
    var edge = (a.flux[0][max(0, i - 2)] + a.flux[0][min(n - 1, i + 2)]) / 2; out.push(log((v[0] + 1e-6) / (edge + 0.1 * v[0] + 1e-6)));
    return out.map(function (z) { return z < -3 ? -3 : z > 4 ? 4 : z; });
  }
  /** How likely a bump is a sound that is clearly there: learnt from 45,000 of them, with an outside detector (madmom) as the teacher. Above 0 is likely. */
  var LEARNT = [-2.359, 0.172, 1.517, -0.189, 0.09, -0.142, -0.006, 0.225, -1.42, 1.5];
  function realness(a, i) {
    var v = traitsOf(a, i), sum = LEARNT[0];
    for (var c = 0; c < v.length; c++) sum += LEARNT[c + 1] * v[c];
    return sum;
  }

  /** How calm each step of the song is: 0 in its loud parts, up to 1 in its quiet ones. A song that is as loud all through is 0 everywhere. */
  function calmOf(a) {
    return kept(a, 'calm', function () {
      var n = a.size, side = trunc(3500 / a.hopMs), sums = new Float64Array(n + 1), i, out = new Float32Array(n), lv = new Float32Array(n);
      for (i = 0; i < n; i++) sums[i + 1] = sums[i] + a.energy[i];
      for (i = 0; i < n; i++) { var x = max(0, i - side), y = min(n, i + side + 1); lv[i] = log((sums[y] - sums[x]) / (y - x) + 1e-9); }
      var ranked = Float32Array.from(lv).sort(), high = ranked[trunc(n * 0.8)];
      for (i = 0; i < n; i++) out[i] = clampF((high - lv[i] - 0.1) / 0.9, 0, 1);
      return out;
    });
  }

  // ---- Extreme: five lanes. The left thumb has the left two, the right thumb the right two, and the middle one belongs to whichever is free.
  // Places are 0 to 4 here, left to right; in a level they are written 0, 1, 1.5, 2 and 3, so that the outer four are the same lanes as everywhere else.
  var FINGERS = [[0, 0], [1, 0], [2, 0], [2, 1], [3, 1], [4, 1]], PLACES = [0, 1, 1.5, 2, 3];      // [place, thumb]
  /**
   * A place and a thumb for every tile, chosen for the whole song at once like lanePath, but following what each thumb is doing: how long ago it last tapped or
   * let go, and which one holds. [again]: places the tiles had where the song played the same before. [slides]: per tile 0, or 1 (up) or -1 (down), 2 or -2 for a long one.
   */
  function fingerPath(chosen, times, count, holds, wish, again, slides) {
    var i, j, p, brights = sortedFloats(chosen.slice(0, count).map(function (x) { return x.bright; })), RUNS = 4, HELD = 4, N = 6 * RUNS * HELD, cost = new Float64Array(N).fill(1e15), back = [], holder = -1, holdEnd = -1e9, first = true;
    for (i = 0; i < count; i++) {
      var c = chosen[i], next = new Float64Array(N).fill(1e15), from = new Int16Array(N).fill(-1), aim, pull, t = times[i], sl = slides ? slides[i] : 0;
      if (c.tune > 0) {
        var under = 0, all = 0;
        for (p = max(0, i - 8); p <= min(count - 1, i + 8); p++) if (chosen[p].tune > 0) { all++; under += chosen[p].tune < c.tune ? 1 : chosen[p].tune === c.tune ? 0.5 : 0; }
        aim = under / all * 5 - 0.5; pull = 0.25;
      } else { var at = binarySearch(brights, c.bright); if (at < 0) at = -at - 1; aim = at / max(1, count) * 5 - 0.5; pull = 0.45; }
      var held = holder >= 0 && t < holdEnd + 120, b = i ? chosen[i - 1] : null, step1 = i ? t - times[i - 1] : 1e9, up = b && b.tune > 0 && c.tune > 0 && step1 <= 900 && abs(c.tune - b.tune) < 11 ? c.tune - b.tune : NaN;
      for (var to = 0; to < 6; to++) {
        var place = FINGERS[to][0], thumb = FINGERS[to][1], own = pull * abs(place - aim) + (place === 2 ? 0.3 : 0);
        if (sl && !(sl > 0 ? (to === 0 || to === 4 || (sl === 2 && to === 3)) : (to === 5 || to === 1 || (sl === -2 && to === 2)))) continue;
        if (wish.lane[i] >= 0) own = 3 * abs(place - wish.lane[i]); else if (wish.hand[i] >= 0 && thumb !== wish.hand[i]) own += wish.whole[i] ? 8 : 2;
        if (again && again[i] >= 0 && !wish.whole[i]) own += 1.2 * min(2, abs(place - again[i]));
        if (first) { next[(to * RUNS) * HELD + (holds[i] > 0 ? (place === 2 ? 2 : 0) + thumb : 0)] = own; continue; }
        for (var q = 0; q < N; q++) {
          if (cost[q] >= 1e15) continue;
          var h = q % HELD, run = trunc(q / HELD) % RUNS + 1, was = trunc(q / HELD / RUNS), wasPlace = FINGERS[was][0], wasThumb = FINGERS[was][1], hThumb = h % 2;
          if (held && (thumb === hThumb || (h > 1 && place === 2))) continue;      // that thumb is down, or that lane is taken
          j = thumb === wasThumb ? i - 1 : i - run - 1;      // the tile this thumb played last
          var last = j >= 0 ? times[j] : -1e9; if (holder >= 0 && hThumb === thumb && holder <= i - 1) last = max(last, holdEnd);
          if (thumb !== wasThumb && run === RUNS) last = holder >= 0 && hThumb === thumb ? holdEnd : -1e9;
          var rest = t - last, step = place - wasPlace, wide = abs(step), v = rest < 120 ? 40 : rest < 150 ? 6 : rest < 180 ? 2 : rest < 240 ? 0.6 : 0;
          if (step === 0) v += thumb !== wasThumb ? (step1 < 260 ? 4 : 0.8) : step1 < 200 ? 3 : step1 < 450 ? 1.5 : 0.6;
          if (place < wasPlace && thumb > wasThumb || place > wasPlace && thumb < wasThumb) v += 6;      // thumbs do not cross
          if (up === up) {
            if (abs(up) < 0.75) v += step === 0 ? -0.4 : wide === 1 ? 0.2 : 0.6;
            else { var way = up > 0 ? step : -step; v += way === 1 ? 0 : way === 2 ? (abs(up) >= 5 ? 0.1 : 0.4) : way >= 3 ? (abs(up) >= 9 ? 0.3 : 1) : way === 0 ? 1.2 : way === -4 ? 0.9 : way === -3 ? 1.3 : 2; }
          }
          v += cost[q] + own;
          var state = (to * RUNS + (thumb === wasThumb ? min(RUNS, run + 1) - 1 : 0)) * HELD + (holds[i] > 0 ? (place === 2 ? 2 : 0) + thumb : h);
          if (v < next[state]) { next[state] = v; from[state] = q; }
        }
      }
      first = false; cost = next; back.push(from);
      if (holds[i] > 0) { holder = i; holdEnd = t + holds[i]; }
    }
    var out = new Int32Array(count), thumbs = new Int8Array(count), best = 0;
    for (p = 1; p < N; p++) if (cost[p] < cost[best]) best = p;
    for (i = count - 1; i >= 0 && best >= 0; i--) { var g = FINGERS[trunc(best / HELD / RUNS)]; out[i] = g[0]; thumbs[i] = g[1]; best = back[i][best]; }
    return { at: out, thumb: thumbs };
  }
  /**
   * Expert and Extreme are filled up with tiles that no single sound asks for, but that are exactly in time: each beat is divided evenly, and the bars get tiles on those
   * steps until they are as busy as the level should be there. Loud parts are filled the most, calm ones less, silence not at all. The steps where the song around has
   * the most going on come first, the same ones bar after bar, so that it feels like its rhythm. The tiles that are there already stay as they are.
   */
  function fillBeat(a, chosen, times, holds, grid, barLen, calm, how, halfFrameMs, durationMs) {
    var count = chosen.length, T = Array.prototype.slice.call(times, 0, count), i, j, k, b, last = grid.length - 1, asIs = { chosen: chosen, times: T, holds: Array.prototype.slice.call(holds, 0, count) };
    if (last < 8 || count < 8) return asIs;
    // In threes or in fours? What the song's own tiles off the beat say.
    var threes = 0, fours = 0;
    for (i = 0, k = 0; i < count; i++) {
      while (k + 1 < last && grid[k + 1] <= T[i]) k++;
      var len = grid[k + 1] - grid[k], into = T[i] - grid[k]; if (into < 0 || into > len) continue;
      if (abs(into - len / 3) < 18 || abs(into - len * 2 / 3) < 18) threes += 1 / 2;
      if (abs(into - len / 4) < 18 || abs(into - len / 2) < 18 || abs(into - len * 3 / 4) < 18) fours += 1 / 3;
    }
    var typical = sortedFloats(grid.slice(1).map(function (x, n) { return x - grid[n]; }))[trunc(last / 2)], parts = threes > fours * 1.5 ? 3 : 1;
    while (typical / (parts * 2) >= how.step) parts *= 2;
    // How far the song's tiles sit from the steps around here: the new ones sit just as far, so that they are in one line with them.
    var off = [], offAt = [];
    for (i = 0, k = 0; i < count; i++) {
      while (k + 1 < last && grid[k + 1] <= T[i]) k++;
      var size = (grid[k + 1] - grid[k]) / parts, away = T[i] - grid[k], res = away - Math.round(away / size) * size;
      if (abs(res) <= min(30, size * 0.25)) { off.push(res); offAt.push(T[i]); }
    }
    var flux = a.flux[0], n = a.size, loud = sortedFloats(a.energy)[trunc(n / 2)], steps = [], z = 0;
    for (b = 0; b < last; b++) for (j = 0; j < parts; j++) {
      var at = grid[b] + (grid[b + 1] - grid[b]) * j / parts;
      while (z + 1 < offAt.length && abs(offAt[z + 1] - at) <= abs(offAt[z] - at)) z++;
      var around = off.slice(max(0, z - 8), z + 9), lean = around.length ? sortedFloats(around)[trunc(around.length / 2)] : 0, frame = max(0, min(n - 1, Math.round((at + lean - halfFrameMs) / a.hopMs)));
      var bump = max(flux[max(0, frame - 1)], max(flux[frame], flux[min(n - 1, frame + 1)])), sound = 0;
      for (k = max(0, frame - 20); k <= min(n - 1, frame + 20); k++) sound = max(sound, a.energy[k]);
      steps.push({ t: roundToInt(at + lean), frame: frame, bump: bump, live: sound >= loud * 0.2, bar: trunc(b / barLen), pos: (b % barLen) * parts + j, half: j * 2 % parts === 0 });
    }
    // What each step of the bar has in the bars around: four either way.
    var per = barLen * parts, sum = [], bars = trunc((last - 1) / barLen) + 1;
    for (i = 0; i < steps.length; i++) { var total = 0, seen = 0; for (k = -4; k <= 4; k++) { var o = steps[i + k * per]; if (o) { total += o.bump; seen++; } } sum.push(total / seen); }
    var top = sortedFloats(sum)[trunc(sum.length * 0.9)] || 1;
    // Where the new tiles would like to be, low to high, step by step: from side to side and wandering, another way every four bars.
    var ROLLS = [[0.1, 0.65, 0.35, 0.9], [0.4, 0.9, 0.1, 0.65], [0.1, 0.9, 0.4, 0.6], [0.35, 0.6, 0.1, 0.9]], shades = sortedFloats(chosen.map(function (x) { return x.bright; }));
    var all = T.map(function (t, n) { return { t: t, end: t + holds[n], hit: chosen[n], hold: holds[n] }; }), first = T[0] - 50, end = min(T[count - 1], durationMs - 400);
    for (b = 0; b < bars; b++) {
      var mine = []; for (i = b * per; i < min(steps.length, (b + 1) * per); i++) mine.push(i);
      if (!mine.length) continue;
      var from = steps[mine[0]].t, long = (grid[min(last, (b + 1) * barLen)] - grid[b * barLen]) / 1000, still = calm ? calm[steps[mine[trunc(mine.length / 2)]].frame] : 0;
      var near = all.filter(function (x) { return x.end > from - 1500 && x.t < from + long * 1000 + 1500; });
      var want = Math.round(how.rate * (1 - how.thin * still) * long) - near.filter(function (x) { return x.t >= from - 20 && x.t < from + long * 1000 - 20; }).length;
      mine.sort(function (x, y) { return (sum[y] / top + (steps[y].half ? 0.25 : 0)) - (sum[x] / top + (steps[x].half ? 0.25 : 0)) || x - y; });
      for (j = 0; j < mine.length && want > 0; j++) {
        var st = steps[mine[j]], ok = st.live && st.t > first && st.t < end, room = how.step * 0.86;
        for (k = 0; k < near.length && ok; k++) {
          var x = near[k], held = x.hold > 0 && st.t > x.t && st.t < x.end + 120;
          if (abs(x.t - st.t) < room || (x.hold > 0 && abs(x.end - st.t) < 110)) ok = false;
          else if (held) for (i = 0; i < near.length; i++) if (near[i] !== x && abs(near[i].t - st.t) < 185) ok = false;      // one thumb is alone here
        }
        if (!ok) continue;
        var tune = 0; if (a.tune && a.clear[st.frame] >= SET.sure) tune = a.tune[st.frame];
        var one = { t: st.t, end: st.t, hold: 0, hit: { frame: st.frame, fine: 0, strength: 0, bright: tune ? a.bright[0][st.frame] : shades[trunc(ROLLS[trunc(b / 4) % 4][st.pos % 4] * (shades.length - 1))], real: 0, src: a, still: still, soft: true, tune: tune, fill: true } };
        all.push(one); near.push(one); want--;
      }
    }
    all.sort(function (x, y) { return x.t - y.t; });
    return { chosen: all.map(function (x) { return x.hit; }), times: all.map(function (x) { return x.t; }), holds: all.map(function (x) { return x.hold; }) };
  }
  /** Can two thumbs play these tiles, with so many ms from a tap or the end of a hold to that thumb's next? The middle lane is for either: every way to share it out is tried. */
  function canPlay(tiles, rest) {
    var ways = [[-1e9, -1e9]];
    for (var i = 0; i < tiles.length; i++) {
      var n = tiles[i], end = n.t + n.hold, a = n.lane === 1.5 ? -1 : n.lane < 1.5 ? 0 : 1, b = n.to === 1.5 ? -1 : n.to < 1.5 ? 0 : 1, next = [];
      if (i && tiles[i - 1].t === n.t && tiles[i - 1].lane === n.lane) return false;
      ways.forEach(function (w) {
        if (a >= 0 && b >= 0 && a !== b) { if (n.t - max(w[0], w[1]) >= rest * 0.8) next.push([end, end]); return; }
        if (max(a, b) !== 1 && n.t - w[0] >= rest) next.push([end, w[1]]);
        if (max(a, b) !== 0 && n.t - w[1] >= rest) next.push([w[0], end]);
      });
      ways = next.filter(function (x, p) { return !next.some(function (y, q) { return q !== p && y[0] <= x[0] && y[1] <= x[1] && (q < p || y[0] < x[0] || y[1] < x[1]); }); });
      if (!ways.length) return false;
    }
    return true;
  }
  /**
   * Trills (a back and forth between two lanes that keeps going: six quick taps or more) are a thumb each, and come in from the outside: on the right side they start in the right lane, on
   * the left side in the left one, and so never in the middle lane. Where one does not, its first tile is moved to the other thumb's side; one that is all on one side is split
   * between both. What two thumbs could not play then is not done: the first tile is left out instead, or, beside a hold, the thumb that is free taps in one lane.
   */
  function trillsIn(notes) {
    var from = 0, turns = notes.length * 4, i, e, k;
    var quick = function (x, y) { return !x.hold && !y.hold && y.t > x.t && y.t - x.t <= 330 && y.lane !== x.lane; };
    /** Tries the tiles from i to e in other lanes; [to] gives each one's. */
    var move = function (i, e, to) {
      var was = [], lo = i, hi = e, x, ok, clear = true;
      while (lo > 0 && notes[lo - 1].t > notes[i].t - 3200) lo--;
      while (hi + 1 < notes.length && notes[hi + 1].t < notes[e].t + 1200) hi++;
      var before = canPlay(notes.slice(lo, hi + 1), 110);
      for (x = i; x <= e; x++) { was.push(notes[x].lane); notes[x].lane = notes[x].to = to(notes[x].lane, x - i); }
      for (x = i; x <= e && clear; x++) for (k = lo; k <= hi; k++) {      // nothing lands on a hold or a slide, or on another tile
        var o = notes[k]; if (o === notes[x]) continue;
        if (notes[x].lane >= min(o.lane, o.to) && notes[x].lane <= max(o.lane, o.to) && notes[x].t > o.t - 90 && notes[x].t < o.t + o.hold + 90) { clear = false; break; }
      }
      ok = clear && canPlay(notes.slice(lo, hi + 1), before ? 110 : 100);
      if (!ok) for (x = i; x <= e; x++) notes[x].lane = notes[x].to = was[x - i];
      return ok;
    };
    for (i = 0; i + 5 < notes.length && turns-- > 0;) {
      e = i; while (e + 1 < notes.length && quick(notes[e], notes[e + 1]) && (e === i || notes[e + 1].lane === notes[e - 1].lane)) e++;
      if (e - i < 5) { i = max(i + 1, e); continue; }
      var a = notes[i].lane, b = notes[i + 1].lane, sideA = a === 1.5 ? 0 : a < 1.5 ? -1 : 1, sideB = b === 1.5 ? 0 : b < 1.5 ? -1 : 1, inner = abs(a - 1.5) < abs(b - 1.5) ? a : b, back = i;
      if (sideA && sideA !== sideB) { i = e; continue; }
      var done = false;
      if (sideA && sideA === sideB) {
        done = move(i, e, function (l) { return l === inner ? 3 - l : l; }) || move(i, e, function (l) { return l === inner ? l : 3 - l; });
        if (!done) {      // the other thumb is held down: one thumb taps on in one lane, every second tile where they come fast
          var swift = (notes[e].t - notes[i].t) / (e - i) < 200;
          for (k = e; k > i; k--) if (notes[k].lane !== a) { if (swift) notes.splice(k, 1); else notes[k].lane = notes[k].to = a; }
          done = true;
        }
      } else {
        var far = sideB < 0 ? [2, 3] : [1, 0];
        done = move(i, i, function () { return far[0]; }) || move(i, i, function () { return far[1]; });
      }
      if (!done) notes.splice(i, 1);
      i = max(0, back - 5);      // what comes just before may have become a trill
    }
    return notes;
  }
  /** Now and then the biggest hit around is for both thumbs at once, one tile each, where both have had time to get there and have time to go on. (Four lanes are counted 0, 1, 3, 4 here.) */
  function twins(notes, how) {
    var over = -1e9, can = [], k;
    for (k = 0; k < notes.length; k++) {
      var n = notes[k], after = k + 1 < notes.length ? notes[k + 1].t : 1e9;
      if (n.big > 0 && !n.hold && n.t - over >= how.twinMs && after - n.t >= how.twinMs) can.push(n);
      over = max(over, n.t + n.hold);
    }
    can.sort(function (x, y) { return compareFloat(y.big, x.big) || x.t - y.t; });
    var most = roundToInt(notes.length * how.twins), had = [];
    can.forEach(function (n) {
      if (had.length >= most || had.some(function (t) { return abs(t - n.t) < 1800; })) return;
      had.push(n.t);
      var other = n.place === 2 ? (n.thumb ? 1 : 3) : 4 - n.place;
      notes.push({ t: n.t, lane: PLACES[other], hold: 0, to: PLACES[other] });
    });
    notes.sort(function (x, y) { return x.t - y.t || x.lane - y.lane; });
  }
  /** The tiles of Extreme: slides and holds first, one at a time, then a thumb for everything, and what no thumb could reach in time is left out. */
  function fiveLanes(chosen, times, count, holds, wish, again, slide) {
    var keep = [], len = [], sl = [], i, k, busy = -1e9;
    for (i = 0; i < count; i++) {
      var t = times[i], e = slide.end[i], long = e >= 0 ? (slide.stop[i] || times[e]) - t : 0, free = t >= busy;
      if (e >= 0 && free && slide.full[i]) {      // a sweep takes both thumbs: nothing else is down while it lasts
        keep.push(i); len.push(long); sl.push(slide.up[i] ? 9 : -9); busy = t + long + 120; i = e; while (i + 1 < count && times[i + 1] < busy) i++; continue;
      }
      keep.push(i);
      if (e >= 0 && free) { len.push(long); sl.push((slide.up[i] ? 1 : -1) * (long >= 300 ? 2 : 1)); busy = t + long + 120; }
      else { len.push(free ? holds[i] : 0); sl.push(0); if (free && holds[i] > 0) busy = t + holds[i] + 120; }
    }
    var pick = function (list) { return keep.map(function (n) { return list[n]; }); };
    var W = { lane: pick(wish.lane), hand: pick(wish.hand), whole: pick(wish.whole) }, T = pick(times), C = pick(chosen);
    var got = fingerPath(C, T, keep.length, len.map(function (x, n) { return abs(sl[n]) === 9 ? 0 : x; }), W, pick(again), sl.map(function (x) { return abs(x) === 9 ? 0 : x; }));
    var notes = [], last = [-1e9, -1e9], down = [-1e9, -1e9], middle = -1e9;
    for (k = 0; k < keep.length; k++) {
      var place = got.at[k], thumb = got.thumb[k], to = place, hold = len[k];
      if (abs(sl[k]) === 9) {
        if (max(last[0], last[1]) + 100 > T[k]) { hold = 0; } else {
          notes.push({ t: T[k], lane: sl[k] > 0 ? 0 : 3, hold: hold, to: sl[k] > 0 ? 3 : 0 }); last[0] = last[1] = down[0] = down[1] = middle = T[k] + hold; continue; }
      }
      if (T[k] - last[thumb] < (down[1 - thumb] > T[k] ? 150 : 110) || down[thumb] > T[k]) continue;
      if (place === 2 && middle > T[k]) continue;
      if (sl[k] && hold) to = sl[k] > 0 ? (place === 0 ? (sl[k] === 2 && k % 2 ? 2 : 1) : 4) : (place === 5 - 1 ? (sl[k] === -2 && k % 2 ? 2 : 3) : 0);
      if (to === 2 && place !== 2) for (i = k + 1; i < keep.length && T[i] < T[k] + hold + 60; i++) if (got.at[i] === 2) { to = place === 0 ? 1 : 3; break; }      // the other thumb needs the middle
      notes.push({ t: T[k], lane: PLACES[place], hold: hold, to: PLACES[to], place: place, thumb: thumb, big: W.whole[k] ? 0 : C[k].strength });
      last[thumb] = T[k] + hold; if (hold) { down[thumb] = T[k] + hold; if (place === 2 || to === 2) middle = T[k] + hold; }
    }
    twins(notes, SET.EXTREME);
    return trillsIn(notes);
  }

  /**
   * Fun shapes, now and then, where the song leaves the lanes open. They never move a tile in time or add one: they only say where it goes.
   * In an even stream of taps with no clear tune, every other stretch becomes a staircase (up the lanes and back down) or a trill; where a tune really goes
   * back and forth between two notes, that is a trill too. A trill is always a thumb each. Holds that follow each other go from hand to hand (a relay).
   */
  function patternsOf(chosen, times, count, holds, grid, five) {
    var lane = new Int8Array(count).fill(-1), hand = new Int8Array(count).fill(-1), i, j, k, turn = 0, lastEnd = -1e9, PAIRS = five ? [[1, 2], [2, 3], [1, 3], [0, 2], [2, 4], [0, 4]] : [[1, 2], [0, 2], [1, 3], [0, 3]], TOP = five ? 4 : 3, ROUND = TOP * 2;      // (with five lanes, 2 is the middle one)
    var prev = -1, side = 0, whole = new Uint8Array(count);      // (whole: tiles whose place is part of a shape, not to be changed for another reason)
    for (i = 0; i < count; i++) if (holds[i] > 0) {
      if (prev >= 0 && times[i] - times[prev] - holds[prev] <= 1000) { side = 1 - side; hand[prev] = 1 - side; hand[i] = side; }
      prev = i;
    }
    function heldAt(i) { return holds[i] > 0 || (prevHold[i] >= 0 && times[i] < times[prevHold[i]] + holds[prevHold[i]] + 120); }
    var prevHold = new Int32Array(count).fill(-1); for (i = 1; i < count; i++) prevHold[i] = holds[i - 1] > 0 ? i - 1 : prevHold[i - 1];
    // The timekeeper: where the song hits every beat and has more going on in between, one thumb keeps the beat in an outside lane while the other does the work.
    var onBeat = new Int32Array(grid.length).fill(-1), g = 0, keeps = -1e9, left = true;
    for (i = 0; i < count; i++) { while (g + 1 < grid.length && abs(grid[g + 1] - times[i]) <= abs(grid[g] - times[i])) g++; if (g < grid.length && abs(grid[g] - times[i]) <= 35 && onBeat[g] < 0) onBeat[g] = i; }
    for (g = 0; g + 8 < grid.length; g++) {
      if (onBeat[g] < 0 || times[onBeat[g]] - keeps < 14000 || grid[g + 1] - grid[g] < 300) continue;
      var h = g, gone = 0, okay = true;
      while (h < grid.length && h - g < 16) {      // one beat in eight may be missing
        if (onBeat[h] < 0 && ++gone > (h - g + 1) / 8) break;
        h++;
      }
      while (h > g && onBeat[h - 1] < 0) h--;
      if (h - g < 8) continue;
      var first = onBeat[g], final = onBeat[h - 1], busy2 = 0, lastFree = -1e9;
      for (k = first; k <= final && okay; k++) {
        if (heldAt(k)) okay = false;
        if (onBeat.indexOf(k, g) >= 0 && onBeat.indexOf(k, g) < h) continue;
        busy2++; if (times[k] - lastFree < 150) okay = false; lastFree = times[k];      // (as fast as one thumb can)
      }
      var same3 = 0, dir3 = 0;      // (a run of the tune up or down is left whole)
      for (k = first + 1; k <= final && okay; k++) {
        var way3 = chosen[k].tune > 0 && chosen[k - 1].tune > 0 && abs(chosen[k].tune - chosen[k - 1].tune) < 11 ? compareFloat(chosen[k].tune, chosen[k - 1].tune) : 0;
        same3 = way3 && way3 === dir3 ? same3 + 1 : (way3 ? 1 : 0); dir3 = way3; if (same3 >= 4) okay = false;
      }
      if (!okay || busy2 < (h - g) * 0.6) continue;
      for (k = first; k <= final; k++) { hand[k] = left ? 1 : 0; whole[k] = 1; }
      for (k = g; k < h; k++) if (onBeat[k] >= 0) { lane[onBeat[k]] = left ? 0 : TOP; hand[onBeat[k]] = -1; }
      left = !left; keeps = times[final]; g = h;
    }
    for (i = 0; i < count - 5; i = j + 1) {
      j = i; if (heldAt(i) || whole[i]) continue;
      var gap = times[i + 1] - times[i], tuned = chosen[i].tune > 0 ? 1 : 0;
      if (gap > 720 || gap < 90) continue;
      while (j + 1 < count && j - i < 31 && !heldAt(j + 1) && !whole[j + 1] && abs(times[j + 1] - times[j] - gap) <= max(18, gap * 0.1)) { j++; if (chosen[j].tune > 0) tuned++; }
      var len = j - i + 1; if (len < 6) continue;
      // back and forth between two notes?
      for (k = i; k + 3 <= j; k++) {
        var x = k; while (x + 2 <= j && chosen[x].tune > 0 && chosen[x + 1].tune > 0 && abs(chosen[x + 2].tune - chosen[x].tune) < 0.75 && abs(chosen[x + 1].tune - chosen[x].tune) >= 1) x++;
        if (x - k >= 3) { var two = PAIRS[turn++ % PAIRS.length], low = chosen[k].tune < chosen[k + 1].tune ? 0 : 1; for (var y = k; y <= x + 1 && y <= j; y++) lane[y] = two[(y - k + low) % 2]; whole.fill(1, k, min(x + 2, j + 1)); lastEnd = times[min(x + 1, j)]; k = x + 1; }
      }
      if (tuned > len * 0.45 || times[i] - lastEnd < 9000 || len < 8) continue;
      // (starts on a beat where it can, and takes two rounds at most)
      var to = min(j, i + 15), two2 = PAIRS[turn % PAIRS.length], trill = gap < 190 || turn % 2 === 1; turn++;
      for (k = i; k <= to; k++) {
        var at = k - i, six = at % ROUND;
        lane[k] = trill ? (at < 8 ? two2 : PAIRS[(turn + 1) % PAIRS.length])[at % 2] : (six <= TOP ? six : ROUND - six); whole[k] = 1;
      }
      lastEnd = times[to];
    }
    return { lane: lane, hand: hand, whole: whole };
  }

  /** The moments the song drops: much louder from here on than in the seconds before. At most two, 20 seconds apart. */
  function dropsOf(a) {
    return kept(a, 'drops', function () {
      var n = a.size, sums = new Float64Array(n + 1), i, found = [], before = trunc(3500 / a.hopMs), after = trunc(2500 / a.hopMs), whole;
      for (i = 0; i < n; i++) sums[i + 1] = sums[i] + a.energy[i];
      whole = sums[n] / n;
      for (i = before; i < n - after; i++) {
        var was = (sums[i] - sums[i - before]) / before, now = (sums[i + after] - sums[i]) / after;
        if (now > whole && now > was * SET.drop) found.push([now / (was + 0.05 * whole), i]);
      }
      found.sort(function (x, y) { return y[0] - x[0]; });
      var out = [];
      for (i = 0; i < found.length && out.length < 2; i++) { var ms = found[i][1] * a.hopMs; if (out.every(function (o) { return abs(o - ms) > 20000; })) out.push(ms); }
      return out;
    });
  }

  /**
   * A lane for every tile (generator 2.0), chosen for the whole song at once: the cheapest path through all the tiles.
   * Where two tiles in a row have a clear note, the lanes go the way the tune goes: up is right, down is left, a wider jump may skip a lane, and a run that
   * is longer than the four lanes starts again from the other side. A drum has its own side for the whole song: the duller it sounds, the further left.
   */
  function lanePath(chosen, times, count, holds, wish) {
    var i, l, p, brights = sortedFloats(chosen.slice(0, count).map(function (x) { return x.bright; })), cost = [], back = [];
    // While a hold is down, its hand is taken: every state is a lane, and which hand holds (0 left, 1 right; 0 when none does).
    var STATES = LANES * 2, busy = -1, busyEnd = -1;
    for (i = 0; i < count; i++) {
      var c = chosen[i], row = new Float64Array(STATES).fill(1e15), from = new Int8Array(STATES), aim, pull;
      if (c.tune > 0) {      // among the notes of the tune around it: low ones start on the left, so that there is room to climb
        var under = 0, all = 0;
        for (p = max(0, i - 8); p <= min(count - 1, i + 8); p++) if (chosen[p].tune > 0) { all++; under += chosen[p].tune < c.tune ? 1 : chosen[p].tune === c.tune ? 0.5 : 0; }
        aim = under / all * LANES - 0.5; pull = 0.3;
      } else {
        var at = binarySearch(brights, c.bright); if (at < 0) at = -at - 1;
        aim = at / max(1, count) * LANES - 0.5; pull = 0.6;
      }
      var inside = busy >= 0 && times[i] < busyEnd + 120;
      var gap = i ? times[i] - times[i - 1] : 1e9, b = i ? chosen[i - 1] : null, up = b && b.tune > 0 && c.tune > 0 && gap <= 900 && abs(c.tune - b.tune) < 11 ? c.tune - b.tune : NaN;      // (a leap of an octave is more often a note read an octave off)
      for (var to = 0; to < STATES; to++) {
        l = to % LANES; var hand = trunc(to / LANES);
        if (!inside && hand) continue;
        if (inside && trunc(l / 2) === hand) continue;
        var best = i ? 1e15 : 0, own = pull * abs(l - aim);
        if (wish && wish.lane[i] >= 0) own = 3 * abs(l - wish.lane[i]);
        else if (wish && wish.hand[i] >= 0 && trunc(l / 2) !== wish.hand[i]) own += wish.whole[i] ? 8 : 2;
        for (var q = 0; q < STATES && i; q++) {
          if (cost[i - 1][q] >= 1e15) continue;
          p = q % LANES;
          if (inside && (busy === i - 1 ? trunc(p / 2) : trunc(q / LANES)) !== hand) continue;
          var step = l - p, wide = abs(step), v;
          if (step === 0) v = gap < 200 ? 4 : gap < 450 ? 1.8 : 0.6;      // the same lane twice is slow to play
          else v = gap < 160 ? 0.15 * (wide - 1) : 0;
          if (trunc(l / 2) === trunc(p / 2)) v += gap < 100 ? 3 : gap < 170 ? 0.5 : 0;
          if (up === up) {
            if (abs(up) < 0.75) v += step === 0 ? (gap < 300 ? 0 : -0.4) : wide === 1 ? 0.2 : 0.6;
            else {
              var way = up > 0 ? step : -step;
              v += way === 1 ? 0 : way === 2 ? (abs(up) >= 5 ? 0.1 : 0.5) : way === 3 ? (abs(up) >= 9 ? 0.3 : 1) : way === 0 ? 1.2 : way === -3 ? 0.9 : way === -2 ? 1.7 : 2.2;
            }
          }
          v += cost[i - 1][q];
          if (v < best) { best = v; from[to] = q; }
        }
        row[to] = own + best;
      }
      if (holds[i] > 0) { busy = i; busyEnd = times[i] + holds[i]; }
      cost.push(row); back.push(from);
    }
    var out = new Int32Array(count), last = 0;
    for (l = 1; l < STATES; l++) if (count && cost[count - 1][l] < cost[count - 1][last]) last = l;
    for (i = count - 1; i >= 0; i--) { out[i] = last % LANES; last = back[i][last]; }
    return out;
  }

  /** The tiles of one difficulty, as [t, lane, hold] or, for a slide, [t, lane, hold, to]. */
  function generate(a, difficultyName, durationMs, parts) {
    var notes = generateNotes(a, difficultyName, durationMs, parts);
    var out = [];
    for (var i = 0; i < notes.length; i++) {
      var nt = notes[i];
      out.push(nt.to !== nt.lane ? [nt.t, nt.lane, nt.hold, nt.to] : [nt.t, nt.lane, nt.hold]);
    }
    return out;
  }

  // The Kotlin generate() with part = ALL, stem = null, whole = a (what the app uses for "Everything").
  // An experiment ("Accurate"): with parts, the song split into its instruments (each one listened to by
  // analyze, and lined up with the whole song by lineUp), every instrument's notes are found by themselves
  // and then put together. Everything after that (how close tiles may be, the beat, lanes, holds, slides)
  // is the same as without, so each difficulty keeps its own pace.
  function generateNotes(a, difficulty, durationMs, parts, plain) {      // plain: Expert as it was before it was made busier, which the easier levels take their slides from
    if (DIFFICULTIES.indexOf(difficulty) < 0) throw new Error('Unknown difficulty: ' + difficulty);
    var EASY = difficulty === 'EASY', NORMAL = difficulty === 'NORMAL', HARD = difficulty === 'HARD', EXTREME = difficulty === 'EXTREME', EXPERT = difficulty === 'EXPERT' || EXTREME, more = EXPERT && !plain ? SET[difficulty] : null;
    var n = a.size;
    if (n < 20) return [];
    var hop = a.hopMs;
    var energy = a.energy;
    var i, k, j;
    // Each step looks at a short stretch of sound; its time is the middle of that stretch.
    var halfFrameMs = f(f(f(hop * FRAME) / HOP) / 2);

    // Smooth a little, then compare each moment with the half second around it.
    // Smooth a little, then compare each moment with the half second around it.
    function listen(src) {
    var energy = src.energy;
    var raw = src.flux[0];
    var brightness = src.bright[0];
    var env = new Float32Array(n);
    for (i = 0; i < n; i++) {
      var p0 = raw[max(0, i - 1)];
      var q0 = raw[min(n - 1, i + 1)];
      env[i] = f(f(f(0.25 * p0) + f(0.5 * raw[i])) + f(0.25 * q0));
    }
    var prefix = new Float64Array(n + 1);
    for (i = 0; i < n; i++) prefix[i + 1] = prefix[i] + env[i];
    var globalMean = f(prefix[n] / n);
    var half = max(4, toInt(f(350 / hop)));

    // Expert also takes the quieter sounds the other levels pass over. Hard takes some of them too.
    // (2.0: on top of that a sound has to stand well out from the half second or so around it. In a full mix there are always small bumps,
    // and a tile on one of those is a tile on nothing.)
    var cut = more ? more.cut : EXPERT ? SET.cutX : SET.cut, least = more ? more.least : EXPERT ? F1_03 : (HARD ? F1_09 : F1_15);
    var loud = more ? more.loud : EXPERT ? F0_06 : (HARD ? F0_13 : F0_2);
    // Near-silence gets no tiles.
    var loudness = sortedFloats(energy)[trunc(n / 2)];
    var hits = [];
    var lo, hi;
    for (i = 3; i < n - 3; i++) {
      var v = env[i];
      if (v <= 0) continue;
      if (energy[min(n - 1, i + 2)] < f(loudness * F0_05)) continue;
      if (v < env[i - 1] || v < env[i - 2] || v < env[i - 3]) continue;
      if (v <= env[i + 1] || v < env[i + 2] || v < env[i + 3]) continue;
      lo = max(0, i - half);
      hi = min(n, i + half + 1);
      var local = f((prefix[hi] - prefix[lo]) / (hi - lo));
      // The calmer the part of the song, the more a sound has to stand out, and the further apart the tiles are.
      var still = calm ? calm[i] : 0;
      if (v > f(f(local * least) + f(globalMean * loud))) {
        var real = realness(src, i) - (more ? more.top : SET.calmTop) * still, soft = real < cut;      // too soft for a tile of its own: see the steady streams
        // Between two steps of the listening (12 ms apart), the top of the bump tells the moment more finely.
        var bend = env[i - 1] - 2 * v + env[i + 1], fine = bend < 0 ? clampF(0.5 * (env[i - 1] - env[i + 1]) / bend, -0.5, 0.5) : 0;
        var note = 0, sure = 0;
        if (src.tune) for (var y = i - 1; y <= i + 1; y++) if (src.clear[y] > sure) { sure = src.clear[y]; note = src.tune[y]; }
        hits.push({ frame: i, fine: fine, strength: f(v - local), bright: brightness[i], src: src, still: still, soft: soft, real: real, tune: sure >= SET.sure ? note : 0 });
      }
    }
    return hits;
    }
    var lo, hi;
    var calm = calmOf(a);
    var hits = listen(a);
    if (parts && parts.length) {
      // What counts as a note in one instrument: at least this much of a typical note of the whole song.
      // Expert takes the faintest, then Hard, then the rest.
      var typicalWhole = hits.length ? sortedFloats(hits.map(function (h) { return h.strength; }))[trunc(hits.length / 2)] : 0;
      var least = f(typicalWhole * (EXPERT ? 0.12 : (HARD ? 0.2 : 0.35)));
      var all = [];
      for (k = 0; k < parts.length; k++) {
        var found = listen(parts[k]);
        for (j = 0; j < found.length; j++) if (found[j].strength >= least) all.push(found[j]);
      }
      all.sort(function (x, y) { return x.frame - y.frame || compareFloat(y.strength, x.strength); });
      // Instruments that start a note at the same moment (within two steps) make one note, and a stronger one.
      var merged = [];
      for (j = 0; j < all.length; j++) {
        var lastHit = merged.length ? merged[merged.length - 1] : null;
        if (lastHit && all[j].frame - lastHit.first <= 2) {
          if (all[j].strength > lastHit.top) {
            lastHit.top = all[j].strength; lastHit.frame = all[j].frame; lastHit.bright = all[j].bright; lastHit.src = all[j].src;
          }
          lastHit.strength = f(lastHit.strength + f(all[j].strength * 0.5));
        } else merged.push({ frame: all[j].frame, first: all[j].frame, top: all[j].strength, strength: all[j].strength, bright: all[j].bright, src: all[j].src });
      }
      // A song whose instruments gave next to nothing keeps the notes of the whole song.
      if (merged.length >= hits.length * 0.5) hits = merged;
    }
    // Expert and Extreme also take a softer sound where it lands right on the beat or an even part of it: there it is part of the rhythm, and not just a bump.
    var even = more ? beats(a) : [], floor = more ? more.even : 0;
    if (even.length > 1) for (j = 0, k = 0; j < hits.length; j++) {
      if (!hits[j].soft || hits[j].real < floor) continue;
      var at4 = timeAt(hits[j]); while (k + 2 < even.length && even[k + 1] <= at4) k++;
      var part = (even[k + 1] - even[k]) / 4, off4 = (at4 - even[k]) / part; if (off4 < -0.5 || off4 > 4 + 0.5) continue;
      if (abs(off4 - roundToInt(off4)) * part <= SET.evenMs) hits[j].soft = false;
    }
    var softs = hits.filter(function (h) { return h.soft; });
    hits = hits.filter(function (h) { return !h.soft; });
    if (hits.length === 0) return [];

    // A faint "new sound" during which the music does not clearly get louder is no note, and gets no tile.
    if (hits.length >= 8) {
      var typical = sortedFloats(hits.map(function (h) { return h.strength; }))[trunc(hits.length / 2)];
      var back3s = toInt(f(3000 / hop));
      hits = hits.filter(function (h) {
        var before = 0, after = 0, recent = 0, x, energy = h.src.energy;
        for (x = max(0, h.frame - 6); x <= max(0, h.frame - 2); x++) before = max(before, energy[x]);
        for (x = h.frame; x <= min(n - 1, h.frame + 4); x++) after = max(after, energy[x]);
        for (x = max(0, h.frame - back3s); x <= max(0, h.frame - 2); x++) recent = max(recent, energy[x]);
        var gone = h.strength < f(typical * 0.25) && (after < f(before * 1.5) || f(after - before) < f(recent * F0_2));
        return !gone;
      });
    }

    // How close together tiles may be: wider apart on Easy, tighter on Hard, in step with the beat.
    var bpm = tempo(a);
    var beat = bpm > 0 ? f(60000 / bpm) : 500;
    var minGap;
    if (EASY) minGap = clampF(f(beat * F0_9), 380, 620);
    else if (NORMAL) minGap = clampF(f(beat * F0_45), 210, 330);
    else if (HARD) minGap = clampF(f(beat * F0_19), 100, 150);
    else minGap = clampF(f(beat * F0_11), 60, 90);
    if (EXTREME) minGap = clampF(f(beat * F0_11), 56, 74);
    var gapFrames = f(minGap / hop);

    function timeOf(frame) { return toInt(f(f(frame * hop) + halfFrameMs)); }
    function timeAt(h) { return h.fine === undefined ? timeOf(h.frame) : roundToInt((h.frame + h.fine) * hop + halfFrameMs - 0.5); }
    var grid = beats(a);
    var barLen = bar(a, grid)[0];

    // Easy and Normal follow the backbone of the song: a sound on the beat counts for much more.
    var weights = EASY ? new Float32Array([1, 0.22, 0.45, 0.22, 0.22])
      : (NORMAL ? new Float32Array([1, 0.4, 0.85, 0.4, 0.4]) : null);
    function weight(h) {
      if (weights === null || grid.length < 2) return h.strength;
      var step = stepOf(timeAt(h), grid);
      return f(h.strength * weights[step < 0 ? 4 : step]);
    }

    // Most important sounds first; a lesser one only gets a tile if it is far enough from the rest.
    var taken = new Uint8Array(n);
    var chosen = [];
    var ranked = hits.map(function (h) { return { h: h, w: weight(h) }; });
    ranked.sort(function (x, y) { return compareFloat(y.w, x.w); });
    for (j = 0; j < ranked.length; j++) {
      var h = ranked[j].h;
      var apart = gapFrames * (1 + (more ? more.gap : 1) * SET.calmGap * (h.still || 0));
      lo = max(0, toInt(f(h.frame - apart)));
      hi = min(n - 1, toInt(f(h.frame + apart)));
      var free = true;
      for (i = lo; i <= hi; i++) if (taken[i]) { free = false; break; }
      if (free) {
        taken[h.frame] = 1;
        chosen.push(h);
      }
    }
    chosen.sort(function (x, y) { return x.frame - y.frame; });

    // Steady streams: where tiles come evenly but for a gap of two, and there is a soft sound right in the middle of it, that sound gets a tile too.
    if (softs.length && SET.fill) {
      var extra = [], z = 0;
      for (i = 1; i + 2 < chosen.length; i++) {
        var wide2 = timeAt(chosen[i + 1]) - timeAt(chosen[i]), before2 = timeAt(chosen[i]) - timeAt(chosen[i - 1]), after2 = timeAt(chosen[i + 2]) - timeAt(chosen[i + 1]), one = wide2 / 2;
        if (one < minGap || one > 700 || (abs(before2 - one) > one * 0.12 && abs(after2 - one) > one * 0.12)) continue;
        var middle = timeAt(chosen[i]) + one, found2 = null;
        while (z < softs.length && timeAt(softs[z]) < middle - 22) z++;
        for (k = z; k < softs.length && timeAt(softs[k]) <= middle + 22; k++) if (!found2 || softs[k].strength > found2.strength) found2 = softs[k];
        if (found2) extra.push(found2);
      }
      chosen = chosen.concat(extra); chosen.sort(function (x, y) { return x.frame - y.frame; });
    }

    // Tiles that are close to the beat are put exactly on it, but only where the beat lines are proven.
    var heard = new Int32Array(hits.length);
    var miss = new Float32Array(hits.length);
    var tick;
    for (j = 0; j < hits.length; j++) {
      heard[j] = timeAt(hits[j]);
      tick = tickNear(heard[j], grid);
      miss[j] = tick === null ? NaN : heard[j] - tick[0];
    }
    var winLo = 0, winHi = 0;
    var times = new Int32Array(chosen.length);
    for (var c = 0; c < chosen.length; c++) {
      var t = max(0, timeAt(chosen[c]));
      while (winLo < heard.length && heard[winLo] < t - 1200) winLo++;
      while (winHi < heard.length && heard[winHi] <= t + 1200) winHi++;
      var near = [];
      for (j = winLo; j < winHi; j++) if (miss[j] === miss[j]) near.push(miss[j]);
      var out = t;
      if (near.length >= 4) {
        var nearSorted = sortedFloats(near);
        var lean = nearSorted[trunc(nearSorted.length / 2)];
        var offs = new Float32Array(nearSorted.length);
        for (j = 0; j < nearSorted.length; j++) offs[j] = abs(f(nearSorted[j] - lean));
        offs.sort();
        var spread = offs[trunc(offs.length / 2)];
        // (Sounds are timed to the nearest 12 ms step, so a spread up to 9 ms is what a perfect fit looks like.)
        if (spread <= SET.spread && abs(lean) <= 15) {
          tick = tickNear(f(t - lean), grid);
          if (tick !== null) {
            var on = f(tick[0] + lean);
            if (abs(f(on - t)) <= min(spread <= 5 ? 30 : SET.near, f(tick[1] * F0_3))) out = max(0, roundToInt(on));
          }
        }
      }
      times[c] = out;
    }
    var strengths = sortedFloats(chosen.map(function (x) { return x.strength; }));
    // ---- First pass: a lane and a length for every tile.
    var count = chosen.length;
    for (i = 0; i < chosen.length; i++) if (times[i] > durationMs - 150) { count = i; break; }
    if (count === 0) return [];
    var lanes = new Int32Array(count);
    var holds = new Int32Array(count);
    // "Big" is at least as strong as most tiles.
    var big = strengths[min(toInt(f(strengths.length * F0_6)), strengths.length - 1)];
    var prevLane = -1;
    var prevBright = 0.5;
    var prevTime = -100000;
    var lane, length, e, ff;
    var step120 = toInt(f(120 / hop));
    /**
     * How long the note that starts at hit h goes on sounding, in ms: the longest of the notes the analyzer
     * followed from the steps around the hit. -1 when the analysis is an old one that followed none.
     */
    function lasts(h) {
      var end = -1, ring = h.src.bright[1];
      for (var x = max(0, h.frame - 1); x <= min(n - 1, h.frame + 2); x++) {
        if (ring[x] < 0) end = max(end, x + toInt(-ring[x]) - 1);
      }
      return end < 0 ? -1 : toInt(f((end - h.frame) * hop));
    }
    // ---- Holds: notes that are really held in the song. The best of them (loud and long) are taken, a larger share of the tiles the harder the level.
    // The other hand may tap on meanwhile, as long as one hand can: on Easy nothing comes until a hold is over.
    var holdMin = EASY ? 700 : (NORMAL ? 600 : (HARD ? 480 : 400)), oneHand = EASY ? 1e9 : (NORMAL ? 380 : (HARD ? 260 : 185));
    var wanted = [];
    for (i = 0; i < count; i++) {
      h = chosen[i]; t = times[i];
      var rung = lasts(h); if (rung < holdMin || !(h.src.flux[2][h.frame] > 0)) continue;
      var over = t + min(rung, 2400), bound = min(over, durationMs - 200), last2 = t;
      for (k = i + 1; k < count && times[k] < bound + 250; k++) {      // up to where one hand could not keep up any more
        if (times[k] - last2 < oneHand) { bound = min(bound, last2 === t ? times[k] - 250 : last2 + 60); break; }
        last2 = times[k];
      }
      if (bound < t + holdMin) continue;
      tick = tickNear(bound, grid);      // it ends on the beat too, where that is near
      if (tick !== null && abs(tick[0] - bound) <= 70) bound = roundToInt(tick[0]);
      // Its end stays clear of any tile: letting go and tapping at one moment is a muddle.
      for (k = i + 1; k < count && times[k] < bound + 120; k++) if (abs(times[k] - bound) < 90) bound = times[k] - 110;
      if (bound >= t + holdMin) wanted.push({ i: i, end: bound, w: h.strength * Math.sqrt(bound - t) * (h.tune > 0 ? 1.5 : 1) });
    }
    wanted.sort(function (x, y) { return compareFloat(y.w, x.w) || x.i - y.i; });
    var most = roundToInt(count * SET.holds[EASY ? 0 : (NORMAL ? 1 : (HARD ? 2 : (EXTREME ? 4 : 3)))]), rest = EASY ? 3000 : (NORMAL ? 2200 : (HARD ? 1600 : 1200)), had = [];
    for (j = 0; j < wanted.length && had.length < most; j++) {
      var wa = wanted[j], ok = true;
      for (k = 0; k < had.length; k++) if (times[wa.i] < had[k].end + rest && had[k].end - wa.end < rest && times[had[k].i] < wa.end + rest) { ok = false; break; }
      if (!ok) continue;
      had.push(wa); holds[wa.i] = wa.end - times[wa.i];
    }
    // Relays: a held note right after another held note is held too, by the other hand (three or four in a row at most).
    if (!EASY) for (j = 0; j < wanted.length; j++) {
      var wb = wanted[j], near2 = false, free = holds[wb.i] === 0, chain = 0;
      for (k = 0; k < had.length && free; k++) {
        var after3 = times[wb.i] - had[k].end, before3 = times[had[k].i] - wb.end;
        if (after3 < 150 && before3 < 150) free = false;
        else if ((after3 >= 150 && after3 <= 900) || (before3 >= 150 && before3 <= 900)) near2 = true;
        if (times[had[k].i] < wb.end + 4500 && had[k].end > times[wb.i] - 4500) chain++;
      }
      if (free && near2 && chain < 4 && had.length < most * 1.4) { had.push(wb); holds[wb.i] = wb.end - times[wb.i]; }
    }
    if (more) {
      var filled = fillBeat(a, chosen.slice(0, count), times, holds, grid, barLen, calm, more, halfFrameMs, durationMs);
      chosen = filled.chosen; times = filled.times; holds = filled.holds; count = chosen.length; lanes = new Int32Array(count);
    }
    var wish = patternsOf(chosen, times, count, holds, grid, EXTREME);
    lanes = EXTREME ? fingerPath(chosen, times, count, holds, wish, null, null).at : lanePath(chosen, times, count, holds, wish);

    // ---- A part of the song that comes round again gets the same keys again.
    if (grid.length >= 8) {
      var rankedBright = sortedFloats(chosen.slice(0, count).map(function (x) { return x.bright; }));
      var level = new Int32Array(count);          // 0 = among the lowest quarter of sounds ... 3 = highest
      for (i = 0; i < count; i++) {
        var pos = binarySearch(rankedBright, chosen[i].bright);
        if (pos < 0) pos = -pos - 1;
        level[i] = min(max(trunc(pos * 4 / max(1, rankedBright.length)), 0), 3);
      }
      var steps = 0;
      for (i = 0; i < count; i++) steps = max(steps, gridPos(times[i], grid) + 1);
      var beatCount = trunc((steps + 3) / 4);
      var at = new Int32Array((beatCount + 4) * 4).fill(-1);   // for each quarter step of the song, the tile on it or -1
      for (i = 0; i < count; i++) {
        var gp = gridPos(times[i], grid);
        if (gp >= 0 && at[gp] < 0) at[gp] = i;
      }
      /** Do the `len` beats from beat x look like the `len` beats from beat y? */
      var alike = function (x, y, len) {
        if (x < 0 || y < 0) return false;
        var both = 0, either = 0, nearC = 0, same = 0;
        for (var st = 0; st < len * 4; st++) {
          var p = at[x * 4 + st], q = at[y * 4 + st];
          if (p >= 0 || q >= 0) either++;
          if (p >= 0 && q >= 0) {
            both++;
            var d = abs(level[p] - level[q]), other = chosen[p].tune > 0 && chosen[q].tune > 0 && abs(chosen[p].tune - chosen[q].tune) % 12 > 1;      // (another tune over the same drums is not the same part)
            if (d <= 1 && !other) nearC++;
            if (d === 0) same++;
          }
        }
        return both >= 2 && both >= f(either * F0_8) && nearC >= f(both * F0_85) && same >= f(both * F0_6);
      };
      // (first beat of the view relative to this beat, how many beats it covers), widest first
      var views = [[-1, 4], [0, 2], [-1, 2]];
      for (var beatNo = 1; beatNo < beatCount; beatNo++) {
        var fromBeat = -1;
        for (var vi = 0; vi < views.length; vi++) {
          var view = views[vi];
          // Only beats a whole number of bars back are looked at.
          var old = beatNo % barLen;
          while (old < beatNo) {
            if (alike(beatNo + view[0], old + view[0], view[1])) { fromBeat = old; break; }
            old += barLen;
          }
          if (fromBeat >= 0) break;
        }
        if (fromBeat < 0) continue;
        for (var st = 0; st < 4; st++) {
          var pp = at[beatNo * 4 + st], qq = at[fromBeat * 4 + st];
          if (pp >= 0 && qq >= 0 && !wish.whole[pp]) lanes[pp] = lanes[qq];
        }
      }
    }

    if (!EXTREME) {
    // ---- Two quick taps are never in one lane where another is free for them.
    for (i = 1; i < count; i++) {
      if (lanes[i] !== lanes[i - 1] || times[i] - times[i - 1] >= 200 || holds[i] > 0 || holds[i - 1] > 0) continue;
      var held = -1;
      for (k = i - 2; k >= 0 && times[k] > times[i] - 2600; k--) if (holds[k] > 0 && times[k] + holds[k] + 120 > times[i]) held = trunc(lanes[k] / 2);
      var next = i + 1 < count && times[i + 1] - times[i] < 200 ? lanes[i + 1] : -1, bestLane = -1, bestCost = 1e9;
      for (k = 0; k < LANES; k++) {
        if (k === lanes[i] || trunc(k / 2) === held) continue;
        var price = abs(k - lanes[i]) + (k === next ? 3 : 0) + (trunc(k / 2) === trunc(lanes[i] / 2) ? 0.5 : 0);
        if (price < bestCost) { bestCost = price; bestLane = k; }
      }
      if (bestLane >= 0) lanes[i] = bestLane;
    }

    // ---- A trill (the same two lanes back and forth, quickly) is a thumb each: one of the two lanes is moved to the other hand's side.
    for (i = 0; i + 3 < count; i = max(i + 1, e)) {
      e = i;
      if (lanes[i] === lanes[i + 1] || trunc(lanes[i] / 2) !== trunc(lanes[i + 1] / 2)) continue;
      while (e + 1 < count && times[e + 1] - times[e] <= 330 && holds[e] === 0 && holds[e + 1] === 0 && lanes[e + 1] !== lanes[e] && (e === i || lanes[e + 1] === lanes[e - 1])) e++;
      if (e - i < 3) continue;
      for (k = i; k <= e; k++) if (lanes[k] === 1 && trunc(lanes[i] / 2) === 0) lanes[k] = -2; else if (lanes[k] === 2) lanes[k] = -1;
      for (k = i; k <= e; k++) if (lanes[k] < 0) lanes[k] = -lanes[k];
    }

    }

    // ---- One hand per tile: a tile that comes while a hold or a slide is down is never on the same pair
    // of lanes (left 0-1, right 2-3) as it.
    var notes = [];
    var tapped = [-1e9, -1e9];                        // when each thumb last tapped
    var busyUntil = [-2147483648, -2147483648];       // per hand (left lanes 0-1, right lanes 2-3)

    // ---- Slides: found on Expert; the other difficulties take some of Expert's (see the end).
    var slideEnd = new Int32Array(count).fill(-1);    // on a run's first tile: its last tile
    var slideUp = new Uint8Array(count);
    var slideFull = new Uint8Array(count);
    var slideSnake = new Uint8Array(count);           // follows straight on from the slide before
    var slideStop = new Int32Array(count);            // (for a slide into a drop: when it ends)
    var lastSlideAt = -100000, lastSlideEnd = -100000, lastDir = 0, snake = 0;
    if (EXPERT) {
      // Into a drop: one big slide that ends just before it, so that the drop itself is a tap.
      dropsOf(a).forEach(function (d) {
        var tile = -1, x, y;
        for (x = 0; x < count; x++) if (abs(times[x] - d) <= 350 && (tile < 0 || chosen[x].strength > chosen[tile].strength)) tile = x;
        if (tile < 0) return;
        for (x = 0; x < tile; x++) if (times[x] >= times[tile] - 1300) break;
        if (x >= tile || times[tile] - times[x] < 560) return;
        for (y = x; y < tile; y++) if (holds[y] > 0) holds[y] = 0;
        slideEnd[x] = tile - 1; slideStop[x] = times[tile] - 150; slideUp[x] = 1; slideFull[x] = 1;
      });
      var s0 = 0;
      while (s0 < count - 2) {
        // As far as the notes keep coming quickly and keep moving one way in pitch.
        e = s0;
        var dir = 0;
        while (e + 1 < count && holds[e] === 0 && holds[e + 1] === 0 &&
               times[e + 1] - times[e] >= 1 && times[e + 1] - times[e] <= 170 && times[e + 1] - times[s0] <= 1000) {
          var stepB = f(chosen[e + 1].bright - chosen[e].bright);
          var way = stepB > F0_004 ? 1 : (stepB < -F0_004 ? -1 : 0);
          if (chosen[e + 1].tune > 0 && chosen[e].tune > 0 && abs(chosen[e + 1].tune - chosen[e].tune) <= 12) way = compareFloat(chosen[e + 1].tune, chosen[e].tune);      // where the notes are clear, they say which way it goes
          if (way === 0 || (dir !== 0 && way !== dir)) break;
          dir = way;
          e++;
        }
        var run = e - s0 + 1, taken = false, made = 0;
        for (k = s0; k <= e; k++) if (chosen[k].fill) made++;
        for (k = max(0, s0 - 12); k <= e; k++) if (slideStop[k] && slideEnd[k] >= s0) taken = true;
        length = times[e] - times[s0];
        var climb = abs(f(chosen[e].bright - chosen[s0].bright));
        // Slides are kept rare: at least eight seconds from the start of one to the start of the next.
        // But a tune that swings straight back the other way takes its slide with it: a snake, of four at most.
        var wideTune = chosen[e].tune > 0 && chosen[s0].tune > 0 && abs(chosen[e].tune - chosen[s0].tune) >= 3;
        var swings = snake < 3 && dir === -lastDir && times[s0] - lastSlideEnd >= 130 && times[s0] - lastSlideEnd <= 1500;
        if (!taken && made * 3 <= run && run >= 3 && length >= 180 && (climb >= F0_04 || wideTune) && (swings || times[s0] - lastSlideAt >= 8000)) {
          slideSnake[s0] = swings ? 1 : 0; snake = swings ? snake + 1 : 0; lastDir = dir; lastSlideEnd = times[e];
          lastSlideAt = times[s0];
          slideEnd[s0] = e;
          slideUp[s0] = dir > 0 ? 1 : 0;
          slideFull[s0] = (run >= 5 && length >= 400) ? 1 : 0;
          s0 = e + 1;
        } else s0++;
      }
    }

    if (EXTREME) return fiveLanes(chosen, times, count, holds, wish, lanes, { end: slideEnd, up: slideUp, full: slideFull, stop: slideStop });

    i = -1;
    while (++i < count) {
      t = times[i];
      if (slideEnd[i] >= 0) {
        e = slideEnd[i];
        length = slideStop[i] ? slideStop[i] - t : times[e] - t;
        if (slideFull[i]) {
          // A sweep takes both hands' lanes: nothing else is down while it lasts.
          if (busyUntil[0] <= t && busyUntil[1] <= t) {
            notes.push({ t: t, lane: slideUp[i] ? 0 : LANES - 1, hold: length, to: slideUp[i] ? LANES - 1 : 0, drop: slideStop[i] > 0, snake: slideSnake[i] > 0 });
            busyUntil[0] = t + length + 120;
            busyUntil[1] = t + length + 120;
            i = e;
            continue;
          }
        } else {
          var hand = trunc(lanes[i] / 2);
          if (busyUntil[hand] > t) hand = 1 - hand;
          if (busyUntil[hand] <= t) {
            var lowLane = hand * 2;
            notes.push({ t: t, lane: slideUp[i] ? lowLane : lowLane + 1, hold: length, to: slideUp[i] ? lowLane + 1 : lowLane, snake: slideSnake[i] > 0 });
            busyUntil[hand] = t + length + 120;
            // Only the run's first note is used up: the rest stay as taps for the other hand.
            continue;
          }
        }
      }
      lane = lanes[i];
      var hold = holds[i];
      // Left thumb, left two lanes; right thumb, right two. A thumb that tapped only just now gives way to the other when that one is free and more rested.
      var side = trunc(lane / 2), rested = t - tapped[side];
      if (rested < 150 && t - tapped[1 - side] > rested && busyUntil[1 - side] <= t) lane = side ? 1 : 2;
      if (busyUntil[trunc(lane / 2)] > t) lane = (lane + 2) % LANES;      // that hand is holding: use the other
      if (busyUntil[trunc(lane / 2)] > t) continue;                       // both hands are holding: no tile
      if (t - tapped[trunc(lane / 2)] < 160 && busyUntil[1 - trunc(lane / 2)] > t + 60) continue;      // the other thumb is held down, and this one could not keep up alone
      var otherHand = 1 - trunc(lane / 2);
      if (hold > 0 && busyUntil[otherHand] > t) hold = 0;                 // one hold at a time
      notes.push({ t: t, lane: lane, hold: hold, to: lane, place: lane < 2 ? lane : lane + 1, big: wish.whole[i] ? 0 : chosen[i].strength });
      tapped[trunc(lane / 2)] = t;
      // A tile closer than a tenth of a second to the next one counts as "at the same time" too.
      busyUntil[trunc(lane / 2)] = hold > 0 ? t + hold + 120 : t + 100;
    }
    if (more) twins(notes, more);
    if (EXPERT) return plain ? notes : trillsIn(notes);

    // ---- The other difficulties take some of Expert's slides: Hard every second one, Normal every third,
    // Easy every fourth. A slide stands in place of the tiles that were there, with a clear gap either side.
    var oneIn = HARD ? 2 : (NORMAL ? 3 : 4);
    var slides = generateNotes(a, 'EXPERT', durationMs, parts, true).filter(function (x) { return x.to !== x.lane; });
    var clearMs = toInt(minGap);
    var turnOf = -1, linked = 0;
    for (k = 0; k < slides.length; k++) {
      if (slides[k].snake && turnOf >= 0) linked++; else { turnOf++; linked = 0; }
      if ((turnOf % oneIn !== 0 || linked > (HARD ? 2 : (NORMAL ? 1 : 0))) && !slides[k].drop) continue;
      var sl = slides[k];
      var fromT = sl.t - clearMs;
      var untilT = sl.t + sl.hold + clearMs;
      var blocked = false;
      for (j = 0; j < notes.length; j++) {
        var nt = notes[j];
        if (nt.hold > 0 && nt.t < untilT && nt.t + nt.hold > (linked ? sl.t - 120 : fromT)) { blocked = true; break; }
      }
      if (blocked) continue;
      notes = notes.filter(function (x) { return !(x.t >= fromT && x.t <= untilT); });
      if (EASY && abs(sl.to - sl.lane) > 1) {
        notes.push(sl.to > sl.lane ? { t: sl.t, lane: 0, hold: sl.hold, to: 1 } : { t: sl.t, lane: LANES - 1, hold: sl.hold, to: LANES - 2 });
      } else notes.push(sl);
    }
    notes.sort(function (x, y) { return x.t - y.t; });
    return trillsIn(notes);
  }

  // ------------------------------------------------------------------ Theme.kt (clear, fromText)

  /** Keys are never gold (a hit) and never red (a miss): a hue too near either is moved off it. */
  function clearHue(hue) {
    var h = ((hue % 360) + 360) % 360;
    if (h >= 30 && h <= 47) return 24;
    if (h >= 48 && h <= 82) return 90;
    if (h >= 343) return 328;
    if (h <= 16) return 22;
    return h;
  }

  /** A song's two hues [keys, background] from its name; the hash wraps at 64 bits as Kotlin's Long does. */
  function themeFromText(text) {
    var x = 1469598103934665603n;
    for (var i = 0; i < text.length; i++) {
      x = BigInt.asIntN(64, (x ^ BigInt(text.charCodeAt(i))) * 1099511628211n);
    }
    var u = BigInt.asUintN(64, x);
    var key = clearHue(Number((u >> 8n) % 360n));
    var away = 150 + Number((u >> 24n) % 61n);          // the background sits well away from the keys
    return [key, (key + away) % 360];
  }

  // ------------------------------------------------------------------ Levels.kt (make, encode)

  var MAKER = 5;      // (5 is generator 2.0)

  /** The saved level document for a song, as Levels.encode writes it (parsed). */
  /**
   * One instrument's analysis, laid over the whole song's: the same number of steps, moved by the few steps
   * (if any) by which the instruments' files start earlier or later than the song's own file.
   */
  function lineUp(a, stems) {
    var n = a.size, best = 0, bestSum = -1, lag, i, k;
    for (lag = -10; lag <= 10; lag++) {
      var sum = 0;
      for (k = 0; k < stems.length; k++) {
        var fl = stems[k].flux[0], m = stems[k].size;
        for (i = max(0, -lag); i < n && i + lag < m; i += 2) sum += a.flux[0][i] * fl[i + lag];
      }
      if (sum > bestSum) { bestSum = sum; best = lag; }
    }
    function moved(src, m) {
      var out = new Float32Array(n);
      for (var x = max(0, -best); x < n && x + best < m; x++) out[x] = src[x + best];
      return out;
    }
    return stems.map(function (st) {
      return { hopMs: a.hopMs, size: n, energy: moved(st.energy, st.size),
        flux: [moved(st.flux[0], st.size), moved(st.flux[1], st.size), moved(st.flux[2], st.size)],
        bright: [moved(st.bright[0], st.size), moved(st.bright[1], st.size), moved(st.bright[2], st.size)] };
    });
  }

  function makeDoc(a, durationMs, themeText, stems, given) {
    if (given) a = Object.assign({}, a, { given: given });
    var levels = {};
    var parts = stems && stems.length ? lineUp(a, stems) : null;
    for (var d = 0; d < DIFFICULTIES.length; d++) levels[DIFFICULTIES[d]] = generate(a, DIFFICULTIES[d], durationMs, parts);
    var grid = beats(a);
    var ticks = [];
    for (var i = 0; i < grid.length; i++) ticks.push(roundToInt(grid[i]));
    var b = bar(a, grid);
    var doc = {
      format: 1, maker: MAKER, lanes: LANES, beats: ticks, bar: [b[0], b[1]],
      theme: parts ? [0, 200] : themeFromText(String(themeText)), levels: levels      // an experiment's keys are red
    };
    if (given) doc.ear = 1;
    return doc;
  }

  var api = {
    MAKER: MAKER, SET: SET, traitsOf: traitsOf, LANES: LANES, SAMPLE_RATE: SAMPLE_RATE, DIFFICULTIES: DIFFICULTIES,
    analyze: analyze, makeDoc: makeDoc, generate: generate, lineUp: lineUp,
    tempo: tempo, beats: beats, bar: bar, themeFromText: themeFromText, clearHue: clearHue
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  if (root) root.CobraLevels = api;
})(typeof self !== 'undefined' ? self : (typeof globalThis !== 'undefined' ? globalThis : null));
