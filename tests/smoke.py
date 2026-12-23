"""Build check, run on Windows by the workflow before packaging.
Checks the bundled tools start, yt-dlp loads, and a thumbnail can be put into an MP4 so Explorer shows it.
With --download it also downloads a short public-domain film end to end."""
import json, os, shutil, subprocess, sys, tempfile, time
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
import boost  # noqa: E402


def full_probe(path):
    r = subprocess.run([core.tool('ffprobe'), '-v', 'error', '-show_format', '-show_streams', '-of', 'json', path],
                       capture_output=True, text=True, encoding='utf-8')
    return json.loads(r.stdout)


def tags_of(path):
    return {k.lower(): v for k, v in (full_probe(path)['format'].get('tags') or {}).items()
            if k not in ('major_brand', 'minor_version', 'compatible_brands')}


def wait(d, events, limit=600):
    t = time.time()
    while d.list() and time.time() - t < limit:
        if any(j['status'] == 'error' for j in d.list()):
            break
        time.sleep(0.2)
    errs = [e['job']['error'] for e in events if e['type'] == 'job' and e['job']['error']]
    assert not errs, errs
    assert not d.list(), 'still running: ' + json.dumps(d.list())


def check_progress(events, label):
    """Bars only ever fill within a step, steps only go forwards, and every update has its sentence."""
    lasts, lsteps = {}, {}
    steps = set()
    for e in events:
        if e['type'] != 'job' or e['job']['status'] != 'downloading':
            continue
        j = e['job']
        last, last_steps = lasts.get(j['id'], (0, -1.0)), lsteps.get(j['id'])
        assert j['detail'].endswith('.') and len(j['detail']) < 200, j['detail']
        assert 1 <= j['step'] <= j['steps'], j
        assert 0 <= j['percent'] <= 100, j
        cur = (j['step'], j['percent'])
        if not j['busy']:
            assert cur[0] > last[0] or cur[0] == last[0] and cur[1] >= last[1] - 0.05 or j['steps'] != last_steps, (label, last, cur, j['detail'])
            lasts[j['id']] = cur
        lsteps[j['id']] = j['steps']
        steps.add(j['detail'].split(':')[0][:40])
    print(label, 'progress OK,', sum(1 for e in events if e['type'] == 'job'), 'updates:', sorted(steps))


# the picker's choices and the format rules
info = {'duration': 100, 'formats': [
    {'format_id': 'a', 'vcodec': 'none', 'acodec': 'mp4a', 'abr': 128, 'tbr': 128, 'ext': 'm4a'},
    {'format_id': '1', 'vcodec': 'avc1', 'acodec': 'none', 'height': 1080, 'width': 1920, 'fps': 30, 'tbr': 4000, 'ext': 'mp4'},
    {'format_id': '2', 'vcodec': 'vp9', 'acodec': 'none', 'height': 1080, 'width': 1920, 'fps': 59.94, 'tbr': 6000, 'ext': 'webm'},
    {'format_id': '3', 'vcodec': 'vp9.2', 'acodec': 'none', 'height': 2160, 'width': 3840, 'fps': 60, 'tbr': 20000, 'ext': 'webm', 'dynamic_range': 'HDR10'},
    {'format_id': '4', 'vcodec': 'avc1', 'acodec': 'mp4a', 'height': 360, 'width': 640, 'fps': 24, 'tbr': 700, 'ext': 'mp4'},
    {'format_id': 'sb', 'vcodec': 'none', 'acodec': 'none', 'ext': 'mhtml'},
]}
opts = core.describe_formats(info)
got = [(o['label'], o['fps'], o['boost'], o['hdr'], o['two']) for o in opts]
assert got == [('4K (2160p)', 60, False, True, True), ('1080p', 60, False, False, True), ('1080p', 30, True, False, True),
               ('360p', 24, True, False, False), ('Audio only (MP3)', None, False, False, False)], got
assert all(o['size'] for o in opts), opts
c = core.clean_choice({'kind': 'video', 'height': '1080', 'fps': 30, 'boost': 1, 'subs': [{'code': 'en'}, 'junk'], 'x': 1})
assert c == {'kind': 'video', 'height': 1080, 'fps': 30, 'boost': True, 'subs': [{'code': 'en', 'auto': False}],
             'engine': 'rife', 'upscale': None, 'upscale_to': 0, 'whisper': None, 'vocals': False, 'two': False, 'label': ''}, c
assert core.clean_choice(None)['kind'] == 'video' and core.clean_choice({'kind': 'audio', 'boost': True})['boost'] is False
fo = core.format_options(c)
assert fo['format_sort'][0] == 'hdr:sdr' and '[height=1080]' in fo['format'], fo
ydl = yt_dlp.YoutubeDL({'quiet': True, **fo})
sel = ydl.build_format_selector(fo['format'])
print('picker choices OK:', [f'{o["label"]} {o["fps_text"]}'.strip() for o in opts], '| format:', fo['format'])

# one video only: a playlist or channel is refused, a page that merely wraps one video is fine
class FakeYdl:
    def extract_info(self, url, download=False, ie_key=None):
        return {'id': 'x', 'title': 'from ' + url, 'formats': [{}]}


two = [{'_type': 'url', 'url': 'https://example.com/1'}, {'_type': 'url', 'url': 'https://example.com/2'}]
try:
    core.Inspector._single(FakeYdl(), {'_type': 'playlist', 'extractor_key': 'YoutubeTab', 'entries': iter(two)})
    raise AssertionError('a playlist was accepted')
