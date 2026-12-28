#!/usr/bin/env node
/*
 * Checks docs/levels.js (the web level maker) against the Android app's own level maker.
 *
 * First let the app write its songs and levels:
 *   ./gradlew testDebugUnitTest          (ParityFixtureTest writes app/build/parity/)
 * then:
 *   node docs/tools/parity.js [folder]   (default: app/build/parity)
 *
 * Exits with 1 on any difference at all: a beat, the bar, the colours, or one tile.
 * Every song the app wrote is checked (song1, song2...). The fourth must be there: it is the only one whose
 * beat the level maker would get wrong (two thirds of its speed) without the check for beats cut in three.
 * The fifth is the one with held notes of known lengths, where a hold's length comes from following its note.
 * (In the analyzer check, "bright1" is no brightness: it holds how long each note rings.)
 */
'use strict';
const fs = require('fs');
const path = require('path');
const CobraLevels = require('../levels.js');

const dir = path.resolve(process.argv[2] || path.join(__dirname, '..', '..', 'app', 'build', 'parity'));
let failures = 0;

function floats(file) {
  const buf = fs.readFileSync(file);
  const out = new Float32Array(buf.length / 4);
  for (let i = 0; i < out.length; i++) out[i] = buf.readFloatLE(i * 4);
  return out;
}

function same(a, b) { return JSON.stringify(a) === JSON.stringify(b); }

/** Compares two lists of tiles in order; a tile counts as missing or extra when its time appears on one side only. */
function compareNotes(want, got) {
  let identical = 0;
  const different = [], missing = [], extra = [];
  const key = (n) => n[0];
  const gotAt = new Map();
  for (const n of got) { if (!gotAt.has(key(n))) gotAt.set(key(n), []); gotAt.get(key(n)).push(n); }
  for (const n of want) {
    const list = gotAt.get(key(n));
    if (!list || list.length === 0) { missing.push(n); continue; }
    const hit = list.findIndex((g) => same(g, n));
    if (hit >= 0) { identical++; list.splice(hit, 1); }
    else { different.push([n, list.shift()]); }
  }
  for (const list of gotAt.values()) for (const n of list) extra.push(n);
  // The order of the list is part of the file too.
  const orderSame = same(want, got);
  return { identical, different, missing, extra, orderSame };
}

// ---- The analyzer on its own, for the first song.
const analysisMeta = path.join(dir, 'song1.analysis.json');
if (fs.existsSync(analysisMeta)) {
  const meta = JSON.parse(fs.readFileSync(analysisMeta, 'utf8'));
  const want = floats(path.join(dir, 'song1.analysis.f32'));
  const a = CobraLevels.analyze(floats(path.join(dir, 'song1.f32')));
  const mine = { flux0: a.flux[0], flux1: a.flux[1], flux2: a.flux[2], bright0: a.bright[0], bright1: a.bright[1], bright2: a.bright[2], energy: a.energy };
  console.log('analysis of song 1: size ' + a.size + ' (app ' + meta.size + '), hopMs ' + a.hopMs + ' (app ' + meta.hopMs + ')');
  if (a.size !== meta.size || a.hopMs !== meta.hopMs) { failures++; console.log('  DIFFERENT size or hopMs'); }
  meta.order.forEach((name, k) => {
    const arr = mine[name];
    let worst = 0, unequal = 0, first = -1;
    for (let i = 0; i < meta.size; i++) {
      const d = Math.abs(arr[i] - want[k * meta.size + i]);
      if (!(d === 0)) { unequal++; if (first < 0) first = i; }
      if (d > worst || d !== d) worst = d;
    }
    console.log('  ' + name.padEnd(8) + ' max abs difference ' + worst + ', values not bit-equal: ' + unequal + (first >= 0 ? ' (first at ' + first + ')' : ''));
    if (unequal > 0) failures++;
  });
}

// ---- The colours, for a few awkward names.
const themesFile = path.join(dir, 'themes.json');
if (fs.existsSync(themesFile)) {
  const themes = JSON.parse(fs.readFileSync(themesFile, 'utf8'));
  let ok = 0, bad = 0;
  for (const text of Object.keys(themes)) {
    const got = CobraLevels.themeFromText(text);
    if (same(got, themes[text])) ok++; else { bad++; console.log('  theme of ' + JSON.stringify(text) + ': app ' + JSON.stringify(themes[text]) + ', web ' + JSON.stringify(got)); }
  }
  console.log('themes from text: ' + ok + ' identical, ' + bad + ' different');
  failures += bad;
}

