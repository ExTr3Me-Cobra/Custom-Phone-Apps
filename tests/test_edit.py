"""Checks Edit (a new copy of a video already in the library) and the size / frame rate the library shows,
with synthetic clips made here by ffmpeg. Nothing is downloaded.
- a library entry records the picture size and frame rate; a sound file records neither;
- older entries without them get them measured (measure_all), once;
- Edit with nothing changed: a copy "Title (2)" beside the original, which is left byte for byte as it was;
- Edit again: "(3)"; Edit of the "(2)" copy: the next free number, never "(2) (2)";
- a title like "(1999)" isn't taken for a copy's number;
- Edit to a higher frame rate: the copy is 60 fps, the original is still 24;
- Edit to a bigger picture (the test upscaler): the copy is bigger, the original isn't;
- Edit to audio only: an MP3 copy numbered "(2)", no size or frame rate on its entry;
- the copy keeps the original's thumbnail;
- Edit of a file that has gone: an error with Retry, nothing written.
Run: python tests/test_edit.py"""
import hashlib, os, shutil, subprocess, sys, tempfile, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
os.environ['BASILISK_RIFE_FAKE'] = '1'   # the stand-in booster and upscaler: the real ones need a graphics card
import core  # noqa: E402
import applog  # noqa: E402
import boost  # noqa: E402
applog.setup('test')
core.tools_blocked = lambda: None

ff = core.tool('ffmpeg')
folder = tmp / 'library'
folder.mkdir()


def clip(path, size='320x180', rate=24, secs=2):
    subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', f'testsrc2=s={size}:r={rate}:d={secs}', '-f', 'lavfi',
                    '-i', f'sine=d={secs}', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p',
                    '-c:a', 'aac', '-shortest', str(path)], check=True)
    return path


def digest(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()


lib = core.Library()
lib.entries.clear()
lib.settings['folder'] = str(folder)
events = []
d = core.Downloader(lib, events.append, 'test')
d.can_ask = lambda: True
d._setup = lambda job: None   # the one-time AI downloads: not wanted in a test


def wait(job, ok=True):
    end = time.time() + 180
    while job['id'] in d.jobs and job['status'] != 'error' and time.time() < end:
        time.sleep(0.2)
    if ok:
        assert job['status'] != 'error', job.get('error')
        assert job['id'] not in d.jobs, 'the job did not finish'
    return job


def entry_for(path):
    return next(e for e in lib.entries if os.path.normcase(e['path']) == os.path.normcase(str(path)))


def names():
    return sorted(p.name for p in folder.iterdir() if p.suffix.lower() in core.VIDEO_EXTS | core.AUDIO_EXTS)


# --- the size and frame rate the library shows
src = clip(folder / 'Synthetic clip.mp4')
m = core.media_size(str(src))
assert (m['width'], m['height'], m['fps']) == (320, 180, 24.0), m
song = folder / 'Synthetic song.mp3'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'sine=d=2', '-c:a', 'libmp3lame', str(song)], check=True)
assert core.media_size(str(song)) == {}, 'a sound file has no picture size or frame rate'

# entries saved by an older build have neither: measure_all fills them in, once
lib.add({'id': 'old-video', 'title': 'Synthetic clip', 'url': '', 'path': str(src), 'site': 'example', 'uploader': '',
         'duration': 2, 'added': '2026-01-01 10:00', 'size': src.stat().st_size, 'method': '', 'language': ''})
lib.add({'id': 'old-song', 'title': 'Synthetic song', 'url': '', 'path': str(song), 'site': 'example', 'uploader': '',
         'duration': 2, 'added': '2026-01-01 10:00', 'size': song.stat().st_size, 'method': '', 'language': ''})
lib.add({'id': 'old-gone', 'title': 'Gone clip', 'url': '', 'path': str(folder / 'gone.mp4'), 'site': '', 'uploader': '',
         'duration': 2, 'added': '2026-01-01 10:00', 'size': 1, 'method': '', 'language': ''})
seen = []
lib.measure_all(seen.append)
v = lib.get('old-video')
assert (v['width'], v['height'], v['fps']) == (320, 180, 24.0), v
assert 'height' not in lib.get('old-song') and 'fps' not in lib.get('old-song'), 'a sound file gets no size'
assert 'height' not in lib.get('old-gone'), 'a missing file is left to be measured when it is back'
assert [x['id'] for x in seen] == ['old-video'], seen
seen.clear()
lib.measure_all(seen.append)
assert not seen, 'measured twice'
print('library size and frame rate (and none for sound): OK')

# a thumbnail for the original, which the copies should reuse
pic = core.frame_from_video(str(src), 2)
core.save_thumb(pic, 'old-video')
before = digest(src)

