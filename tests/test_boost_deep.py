"""Boosting keeps a 10-bit or HDR video 10-bit and HDR: the new frames keep the fine colour steps (no banding
in smooth gradients), HDR10's colour tags and mastering metadata survive, and an ordinary 8-bit video is saved
just as before. Synthetic clips only, stand-in frame engine, no GPU.
Run: python tests/test_boost_deep.py"""
import json, os, subprocess, sys, tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
os.environ['BASILISK_RIFE_FAKE'] = '1'
import numpy as np  # noqa: E402
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')
import boost  # noqa: E402

ff, fp = core.tool('ffmpeg'), core.tool('ffprobe')
# a smooth 10-bit gradient across the lower half (every column its own level), with a box moving across the
# top so that the engine really draws the frames in between
SCENE = ("color=s=1024x128:r=24:d=3,format=yuv420p10le,geq=lum='if(gt(Y,63),64+X*876/1023,"
         "if(between(X,20+T*120,60+T*120)*between(Y,8,48),940,512))':cb=512:cr=512")


def probe(path):
    r = subprocess.run([fp, '-v', 'error', '-select_streams', 'v:0', '-show_entries',
                        'stream=codec_name,pix_fmt,color_transfer,color_primaries,color_space', '-of', 'json', str(path)],
                       capture_output=True, text=True)
    return json.loads(r.stdout)['streams'][0]


def levels(path, frame):
    """Distinct brightness levels along one row of the gradient, in a frame that was drawn in between."""
    raw = subprocess.run([ff, '-v', 'error', '-i', str(path), '-vf', f'select=eq(n\\,{frame}),format=gray16le',
                          '-frames:v', '1', '-f', 'rawvideo', 'pipe:1'], capture_output=True).stdout
    img = np.frombuffer(raw, '<u2').reshape(128, 1024)
    return len(np.unique(img[100, 32:-32] >> 6))        # in 10-bit steps




def boost_it(src, out, work):
    try:
        return boost.run(str(src), str(out), work, lambda *a: None, lambda: False, 'test', interp='rife')
    except Exception:                        # show what the tools said, so a failure elsewhere can be read
        for f in sorted(applog.log_dir().glob('*.log')):
            print(f'--- {f.name} (end) ---\n' + f.read_text('utf-8', 'replace')[-4000:])
        raise


ok = []
# 1) 10-bit SDR H.264 (as many anime releases are): stays 10-bit H.264, gradients keep their 10-bit steps
src = tmp / 'deep.mkv'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', SCENE, '-c:v', 'libx264', '-preset', 'ultrafast',
                '-qp', '0', '-pix_fmt', 'yuv420p10le', str(src)], check=True)
out = tmp / 'deep_out.mkv'
st = boost_it(src, out, tmp / 'w1')
p = probe(out)
assert p['codec_name'] == 'h264' and p['pix_fmt'] == 'yuv420p10le', p
assert st['bits'] == 10 and st['drawn'] > 50, st
lv = levels(out, 1)                       # output frame 1 of 24->60 is drawn between source frames 0 and 1
assert lv > 600, lv                       # an 8-bit picture can't have more than 256 here
ok.append(f'10-bit H.264 stays 10-bit; a drawn frame keeps {lv} levels across the gradient (8 bits: at most 256)')

# 2) HDR10 HEVC: stays HEVC 10-bit with its colour tags, mastering display and light level
hdr = tmp / 'hdr.mp4'
md = 'G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,50)'
# (newer ffmpeg takes colour tags from the frames, so they're set there as well as on the encoder)
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', SCENE, '-vf',
                'setparams=color_primaries=bt2020:color_trc=smpte2084:colorspace=bt2020nc:range=tv',
                '-c:v', 'libx265', '-preset', 'ultrafast',
                '-x265-params', f'log-level=error:hdr10=1:repeat-headers=1:master-display={md}:max-cll=1000,400',
                '-color_primaries', 'bt2020', '-color_trc', 'smpte2084', '-colorspace', 'bt2020nc',
                '-pix_fmt', 'yuv420p10le', '-tag:v', 'hvc1', str(hdr)], check=True)
assert probe(hdr)['color_transfer'] == 'smpte2084', probe(hdr)     # the source really is HDR10
assert boost._hdr_meta(str(hdr)) == f'master-display={md}:max-cll=1000,400', boost._hdr_meta(str(hdr))
out = tmp / 'hdr_out.mp4'
st = boost_it(hdr, out, tmp / 'w2')
p = probe(out)
assert (p['codec_name'], p['pix_fmt'], p['color_transfer'], p['color_primaries'], p['color_space']) == \
    ('hevc', 'yuv420p10le', 'smpte2084', 'bt2020', 'bt2020nc'), p
assert boost._hdr_meta(str(out)) == f'master-display={md}:max-cll=1000,400', boost._hdr_meta(str(out))
tag = subprocess.run([fp, '-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_tag_string', '-of', 'csv=p=0',
                      str(out)], capture_output=True, text=True).stdout.strip()
assert tag == 'hvc1', tag
assert st['hdr'] and abs(boost.video_info(str(out))['fps'] - 60) < 0.01, st
ok.append('HDR10 stays HEVC 10-bit with BT.2020/PQ tags, mastering display and light level (tagged hvc1 for MP4)')

# 3) An ordinary 8-bit video is saved exactly as before
sdr = tmp / 'sdr.mp4'
subprocess.run([ff, '-v', 'error', '-y', '-f', 'lavfi', '-i', SCENE.replace('yuv420p10le', 'yuv420p'), '-c:v', 'libx264',
                '-preset', 'ultrafast', '-pix_fmt', 'yuv420p', '-vf', 'setparams=color_primaries=bt709:color_trc=bt709:colorspace=bt709',
                '-color_primaries', 'bt709', '-color_trc', 'bt709',
                '-colorspace', 'bt709', str(sdr)], check=True)
assert probe(sdr)['color_transfer'] == 'bt709', probe(sdr)
out = tmp / 'sdr_out.mp4'
st = boost_it(sdr, out, tmp / 'w3')
p = probe(out)
assert p['codec_name'] == 'h264' and p['pix_fmt'] == 'yuv420p' and st['bits'] == 8, (p, st)
assert (p['color_transfer'], p['color_primaries'], p['color_space']) == ('bt709', 'bt709', 'bt709'), p
ok.append('8-bit video: H.264 8-bit as before, its BT.709 colour tags kept')

assert boost.deep_source('yuv420p10le') and boost.deep_source('p010le') and boost.deep_source('yuv444p12le')
assert not boost.deep_source('yuv420p') and not boost.deep_source('nv12') and not boost.deep_source('')
ok.append('bit depth read from the pixel format')

for line in ok:
    print('ok  ', line)
print('DEEP COLOUR TESTS PASSED')
