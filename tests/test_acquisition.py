"""Checks for how a job reports and survives its work, with synthetic videos only (no network, no GPU):
the acquisition method shown when a screen capture turns into a direct download, the phase timings,
missing stream pieces, the library-first save when boosting fails, and a decoder that crashes part-way.
Run: python tests/test_acquisition.py"""
import json, os, shutil, subprocess, sys, tempfile, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
os.environ['BASILISK_RIFE_FAKE'] = '1'
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
import boost  # noqa: E402

ff = core.tool('ffmpeg')


def clip(path, size='320x180', rate=25, secs=4):
    subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', f'testsrc2=s={size}:r={rate}:d={secs}', '-f', 'lavfi',
                    '-i', f'sine=d={secs}', '-c:v', 'libx264', '-preset', 'ultrafast', '-g', str(rate * 2),
                    '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', str(path)], check=True)
    return path


def downloader(folder):
    lib = core.Library()
    lib.entries.clear()                                   # one library file is shared; start each case empty
    lib.settings['folder'] = str(folder)
    folder.mkdir(parents=True, exist_ok=True)
    events = []
    return lib, events, core.Downloader(lib, events.append, 'test')


def new_job(d, choice, title='Sample video'):
    job = d.add('https://example.invalid/watch/1', choice)
    d.q.get()
    job.update(_title=title)
    job['choice'] = dict(job['choice'])
    d._plan(job, ['download', 'finish', *d._extras(job['choice'])])
    d._phase(job, 'acquisition')
    d._method(job, 'download')
    return job


# 1) Boosting fails: the original is in the library before boosting starts, and stays there, once.
lib, events, d = downloader(tmp / 'lib1')
src = clip(tmp / 'lib1' / 'Sample video.mp4')
real_run = boost.run
seen_in_library = []


def failing_run(path, *a, **k):
    seen_in_library.append([e['path'] for e in lib.entries])
    raise boost.BoostError('ffmpeg stopped while reading the video (exit code 0xC0000005): synthetic')


boost.run = failing_run
job = new_job(d, {'kind': 'video', 'boost': True, 'engine': 'rife'})
d._record(job, {'filepath': str(src), 'title': 'Sample video', 'duration': 4}, None)
boost.run = real_run
assert seen_in_library == [[str(src)]], seen_in_library                         # saved before boosting began
assert [e['path'] for e in lib.entries] == [str(src)] and src.is_file(), lib.entries
assert job['done_count'] == 1, job['done_count']
assert any('couldn\'t be boosted' in n for n in job['_notes']), job.get('_notes')
added = [e['entry']['id'] for e in events if e['type'] == 'added']
assert len(set(added)) == 1 and len(added) == 2, added                            # one entry, updated in place
print('boost failure keeps the original in the library: OK')

# 2) Something unexpected inside boosting (not a BoostError) still never costs the video.
lib, events, d = downloader(tmp / 'lib2')
src = clip(tmp / 'lib2' / 'Sample video.mp4')
boost.run = lambda *a, **k: (_ for _ in ()).throw(MemoryError('synthetic'))
job = new_job(d, {'kind': 'video', 'boost': True, 'engine': 'rife'})
d._record(job, {'filepath': str(src), 'title': 'Sample video', 'duration': 4}, None)
boost.run = real_run
assert [e['path'] for e in lib.entries] == [str(src)] and job['done_count'] == 1, lib.entries
assert any('MemoryError' in n or 'synthetic' in n for n in job['_notes']), job['_notes']
print('unexpected boost error keeps the original: OK')

# 3) Boosting works: one library entry, the same id from the early save to the boosted file.
lib, events, d = downloader(tmp / 'lib3')
src = clip(tmp / 'lib3' / 'Sample video.mp4')
job = new_job(d, {'kind': 'video', 'boost': True, 'engine': 'rife'})
d._record(job, {'filepath': str(src), 'title': 'Sample video', 'duration': 4}, None)
d._phase(job, None)
assert len(lib.entries) == 1 and abs(boost.video_info(lib.entries[0]['path'])['fps'] - 60) < 0.01, lib.entries
added = [e['entry']['id'] for e in events if e['type'] == 'added']
assert len(set(added)) == 1 and added[0] == lib.entries[0]['id'], added
assert lib.entries[0]['method'] == core.METHODS['download'], lib.entries[0]
t = job['times']
assert set(t) == {'acquisition', 'validation', 'processing', 'finalization'}, t
assert t['processing'] >= t['validation'], t
print('boost success updates the same entry: OK, times', core.times_text(t))

# 4) The method follows what actually happened: screen capture asked, direct link used.
lib, events, d = downloader(tmp / 'lib4')
job = d.add('https://example.invalid/watch/2', {'kind': 'record'})
d.q.get()
job.update(_title='Sample video')
job['choice'] = dict(job['choice'])
d._method(job, 'browser-search')
calls = []


def fake_download(job, tmp_, url=None, extra=None, choice=None):
    calls.append(url)
    if 'bad' in url:
        raise RuntimeError('HTTP Error 403: Forbidden')
    assert job['method'] == core.METHODS['browser-link']
    job['done_count'] += 1


