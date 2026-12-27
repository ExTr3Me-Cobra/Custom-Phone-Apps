"""Run by the automatic check: starts the installed helper with the real Demucs model, sends it a
generated 12-second tune (drum clicks, a bass note, a melody) as a phone would, and checks that the
parts come back. Also checks that yt-dlp and its YouTube pieces are installed and load."""
import json
import os
import subprocess
import sys
import time
import urllib.request
import wave

import numpy as np

root = os.path.join(os.environ['LOCALAPPDATA'], 'Cobra Keys Forge')
sys.path.insert(0, root)
import forge  # noqa: E402

import yt_dlp  # noqa: E402
import yt_dlp_ejs  # noqa: E402,F401  (the scripts yt-dlp needs for YouTube)
print('yt-dlp', yt_dlp.version.__version__)
with yt_dlp.YoutubeDL(forge.ydl_options()) as ydl:
    assert ydl.get_info_extractor('YoutubeMusicSearchURL') and ydl.get_info_extractor('YoutubeSearch')
for name in ('ffmpeg', 'deno'):
    out = subprocess.run([forge.tool(name), '-version' if name == 'ffmpeg' else '--version'], capture_output=True, text=True)
    assert out.returncode == 0, name
    print(out.stdout.splitlines()[0])

rate = forge.RATE
t = np.arange(rate * 12) / rate
rng = np.random.default_rng(3)
drums = rng.standard_normal(t.size) * np.exp(-((t * 2) % 1) * 25) * 0.5
bass = 0.4 * np.sin(2 * np.pi * 55 * t)
tune = 0.25 * np.sin(2 * np.pi * 440 * 2 ** (np.floor(t * 2) % 5 / 12) * t)
pcm = (np.clip(drums + bass + tune, -1, 1) * 32767).astype('<i2')
src = os.path.join(root, 'check.wav')
with wave.open(src, 'wb') as w:
    w.setnchannels(1); w.setsampwidth(2); w.setframerate(rate); w.writeframes(pcm.tobytes())

proc = subprocess.Popen([sys.executable, os.path.join(root, 'forge.py')])
try:
    base = f'http://127.0.0.1:{forge.PORT}'
    code = None
    for _ in range(100):
        try:
            urllib.request.urlopen(base + '/hello', timeout=2).read()
            code = json.load(open(os.path.join(root, 'config.json')))['code']
            break
        except OSError:
            time.sleep(0.3)
    assert code, 'the helper did not start'

    def call(method, path, body=None):
        req = urllib.request.Request(base + path, data=body, method=method, headers={'X-Cobra-Code': code})
        return urllib.request.urlopen(req, timeout=60).read()

    job = json.loads(call('POST', '/upload?title=Check&ext=wav', open(src, 'rb').read()))
    started = time.time()
    while time.time() - started < 600:
        job = json.loads(call('GET', '/jobs/' + job['id']))
        if job['state'] in ('done', 'error'):
            break
        time.sleep(1)
    print(json.dumps(job, indent=1))
    assert job['state'] == 'done', job
    names = {s['name'] for s in job['stems']}
    assert {'drums', 'bass'} <= names, names
    for s in job['stems']:
        assert len(call('GET', f'/jobs/{job["id"]}/file/{s["file"]}')) > 2000
    print('split took', round(time.time() - started), 's on', job['device'], '->', sorted(names))
finally:
    proc.terminate()
