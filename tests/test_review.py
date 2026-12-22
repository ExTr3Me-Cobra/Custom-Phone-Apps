"""Checks the fixes from the whole-app review, with synthetic data only and nothing from the internet:
- names: long and non-Latin titles are cut by bytes, so "Title (2)" keeps its number; Windows device names;
- the library: a damaged library.json is kept aside and the last good copy is used, never saved over;
  a save waits for a file held by another program; old entries are measured with few saves; a file that
  couldn't be measured just now is tried again later;
- "replace": the old file is set aside and only deleted once the new one landed; it goes back otherwise;
  a new file with another extension takes the old file's place in the library;
- leftovers of a run that was closed mid-download are tidied at the start;
- Retry clicked twice starts one new job; a cancelled job's card isn't brought back by a late update.
Run: python tests/test_review.py"""
import json, os, sys, tempfile, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')

ok = []
folder = tmp / 'library'
folder.mkdir()

# ---------------------------------------------------------------- names
long_cjk = '動画のタイトル' * 30          # 630 bytes in UTF-8
cut = core.fit_name(long_cjk)
assert len(cut.encode()) <= core.NAME_BYTES and long_cjk.startswith(cut) and cut, len(cut.encode())
lib0 = core.Library()
lib0.settings['folder'] = str(folder)
d0 = core.Downloader(lib0, lambda ev: None, 'test')
(folder / f'{cut}.mp4').write_bytes(b'x')
free = d0.free_name(folder, long_cjk)
assert free.endswith(' (2)') and len((free + '.mp4').encode()) <= 150, free
(folder / f'{cut}.mp4').unlink()
ok.append('a long title in Japanese is cut by bytes: "… (2).mp4" fits in 150 bytes, number kept')
assert core.fit_name('a' * 300) == 'a' * core.NAME_BYTES and core.fit_name('short') == 'short'
assert core.fit_name('x' * 139 + 'é') == 'x' * 139, 'a character cut in half must be dropped whole'
ok.append('a long Latin title is cut to the limit; a letter is never cut in half')
assert core.clean_name('CON.mp4 trailer').startswith('_'), core.clean_name('CON.mp4 trailer')
assert core.clean_name('nul .') == '_nul', core.clean_name('nul .')
assert core.clean_name('Lpt1') == '_Lpt1' and core.clean_name('Console') == 'Console'
assert core.clean_name('Name ends in dots...  ') == 'Name ends in dots'
ok.append('Windows device names ("CON.mp4 trailer", "nul .") get a "_"; trailing dots and spaces go')

# ---------------------------------------------------------------- library file
data = core.data_dir()
good = {'entries': [{'id': 'a' * 32, 'title': 'Synthetic clip', 'path': str(folder / 'Synthetic clip.mp4')}],
        'settings': {'folder': str(folder), 'theme': 'midnight'}}
(data / 'library.json.bak').write_text(json.dumps(good), 'utf-8')
(data / 'library.json').write_text('{"entries": [ {"id": "trunc', 'utf-8')   # cut short by a power cut
lib = core.Library()
assert [e['id'] for e in lib.entries] == ['a' * 32], lib.entries
assert (data / 'library.json.bad').read_text('utf-8').startswith('{"entries": [ {"id": "trunc')
lib.save()
assert json.loads((data / 'library.json.bak').read_text('utf-8')) == good, 'the last good copy was overwritten'
assert json.loads((data / 'library.json').read_text('utf-8'))['entries'][0]['id'] == 'a' * 32
ok.append('damaged library.json: kept as .bad, the last good copy loaded, and that copy not saved over')

lib2 = core.Library()     # the next run: the file is good now, and becomes the new last good copy
lib2.entries.append({'id': 'b' * 32, 'title': 'Second', 'path': str(folder / 'Second.mp4')})
lib2.save()
assert len(json.loads((data / 'library.json.bak').read_text('utf-8'))['entries']) == 1
assert len(json.loads((data / 'library.json').read_text('utf-8'))['entries']) == 2
ok.append('a good start keeps the previous library as the last good copy before saving')

real_replace, fails = os.replace, [2]


def busy_replace(a, b):
    if fails[0] and str(b).endswith('library.json'):
        fails[0] -= 1
        raise PermissionError(13, 'held by another program')
    return real_replace(a, b)


os.replace = busy_replace
try:
    lib2.settings['theme'] = 'forest'
    lib2.save()
finally:
    os.replace = real_replace
