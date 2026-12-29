// Starts everyone afresh in a clone of the private library, keeping a record, or puts the record back.
//
//   node tools/wipe.js <library clone>          every score, ghost, game log and proudest score goes into backup/wipe-1.json and is taken out
//   node tools/wipe.js <library clone> --back   puts them back beside what has been made since: of two best scores the higher stays, and games are added together
//
// It only writes files: look at the changes, then commit them all at once. Songs, levels, names, pictures and settings are not touched.
// To undo the wipe fully, also set WIPED_AT to 0 in docs/index.html, bump the version there and in docs/sw.js, and publish: until then the app leaves out games dated
// before the wipe. backup/wipe-1/<player>-<time>.json holds what each phone alone knew (accuracy and stars of its bests, and games it had not sent yet).
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const [lib, how] = process.argv.slice(2), record = lib && path.join(lib, 'backup', 'wipe-1.json');
if (!lib || (how && how !== '--back')) { console.error('see the top of this file'); process.exit(1); }
const under = dir => fs.existsSync(path.join(lib, dir)) ? fs.readdirSync(path.join(lib, dir), { withFileTypes: true }).flatMap(e => e.isDirectory() ? under(dir + '/' + e.name) : [dir + '/' + e.name]) : [];
const print = b => crypto.createHash('sha1').update('blob ' + b.length + '\0').update(b).digest('hex'), read = f => fs.readFileSync(path.join(lib, f), 'utf8');
const progress = f => /^(scores|ghosts|plays)\/.*\.json$/.test(f) || /^people\/[^/]+\.json$/.test(f);
if (!how) {
  if (fs.existsSync(record)) { console.error('there is a record already: ' + record); process.exit(1); }
  const files = {}; for (const f of ['scores', 'ghosts', 'plays', 'people'].flatMap(under).filter(progress)) files[f] = read(f);
  fs.mkdirSync(path.dirname(record), { recursive: true }); fs.writeFileSync(record, JSON.stringify({ at: Date.now(), files }));
  const back = JSON.parse(fs.readFileSync(record, 'utf8')).files; for (const f in files) if (back[f] !== read(f)) throw new Error('the record does not hold ' + f);
  for (const f in files) fs.unlinkSync(path.join(lib, f));
  console.log(Object.keys(files).length + ' files recorded and taken out');
} else {
  const { files } = JSON.parse(fs.readFileSync(record, 'utf8')); let n = 0;
  const stamp = {}, now = (id, was) => {      // levels made again since for everyone take the scores of the ones before
    if (!stamp[id]) { const at = 'songs/' + id + '/levels.json'; if (!fs.existsSync(path.join(lib, at))) return was; const b = fs.readFileSync(path.join(lib, at)); stamp[id] = { sha: print(b), was: JSON.parse(b).was || [] }; }
    return stamp[id].was.includes(was) ? stamp[id].sha : was; };
  for (const f in files) {
    const old = JSON.parse(files[f]), has = fs.existsSync(path.join(lib, f)) ? JSON.parse(read(f)) : null, [kind, id] = f.split('/'); let out = old;
    if (kind === 'scores') { out = { ...old, levels: now(id, old.levels), era: 2 }; if (has && has.levels === out.levels) for (const k in has.best) out.best[k] = Math.max(out.best[k] || 0, has.best[k]); }
    else if (kind === 'ghosts') { out = { ...old, levels: now(id, old.levels), at: Date.now() }; if (has && has.score >= old.score) out = has; }
    else if (Array.isArray(old)) out = old.concat(has || []);
    else if (has) out = has;
    fs.mkdirSync(path.dirname(path.join(lib, f)), { recursive: true }); fs.writeFileSync(path.join(lib, f), JSON.stringify(out)); n++;
  }
  console.log(n + ' files put back');
}