except core.PlaylistLink:
    pass
one = core.Inspector._single(FakeYdl(), {'_type': 'playlist', 'extractor_key': 'Generic', 'entries': iter(two)})
assert one['title'] == 'from https://example.com/1', one
try:  # only the first entry is ever fetched, so the list's own count has to give it away
    core.Inspector._single(FakeYdl(), {'_type': 'playlist', 'extractor_key': 'YoutubeTab', 'entries': iter(two[:1]), 'playlist_count': 40})
    raise AssertionError('a playlist was accepted')
except core.PlaylistLink:
    pass
one = core.Inspector._single(FakeYdl(), {'_type': 'playlist', 'extractor_key': 'YoutubeTab', 'entries': iter(two[:1])})
assert one['title'] == 'from https://example.com/1', one
for raw, want in (('ERROR: [youtube] abc: Sign in to confirm you’re not a bot. Use --cookies-from-browser or --cookies', 'proof that a person'),
                  ('ERROR: [vimeo] 1: This video is private. Use --cookies to log in', 'signed in'),
                  ('ERROR: Unsupported URL: https://example.com', 'isn\'t supported')):
    nice = core.nice_error(raw)
    assert want in nice and '--cookies' not in nice and 'github' not in nice, nice
print('playlist refusal and error wording OK')

# cleaning the tags keeps chapter names, track languages and (with no new picture) the cover already there
chap = tmp / 'chapters.mp4'
meta = tmp / 'meta.txt'
meta.write_text(';FFMETADATA1\n[CHAPTER]\nTIMEBASE=1/1000\nSTART=0\nEND=1000\ntitle=Intro\n'
                '[CHAPTER]\nTIMEBASE=1/1000\nSTART=1000\nEND=2000\ntitle=Part Two\n', 'utf-8')
subprocess.run([ff, '-v', 'error', '-i', str(mp4), '-i', str(meta), '-map', '0', '-map_metadata', '1', '-c', 'copy',
                '-metadata:s:a:0', 'language=fra', '-metadata', 'comment=https://example.com/x', str(chap)], check=True)
before = [(x['codec_type'], x.get('tags')) for x in full_probe(str(chap))['streams']]
assert core.tidy(str(chap), {'title': 'Chapters'}) is None
r = subprocess.run([core.tool('ffprobe'), '-v', 'error', '-show_chapters', '-show_streams', '-show_format', '-of', 'json', str(chap)],
                   capture_output=True, text=True, encoding='utf-8')
doc = json.loads(r.stdout)
assert [c['tags']['title'] for c in doc['chapters']] == ['Intro', 'Part Two'], doc['chapters']
assert any(x.get('disposition', {}).get('attached_pic') for x in doc['streams']), 'the cover was dropped'
assert [x['tags'].get('language') for x in doc['streams'] if x['codec_type'] == 'audio'] in (['fra'], ['fre']), \
    (before, [(x['codec_type'], x.get('tags')) for x in doc['streams']])
assert 'comment' not in {k.lower() for k in doc['format']['tags']} and doc['format']['tags']['title'] == 'Chapters'
print('tags: chapters, languages and cover kept; link removed')

rec = tmp / 'recording.part'
subprocess.run([ff, '-v', 'error', '-f', 'lavfi', '-i', 'testsrc=size=640x360:rate=30:duration=3', '-f', 'lavfi',
                '-i', 'sine=duration=3', '-c:v', 'libvpx', '-c:a', 'libopus', '-shortest', '-f', 'webm', str(rec)], check=True)
vtt = tmp / 'en.vtt'
vtt.write_text('WEBVTT\n\n00:00.500 --> 00:02.000\nHello there\n', 'utf-8')
rlib = core.Library()
rlib.settings['folder'] = str(tmp / 'rec')
revents = []
rd = core.Downloader(rlib, revents.append, 'smoke')
for kind, ext in (('record', '.mp4'), ('audio', '.mp3')):
    job = rd.add('https://example.com/watch', {'kind': kind})
    rd.q.get()  # this test drives the job by hand
    job.update(_title='Test: a "recording"?', _site='example.com', _subs=[(str(vtt), 'en', 'English')] if kind == 'record' else [])
    rd._plan(job, ['open', 'record', 'save', 'finish'])
    rd._finish_recording(job, {'path': str(rec), 'mime': 'video/webm;codecs=vp8,opus', 'duration': 3})
    e = rlib.entries[0]
    assert e['path'].endswith(ext) and Path(e['path']).is_file(), e
    assert abs(float(core.probe(e['path'])['format']['duration']) - 3) < 0.5
    t = tags_of(e['path'])
    assert t.get('title') == 'Test: a "recording"?' and 'encoder' not in t, t
    streams = full_probe(e['path'])['streams']
    if kind == 'record':
        subs = [s for s in streams if s['codec_type'] == 'subtitle']
        assert len(subs) == 1 and subs[0]['tags']['language'] == 'eng', streams
        assert any(s.get('disposition', {}).get('attached_pic') for s in streams), 'no cover picture'
        blob = Path(e['path']).read_bytes()
        assert b'x264 - core' not in blob and b'Lavf' not in blob, 'encoder fingerprints left in the file'
    print('recording saved as', Path(e['path']).name, e['size'], 'bytes, tags', sorted(t))