# --- Edit with nothing changed: a plain copy, "(2)"
job = wait(d.edit(lib.get('old-video'), {'kind': 'video', 'height': 180}))
assert names() == ['Synthetic clip (2).mp4', 'Synthetic clip.mp4', 'Synthetic song.mp3'], names()
assert digest(src) == before, 'the original changed'
e2 = entry_for(folder / 'Synthetic clip (2).mp4')
assert e2['title'] == 'Synthetic clip (2)', e2['title']
assert (e2['width'], e2['height'], e2['fps']) == (320, 180, 24.0), e2
assert e2['id'] != 'old-video' and lib.get('old-video'), 'the original entry must stay'
assert lib.thumb_uri(e2['id']), 'the copy has no thumbnail'
assert any(ev.get('type') == 'added' and ev['entry']['id'] == e2['id'] for ev in events)
print('edit, unchanged: a "(2)" copy, original untouched: OK')

# --- again: "(3)"; and an edit of the "(2)" copy is "(4)", not "(2) (2)"
wait(d.edit(lib.get('old-video'), {'kind': 'video', 'height': 180}))
wait(d.edit(e2, {'kind': 'video', 'height': 180}))
assert 'Synthetic clip (3).mp4' in names() and 'Synthetic clip (4).mp4' in names(), names()
assert entry_for(folder / 'Synthetic clip (4).mp4')['title'] == 'Synthetic clip (4)'
assert core.unnumbered('Live show (1999)') == 'Live show (1999)' and core.unnumbered('Clip (12)') == 'Clip'
print('numbering (3), (4), copy of a copy: OK')

# --- a higher frame rate: the copy is 60 fps, the original stays 24
job = wait(d.edit(lib.get('old-video'), {'kind': 'video', 'height': 180, 'boost': True, 'engine': 'rife'}))
p5 = folder / 'Synthetic clip (5).mp4'
assert p5.is_file(), names()
assert abs(boost.video_info(str(p5))['fps'] - 60) < 0.01
assert entry_for(p5)['fps'] == 60.0, entry_for(p5)
assert not any('60fps' in n for n in names()), 'a boosted edit is the "(n)" copy itself, not another file'
assert digest(src) == before and abs(boost.video_info(str(src))['fps'] - 24) < 0.01
print('edit to 60 fps: OK')

# --- a bigger picture (the test upscaler doubles it): the copy is bigger, the original isn't
job = wait(d.edit(lib.get('old-video'), {'kind': 'video', 'height': 180, 'upscale': 'live', 'upscale_to': 1080}))
p6 = folder / 'Synthetic clip (6).mp4'
i6 = boost.video_info(str(p6))
assert i6['height'] > 180 and i6['width'] > 320, i6
assert entry_for(p6)['height'] == i6['height'], entry_for(p6)
assert digest(src) == before
print('edit to a bigger picture: OK', f'{i6["width"]}x{i6["height"]}')

# --- audio only: an MP3, numbered too, with no size or frame rate on its entry
job = wait(d.edit(lib.get('old-video'), {'kind': 'audio'}))
mp3 = folder / 'Synthetic clip (2).mp3'
assert mp3.is_file(), names()
ea = entry_for(mp3)
assert ea['title'] == 'Synthetic clip (2)' and 'fps' not in ea and 'height' not in ea, ea
assert digest(src) == before
print('edit to audio only: OK')

# --- the file has gone: an error with Retry, and nothing new in the folder
had = names()
gone = dict(lib.get('old-gone'))
job = wait(d.edit(gone, {'kind': 'video', 'height': 180}), ok=False)
assert job['status'] == 'error' and job['retry'] and 'moved, renamed or deleted' in job['error'], job.get('error')
assert names() == had, names()
d.cancel(job['id'])
print('edit of a missing file: OK')

# --- the window's side: edit_info offers the size it is now, bigger sizes and audio
sys.modules.setdefault('webview', type(sys)('webview'))
import app  # noqa: E402
api = app.Api.__new__(app.Api)
api._lib, api._dl, api._window = lib, d, None
info = api.edit_info('old-video')
assert info['kind'] == 'video' and info['edit'] == 'old-video', info
assert [o['id'] for o in info['options']] == ['same', 'audio'], info['options']
assert info['options'][0]['height'] == 180 and info['options'][0]['fps_text'] == '24 fps' and info['options'][0]['boost']
assert 'prefs' in info and 'tools' in info
assert api.edit_info('old-song')['kind'] == 'error' and api.edit_info('old-gone')['kind'] == 'error'
assert api.edit_info('no-such-id')['kind'] == 'error'
jid = api.edit('old-video', {'kind': 'video', 'height': 180})
assert jid and wait(d.jobs.get(jid) or {'id': jid, 'status': 'done'})
assert 'Synthetic clip (7).mp4' in names(), names()
print('edit_info / edit from the window: OK')

shutil.rmtree(tmp, ignore_errors=True)
print('EDIT TESTS PASSED')