assert fails[0] == 0 and json.loads((data / 'library.json').read_text('utf-8'))['settings']['theme'] == 'forest'
ok.append('a save waits for a library file held for a moment by another program')

# measuring old entries: few saves, and a file that couldn't be measured just now is tried again later
lib2.entries.clear()
for i in range(30):
    p = folder / f'old {i}.mp4'
    p.write_bytes(b'x')
    lib2.entries.append({'id': f'{i:032d}', 'title': p.stem, 'path': str(p)})
real_size, real_save, saves = core.media_size, lib2.save, [0]
core.media_size = lambda p: {} if p.endswith('old 7.mp4') else {'width': 640, 'height': 360, 'fps': 25.0}
lib2.save = lambda: (saves.__setitem__(0, saves[0] + 1), real_save())
lib2.view = lambda e: e
try:
    lib2.measure_all()
finally:
    core.media_size = real_size
    del lib2.save
assert saves[0] <= 2, f'{saves[0]} saves for 30 entries'
assert sum('height' in e for e in lib2.entries) == 29
assert 'height' not in next(e for e in lib2.entries if e['title'] == 'old 7'), 'a passing failure was kept for good'
ok.append(f'30 old entries measured with {saves[0]} save(s); one that could not be measured now is left for next time')

# ---------------------------------------------------------------- replace, set aside
events = []
d = core.Downloader(lib2, events.append, 'test')


def job(done):
    return {'id': 'r' * 32, 'title': 't', 'done_count': done, 'choice': core.clean_choice({'kind': 'video'})}


old = folder / 'Replace me.mp4'
old.write_bytes(b'the old one')
j = job(0)
d._set_aside(j, old)
assert not old.exists() and (folder / 'Replace me.b7-old.mp4').exists()
d._settle_aside(j)       # the download failed or was cancelled
assert old.read_bytes() == b'the old one' and not (folder / 'Replace me.b7-old.mp4').exists()
ok.append('replace, then the download fails: the old file is put back as it was')

j = job(0)
d._set_aside(j, old)
old.write_bytes(b'the new one')     # the new file landed under the same name
j['done_count'] = 1
d._settle_aside(j)
assert old.read_bytes() == b'the new one' and not (folder / 'Replace me.b7-old.mp4').exists()
ok.append('replace, then the download lands: the old file is deleted only now')

mkv = folder / 'Other kind.mkv'
mkv.write_bytes(b'old mkv')
lib2.entries.insert(0, {'id': 'c' * 32, 'title': 'Other kind', 'path': str(mkv)})
j = job(0)
d._set_aside(j, mkv)
(folder / 'Other kind.mp4').write_bytes(b'new mp4')
j['done_count'] = 1
events.clear()
d._settle_aside(j)
assert not mkv.exists() and not list(folder.glob('Other kind.b7-old*'))
assert not [e for e in lib2.entries if e['id'] == 'c' * 32] and {'type': 'removed', 'id': 'c' * 32} in events
ok.append('replace with another extension: the old file and its library entry go, and the window is told')

# what ask_name does when "replace" is answered
d.can_ask = lambda: True
clash = folder / 'Asked.mp4'
clash.write_bytes(b'already here')


def answer(ev):
    events.append(ev)
    if ev.get('type') == 'name_clash':
        threading.Timer(0.2, lambda: d.answer_name(ev['id'], 'replace', '')).start()


d.emit = answer
j = {**job(0), 'id': 's' * 32}
name, replace = d.ask_name(j, folder, 'Asked')
assert (name, replace) == ('Asked', True) and not clash.exists() and (folder / 'Asked.b7-old.mp4').exists(), (name, replace)
d._settle_aside(j)
assert clash.read_bytes() == b'already here'
ok.append('"Replace it" answered: the name is used, the old file waits aside and comes back if nothing lands')

# ---------------------------------------------------------------- leftovers
(folder / 'Half.b7-tmp.mp4').write_bytes(b'x')
(folder / 'Cover.vg-tmp.mp4').write_bytes(b'x')
(folder / 'Boosted.b7-boost.mkv').write_bytes(b'x')
(folder / 'Song.b7-audio.m4a').write_bytes(b'x')
(folder / 'Kept.b7-old.mp4').write_bytes(b'the only copy')
(folder / 'Twice.mp4').write_bytes(b'new')
(folder / 'Twice.b7-old.mp4').write_bytes(b'old')
(folder / 'Ordinary b7-tmp name.mp4').write_bytes(b'mine')
n = d.sweep(folder)
names = sorted(p.name for p in folder.iterdir() if p.name[:4] in ('Half', 'Cove', 'Boos', 'Song', 'Kept', 'Twic', 'Ordi'))
assert names == ['Kept.mp4', 'Ordinary b7-tmp name.mp4', 'Twice.mp4'], names
assert (folder / 'Kept.mp4').read_bytes() == b'the only copy' and (folder / 'Twice.mp4').read_bytes() == b'new' and n == 5
ok.append('leftovers of an interrupted run are deleted; a file set aside for a replace that never landed goes back')