d._download = fake_download
ok = d._try_links(job, tmp / 'w4', ['https://cdn.example.invalid/bad.m3u8', 'https://cdn.example.invalid/good.m3u8'],
                  {'duration': 4}, 'https://example.invalid/watch/2')
assert ok and job['method'] == core.METHODS['browser-link'], job.get('method')
methods = [e['job'].get('method') for e in events if e['type'] == 'job']
assert core.METHODS['browser-search'] in methods and methods[-1] == core.METHODS['browser-link'], methods
assert 'screen' not in job['method'].lower().replace('no screen capture needed', ''), job['method']
job2 = d.add('https://example.invalid/watch/3', {'kind': 'record'})
d.q.get()
d._method(job2, 'browser-search')
d._download = lambda *a, **k: (_ for _ in ()).throw(RuntimeError('HTTP Error 403: Forbidden'))
assert not d._try_links(job2, tmp / 'w5', ['https://cdn.example.invalid/bad.m3u8'], {}, 'https://example.invalid/watch/3')
assert job2['method'] == core.METHODS['browser-search'], job2['method']
print('acquisition method reported: OK:', job['method'])

# 5) Pieces of the stream the site never sent are counted and reported before any slow work.
errors = []
yl = applog.YtdlpLog('abcdef0123', errors)
for n in (17, 18):
    yl.debug(f'[download] fragment not found; Skipping fragment {n} ...')
yl.debug('[download]  50.0% of ~ 100.00MiB at 10.00MiB/s')
assert yl.skipped == 2, yl.skipped
lib, events, d = downloader(tmp / 'lib5')
src = clip(tmp / 'lib5' / 'Sample video.mp4')
job = new_job(d, {'kind': 'video'})
job['_ylog'] = yl
d._record(job, {'filepath': str(src), 'title': 'Sample video', 'duration': 4}, None)
assert any('never sent 2 pieces' in n for n in job['_notes']), job.get('_notes')
job = new_job(d, {'kind': 'video'})
d._record(job, {'filepath': str(src), 'title': 'Sample video', 'duration': 60}, None)
assert any('shorter than' in n for n in job['_notes']), job.get('_notes')
print('missing stream pieces and short files noted: OK')

# 6) The decoder crashing part-way: started again past the last good frame, same frames as without a crash.
src = clip(tmp / 'dec.mp4', '640x360', 25, 8)
outs = {}
for kill in ('', '60', '60,60', '60,60,150'):
    os.environ['BASILISK_TEST_KILL_DECODER'] = kill
    dst = tmp / f'dec_{kill or "none"}.mp4'
    st = boost.run(str(src), str(dst), tmp / 'decwork', lambda *a: None, lambda: False, 'test', interp='rife')
    vi = boost.video_info(str(dst))
    assert st['frames_out'] == 480 and abs(vi['duration'] - 8) < 0.05 and abs(vi['fps'] - 60) < 0.01, (kill, st, vi)
    want = len([x for x in kill.split(',') if x])
    assert st['decoder_restarts'] == want, (kill, st)
    outs[kill] = (st, subprocess.run([ff, '-v', 'error', '-i', str(dst), '-map', '0:v', '-f', 'framemd5', '-'],
                                     capture_output=True, text=True, check=True).stdout.splitlines())
os.environ.pop('BASILISK_TEST_KILL_DECODER')
md5 = lambda lines: [x.split(',')[-1] for x in lines if not x.startswith('#')]  # noqa: E731
assert md5(outs['60'][1]) == md5(outs[''][1]), 'a restart changed the picture'
assert outs['60,60'][0]['frames_bridged'] == 25, outs['60,60'][0]
assert [c['frame'] for c in outs['60,60'][0]['decoder_crashes']] in ([60, 60], [61, 61]), outs['60,60'][0]['decoder_crashes']
before = 60 * 60 // 25 - 2                                        # output frames made before the crash point
same = sum(a == b for a, b in zip(md5(outs['60,60'][1])[:before], md5(outs[''][1])[:before]))
assert same >= before - 45, (same, before)   # x264 looks ~40 frames ahead, so frames just before the bridge shift too
same = sum(a == b for a, b in zip(md5(outs['60,60'][1]), md5(outs[''][1])))
assert set(outs[''][0]['time']) >= {'interp', 'decode_wait', 'encode_wait', 'compare'}, outs[''][0]['time']
print('decoder crash recovery: OK, restarted output identical; bridged second differs in', 480 - same, 'frames')

# 7) A decoder that crashes over and over gives up with ffmpeg's own words, and keeps nothing half-made.
os.environ['BASILISK_TEST_KILL_DECODER'] = ','.join(['60'] * 40)
try:
    boost.run(str(src), str(tmp / 'dec_never.mp4'), tmp / 'decwork', lambda *a: None, lambda: False, 'test', interp='rife')
    raise AssertionError('should have given up')
except boost.BoostError as e:
    assert 'ffmpeg stopped while reading the video' in str(e), e
    assert not (tmp / 'dec_never.mp4').exists()
os.environ.pop('BASILISK_TEST_KILL_DECODER')
print('decoder that never recovers: gives up cleanly: OK')

shutil.rmtree(tmp, ignore_errors=True)
print('ACQUISITION TESTS PASSED')
