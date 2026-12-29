// Runs off the screen's thread: listens to a song (mono sound at 22050 Hz) and makes its levels.
importScripts('levels.js');
self.onmessage = ev => {
  const m = ev.data;
  try {
    let analysis = m.analysis;
    if (!analysis) {
      let last = -1;
      analysis = CobraLevels.analyze(m.samples, p => { const pc = Math.floor(p * 100); if (pc !== last) { last = pc; self.postMessage({ progress: p, part: 0 }); } });
    }
    // An experiment: the song's instruments, each listened to by itself, then put together into one level.
    const stems = (m.stems || []).map((st, i) => CobraLevels.analyze(st, p => self.postMessage({ progress: p, part: i + 1, parts: m.stems.length })));
    const doc = CobraLevels.makeDoc(analysis, m.durationMs, m.themeText, stems, m.strict);
    self.postMessage({ done: true, doc, analysis });
  } catch (e) {
    self.postMessage({ error: String(e && e.message || e) });
  }
};
