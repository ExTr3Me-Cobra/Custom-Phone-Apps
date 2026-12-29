// Swaps the levels of songs in a clone of the private library without touching anyone's scores.
//
//   node tools/relevel.js <library clone> <folder of new levels: <id>.json> <backup name>
//       puts the new levels in, keeping the ones they replace in backup/<backup name>/<id>.json
//   node tools/relevel.js <library clone> --back <backup name>
//       puts the levels of that backup back
//
// Score files and ghost runs carry the fingerprint (git's) of the levels they were made on, and only count while it matches. So wherever one carries the
// fingerprint of the levels being replaced, that stamp, and nothing else in the file, is changed to the new one. The new levels also name the ones they
// took over from ("was"), which is how a phone knows to keep the bests it has. It only writes files: look at the changes, then commit them all at once.
const fs = require('fs'), path = require('path'), crypto = require('crypto');
const [lib, from, name] = process.argv.slice(2);
if (!lib || !from || !name || !/^[a-z0-9-]+$/.test(name)) { console.error('see the top of this file'); process.exit(1); }
const print = b => crypto.createHash('sha1').update('blob ' + b.length + '\0').update(b).digest('hex');
const back = from === '--back', keepIn = path.join(lib, 'backup', name), source = back ? keepIn : from;
if (!back && fs.existsSync(keepIn)) { console.error('that backup is already there: ' + keepIn); process.exit(1); }
const under = dir => fs.existsSync(dir) ? fs.readdirSync(dir, { withFileTypes: true }).flatMap(e => e.isDirectory() ? under(path.join(dir, e.name)) : [path.join(dir, e.name)]) : [];
let songs = 0, stamped = 0, other = 0;
for (const file of fs.readdirSync(source).filter(f => f.endsWith('.json'))) {
  const id = file.slice(0, -5), at = path.join(lib, 'songs', id, 'levels.json');
  if (!fs.existsSync(at)) { console.log('not in the library, left out: ' + id); continue; }
  const old = fs.readFileSync(at), was = print(old), doc = JSON.parse(fs.readFileSync(path.join(source, file), 'utf8'));
  doc.was = [...new Set([was, ...(JSON.parse(old).was || [])])];
  const fresh = Buffer.from(JSON.stringify(doc)), now = print(fresh);
  if (!back) { fs.mkdirSync(keepIn, { recursive: true }); fs.writeFileSync(path.join(keepIn, file), old); }
  fs.writeFileSync(at, fresh); songs++;
  for (const f of [...under(path.join(lib, 'scores', id)), ...under(path.join(lib, 'ghosts', id))]) {
    const text = fs.readFileSync(f, 'utf8');
    if (JSON.parse(text).levels !== was) { other++; continue; }      // from levels before these: it did not count, and still does not
    const parts = text.split(was); if (parts.length !== 2) throw new Error('the stamp is not there exactly once: ' + f);
    fs.writeFileSync(f, parts.join(now)); stamped++;
  }
}
console.log(`${songs} songs changed, ${stamped} score and ghost files moved over, ${other} from even older levels left as they were`);