check_progress(revents, 'recording')

# the FPS Booster's whole pipeline; the stand-in engine here, the real RIFE engine in app.py --selftest
os.environ['BASILISK_RIFE_FAKE'] = '1'
twos = tmp / 'twos.mp4'
subprocess.run([ff, '-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=size=320x180:rate=12:duration=2', '-f', 'lavfi',
                '-i', 'smptebars=size=320x180:rate=12:duration=2', '-f', 'lavfi', '-i', 'sine=duration=4',
                '-filter_complex', '[0:v][1:v]concat=n=2:v=1[c];[c]fps=24[v]', '-map', '[v]', '-map', '2:a',
                '-c:v', 'libx264', '-crf', '12', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', str(twos)], check=True)
said = []
stats = boost.run(str(twos), str(tmp / 'twos60.mp4'), tmp / 'boostwork', lambda pct, text: said.append((pct, text)), lambda: False, 'smoke')
vi = boost.video_info(str(tmp / 'twos60.mp4'))
assert stats and stats['frames_out'] == 240 and stats['cuts'] == 1 and stats['repeats'] > 30, stats
assert abs(vi['fps'] - 60) < 0.01 and abs(vi['duration'] - 4) < 0.1, vi
assert any(s['codec_type'] == 'audio' for s in core.probe(str(tmp / 'twos60.mp4'))['streams'])
pcts = [p for p, _ in said if p is not None]
assert pcts == sorted(pcts) and pcts[-1] <= 100, pcts
assert boost.run(str(tmp / 'twos60.mp4'), str(tmp / 'again.mp4'), tmp / 'boostwork', lambda *a: None, lambda: False) is None
print('FPS Booster pipeline OK:', {k: stats[k] for k in ('frames_in', 'frames_out', 'drawn', 'repeats', 'cuts')}, '|', said[-1][1])

# a download replaced by its boosted version; a recording keeps the original and gains a (60fps) copy
blib = core.Library()
blib.settings['folder'] = str(tmp / 'boosted')
(tmp / 'boosted').mkdir()
bevents = []
bd = core.Downloader(blib, bevents.append, 'smoke')
for recorded in (False, True):
    f = tmp / 'boosted' / ('rec.mp4' if recorded else 'dl.mp4')
    shutil.copy(twos, f)
    job = bd.add('https://example.com/b', {'kind': 'record' if recorded else 'video', 'boost': True})
    bd.q.get()
    job.update(_title='Boost me', _recorded=recorded)
    bd._plan(job, ['download', 'boost', 'finish'])
    bd._record(job, {'filepath': str(f), 'title': 'Boost me', 'duration': 4}, None)
    assert not job.get('_notes'), job.get('_notes')
    names = sorted(p.name for p in (tmp / 'boosted').iterdir())
    if recorded:
        assert names == ['dl.mp4', 'rec (60fps).mp4', 'rec.mp4'], names
        assert abs(boost.video_info(str(f))['fps'] - 24) < 0.01
        assert abs(boost.video_info(str(f.with_name('rec (60fps).mp4')))['fps'] - 60) < 0.01
        assert blib.entries[0]['title'] == 'Boost me (60fps)', blib.entries[0]
    else:
        assert names == ['dl.mp4'], names
        assert abs(boost.video_info(str(f))['fps'] - 60) < 0.01
        assert tags_of(str(f)).get('title') == 'Boost me'
check_progress(bevents, 'booster')
# a WebM can't hold the smooth H.264 video: its boosted version becomes an MKV and the WebM goes
wf = tmp / 'boosted' / 'clip.webm'
subprocess.run([ff, '-v', 'error', '-i', str(twos), '-c:v', 'libvpx', '-b:v', '1M', '-c:a', 'libopus', str(wf)], check=True)
job = bd.add('https://example.com/w', {'kind': 'video', 'boost': True})
bd.q.get()
job.update(_title='Web M')
bd._plan(job, ['download', 'boost', 'finish'])
bd._record(job, {'filepath': str(wf), 'title': 'Web M', 'duration': 4}, None)
assert not job.get('_notes'), job.get('_notes')
assert not wf.exists() and blib.entries[0]['path'].endswith('clip.mkv'), blib.entries[0]
assert abs(boost.video_info(blib.entries[0]['path'])['fps'] - 60) < 0.01
# cancelling during the booster keeps the finished download, un-boosted, in the library
cf = tmp / 'boosted' / 'cancel.mp4'
shutil.copy(twos, cf)
job = bd.add('https://example.com/c', {'kind': 'video', 'boost': True})
bd.q.get()
job.update(_title='Cancel me', cancel=True)
bd._plan(job, ['download', 'boost', 'finish'])
try:
    bd._record(job, {'filepath': str(cf), 'title': 'Cancel me', 'duration': 4}, None)
    raise AssertionError('the cancel was lost')
except core.Cancelled:
    pass
assert cf.is_file() and blib.entries[0]['title'] == 'Cancel me' and abs(boost.video_info(str(cf))['fps'] - 24) < 0.01
assert not list((tmp / 'boosted').glob('*b7-*')), list((tmp / 'boosted').iterdir())
print('booster: WebM to MKV and cancel-keeps-the-file OK')

import packs  # noqa: E402
import whisper  # noqa: E402
packs_name = packs.upscale_model
# the encoder dying half-way through a piece: it's restarted, that piece is saved again, nothing is lost
os.environ.update(BASILISK_TEST_PIECE='50', BASILISK_TEST_KILL_ENCODER='2')
plain = boost.run(str(twos), str(tmp / 'plain.mp4'), tmp / 'k0', lambda *a: None, lambda: False, 'smoke', interp='rife')
os.environ.pop('BASILISK_TEST_KILL_ENCODER')
os.environ.pop('BASILISK_TEST_PIECE')
whole = boost.run(str(twos), str(tmp / 'whole.mp4'), tmp / 'k1', lambda *a: None, lambda: False, 'smoke', interp='rife')
assert plain['encoder_restarts'] == 1 and plain['pieces'] == 5 and whole['pieces'] == 1 and whole['encoder_restarts'] == 0, (plain, whole)
def stamps(f):
    out = subprocess.run([core.tool('ffprobe'), '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'packet=pts_time',
                          '-of', 'csv=p=0', str(f)], capture_output=True, text=True, check=True).stdout.split()
    return sorted(float(x) for x in out if x not in ('N/A', ''))
ta, tb = stamps(tmp / 'plain.mp4'), stamps(tmp / 'whole.mp4')
assert len(ta) == len(tb) == 240 and max(abs(x - y) for x, y in zip(ta, tb)) < 0.0005, (len(ta), len(tb), [(x, y) for x, y in zip(ta, tb) if abs(x - y) >= 0.0005][:5])
r = subprocess.run([ff, '-v', 'error', '-i', str(tmp / 'plain.mp4'), '-i', str(tmp / 'whole.mp4'), '-filter_complex', 'psnr=stats_file=-', '-f', 'null', '-'],
                   capture_output=True, text=True)
worst = min(float(x.split('psnr_avg:')[1].split()[0].replace('inf', '99')) for x in r.stdout.splitlines() if 'psnr_avg:' in x)
assert worst > 38 and r.stdout.count('psnr_avg:') == 240, (worst, r.stderr)
assert not list(tmp.glob('*.b7-parts')), list(tmp.glob('*.b7-parts'))
print('encoder killed mid-video: restarted, 5 pieces joined, same frames and timing as one piece (worst frame', worst, 'dB)')

# the Anime Upscaler on its own, and together with a booster, in one pass (stand-in engines)
up = boost.run(str(twos), str(tmp / 'twos2x.mp4'), tmp / 'upwork', lambda *a: None, lambda: False, 'smoke', interp=None, upscale='anime', target=360)
vi = boost.video_info(str(tmp / 'twos2x.mp4'))
assert up and (vi['width'], vi['height']) == (640, 360) and abs(vi['fps'] - 24) < 0.01 and abs(vi['duration'] - 4) < 0.1, (up, vi)
assert up['frames_out'] == 96 and up['drawn'] == 0 and up['enlarged'] < 60, up     # held drawings are enlarged once
said = []
both = boost.run(str(twos), str(tmp / 'twos2x60.mp4'), tmp / 'upwork', lambda pct, text: said.append(text), lambda: False, 'smoke',
                 interp='rife', upscale='live', target=500)
vi = boost.video_info(str(tmp / 'twos2x60.mp4'))
assert both and (vi['width'], vi['height']) == (888, 500) and abs(vi['fps'] - 60) < 0.01, (both, vi)   # two passes (4x), then fitted
assert both['frames_out'] == 240 and both['enlarged'] < 240, both
assert any('Boosting 24 to 60 fps with RIFE and upscaling to 500p with 2xLiveActionV1: frame' in x for x in said), said[-2:]
assert boost.plan({'fps': 60, 'height': 2160}, 'rife', 'anime') == (None, None)
assert boost.plan({'fps': 60, 'height': 1080}, None, 'live', 1440) == (None, 'live') and boost.plan({'fps': 60, 'height': 1440}, None, 'live', 1440) == (None, None)
assert core.clean_choice({'upscale': 'live', 'upscale_to': 1080})['upscale_to'] == 1080 and core.clean_choice({'upscale': 'cugan'})['upscale'] is None
assert boost.upscale_size(1920, 1080, 1440) == (2, 2560, 1440) and boost.upscale_size(1280, 720, 2160) == (4, 3840, 2160)
assert boost.upscale_size(1920, 1080, 2160) == (2, 3840, 2160) and boost.upscale_size(854, 480, 2160) == (4, 3416, 1920)
assert boost.plan({'fps': 24, 'height': 1080}, 'fortuna', 'anime') == ('fortuna', 'anime')
assert boost.upscale_size(1280, 720, 1080) == (2, 1920, 1080) and packs_name('anime', 480).endswith('SD_V1beta34_Compact.pth') and packs_name('anime', 1080).endswith('HD_V3_Compact.pth') and packs_name('live', 1080).endswith('2xLiveActionV1_SPAN.pth')
print('Anime Upscaler pipeline OK:', {k: up[k] for k in ('frames_out', 'enlarged', 'repeats')}, '|', said[-2])

# a site that lists each size twice, once without its frame rate, gets one row per size
dup = core.describe_formats({'duration': 100, 'formats': [
    {'format_id': 'hls-1080', 'height': 1080, 'width': 1920, 'fps': 30, 'vcodec': 'avc1', 'acodec': 'mp4a', 'tbr': 3000, 'ext': 'mp4'},
    {'format_id': '1080p', 'height': 1080, 'width': 1920, 'vcodec': 'avc1', 'acodec': 'mp4a', 'tbr': 3100, 'ext': 'mp4'},
    {'format_id': 'hls-720', 'height': 720, 'width': 1280, 'fps': 30, 'vcodec': 'avc1', 'acodec': 'mp4a', 'tbr': 1500, 'ext': 'mp4'},
    {'format_id': '720p', 'height': 720, 'width': 1280, 'vcodec': 'avc1', 'acodec': 'mp4a', 'ext': 'mp4'},
    {'format_id': '240p', 'height': 240, 'width': 426, 'vcodec': 'avc1', 'acodec': 'mp4a', 'ext': 'mp4'}]})
assert [(o['label'], o['fps_text']) for o in dup] == [('1080p', '30 fps'), ('720p', '30 fps'), ('240p', ''), ('Audio only (MP3)', '')], dup
assert all(o['size'] for o in dup[:2]), dup

# the picker's choice is cleaned: unknown engines and tools on audio are dropped
c = core.clean_choice({'kind': 'video', 'boost': True, 'engine': 'fortuna', 'upscale': 'anime', 'upscale_to': '1440', 'whisper': 'english', 'vocals': 1})
assert c['upscale_to'] == 1440 and core.clean_choice({'upscale': 'live', 'upscale_to': 99})['upscale_to'] == 2160 and core.clean_choice({'upscale_to': 1440})['upscale_to'] == 0
assert (c['engine'], c['upscale'], c['whisper'], c['vocals']) == ('fortuna', 'anime', 'english', True), c
c = core.clean_choice({'kind': 'audio', 'boost': True, 'engine': 'x', 'upscale': 'zzz', 'whisper': 'same', 'vocals': True})
assert (c['boost'], c['engine'], c['upscale'], c['whisper'], c['vocals']) == (False, 'rife', None, None, True), c

# a whole job with every extra ticked: one-time downloads, Fortuna, upscaler, Whisper, split vocals.
# The engines are stand-ins here (the real ones run in app.py --selftest); this checks the plumbing,
# the step order, the file names and that failures fall back instead of losing the video.
ready = set()
packs.have = lambda n: n in ready
packs.missing_bytes = lambda names: sum(100 for n in names if n not in ready)
def fake_ensure(n, report, cancelled):
    report(50.0, f'One-time download of {n}: half way.')
    if n == 'whisper-cuda':
        raise packs.PackError('no NVIDIA engine here')
    ready.add(n)
packs.ensure = fake_ensure
whisper.needed = lambda mode: ['whisper-large', 'whisper-cuda']
def fake_whisper(src, mode, wtmp, report, cancelled):
    wtmp.mkdir(parents=True, exist_ok=True)
    (wtmp / 'subs.srt').write_text('1\n00:00:00,500 --> 00:00:02,000\nHello there.\n', 'utf-8')
    report(60.0, 'Whisper subtitles: translating the speech into English on the processor.')
    return {'file': str(wtmp / 'subs.srt'), 'lang': 'en', 'name': 'English (Whisper translation)', 'device': 'test', 'cues': 1}
whisper.make = fake_whisper
def fake_tool(script, cfg, ttmp, on_progress, cancelled, idle=900):
    assert script == 'vocals.py' and Path(cfg['src']).is_file(), cfg
    ttmp.mkdir(parents=True, exist_ok=True)
    for k, freq in (('vocals', 440), ('instrumental', 220)):
        subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', f'sine=frequency={freq}:duration=4', '-ac', '2', cfg[k]], check=True)
    on_progress({'stage': 'split', 'done': 1, 'total': 2, 'device': 'test'})
    return {'ok': True, 'device': 'test', 'seconds': 4.0}
packs.run_tool = fake_tool
alib = core.Library()
alib.settings['folder'] = str(tmp / 'ai')
(tmp / 'ai').mkdir()
aevents = []
ad = core.Downloader(alib, aevents.append, 'smoke')
af = tmp / 'ai' / 'Everything.mp4'
shutil.copy(twos, af)
job = ad.add('https://example.com/a', {'kind': 'video', 'boost': True, 'engine': 'fortuna', 'upscale': 'anime',
                                      'whisper': 'english', 'vocals': True})
ad.q.get()
job.update(_title='Everything')
job['choice'] = dict(job['choice'])
ad._plan(job, ['setup'])
ad._setup(job)
assert ready == {'torch', 'fortuna', 'vocals', 'whisper-large', 'up-anime'}, ready
assert job['choice']['whisper'] == 'english' and not job.get('_notes'), job      # the NVIDIA engine failing isn't fatal
ad._plan(job, ['download', 'finish', *ad._extras(job['choice'])])
ad._step(job, 'download', 'Downloading.', 100.0)
packs.python = lambda: sys.executable
ad._record(job, {'filepath': str(af), 'title': 'Everything', 'duration': 4}, None)
names = sorted(x.name for x in (tmp / 'ai').iterdir())
assert names == ['Everything (instrumental).mp3', 'Everything (vocals).mp3', 'Everything.mp4', 'Everything.srt'], names   # the subtitles also sit next to the video
vi = boost.video_info(str(af))
assert (vi['width'], vi['height']) == (1280, 720) and abs(vi['fps'] - 60) < 0.01, vi   # 180p can only reach 4x
streams = full_probe(str(af))['streams']
subs = [x for x in streams if x['codec_type'] == 'subtitle']
assert len(subs) == 1 and subs[0]['tags']['language'] == 'eng', subs
titles = sorted(e['title'] for e in alib.entries if e['title'].startswith('Everything'))
assert titles == ['Everything', 'Everything (instrumental)', 'Everything (vocals)'], titles
# (the stand-in Fortuna server can't start under this Python, so the job fell back to RIFE and said so)
assert any('RIFE was used instead' in n for n in job.get('_notes', [])), job.get('_notes')
seen = [j['job']['step'] for j in aevents if j['type'] == 'job' and j['job']['status'] == 'downloading']
assert seen == sorted(seen) and max(seen) == 6 and aevents[-1]['type'] == 'added', (seen[-5:], job['_plan'])
check_progress(aevents, 'all extras')
print('all extras together OK:', names, '| steps', job['_plan'], '| notes', job.get('_notes'))

assert packs.everything() == ['torch', 'up-live', 'up-anime', 'fortuna', 'vocals', 'whisper-large', 'whisper-cuda'], packs.everything()
# a recording keeps the original and its copy is named for what was done
rf = tmp / 'ai' / 'rec.mp4'
shutil.copy(twos, rf)
job = ad.add('https://example.com/r', {'kind': 'record', 'boost': True, 'upscale': 'live'})
ad.q.get()
job.update(_title='Rec', _recorded=True)
ad._plan(job, ['open', 'record', 'save', 'finish', *ad._extras(job['choice'])])
ad._record(job, {'filepath': str(rf), 'title': 'Rec', 'duration': 4}, None)
assert (tmp / 'ai' / 'rec (720p 60fps).mp4').is_file() and abs(boost.video_info(str(rf))['fps'] - 24) < 0.01
assert {e['title'] for e in alib.entries} >= {'Rec', 'Rec (720p 60fps)'}, [e['title'] for e in alib.entries]
print('recording + upscaler copy naming OK')

# what the hidden window's fetches are taken for
import recorder  # noqa: E402
for u, c, k in (('https://a/x.m3u8?t=1', '', 'hls'), ('https://a/play/abc', 'application/vnd.apple.mpegurl', 'hls'),
                ('https://a/m', 'application/dash+xml', 'dash'), ('https://a/seg-12.ts', 'video/mp2t', None),
                ('https://a/v.mp4', 'video/mp4', 'file'), ('https://a/stream', 'video/webm', 'file'),
                ('https://a/chunk_3.m4s', 'video/mp4', None), ('https://a/x.js', 'text/javascript', None)):
    assert recorder.media_kind(u, c) == k, (u, c, recorder.media_kind(u, c))

# the usage meter never raises and gives sane numbers
import usage  # noqa: E402
m = usage.Meter()
m.read(); time.sleep(0.6); u = m.read()
assert set(u) == {'cpu', 'ram', 'gpu'} and (u['cpu'] is None or 0 <= u['cpu'] <= 100), u
print('usage meter:', u)
del os.environ['BASILISK_RIFE_FAKE']

zip_path = tmp / 'log.zip'
applog.export(str(zip_path), rlib.settings)
import zipfile  # noqa: E402
names = zipfile.ZipFile(zip_path).namelist()
assert 'system-info.txt' in names and any(n.startswith('logs/') for n in names), names
print('log export OK:', names)

if '--download' in sys.argv:
    URL = 'https://archive.org/details/Popeye_forPresident'
    lib = core.Library()
    lib.settings['folder'] = str(tmp / 'out')
    events = []
    d = core.Downloader(lib, events.append, 'smoke')
    look = d.inspector.look(URL)
    assert look['kind'] == 'video' and look['options'] and look['options'][-1]['kind'] == 'audio', look
    print('picker saw:', look['title'], [f'{o["label"]} {o["fps_text"]}'.strip() for o in look['options']])
    small = [o for o in look['options'] if o['kind'] == 'video'][-1]
    d.add(URL, {**small, 'boost': False}, look['title'], look.get('thumb'))
    wait(d, events)
    assert lib.entries and Path(lib.entries[0]['path']).is_file(), 'nothing downloaded'
    e = lib.entries[0]
    t = tags_of(e['path'])
    assert t.get('title') and 'encoder' not in t and not any('http' in str(v) for v in t.values()), t
    assert e['path'].endswith('.mp4'), e
    check_progress(events, 'download')
    print('downloaded', e['title'], Path(e['path']).stat().st_size, 'bytes, tags', sorted(t))
    # the same link again without the picker's cached details, as audio
    events.clear()
    d.add(URL, {'kind': 'audio'})
    wait(d, events)
    e = lib.entries[0]
    assert e['path'].endswith('.mp3') and Path(e['path']).is_file(), e
    t = tags_of(e['path'])
    assert t.get('title') and 'encoder' not in t, t
    check_progress(events, 'audio')
    print('downloaded', Path(e['path']).name, Path(e['path']).stat().st_size, 'bytes, tags', sorted(t))
# nothing secret reaches the log, and a download never carries a page's full address to another site
import applog as _al
import core as _core
_line = _al.scrub("params {'http_headers': {'Referer': 'https://p.example/embed?e=1', 'Cookie': 'sid=abc123; x=1', "
                  "'Authorization': 'Bearer aaa.bbb'}} https://cdn.example/v/master.m3u8?token=abcDEF123&expires=1700000000&id=42")
assert 'abc123' not in _line and 'aaa.bbb' not in _line and 'abcDEF123' not in _line and '1700000000' not in _line, _line
assert 'id=42' in _line and 'master.m3u8' in _line, _line
assert _al.scrub('https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30').endswith('v=dQw4w9WgXcQ&t=30')
assert _core.SAFE_HEADERS == ('Referer', 'Origin', 'User-Agent', 'Cookie')
assert _core.referer_for('https://cdn.example/a.m3u8', 'https://site.example/watch/1?session=abc') == 'https://site.example/'
assert _core.referer_for('https://site.example/a.m3u8', 'https://site.example/watch/1?session=abc') == 'https://site.example/watch/1'
assert _core.referer_for('https://x.example/a', 'about:blank') == ''
print('log scrubbing and header trimming OK')
# ---- working out which of the things a page fetched is the video (detect.py)
import detect as _d
for _u, _c, _dest, _rng, _len, _k in [
    ('https://c.example/v/master.m3u8?t=1', 'text/html', 'empty', False, 500, 'hls'),
    ('https://c.example/v/list', 'application/vnd.apple.mpegurl', 'empty', False, 500, 'hls'),
    ('https://c.example/v/manifest', 'application/dash+xml', 'empty', False, 500, 'dash'),
    ('https://c.example/v/list', 'text/plain', 'empty', False, 900, 'maybe'),
    ('https://c.example/api/stream/9f2', 'application/octet-stream', 'empty', False, None, 'maybe'),
    ('https://c.example/app.js', 'text/plain', 'script', False, 900, None),
    ('https://c.example/pixel', 'image/gif', 'image', False, 43, None),
    ('https://c.example/huge', 'application/octet-stream', 'empty', False, 90_000_000, None),
    ('https://c.example/get/8823', 'video/mp4', 'video', True, 80_000_000, 'file'),
    ('https://c.example/film.mp4', '', 'video', True, None, 'file'),
    ('https://c.example/v/seg-12.m4s', 'video/mp4', 'empty', False, 400_000, 'piece'),
    ('https://c.example/v/00012.ts', 'application/octet-stream', 'empty', False, 400_000, 'piece'),
    ('https://c.example/v/init.mp4', 'video/mp4', 'empty', False, 900, 'init'),
    ('https://c.example/v/blob-part', 'video/mp4', 'empty', True, 2_000_000, 'piece'),
    ('https://c.example/subs/en.vtt', 'text/plain', 'empty', False, 900, 'sub'),
]:
    assert _d.classify(_u, _c, _dest, _rng, _len) == _k, (_u, _c, _d.classify(_u, _c, _dest, _rng, _len), _k)
_master = ('#EXTM3U\n#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="en",URI="aud/list"\n'
           '#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="s",NAME="en",URI="sub/list"\n'
           '#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=320x180,AUDIO="a"\nlow/list\n'
           '#EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=1280x720,AUDIO="a"\nhigh/list?x=1\n')
_m = _d.read_playlist(_master, 'https://c.example/v/master')
assert _m['master'] and [v['height'] for v in _m['variants']] == [180, 720] and _m['audio'] == 1 and _m['subs'] == 1, _m
assert 'https://c.example/v/high/list?x=1' in _m['children'] and not _m['protected']
_media = '#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI="k"\n#EXTINF:4,\na.ts\n#EXTINF:4,\nb.ts\n#EXT-X-ENDLIST\n'
_x = _d.read_playlist(_media)
assert not _x['master'] and _x['pieces'] == 2 and not _x['live'] and not _x['protected'], _x
assert _d.read_playlist(_media.replace('AES-128', 'SAMPLE-AES'))['protected']
assert _d.read_playlist('#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,KEYFORMAT="com.apple.streamingkeydelivery"\n')['protected']
_mpd = ('<?xml version="1.0"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" type="static"><Period>'
        '<AdaptationSet contentType="video"><Representation id="0" height="360" bandwidth="1"/><Representation id="1" height="1080" bandwidth="2"/></AdaptationSet>'
        '<AdaptationSet contentType="audio"><Representation id="2" bandwidth="3"/></AdaptationSet></Period></MPD>')
_x = _d.read_playlist(_mpd)
assert _x['kind'] == 'dash' and sorted(v['height'] for v in _x['variants']) == [360, 1080] and _x['audio'] == 1 and not _x['protected'], _x
assert _d.read_playlist(_mpd.replace('<Representation id="0"', '<ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/><Representation id="0"'))['protected']
assert _d.read_playlist('<html><body>404</body></html>') is None and _d.read_playlist('{"a": 1}') is None
# a whole page's worth of responses: redirect, a playlist declared as plain text, its per-quality lists, pieces, junk
_n = _d.Net('test')
_h = {'Referer': 'https://p.example/embed', 'User-Agent': 'UA', 'Cookie': 'sid=SECRETCOOKIE', 'Sec-Fetch-Dest': 'empty'}
_n.add('https://p.example/go?token=SECRETTOKEN', 302, location='https://c.example/v/master?token=SECRETTOKEN', request=_h)
_n.add('https://c.example/v/master?token=SECRETTOKEN', 200, ctype='text/plain', length=400, request=_h)
_n.add('https://c.example/v/high/list?x=1', 200, ctype='application/vnd.apple.mpegurl', length=400, request=_h)
_n.add('https://c.example/track?e=play', 200, ctype='text/plain', length=2, request=_h)
_n.add('https://c.example/ad/clip.mp4', 200, ctype='video/mp4', length=900_000, request={**_h, 'Sec-Fetch-Dest': 'video'})
for _i in range(5):
    _n.add(f'https://c.example/v/high/seg-{_i}.ts', 200, ctype='video/mp2t', length=500_000, request=_h)
_n.add('https://c.example/post', 200, method='POST', ctype='text/plain', request=_h)
_texts = {'https://c.example/v/master?token=SECRETTOKEN': _master, 'https://c.example/v/high/list?x=1': _media, 'https://c.example/track?e=play': 'ok'}
_asked = []
_n.probe(lambda u, h, limit: (_asked.append((u, h, limit)), _texts[u])[1])
_links = _n.links()
assert [e.kind for e in _links] == ['hls', 'file'] and _links[0].url.endswith('/v/master?token=SECRETTOKEN'), [(e.kind, e.url) for e in _links]
assert _links[0].came_from and _links[0].headers == {'Referer': 'https://p.example/embed', 'User-Agent': 'UA', 'Cookie': 'sid=SECRETCOOKIE'}
assert all(h.get('Cookie') for _u2, h, _l in _asked) and max(l for _u2, _h2, l in _asked) <= 600_000
_r = _n.report({'blob': True, 'mse': ['video/mp4']})
assert _r['links'][0]['qualities'] == [180, 720] and _r['links'][0]['declared'] == 'text/plain' and _r['links'][0]['needs_cookies']
assert _r['stream_pieces'] == {'c.example': 5} and _r['playlists_ruled_out'] == 1 and _r['blob_player'], _r
assert 'SECRET' not in repr(_r) and 'SECRET' not in _n.explain(), 'a secret is in the report'
_p = _d.Net('test')
_p.add('https://c.example/v/master', 200, ctype='application/vnd.apple.mpegurl', request=_h)
_p.probe(lambda u, h, limit: _media.replace('AES-128', 'SAMPLE-AES'))
assert _p.protected and not _p.links() and 'copy-protected' in _p.explain()
_q = _d.Net('test')
for _i in range(3):
    _q.add(f'https://c.example/v/chunk-{_i}.m4s', 200, ctype='video/mp4', request=_h)
assert 'pieces' in _q.explain() and not _q.links()
print('stream detection OK')
print('SMOKE TEST PASSED')

# what the page's own scripts noted (the window's record can miss answers fetched deep inside frames)
import detect as _d
_n = _d.Net('t')
_n.add('https://cdn.example/x/9f3a', 200, 'GET', 'text/plain', 300, {'Referer': 'https://player.example/e/1'}, hint='hls', page=True)
_n.add('https://cdn.example/x/9f3a', 200, 'GET', 'text/plain', 300, {'Referer': 'https://player.example/e/1', 'Sec-Fetch-Dest': 'empty'})
_n.add('https://cdn.example/s/1.m4s', 200, 'GET', 'video/mp4', 9000, {'Sec-Fetch-Dest': 'empty'}, page=True)
_n.add('https://cdn.example/s/1.m4s', 200, 'GET', 'video/mp4', 9000, {'Sec-Fetch-Dest': 'empty'})
assert [e.kind for e in _n.links()] == ['hls'] and sum(_n.pieces.values()) == 1 and _n.total == 2, (_n.links(), _n.pieces, _n.total)
print('page-noted answers OK')

# the exported log doesn't say which websites were opened
_h = applog.hide_sites({'a': "job start: https://www.video.example/watch/some-show/ep-1?x=1 (ok). page went to another site (ads.other.test)\n"
                             "fetched https://cdn.other.test/hls/abc/master.m3u8, then video.example again; http://127.0.0.1:5000/x stays",
                        'b': 'saw https://video.example/embed/9'})
assert 'video.example' not in str(_h) and 'other.test' not in str(_h) and 'some-show' not in str(_h), _h
assert 'https://site-1/…/…/…?… (ok)' in _h['a'] and 'https://site-2/…/…/….m3u8,' in _h['a'] and 'then site-1 again' in _h['a'], _h
assert 'https://site-1/…/…' in _h['b'] and 'http://127.0.0.1:5000/x' in _h['a'], _h
print('export hides websites OK')

# ...nor what the videos were called
applog.note_name('My Show: Episode 1?', 'https://not.a/title')
_h = applog.hide_names({'a': 'title My Show: Episode 1? saved C:\\Videos\\My Show Episode 1.mp4 and Other Clip (60fps).mp4'}, ['Other Clip'])
assert 'My Show' not in _h['a'] and 'Other Clip' not in _h['a'] and _h['a'].count('video-') == 3 and '(60fps).mp4' in _h['a'], _h
zp = tmp / 'log2.zip'
applog.get('t').info('downloading My Show: Episode 1? from https://www.video.example/watch/x')
applog.export(str(zp), {}, ['Other Clip'])
_z = zipfile.ZipFile(zp)
_all = ' '.join(_z.read(n).decode('utf-8', 'replace') for n in _z.namelist())
assert 'My Show' not in _all and 'video.example' not in _all and applog.NAMES_FILE not in _z.namelist(), _z.namelist()
print('export hides titles OK')
