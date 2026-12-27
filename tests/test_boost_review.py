"""Checks from the review of the booster, the GPU pack and Whisper, with synthetic data only (no network,
no GPU, stand-in frame engine): progress on a still picture, the end-of-run clean-up, fonts kept in an MKV,
when the encoder is moved to the efficiency cores, a single-piece pack file, a Cancel while another
download holds the queue, and Whisper's words when the sound can't be read.
Run: python tests/test_boost_review.py"""
import json, os, subprocess, sys, tempfile, threading, time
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
import packs  # noqa: E402
import whisper  # noqa: E402

ff = core.tool('ffmpeg')
ffprobe = core.tool('ffprobe')

# 1) A long still picture: nothing new is written while it lasts, yet the progress keeps moving (the bar,
#    and the app's 300-second watchdog, which would otherwise take a long still for a hung graphics card).
still = tmp / 'still.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'color=c=gray:s=1280x720:r=24:d=120', '-f', 'lavfi',
                '-i', 'sine=d=120', '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac',
                '-shortest', str(still)], check=True)
seen, texts, docs = [], [], []
work = tmp / 'w1'
stop_watch = threading.Event()


def watch():
    last = None
    while not stop_watch.is_set():
        try:
            d = json.loads((work / 'progress.json').read_text('utf-8'))
        except (OSError, ValueError):
            d = None
        if d and d != last:
            docs.append(d)
            last = d
        time.sleep(0.02)


threading.Thread(target=watch, daemon=True).start()
# The join can finish between two of the app's 0.2 s looks at the progress on a fast machine. Hold it for a
# second (an ffmpeg on PATH that waits before a concat join) so check 3 sees the stage every time.
slow = tmp / 'slow-bin'
slow.mkdir()
(slow / 'ffmpeg').write_text('#!/bin/sh\ncase " $* " in *" concat "*) touch "%s"; sleep 1;; esac\nexec "%s" "$@"\n'
                            % (slow / 'joined', ff))
(slow / 'ffmpeg').chmod(0o755)
old_path = os.environ['PATH']
os.environ['PATH'] = str(slow) + os.pathsep + old_path
st = boost.run(str(still), str(tmp / 'still_out.mp4'), work, lambda pct, text: (seen.append(round(pct, 1)), texts.append(text)),
               lambda: False, 'test', interp='rife')
stop_watch.set()
os.environ['PATH'] = old_path
assert abs(boost.video_info(str(tmp / 'still_out.mp4'))['fps'] - 60) < 0.01, st
assert st['repeats'] > 2800, st
during = [d for d in docs if d.get('written') == 0 and d.get('due')]
assert len(during) >= 3 and during[-1]['due'] > during[0]['due'], [(d.get('written'), d.get('due')) for d in docs[:10]]
assert any(p > 5 for p in seen), seen[:20]
print(f'still picture: {len(during)} progress updates while nothing new was written (up to frame '
      f"{during[-1]['due']} of {during[-1]['total']}): OK")

# 2) A clean run leaves no list of helper programs (the app would stop those numbers next time) and
#    no working notes in the statistics.
assert not (work / 'children.json').exists(), list(work.iterdir())
assert not {'stage', 'beat', 'due'} & set(st), st
print('clean run: no stale program list: OK')

# 3) The app side shows the join stage and doesn't take it for a hang.
assert (slow / 'joined').exists(), 'the slowed join was not used'
assert any('joining the new picture with the sound' in t for t in texts), texts[-5:]
print('the join is shown as its own stage: OK')

# 4) A helper that fails leaves no pieces folder beside the video.
dec = tmp / 'dec.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=25:d=6', '-c:v', 'libx264',
                '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', str(dec)], check=True)
os.environ['BASILISK_TEST_KILL_DECODER'] = ','.join(['60'] * 40)
os.environ['BASILISK_TEST_PIECE'] = '20'
try:
    boost.run(str(dec), str(tmp / 'never.mp4'), tmp / 'w2', lambda *a: None, lambda: False, 'test', interp='rife')
    raise AssertionError('should have failed')
except boost.BoostError:
    pass
os.environ.pop('BASILISK_TEST_KILL_DECODER')
os.environ.pop('BASILISK_TEST_PIECE')
assert not boost.parts_folder(tmp / 'never.mp4').exists() and not (tmp / 'never.mp4').exists(), list(tmp.iterdir())
print('failed boost: no pieces folder left: OK')

# 5) Fonts attached to an MKV (styled subtitles use them) are still there after boosting.
font = tmp / 'Sample.ttf'
font.write_bytes(b'\0\1\0\0' + bytes(2000))
mkv = tmp / 'styled.mkv'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=320x180:r=24:d=3', '-f', 'lavfi', '-i', 'sine=d=3',
                '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest',
                '-attach', str(font), '-metadata:s:t', 'mimetype=application/x-truetype-font', str(mkv)], check=True)
out = tmp / 'styled_out.mkv'
boost.run(str(mkv), str(out), tmp / 'w3', lambda *a: None, lambda: False, 'test', interp='rife')
kinds = subprocess.run([ffprobe, '-v', 'error', '-show_entries', 'stream=codec_type', '-of', 'csv=p=0', str(out)],
                       capture_output=True, text=True, check=True).stdout.split()
assert kinds.count('attachment') == 1 and kinds.count('video') == 1 and kinds.count('audio') == 1, kinds
print('MKV fonts kept:', kinds, 'OK')

