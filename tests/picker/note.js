// A job that saved its file but couldn't do one of the extras shows a calm "Saved" card, not an error: a green
// tick and "Saved to your library", then the note in ordinary text. A real failure still looks like one.
// Run: node tests/picker/note.js   (prints NOTE TESTS PASSED, exits 1 on any failure; screenshots in $SHOTS if set)
const path = require('path');
const { chromium } = require('playwright');

const page = path.join(__dirname, '..', '..', 'ui', 'index.html');
let failed = 0;
const check = (name, ok, got) => { console.log((ok ? 'ok   ' : 'FAIL ') + name + (ok ? '' : '  got: ' + JSON.stringify(got))); if (!ok) failed++; };
const note = { id: 'n1', title: 'Clip', status: 'error', retry: false, percent: 100, detail: '',
  note: "Couldn't split the vocals: the separator ran out of memory.",
  error: "Saved to your library, but couldn't split the vocals: the separator ran out of memory." };
const bad = { id: 'e1', title: 'Other clip', status: 'error', retry: true, percent: 0, detail: '',
  error: "The site didn't answer." };

(async () => {
  const b = await chromium.launch(); const p = await b.newPage({ viewport: { width: 760, height: 420 } });
  const errors = [];
  p.on('pageerror', e => errors.push(e.message));
  await p.addInitScript(() => {
    window.pywebview = { api: new Proxy({}, { get: (t, k) =>
      k === 'state' ? async () => ({ folder: 'C:\\x', library: [], jobs: [] }) : async () => null }) };
  });
  await p.goto('file://' + page);
  await p.waitForTimeout(300);
  await p.evaluate(([a, c]) => { window.onBackend({ type: 'job', job: a }); window.onBackend({ type: 'job', job: c }); }, [note, bad]);
  await p.evaluate((a) => window.onBackend({ type: 'job', job: a }), note);   // drawn twice: nothing doubles up
  const got = await p.evaluate(() => {
    const card = document.querySelector('.job[data-id="n1"]'), err = document.querySelector('.job[data-id="e1"]');
    const col = (e) => e && getComputedStyle(e).color;
    return { cls: card.className, saved: card.querySelectorAll('.meta .saved').length,
      savedText: card.querySelector('.meta .saved') && card.querySelector('.meta .saved').textContent,
      say: card.querySelector('.meta .say') && card.querySelector('.meta .say').textContent,
      sayCol: col(card.querySelector('.meta .say')), tickCol: col(card.querySelector('.meta .saved')),
      border: getComputedStyle(card).borderColor, errCls: err.className, errText: err.querySelector('.meta').textContent,
      ok: getComputedStyle(document.documentElement).getPropertyValue('--ok').trim(),
      dim: getComputedStyle(document.documentElement).getPropertyValue('--dim').trim() };
  });
  const rgb = (hex) => { const n = parseInt(hex.slice(1), 16); return `rgb(${n >> 16}, ${(n >> 8) & 255}, ${n & 255})`; };
  check('the saved-with-a-note card is a note, not an error', /\bnote\b/.test(got.cls) && !/\berror\b/.test(got.cls), got.cls);
  check('it starts with one "Saved to your library" line', got.saved === 1 && got.savedText === 'Saved to your library', got);
  check('the note follows in ordinary text', got.say === note.note && got.sayCol === rgb(got.dim), got);
  check('the tick is green', got.tickCol === rgb(got.ok), got.tickCol);
  check('no amber warning colours', !/224, 179, 80|217, 169, 63/.test(got.border + got.sayCol), got.border);
  check('a real failure still reads as one', /\berror\b/.test(got.errCls) && got.errText === bad.error, got);
  if (process.env.SHOTS) {
    for (const t of ['', 'light', 'forest']) {
      await p.evaluate((t) => t ? document.documentElement.setAttribute('data-theme', t) : document.documentElement.removeAttribute('data-theme'), t);
      await (await p.$('#jobs')).screenshot({ path: path.join(process.env.SHOTS, `note-${t || 'default'}.png`) });
    }
  }
  check('no page errors', errors.length === 0, errors);
  await b.close();
  console.log(failed ? `${failed} NOTE TEST(S) FAILED` : 'NOTE TESTS PASSED');
  process.exit(failed ? 1 : 0);
})();
