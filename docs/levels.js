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
    if (onProgress) onProgress(1);
    // (bright[1] holds how long each note rings, not a brightness: see above.)
    return { hopMs: f(f(HOP * 1000) / sampleRate), flux: flux, bright: bright, energy: energy, size: total };
  }

  // ------------------------------------------------------------------ LevelGenerator.kt

  var LANES = 4;
  var DIFFICULTIES = ['EASY', 'NORMAL', 'HARD', 'EXPERT'];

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

  /** The tiles of one difficulty, as [t, lane, hold] or, for a slide, [t, lane, hold, to]. */
  function generate(a, difficultyName, durationMs, parts, strict) {
    var notes = generateNotes(a, difficultyName, durationMs, parts, strict);
    var out = [];
    for (var i = 0; i < notes.length; i++) {
      var nt = notes[i];
      out.push(nt.to !== nt.lane ? [nt.t, nt.lane, nt.hold, nt.to] : [nt.t, nt.lane, nt.hold]);
    }
    return out;
  }

  /** Every spot a tile may be on in an "On the beat" level: each beat of the song and the quarters between two, carried on
   *  evenly to the song's start and end. In whole ms, so that a tile is exactly on one. */
  function spotsOf(grid, durationMs) {
    var m = grid.length, all = [], i, t, step;
    for (step = grid[1] - grid[0], t = grid[0] - step / 4; t >= 0; t -= step / 4) all.unshift(roundToInt(t));
    for (i = 0; i < m; i++) { all.push(roundToInt(grid[i])); if (i + 1 < m) for (var q = 1; q < 4; q++) all.push(roundToInt(grid[i] + (grid[i + 1] - grid[i]) * q / 4)); }
    for (step = grid[m - 1] - grid[m - 2], t = grid[m - 1] + step / 4; t <= durationMs; t += step / 4) all.push(roundToInt(t));
    return all;
  }
  /** The place in spots of the one nearest to t. */
  function spotNear(spots, t) {
    var k = binarySearch(spots, t);
    if (k >= 0) return k;
    k = -k - 1;
    if (k <= 0) return 0;
    if (k >= spots.length) return spots.length - 1;
    return t - spots[k - 1] <= spots[k] - t ? k - 1 : k;
  }

  // The Kotlin generate() with part = ALL, stem = null, whole = a (what the app uses for "Everything").
  // An experiment ("Accurate"): with parts, the song split into its instruments (each one listened to by
  // analyze, and lined up with the whole song by lineUp), every instrument's notes are found by themselves
  // and then put together. Everything after that (how close tiles may be, the beat, lanes, holds, slides)
  // is the same as without, so each difficulty keeps its own pace.
  // Another experiment ("On the beat"): with strict, every tile, and every end of a hold or a slide, is exactly on a
  // beat of the song, or a quarter, half or three quarters of the way to the next. A sound close to such a spot gets its tile there; any other gets none.
  function generateNotes(a, difficulty, durationMs, parts, strict) {
    if (DIFFICULTIES.indexOf(difficulty) < 0) throw new Error('Unknown difficulty: ' + difficulty);
    var EASY = difficulty === 'EASY', NORMAL = difficulty === 'NORMAL', HARD = difficulty === 'HARD', EXPERT = difficulty === 'EXPERT';
    var n = a.size;
    if (n < 20) return [];
    var hop = a.hopMs;
    var energy = a.energy;
    var i, k, j;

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
    var clear = EXPERT ? F1_03 : (HARD ? F1_09 : F1_15);
    var loud = EXPERT ? F0_06 : (HARD ? F0_13 : F0_2);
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
      if (v > f(f(local * clear) + f(globalMean * loud))) hits.push({ frame: i, strength: f(v - local), bright: brightness[i], src: src });
    }
    return hits;
    }
    var lo, hi;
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
    var gapFrames = f(minGap / hop);

    // Each step looks at a short stretch of sound; its time is the middle of that stretch.
    var halfFrameMs = f(f(f(hop * FRAME) / HOP) / 2);
    function timeOf(frame) { return toInt(f(f(frame * hop) + halfFrameMs)); }
    var grid = beats(a);
    var barLen = bar(a, grid)[0];
    var spots = strict && grid.length >= 2 ? spotsOf(grid, durationMs) : null;
    if (spots) {
      var onSpot = [];
      for (j = 0; j < hits.length; j++) {
        var hit = hits[j], heardAt = timeOf(hit.frame), sp = spotNear(spots, heardAt);
        var quarter = sp > 0 ? spots[sp] - spots[sp - 1] : spots[1] - spots[0];
        // "Close" leaves out what is played in thirds of a beat: that is a third of a quarter away from the nearest spot.
        if (abs(spots[sp] - heardAt) > min(60, quarter * 0.28)) continue;
        hit.spot = sp;
        var same = onSpot.length ? onSpot[onSpot.length - 1] : null;
        if (same && same.spot === sp) { if (hit.strength > same.strength) onSpot[onSpot.length - 1] = hit; }
        else onSpot.push(hit);
      }
      hits = onSpot;
      if (hits.length === 0) return [];
    }

    // Easy and Normal follow the backbone of the song: a sound on the beat counts for much more.
    var weights = EASY ? new Float32Array([1, 0.22, 0.45, 0.22, 0.22])
      : (NORMAL ? new Float32Array([1, 0.4, 0.85, 0.4, 0.4]) : null);
    function weight(h) {
      if (weights === null || grid.length < 2) return h.strength;
      var step = stepOf(timeOf(h.frame), grid);
      return f(h.strength * weights[step < 0 ? 4 : step]);
    }

    // Most important sounds first; a lesser one only gets a tile if it is far enough from the rest.
    var taken = new Uint8Array(n);
    var chosen = [];
    var ranked = hits.map(function (h) { return { h: h, w: weight(h) }; });
    ranked.sort(function (x, y) { return compareFloat(y.w, x.w); });
    for (j = 0; j < ranked.length; j++) {
      var h = ranked[j].h;
      lo = max(0, toInt(f(h.frame - gapFrames)));
      hi = min(n - 1, toInt(f(h.frame + gapFrames)));
      var free = true;
      if (spots) {      // the room between tiles is counted from spot to spot
        for (i = 0; i < chosen.length; i++) if (abs(spots[chosen[i].spot] - spots[h.spot]) < minGap * 0.97) { free = false; break; }
      } else for (i = lo; i <= hi; i++) if (taken[i]) { free = false; break; }
      if (free) {
        taken[h.frame] = 1;
        chosen.push(h);
      }
    }
    chosen.sort(function (x, y) { return x.frame - y.frame; });

    // Tiles that are close to the beat are put exactly on it, but only where the beat lines are proven.
    var heard = new Int32Array(hits.length);
    var miss = new Float32Array(hits.length);
    var tick;
    for (j = 0; j < hits.length; j++) {
      heard[j] = timeOf(hits[j].frame);
      tick = tickNear(heard[j], grid);
      miss[j] = tick === null ? NaN : heard[j] - tick[0];
    }
    var winLo = 0, winHi = 0;
    var times = new Int32Array(chosen.length);
    for (var c = 0; c < chosen.length; c++) {
      var t = max(0, timeOf(chosen[c].frame));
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
        if (spread <= 9 && abs(lean) <= 15) {
          tick = tickNear(f(t - lean), grid);
          if (tick !== null) {
            var on = f(tick[0] + lean);
            if (abs(f(on - t)) <= min(35, f(tick[1] * F0_3))) out = max(0, roundToInt(on));
          }
        }
      }
      times[c] = spots ? spots[chosen[c].spot] : out;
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
    for (i = 0; i < count; i++) {
      h = chosen[i];
      t = times[i];
      energy = h.src.energy;

      // Lower sounds lean left, higher sounds lean right, compared with the notes around this one.
      lo = max(0, i - 6);
      hi = min(chosen.length - 1, i + 6);
      var below = 0;
      for (k = lo; k <= hi; k++) {
        if (chosen[k].bright < h.bright) below += 1;
        else if (chosen[k].bright === h.bright) below += 0.5;
      }
      lane = min(LANES - 1, toInt(f(f(below / (hi - lo + 1)) * LANES)));
      if (lane === prevLane && t - prevTime < 450) {
        var up = h.bright === prevBright ? (i % 2 === 0) : h.bright > prevBright;
        lane += up ? 1 : -1;
        if (lane < 0) lane = 1;
        if (lane >= LANES) lane = LANES - 2;
      }
      lanes[i] = lane;

      // A long note that keeps ringing becomes a hold tile.
      var next = i + 1 < chosen.length ? times[i + 1] : durationMs;
      var gap = next - t;
      var rings = false;
      if (gap >= max(700, f(minGap * F1_6))) {
        var rFrom = h.frame + step120;
        var rTo = min(n - 1, h.frame + toInt(f((gap - 200) / hop)));
        if (rTo > rFrom) {
          var rSum = 0;
          for (k = rFrom; k <= rTo; k++) rSum = f(rSum + energy[k]);
          rings = f(f(rSum / (rTo - rFrom + 1)) / max(F0_001, energy[min(n - 1, h.frame + 2)])) > F0_72;
        }
      }
      if (rings) {
        // Where a note was followed for 400 ms or more, the hold ends where that note stops, when that is
        // before the next tile. Where none was (a drum hit, say) the hold keeps the length of the gap.
        length = min(gap - 300, 2400);
        var sounded = lasts(h);
        if (sounded >= 400 && sounded < length) length = sounded;
        holds[i] = length;
      } else if (h.strength >= big && h.src.flux[2][h.frame] > 0) {
        // A sung or played note (not a drum) that rings on is held until the next big sound or until it
        // has faded to half, whichever comes first.
        k = i + 1;
        while (k < chosen.length) {
          ff = chosen[k].frame;
          if (chosen[k].strength >= big) break;
          if (energy[min(n - 1, ff + 2)] > f(F1_3 * energy[max(0, ff - 2)])) break;
          k++;
        }
        var until = k < chosen.length ? times[k] : durationMs;
        var start = energy[min(n - 1, h.frame + 2)];
        ff = h.frame + step120;
        var halfStart = f(0.5 * start);
        while (ff < n && energy[ff] >= halfStart) ff++;
        var rang = toInt(f((ff - h.frame) * hop));
        // Below Expert the hold also ends before the next tile, so it never pushes one out of its place.
        var room = EXPERT ? until : min(until, next);
        length = min(min(room - t - 250, rang), 2400);
        var atLeast = EXPERT ? 350 : (HARD ? 500 : (NORMAL ? 700 : 900));
        // Better, where a note was followed for 400 ms or more: until that note stops, if that still makes a hold.
        var sounded2 = lasts(h);
        if (sounded2 >= 400) {
          var truer = min(min(room - t - 250, sounded2), 2400);
          if (truer >= atLeast) length = truer;
        }
        if (length >= atLeast) holds[i] = length;
      }

      if (spots && holds[i] > 0) {      // a hold ends on a spot too: the last one it reaches
        k = spotNear(spots, t + holds[i]);
        if (spots[k] > t + holds[i] + 40) k--;
        holds[i] = spots[k] - t >= 300 ? spots[k] - t : 0;
      }
      prevLane = lane;
      prevBright = h.bright;
      prevTime = t;
    }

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
            var d = abs(level[p] - level[q]);
            if (d <= 1) nearC++;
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
          if (pp >= 0 && qq >= 0) lanes[pp] = lanes[qq];
        }
      }
    }

    // ---- One hand per tile: a tile that comes while a hold or a slide is down is never on the same pair
    // of lanes (left 0-1, right 2-3) as it.
    var notes = [];
    var busyUntil = [-2147483648, -2147483648];       // per hand (left lanes 0-1, right lanes 2-3)

    // ---- Slides: found on Expert; the other difficulties take some of Expert's (see the end).
    var slideEnd = new Int32Array(count).fill(-1);    // on a run's first tile: its last tile
    var slideUp = new Uint8Array(count);
    var slideFull = new Uint8Array(count);
    var lastSlideAt = -100000;
    if (EXPERT && !spots) {
      var s0 = 0;
      while (s0 < count - 2) {
        // As far as the notes keep coming quickly and keep moving one way in pitch.
        e = s0;
        var dir = 0;
        while (e + 1 < count && holds[e] === 0 && holds[e + 1] === 0 &&
               times[e + 1] - times[e] >= 1 && times[e + 1] - times[e] <= 170 && times[e + 1] - times[s0] <= 1000) {
          var stepB = f(chosen[e + 1].bright - chosen[e].bright);
          var way = stepB > F0_004 ? 1 : (stepB < -F0_004 ? -1 : 0);
          if (way === 0 || (dir !== 0 && way !== dir)) break;
          dir = way;
          e++;
        }
        var run = e - s0 + 1;
        length = times[e] - times[s0];
        var climb = abs(f(chosen[e].bright - chosen[s0].bright));
        // Slides are kept rare: at least eight seconds from the start of one to the start of the next.
        if (run >= 3 && length >= 180 && climb >= F0_04 && times[s0] - lastSlideAt >= 8000) {
          lastSlideAt = times[s0];
          slideEnd[s0] = e;
          slideUp[s0] = dir > 0 ? 1 : 0;
          slideFull[s0] = (run >= 5 && length >= 400) ? 1 : 0;
          s0 = e + 1;
        } else s0++;
      }
    }

    i = -1;
    while (++i < count) {
      t = times[i];
      if (slideEnd[i] >= 0) {
        e = slideEnd[i];
        length = times[e] - t;
        if (slideFull[i]) {
          // A sweep takes both hands' lanes: nothing else is down while it lasts.
          if (busyUntil[0] <= t && busyUntil[1] <= t) {
            notes.push({ t: t, lane: slideUp[i] ? 0 : LANES - 1, hold: length, to: slideUp[i] ? LANES - 1 : 0 });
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
            notes.push({ t: t, lane: slideUp[i] ? lowLane : lowLane + 1, hold: length, to: slideUp[i] ? lowLane + 1 : lowLane });
            busyUntil[hand] = t + length + 120;
            // Only the run's first note is used up: the rest stay as taps for the other hand.
            continue;
          }
        }
      }
      lane = lanes[i];
      var hold = holds[i];
      if (busyUntil[trunc(lane / 2)] > t) lane = (lane + 2) % LANES;      // that hand is holding: use the other
      if (busyUntil[trunc(lane / 2)] > t) continue;                       // both hands are holding: no tile
      var otherHand = 1 - trunc(lane / 2);
      if (hold > 0 && busyUntil[otherHand] > t) hold = 0;                 // one hold at a time
      notes.push({ t: t, lane: lane, hold: hold, to: lane });
      // A tile closer than a tenth of a second to the next one counts as "at the same time" too.
      busyUntil[trunc(lane / 2)] = hold > 0 ? t + hold + 120 : t + 100;
    }
    if (EXPERT && !spots) return notes;

    // ---- The other difficulties take some of Expert's slides: Hard every second one, Normal every third,
    // Easy every fourth. A slide stands in place of the tiles that were there, with a clear gap either side.
    // (On the beat, Expert takes all the slides of the usual Expert level, and each is put on the spots.)
    var oneIn = EXPERT ? 1 : (HARD ? 2 : (NORMAL ? 3 : 4));
    var slides = generateNotes(a, 'EXPERT', durationMs, parts).filter(function (x) { return x.to !== x.lane; });
    if (spots) slides = slides.map(function (x) {
      var from = spotNear(spots, x.t), to = max(from + 1, spotNear(spots, x.t + x.hold)), need = 130 * abs(x.to - x.lane);
      while (to < spots.length && spots[to] - spots[from] < need) to++;
      if (to >= spots.length || abs(spots[from] - x.t) > 60) return null;
      return { t: spots[from], lane: x.lane, hold: spots[to] - spots[from], to: x.to };
    }).filter(function (x) { return x; });
    var clearMs = toInt(minGap);
    for (k = 0; k < slides.length; k++) {
      if (k % oneIn !== 0) continue;
      var sl = slides[k];
      var fromT = sl.t - clearMs;
      var untilT = sl.t + sl.hold + clearMs;
      var blocked = false;
      for (j = 0; j < notes.length; j++) {
        var nt = notes[j];
        if (nt.hold > 0 && nt.t < untilT && nt.t + nt.hold > fromT) { blocked = true; break; }
      }
      if (blocked) continue;
      notes = notes.filter(function (x) { return !(x.t >= fromT && x.t <= untilT); });
      if (EASY && abs(sl.to - sl.lane) > 1) {
        notes.push(sl.to > sl.lane ? { t: sl.t, lane: 0, hold: sl.hold, to: 1 } : { t: sl.t, lane: LANES - 1, hold: sl.hold, to: LANES - 2 });
      } else notes.push(sl);
    }
    notes.sort(function (x, y) { return x.t - y.t; });
    return notes;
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

  var MAKER = 4;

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

  function makeDoc(a, durationMs, themeText, stems, strict) {
    if (strict && beats(a).length < 24) throw new Error('no steady beat was found in it');
    var levels = {};
    var parts = stems && stems.length ? lineUp(a, stems) : null;
    for (var d = 0; d < DIFFICULTIES.length; d++) levels[DIFFICULTIES[d]] = generate(a, DIFFICULTIES[d], durationMs, parts, strict);
    var grid = beats(a);
    var ticks = [];
    for (var i = 0; i < grid.length; i++) ticks.push(roundToInt(grid[i]));
    var b = bar(a, grid);
    return {
      format: 1, maker: MAKER, lanes: LANES, beats: ticks, bar: [b[0], b[1]],
      theme: strict ? [205, 265] : parts ? [0, 200] : themeFromText(String(themeText)), levels: levels      // an experiment's keys are red, or blue for one on the beat
    };
  }

  var api = {
    MAKER: MAKER, LANES: LANES, SAMPLE_RATE: SAMPLE_RATE, DIFFICULTIES: DIFFICULTIES,
    analyze: analyze, makeDoc: makeDoc, generate: generate, lineUp: lineUp,
    tempo: tempo, beats: beats, bar: bar, themeFromText: themeFromText, clearHue: clearHue
  };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  if (root) root.CobraLevels = api;
})(typeof self !== 'undefined' ? self : (typeof globalThis !== 'undefined' ? globalThis : null));