# 6) Only a crash moves the encoder to the efficiency cores, and not for good.
if os.name == 'nt':
    assert boost.crashed(0xC0000005) and boost.crashed(-1073741819) and not boost.crashed(1) and not boost.crashed(0)
else:
    assert boost.crashed(-11) and not boost.crashed(-9) and not boost.crashed(-15) and not boost.crashed(1)
assert not boost.crashed(None)
src_text = Path(boost.__file__).read_text('utf-8')
assert 'if self.stopped or not crashed(code):' in src_text
mark = core.data_dir() / boost.CALM_MARK
mark.parent.mkdir(parents=True, exist_ok=True)
mark.write_text('old\n')
old = time.time() - (boost.CALM_DAYS + 1) * 86400
os.utime(mark, (old, old))
boost.run(str(dec), str(tmp / 'calm.mp4'), tmp / 'w4', lambda *a: None, lambda: False, 'test', interp='rife')
assert not mark.exists(), 'an old crash mark should expire'
# A BIOS update clears a recent mark; the same BIOS keeps it.
os.environ['BASILISK_TEST_FIRMWARE'] = 'TEST-BIOS 2 01/01/2026'
mark.write_text('the encoder crashed on the fast cores\nbios: TEST-BIOS 1 01/01/2025\n')
boost.run(str(dec), str(tmp / 'calm2.mp4'), tmp / 'w5', lambda *a: None, lambda: False, 'test', interp='rife')
assert not mark.exists(), 'a mark from another BIOS should be cleared'
mark.write_text('the encoder crashed on the fast cores\n')
boost.run(str(dec), str(tmp / 'calm3.mp4'), tmp / 'w6', lambda *a: None, lambda: False, 'test', interp='rife')
assert not mark.exists(), 'a mark from before BIOS notes should be cleared'
mark.write_text('the encoder crashed on the fast cores\nbios: TEST-BIOS 2 01/01/2026\n')
boost.run(str(dec), str(tmp / 'calm4.mp4'), tmp / 'w7', lambda *a: None, lambda: False, 'test', interp='rife')
assert mark.exists(), 'a recent mark from this BIOS should stay'
mark.unlink()
del os.environ['BASILISK_TEST_FIRMWARE']
print('efficiency cores: crash-only, the mark expires, and a BIOS update clears it: OK')

# 7) A pack file stored in one piece is checked and renamed, not copied.
import hashlib  # noqa: E402
piece = tmp / 'big.bin.whole'
piece.write_bytes(os.urandom(300_000))
digest = hashlib.sha256(piece.read_bytes()).hexdigest()
ino = piece.stat().st_ino
packs.join_parts([piece], tmp / 'big.bin', digest)
assert (tmp / 'big.bin').stat().st_ino == ino and not piece.exists()
bad = tmp / 'bad.bin.whole'
bad.write_bytes(b'x' * 1000)
try:
    packs.join_parts([bad], tmp / 'bad.bin', digest)
    raise AssertionError('a wrong checksum should fail')
except packs.PackError:
    assert not bad.exists() and not (tmp / 'bad.bin').exists()
parts = [tmp / 'two.1', tmp / 'two.2']
parts[0].write_bytes(b'a' * 500)
parts[1].write_bytes(b'b' * 500)
packs.join_parts(parts, tmp / 'two', hashlib.sha256(b'a' * 500 + b'b' * 500).hexdigest())
assert (tmp / 'two').read_bytes() == b'a' * 500 + b'b' * 500
print('pack files: one piece renamed, several joined, bad checksum refused: OK')

# 8) A Cancel while another download holds the queue is heard at once.
held, release = threading.Event(), threading.Event()


def holder():
    with packs._one_at_a_time:
        held.set()
        release.wait(30)


threading.Thread(target=holder, daemon=True).start()
held.wait(5)
said, t0 = [], time.monotonic()
try:
    packs.ensure('up-live', lambda pct, text: said.append(text), lambda: time.monotonic() - t0 > 1.0)
    raise AssertionError('should have been cancelled')
except core.Cancelled:
    pass
took = time.monotonic() - t0
release.set()
assert took < 3 and any('Waiting for another' in s for s in said), (took, said)
print(f'Cancel while waiting for another download: heard after {took:.1f} s: OK')

# 9) Whisper tells "no sound" apart from "couldn't read the sound".
whisper.available = lambda: None
model = tmp / 'model.bin'
model.write_bytes(b'0')
packs.path = lambda name: model
silent = tmp / 'silent.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=160x90:r=10:d=2', '-c:v', 'libx264',
                '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', str(silent)], check=True)
broken = tmp / 'broken.mp4'
broken.write_bytes(b'not a video at all' * 100)
msgs = {}
for name, f in (('silent', silent), ('broken', broken)):
    try:
        whisper.make(str(f), 'same', tmp / ('wh_' + name), lambda *a: None, lambda: False)
        raise AssertionError('should have failed')
    except whisper.WhisperError as e:
        msgs[name] = str(e)
assert msgs['silent'] == 'This video has no sound to write subtitles from.', msgs
assert msgs['broken'].startswith('The sound couldn\'t be read from this video (') and str(tmp) not in msgs['broken'], msgs
print('Whisper messages:', json.dumps(msgs))
print('ALL PASSED')