# ---------------------------------------------------------------- retry twice, cancelled card
d.emit = events.append
added = []
real_add = d.add
d.add = lambda *a, **k: added.append(a)
bad = {'id': 'e' * 32, 'url': 'https://example.invalid/v', 'choice': core.clean_choice({'kind': 'video'}),
       'title': 'x', 'status': 'error', 'done_count': 0}
d.jobs[bad['id']] = bad
d.order.append(bad['id'])
ts = [threading.Thread(target=d.retry, args=(bad['id'],)) for _ in range(4)]
for t in ts:
    t.start()
for t in ts:
    t.join()
d.add = real_add
assert len(added) == 1, f'{len(added)} new jobs from four clicks'
ok.append('Retry clicked four times at once: one new job')

events.clear()
gone = {'id': 'f' * 32, 'title': 'x', 'status': 'downloading'}
d._send(gone)
assert not [e for e in events if e.get('type') == 'job'], events
ok.append('a late update of a job that was cancelled does not bring its card back')

# ------------------------------------------------------------------ the window's side: show and rename
sys.modules.setdefault('webview', type(sys)('webview'))
import app  # noqa: E402
api = app.Api.__new__(app.Api)
api._lib, api._dl, api._window = lib, d, None
opened = []
api._explorer = staticmethod(lambda args: opened.append(args))
fold = tmp / 'shown'
fold.mkdir()
vid = fold / 'Synthetic show.mp4'
vid.write_bytes(b'x' * 10)
lib.add({'id': 'show-1', 'title': 'Synthetic show', 'path': str(vid), 'kind': 'video'})
assert api.show('show-1') == {'ok': True} and opened[-1] == ['/select,', str(vid)]
vid.unlink()
assert api.show('show-1') == {'ok': True} and opened[-1] == [str(fold)]
lib.get('show-1')['path'] = str(tmp / 'no-folder' / 'gone.mp4')
r = api.show('show-1')
assert r['ok'] is False and 'folder' in r['error'], r
ok.append('Show in folder says so when neither the file nor its folder is there')

vid.write_bytes(b'x' * 10)
lib.get('show-1')['path'] = str(vid)
real_rename = Path.rename


def busy(self, target):
    raise PermissionError(13, 'in use')


Path.rename = busy
try:
    r = api.rename('show-1', 'synthetic SHOW')   # only the letter case changes
finally:
    Path.rename = real_rename
assert r == {'ok': False, 'error': 'The file is open in another program. Close it and try again.'}, r
assert lib.get('show-1')['title'] == 'Synthetic show', 'nothing changes when the rename fails'
r = api.rename('show-1', 'synthetic SHOW')
assert r.get('ok', True) is not False and lib.get('show-1')['title'] == 'synthetic SHOW', r
assert lib.get('show-1')['path'].endswith('synthetic SHOW.mp4')
ok.append('a rename that only changes letter case reports a file in use instead of failing silently')

# the library list carries only a thumbnail's version; the picture comes when asked for
from PIL import Image  # noqa: E402
import io  # noqa: E402
tl = core.Library()
tv = tmp / 'thumbclip.mp4'
tv.write_bytes(b'x')
tl.entries.append({'id': 'tthumb1', 'path': str(tv), 'title': 'Synthetic'})
assert tl.view(tl.entries[-1])['thumb_v'] is None and 'thumb' not in tl.view(tl.entries[-1])
buf = io.BytesIO()
Image.new('RGB', (64, 36), (10, 120, 200)).save(buf, 'PNG')
core.save_thumb(buf.getvalue(), 'tthumb1')
v1 = tl.view(tl.entries[-1])
assert v1['thumb_v'] and 'thumb' not in v1 and len(json.dumps(v1)) < 1000, v1
got = tl.thumbs(['tthumb1', 'nope', 5])
assert list(got) == ['tthumb1'] and got['tthumb1'].startswith('data:image/jpeg;base64,'), got
ok.append('library list: thumbnail version only, the picture on request')

for line in ok:
    print('ok  ', line)
print('REVIEW TESTS PASSED')
