"""Checks that a download never overwrites a file of the same name without asking, with synthetic data only:
- first download of a name: saved under that name, no question;
- same name again: the window is asked; "rename" saves under the typed name and leaves the old file alone;
- a typed name that is also taken: asked again;
- "keep both" (cancel, or no answer in time): saved as "name (2)";
- "replace": the old file is replaced, as asked;
- an MP3 of a title that has an MP4: no question (another kind of file);
- no window to answer: keeps both at once;
- a screen recording saved under a taken name: asked the same way.
Everything is served from this machine. Run: python tests/test_rename.py"""
import functools, hashlib, http.server, os, subprocess, sys, tempfile, threading, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
core.tools_blocked = lambda: None  # (the Windows helper-program check: this test runs on any system)

ff = core.tool('ffmpeg')
SECS = 3
site = tmp / 'site'
site.mkdir()
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', f'testsrc2=s=320x180:r=25:d={SECS}', '-f', 'lavfi',
                '-i', f'sine=d={SECS}', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-g', '50',
                '-c:a', 'aac', '-shortest', '-f', 'hls', '-hls_time', '2', '-hls_playlist_type', 'vod',
                '-hls_segment_filename', str(site / 'clip_%02d.ts'), str(site / 'clip.m3u8')], check=True)


class Quiet(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(('127.0.0.1', 0), functools.partial(Quiet, directory=str(site)))
threading.Thread(target=srv.serve_forever, daemon=True).start()
LINK = f'http://127.0.0.1:{srv.server_address[1]}/clip.m3u8'

folder = tmp / 'library'
folder.mkdir()
lib = core.Library()
lib.entries.clear()
lib.settings['folder'] = str(folder)
answers = []   # what the stand-in window answers, in order: (action, name) or None for no answer
asked = []


def window(ev):
    """Stands in for the window: answers a name question the way a person would, a moment later."""
    if ev.get('type') != 'name_clash':
        return
    asked.append(ev)
    ans = answers.pop(0) if answers else None
    if ans:
        threading.Timer(0.3, lambda: d.answer_name(ev['id'], *ans)).start()


d = core.Downloader(lib, window, 'test')
d.can_ask = lambda: True


def run_job(url=LINK):
    job = d.add(url, {'kind': 'video', 'height': None})
    end = time.time() + 120
    while job['id'] in d.jobs and time.time() < end:
        time.sleep(0.2)
    assert job['id'] not in d.jobs, 'the job did not finish'
    assert job['status'] != 'error', job.get('error')
    return job


def files():
    return sorted(p.name for p in folder.iterdir() if p.suffix.lower() in core.VIDEO_EXTS | core.AUDIO_EXTS)


def digest(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()


ok = []
# 1) a new name: no question
run_job()
first = files()
assert len(first) == 1 and not asked, (first, asked)
name = first[0]
stem, ext = Path(name).stem, Path(name).suffix
# mark the first file so a replacement can be told apart from it
original = folder / name
with open(original, 'ab') as f:
    f.write(b'\0' * 16)
before = digest(original)
ok.append(f'new name: saved as "{name}" without a question')

# 2) the same name again, renamed in the window
answers[:] = [('rename', 'My copy')]
run_job()
assert len(asked) == 1 and asked[-1]['name'] == stem and asked[-1]['suggest'] == f'{stem} (2)', asked
assert files() == sorted([name, f'My copy{ext}']), files()
assert digest(original) == before, 'the old file was changed'
ok.append('same name again: asked; saved under the typed name, the old file untouched')

# 3) a typed name that is taken too: asked again
answers[:] = [('rename', 'My copy'), ('rename', 'Third one')]
run_job()
assert len(asked) == 3 and asked[-1]['name'] == 'My copy', asked
assert f'Third one{ext}' in files() and digest(original) == before, files()
ok.append('typed name also taken: asked again, then saved under the second name')

# 4) keep both (the question closed with Cancel)
answers[:] = [('keep', '')]
run_job()
assert f'{stem} (2){ext}' in files() and digest(original) == before, files()
ok.append(f'"keep both": saved as "{stem} (2){ext}", the old file untouched')

# 5) no answer in time: keeps both too
d.NAME_WAIT = 2
answers[:] = [None]
run_job()
assert f'{stem} (3){ext}' in files() and digest(original) == before, files()
d.NAME_WAIT = 600
ok.append(f'no answer: saved as "{stem} (3){ext}", nothing overwritten')

# 6) replace, as asked
answers[:] = [('replace', '')]
count = len(files())
run_job()
assert len(files()) == count and digest(original) != before, files()
assert len([e for e in lib.entries if Path(e['path']).name == name]) == 1, [e['path'] for e in lib.entries]
ok.append('"replace": the old file was replaced and the library lists it once')

# 7) the same title as MP3: a different kind of file, so no question
n_asked = len(asked)
video_before = digest(original)
job = d.add(LINK, {'kind': 'audio'})
end = time.time() + 120
while job['id'] in d.jobs and time.time() < end:
    time.sleep(0.2)
assert job['status'] != 'error', job.get('error')
assert len(asked) == n_asked and f'{stem}.mp3' in files(), (asked[n_asked:], files())
assert original.exists() and digest(original) == video_before, 'the MP4 of the same title was changed or deleted'
assert not [p for p in folder.iterdir() if 'b7-audio' in p.name], list(folder.iterdir())
ok.append(f'same title as MP3: saved as "{stem}.mp3" without a question; the MP4 of that title untouched')

# 8) no window to answer (the app running without one): keeps both at once, no waiting
d.can_ask = lambda: False
started = time.time()
run_job()
assert len(asked) == n_asked and f'{stem} (4){ext}' in files() and time.time() - started < 60, files()
assert digest(original) == video_before, 'the old file was changed'
d.can_ask = lambda: True
ok.append(f'no window: saved as "{stem} (4){ext}" at once, nothing overwritten')

# 9) a screen recording saved under a taken name
rec = tmp / 'rec.webm'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=2', '-f', 'lavfi', '-i', 'sine=d=2',
                '-c:v', 'libvpx', '-b:v', '300k', '-c:a', 'libopus', '-shortest', str(rec)], check=True)
(folder / 'Recorded clip.mp4').write_bytes(b'not really a video' * 100)
held = digest(folder / 'Recorded clip.mp4')
answers[:] = [('rename', 'Recorded clip, second')]
job = {'id': 'rec' + '0' * 13, 'url': LINK, 'choice': core.clean_choice({'kind': 'video'}), '_title': 'Recorded clip',
       'done_count': 0, 'title': 'Recorded clip', 'status': 'downloading', 'percent': 0.0, 'busy': False, 'step': 0,
       'steps': 0, 'detail': '', 'error': None}
d._finish_recording(job, {'path': str(rec), 'mime': 'video/webm', 'duration': 2})
assert asked[-1]['name'] == 'Recorded clip', asked[-1]
assert (folder / 'Recorded clip, second.mp4').stat().st_size > 1024
assert digest(folder / 'Recorded clip.mp4') == held, 'the old recording was changed'
ok.append('recording under a taken name: asked; saved under the typed name, the old file untouched')

srv.shutdown()
for line in ok:
    print('ok  ', line)
print('RENAME TESTS PASSED')
