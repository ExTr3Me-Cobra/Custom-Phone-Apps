"""When the Fortuna booster fails part-way, RIFE carries on after the pieces Fortuna already saved instead of
starting over. Synthetic video, a stand-in Fortuna helper that stops after a set number of frames (as an
out-of-memory graphics card would), and the stand-in RIFE engine. No GPU, no network.
Run: python tests/test_fortuna_fallback.py"""
import json, os, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
os.environ['BASILISK_RIFE_FAKE'] = '1'
os.environ['BASILISK_TEST_PIECE'] = '30'
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
import boost  # noqa: E402

ff = core.tool('ffmpeg')
fake = tmp / 'fake_fortuna.py'
fake.write_text('''
import json, struct, sys
out, inp = sys.stdout.buffer, sys.stdin.buffer
w, h, limit = int(sys.argv[2]), int(sys.argv[3]), int(sys.argv[1])
out.write((json.dumps({'ok': True, 'device': 'a stand-in'}) + '\\n').encode()); out.flush()
size, a, b, made = w * h * 3, None, None, 0
while True:
    c = inp.read(1)
    if c == b'P':
        a, b = inp.read(size), inp.read(size); out.write(b'K'); out.flush()
    elif c == b'T':
        t = struct.unpack('<d', inp.read(8))[0]
        made += 1
        if made > limit:
            sys.stderr.write('out of graphics memory (stand-in)\\n'); sys.stderr.flush(); sys.exit(1)
        out.write(b'K' + bytes(x if t < 0.5 else y for x, y in zip(a, b))); out.flush()
    else:
        break
''', 'utf-8')

src = tmp / 'clip.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=160x96:r=24:d=12', '-f', 'lavfi', '-i', 'sine=d=12',
                '-c:v', 'libx264', '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-shortest', str(src)], check=True)


def fortuna(limit):
    return {'python': sys.executable, 'script': str(fake), 'weights': str(limit), 'cpu': False}


ok = []
out = tmp / 'clip.boosted.mp4'
# 1) Fortuna stops after 200 drawn frames: the pieces it finished stay, with a note of how far they reach
try:
    boost.run(str(src), str(out), tmp / 'w1', lambda *a: None, lambda: False, 'test', interp='fortuna',
              fortuna=fortuna(200), keep_parts=True)
    raise AssertionError('the stand-in should have failed')
except boost.BoostError as e:
    assert 'out of graphics memory' in str(e) or 'stopped unexpectedly' in str(e), e
parts = boost.parts_folder(out)
note = json.loads((parts / 'saved.json').read_text('utf-8'))
assert note['pieces'] >= 3 and not out.exists(), note
ok.append(f'Fortuna failed after {note["pieces"]} saved pieces; they were kept')

# 2) RIFE carries on after them: it skips what's done, and the result is whole and the right length
texts = []
st = boost.run(str(src), str(out), tmp / 'w2', lambda pct, t: texts.append(t), lambda: False, 'test', interp='rife', resume=True)
assert st['reused'] == note['pieces'] * 30, st
assert st['drawn'] < st['frames_out'] - st['reused'] + 5, st   # nothing redrawn in the reused part
info = boost.video_info(str(out))
assert abs(info['duration'] - 12) < 0.2 and abs(info['fps'] - 60) < 0.01, info
n = int(subprocess.run([core.tool('ffprobe'), '-v', 'error', '-count_frames', '-select_streams', 'v:0', '-show_entries',
                        'stream=nb_read_frames', '-of', 'csv=p=0', str(out)], capture_output=True, text=True).stdout.strip())
assert n == st['frames_out'] == 720, (n, st['frames_out'])
assert not parts.exists()
ok.append(f'RIFE reused {st["reused"]} frames and drew only the rest; the result has all {n} frames and its sound')

# 3) Pieces saved from a different video (or with other settings) are never reused
out.unlink()
try:
    boost.run(str(src), str(out), tmp / 'w3', lambda *a: None, lambda: False, 'test', interp='fortuna',
              fortuna=fortuna(200), keep_parts=True)
except boost.BoostError:
    pass
other = tmp / 'other.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc2=s=160x96:r=24:d=12', '-vf', 'negate', '-c:v', 'libx264',
                '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', str(other)], check=True)
os.replace(other, src)     # same name, different picture
st = boost.run(str(src), str(out), tmp / 'w4', lambda *a: None, lambda: False, 'test', interp='rife', resume=True)
assert st['reused'] == 0 and st['frames_out'] == 720, st
ok.append('pieces from a changed video are thrown away, not reused')

# 4) Without keep_parts (any other failure), nothing is left behind as before
out.unlink()
try:
    boost.run(str(src), str(out), tmp / 'w5', lambda *a: None, lambda: False, 'test', interp='fortuna', fortuna=fortuna(200))
except boost.BoostError:
    pass
assert not boost.parts_folder(out).exists()
ok.append('without keep_parts a failure leaves no pieces')

for line in ok:
    print('ok  ', line)
print('FORTUNA FALLBACK TESTS PASSED')