// ---- Every song: beats, bar, colours and every tile of every difficulty.
const songs = fs.readdirSync(dir).filter((f) => /^song\d+\.json$/.test(f)).sort();
if (songs.length > 0 && songs.indexOf('song4.json') < 0) { failures++; console.log('song4 is missing from ' + dir + '; run the app\'s tests again.'); }
if (songs.length === 0) { console.log('No songs in ' + dir + '; run the app\'s tests first.'); process.exit(2); }
for (const file of songs) {
  const name = file.replace('.json', '');
  const fixture = JSON.parse(fs.readFileSync(path.join(dir, file), 'utf8'));
  const want = JSON.parse(fixture.levelsText);
  const samples = floats(path.join(dir, name + '.f32'));
  const t0 = process.hrtime.bigint();
  const a = CobraLevels.analyze(samples);
  const t1 = process.hrtime.bigint();
  const got = JSON.parse(JSON.stringify(CobraLevels.makeDoc(a, fixture.durationMs, fixture.themeText)));
  const t2 = process.hrtime.bigint();
  console.log(name + ' (' + (samples.length / 22050).toFixed(1) + ' s): analyze ' + (Number(t1 - t0) / 1e6).toFixed(0) + ' ms, makeDoc ' + (Number(t2 - t1) / 1e6).toFixed(0) + ' ms');

  const line = (label, okay, detail) => { console.log('  ' + label.padEnd(8) + (okay ? 'identical' : 'DIFFERENT') + (detail ? '  ' + detail : '')); if (!okay) failures++; };
  for (const k of ['format', 'maker', 'lanes']) if (want[k] !== got[k]) line(k, false, 'app ' + want[k] + ', web ' + got[k]);
  if (fixture.tempo !== undefined) line('tempo', fixture.tempo === CobraLevels.tempo(a), 'app ' + fixture.tempo + ', web ' + CobraLevels.tempo(a));
  let beatsOff = 0, firstBeat = '';
  for (let i = 0; i < Math.max(want.beats.length, got.beats.length); i++) {
    if (want.beats[i] !== got.beats[i]) { beatsOff++; if (!firstBeat) firstBeat = 'first at #' + i + ': app ' + want.beats[i] + ', web ' + got.beats[i]; }
  }
  line('beats', beatsOff === 0, want.beats.length + ' in the app, ' + got.beats.length + ' here, ' + beatsOff + ' different ' + firstBeat);
  line('bar', same(want.bar, got.bar), 'app ' + JSON.stringify(want.bar) + ', web ' + JSON.stringify(got.bar));
  line('theme', same(want.theme, got.theme), 'app ' + JSON.stringify(want.theme) + ', web ' + JSON.stringify(got.theme));
  const keysWant = Object.keys(want.levels).sort(), keysGot = Object.keys(got.levels).sort();
  if (!same(keysWant, keysGot)) line('levels', false, 'app has ' + keysWant + ', web has ' + keysGot);
  for (const d of ['EASY', 'NORMAL', 'HARD', 'EXPERT']) {
    const w = want.levels[d] || [], g = got.levels[d] || [];
    const r = compareNotes(w, g);
    const okay = r.different.length === 0 && r.missing.length === 0 && r.extra.length === 0 && r.orderSame;
    const holds = w.filter((n) => n.length === 3 && n[2] > 0).length, slides = w.filter((n) => n.length > 3).length;
    console.log('  ' + d.padEnd(8) + (okay ? 'identical' : 'DIFFERENT') + '  app ' + w.length + ' tiles (' + holds + ' holds, ' + slides + ' slides), web ' + g.length +
      ': ' + r.identical + ' identical, ' + r.different.length + ' different, ' + r.missing.length + ' missing, ' + r.extra.length + ' extra' + (r.orderSame ? '' : ', order differs'));
    if (!okay) {
      failures++;
      for (const [x, y] of r.different.slice(0, 5)) console.log('      different: app ' + JSON.stringify(x) + ', web ' + JSON.stringify(y));
      for (const x of r.missing.slice(0, 5)) console.log('      missing:   ' + JSON.stringify(x));
      for (const x of r.extra.slice(0, 5)) console.log('      extra:     ' + JSON.stringify(x));
    }
  }
}

console.log(failures === 0 ? 'RESULT: everything identical' : 'RESULT: ' + failures + ' check(s) with differences');
process.exit(failures === 0 ? 0 : 1);
