"""Closing the app part-way through a long boost: the job comes back when the app opens again and carries on
after the pieces already saved, instead of starting over. Also: the boost helper stops by itself when the app
is gone (it used to keep the graphics card busy), queued jobs come back, and a job that keeps being cut short
isn't brought back forever. Synthetic clip, the stand-in booster slowed down; no GPU, no network.
Run: python tests/test_resume.py"""
import json, os, signal, subprocess, sys, tempfile, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
tmp = Path(tempfile.mkdtemp())
env = {**os.environ, 'APPDATA': str(tmp / 'appdata'), 'LOCALAPPDATA': str(tmp / 'local'), 'BASILISK_RIFE_FAKE': '1',
       'BASILISK_TEST_PIECE': '30', 'PYTHONPATH': str(ROOT)}
os.environ.update(env)
sys.path.insert(0, str(ROOT))
import core  # noqa: E402
import boost  # noqa: E402

folder = tmp / 'library'
folder.mkdir()
src = folder / 'Clip.mp4'
subprocess.run([core.tool('ffmpeg'), '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=160x96:r=24:d=12', '-f', 'lavfi',
                '-i', 'sine=d=12', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest',
                str(src)], check=True)

# The "app": a library with the clip, and an Edit of it to 60 fps. It is killed outright part-way, as closing
# the window (or a restart) would end it: nothing of its own gets to run.
APP = r'''
import sys, time
import core, applog
applog.setup('test')
core.tools_blocked = lambda: None
lib = core.Library()
lib.entries.clear()
lib.settings['folder'] = sys.argv[1]
if sys.argv[2] == 'start':
    lib.add({'id': 'clip', 'title': 'Clip', 'path': sys.argv[1] + '/Clip.mp4', 'url': '', 'site': '', 'duration': 12})
d = core.Downloader(lib, lambda ev: None, 'test')
d.can_ask = lambda: True
d._setup = lambda job: None
if sys.argv[2] == 'start':
    d.edit(lib.get('clip'), {'kind': 'video', 'height': 96, 'boost': True, 'engine': 'rife'})
    d.add('https://example.invalid/queued-video', {'kind': 'video'}, 'Queued video', None, start=False)
    d._save_queue()          # (a job added without starting isn't noted: this one stands for a queued job)
while True:
    time.sleep(0.2)
    with d.lock:
        busy = [j for j in d.jobs.values() if j['status'] != 'error']
    print('JOBS', [(j['title'], j['status'], j.get('detail')) for j in d.jobs.values()], flush=True)
    if not busy:
        break
'''
app = tmp / 'app_run.py'
app.write_text(APP, 'utf-8')
copy = folder / 'Clip (2).mp4'          # an Edit works on a numbered copy
out = folder / 'Clip (2).b7-boost.mp4'
parts = boost.parts_folder(out)
ok = []


def helpers():   # this test's own boost helpers only
    r = subprocess.run(['pgrep', '-f', 'boost-worker ' + str(tmp)], capture_output=True, text=True)
    return [int(x) for x in r.stdout.split()]


def pieces():
    try:
        return json.loads((parts / 'saved.json').read_text('utf-8'))['pieces']
    except (OSError, ValueError, KeyError):
        return 0


# 1) the first run: killed once a few pieces are saved
env1 = {**env, 'BASILISK_TEST_SLOW_FRAME': '0.02'}
p = subprocess.Popen([sys.executable, str(app), str(folder), 'start'], env=env1, cwd=str(ROOT),
                     stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
import atexit  # noqa: E402
atexit.register(lambda: p.poll() is None and p.kill())   # never leave a test app running
end = time.time() + 120
while pieces() < 4 and time.time() < end and p.poll() is None:
    time.sleep(0.1)
assert pieces() >= 4, f'the boost never got going ({pieces()} pieces)'
assert helpers(), 'no boost helper was running'
os.kill(p.pid, signal.SIGKILL)
p.wait()
had = pieces()
end = time.time() + 15
while helpers() and time.time() < end:
    time.sleep(0.2)
assert not helpers(), 'the boost helper kept running after the app was gone'
assert parts.is_dir() and pieces() >= had, 'the saved pieces went with the app'
ok.append(f'the app was killed after {had} saved pieces: its boost helper stopped by itself, and the pieces stayed')

q = json.loads((tmp / 'appdata' / core.APP / 'queue.json').read_text('utf-8'))['jobs']
assert [r['title'] for r in q] == ['Clip (2)', 'Queued video'], q
assert q[0]['resume'] and q[0]['resume']['stage'] == 'boost', q[0]
ok.append('the unfinished boost and the queued job were both noted')

# 2) the app opens again: the boost carries on after those pieces, and the queued job comes back too
r = subprocess.run([sys.executable, str(app), str(folder), 'again'], env=env, cwd=str(ROOT), capture_output=True,
                   text=True, timeout=300)
assert "('Queued video', 'queued', 'Starting again" in r.stdout, r.stdout[-2000:]
log = '\n'.join(f.read_text('utf-8', 'replace') for f in (tmp / 'local').rglob('*.log'))
log += '\n'.join(f.read_text('utf-8', 'replace') for f in (tmp / 'appdata').rglob('*.log'))
reused = [ln for ln in log.splitlines() if 'carrying on after' in ln]
assert reused, 'the boost started over'
kept = int(reused[-1].split('frames (')[1].split()[0])
assert kept >= had, (kept, had)
info = boost.video_info(str(copy))
assert abs(info['fps'] - 60) < 0.01 and abs(info['duration'] - 12) < 0.2, info
assert abs(boost.video_info(str(src))['fps'] - 24) < 0.01, 'the original was touched'
n = int(subprocess.run([core.tool('ffprobe'), '-v', 'error', '-count_frames', '-select_streams', 'v:0', '-show_entries',
                        'stream=nb_read_frames', '-of', 'csv=p=0', str(copy)], capture_output=True, text=True).stdout.strip())
assert n == 720, n
assert not out.exists() and not parts.exists(), 'leftovers stayed'
ok.append(f'on the next start it carried on ({reused[-1].split("] ")[-1].strip()}); the result is 60 fps, all {n} frames')
q = json.loads((tmp / 'appdata' / core.APP / 'queue.json').read_text('utf-8'))['jobs']
assert q == [], q
ok.append('the queued job came back (and failed on its made-up address, as it should); nothing is left noted')

# 3) a job that keeps being cut short is brought back 3 times, then dropped
(tmp / 'appdata' / core.APP / 'queue.json').write_text(json.dumps({'jobs': [
    {'id': 'x' * 32, 'url': 'https://example.invalid/v', 'choice': {'kind': 'video'}, 'title': 'Loop', 'tries': 3}]}), 'utf-8')
lib2 = core.Library()
d = core.Downloader(lib2, lambda ev: None, 'test')
assert not d.jobs, d.jobs
ok.append('a job already cut short 3 times is not brought back again')

for line in ok:
    print('ok  -', line)
print('ALL OK')
