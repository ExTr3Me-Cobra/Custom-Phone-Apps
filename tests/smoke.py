"""Build check, run on Windows by the workflow before packaging.
Checks the bundled tools start, yt-dlp loads, and a thumbnail can be put into an MP4 so Explorer shows it.
With --download it also downloads a short public-domain film end to end."""
import json, os, subprocess, sys, tempfile, time
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import yt_dlp  # noqa: E402

print('yt-dlp', yt_dlp.version.__version__)
for name in ('ffmpeg', 'ffprobe', 'deno'):
    exe = core.tool(name)
    assert exe and Path(exe).is_file(), f'{name} not found in bin/'
    out = subprocess.run([exe, '-version' if name != 'deno' else '--version'], capture_output=True, text=True).stdout
    print(name, out.splitlines()[0])

# thumbnail into an mp4
ff = core.tool('ffmpeg')
mp4 = tmp / 'clip.mp4'
subprocess.run([ff, '-v', 'error', '-f', 'lavfi', '-i', 'testsrc=size=320x180:duration=2', '-f', 'lavfi',
                '-i', 'sine=duration=2', '-c:v', 'libx264', '-c:a', 'aac', '-shortest', str(mp4)], check=True)
from PIL import Image  # noqa: E402
import io  # noqa: E402
buf = io.BytesIO(); Image.new('RGB', (640, 360), (200, 30, 30)).save(buf, 'PNG')
small, full = core.save_thumb(buf.getvalue(), 'test')
assert core.embed_cover(str(mp4), str(full)) is None
streams = core.probe(str(mp4))['streams']
assert sum(1 for s in streams if s.get('disposition', {}).get('attached_pic')) == 1, streams
print('cover embedded OK')

# a browser recording (MediaRecorder WebM) becomes a normal MP4 / MP3 in the library
import applog  # noqa: E402
applog.setup('smoke')
rec = tmp / 'recording.part'
subprocess.run([ff, '-v', 'error', '-f', 'lavfi', '-i', 'testsrc=size=640x360:rate=30:duration=3', '-f', 'lavfi',
                '-i', 'sine=duration=3', '-c:v', 'libvpx', '-c:a', 'libopus', '-shortest', '-f', 'webm', str(rec)], check=True)
rlib = core.Library()
rlib.settings['folder'] = str(tmp / 'rec')
rd = core.Downloader(rlib, lambda e: None)
for q, ext in (('best', '.mp4'), ('audio', '.mp3')):
    job = {'id': q * 8, 'url': 'https://example.com/watch', 'quality': q, 'title': '', 'status': 'downloading',
           'percent': 0, 'detail': '', 'error': None, 'done_count': 0, '_title': 'Test: a "recording"?', '_site': 'example.com'}
    rd._finish_recording(job, {'path': str(rec), 'mime': 'video/webm;codecs=vp8,opus', 'duration': 3})
    e = rlib.entries[0]
    assert e['path'].endswith(ext) and Path(e['path']).is_file(), e
    assert abs(float(core.probe(e['path'])['format']['duration']) - 3) < 0.5
    print('recording saved as', Path(e['path']).name, e['size'], 'bytes')
zip_path = tmp / 'log.zip'
applog.export(str(zip_path), rlib.settings)
import zipfile  # noqa: E402
names = zipfile.ZipFile(zip_path).namelist()
assert 'system-info.txt' in names and any(n.startswith('logs/') for n in names), names
print('log export OK:', names)

if '--download' in sys.argv:
    lib = core.Library()
    lib.settings['folder'] = str(tmp / 'out')
    events = []
    d = core.Downloader(lib, events.append)
    d.add('https://archive.org/details/Popeye_forPresident')
    t = time.time()
    while d.list() and time.time() - t < 300:
        time.sleep(1)
    errs = [e['job']['error'] for e in events if e['type'] == 'job' and e['job']['error']]
    assert not errs, errs
    assert lib.entries and Path(lib.entries[0]['path']).is_file(), 'nothing downloaded'
    print('downloaded', lib.entries[0]['title'], Path(lib.entries[0]['path']).stat().st_size, 'bytes,',
          sum(1 for e in events if e['type'] == 'job' and e['job']['status'] == 'downloading'), 'progress updates')
print('SMOKE TEST PASSED')
