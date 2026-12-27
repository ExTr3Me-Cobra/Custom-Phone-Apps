"""Checks the PC helper's song matching and its conversation with the phone.

Run: python -m pytest pc/test_forge.py   (needs numpy and ffmpeg; uses a stand-in splitter, not Demucs)
"""
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import urllib.request
import wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import forge  # noqa: E402


def best(cands, title, artist, seconds):
    ranked = sorted(cands, key=lambda c: -forge.score(c, title, artist, seconds))
    return ranked[0], forge.score(ranked[0], title, artist, seconds)


def test_picks_the_record_not_the_live_or_cover_version():
    cands = [
        {'title': 'Halo (Live at Wembley)', 'channel': 'Beyoncé', 'duration': 301},
        {'title': 'Halo', 'channel': 'Beyoncé - Topic', 'duration': 262, 'music': True},
        {'title': 'Halo - Beyoncé (Cover by Someone)', 'channel': 'Someone', 'duration': 259},
        {'title': 'Beyoncé - Halo (Official Video)', 'channel': 'Beyoncé', 'duration': 225},
        {'title': 'Halo (Karaoke Version)', 'channel': 'Sing King', 'duration': 262},
    ]
    top, s = best(cands, 'Halo', 'Beyoncé', 261.6)
    assert top['channel'] == 'Beyoncé - Topic' and s > 85


def test_wanted_live_or_remix_versions_are_not_punished():
    live = {'title': 'Hotel California (Live)', 'channel': 'Eagles', 'duration': 432}
    studio = {'title': 'Hotel California', 'channel': 'Eagles', 'duration': 391}
    assert forge.score(live, 'Hotel California - Live', 'Eagles', 432) > forge.score(studio, 'Hotel California - Live', 'Eagles', 432)
    assert forge.score(studio, 'Hotel California - 2013 Remaster', 'Eagles', 391) > 85


def test_someone_elses_song_with_the_same_name_is_refused():
    other = {'title': 'Stay', 'channel': 'Rihanna', 'duration': 240}
    assert forge.score(other, 'Stay', 'The Kid LAROI, Justin Bieber', 141) < 30
    wrong = {'title': 'Completely different song', 'channel': 'The Kid LAROI', 'duration': 141}
    assert forge.score(wrong, 'Stay', 'The Kid LAROI', 141) < 0


def test_names_with_accents_brackets_and_features():
    c = {'title': 'Rosalia, J Balvin - Con Altura (Official Video) ft. El Guincho', 'channel': 'ROSALÍA', 'duration': 162}
    assert forge.score(c, 'Con Altura (feat. El Guincho)', 'ROSALÍA, J Balvin, El Guincho', 161) > 80


def http(method, url, code, body=None):
    req = urllib.request.Request(url, data=body, method=method, headers={'X-Cobra-Code': code})
    with urllib.request.urlopen(req, timeout=30) as r:
        return r.read()


def test_youtube_links():
    assert forge.youtube_id('https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=x') == 'dQw4w9WgXcQ'
    assert forge.youtube_id('https://youtu.be/dQw4w9WgXcQ?si=abc') == 'dQw4w9WgXcQ'
    assert forge.youtube_id('https://music.youtube.com/watch?v=dQw4w9WgXcQ') == 'dQw4w9WgXcQ'
    assert forge.youtube_id('https://youtube.com/shorts/dQw4w9WgXcQ') == 'dQw4w9WgXcQ'
    assert forge.youtube_id('https://www.youtube.com/playlist?list=PL123') is None
    assert forge.youtube_id('https://example.com/watch?v=dQw4w9WgXcQ') is None
    assert forge.youtube_id('file:///etc/passwd') is None


def test_upload_split_and_fetch():
    """A phone sends a music file; the helper splits it and hands back the song and the parts."""
    work = tempfile.mkdtemp()
    env = {**os.environ, 'COBRA_FORGE_HOME': work, 'COBRA_FORGE_FAKE_SPLIT': '1'}
    proc = subprocess.Popen([sys.executable, os.path.join(HERE, 'forge.py')], env=env)
    try:
        import numpy as np
        t = np.arange(forge.RATE * 4) / forge.RATE
        pcm = ((0.4 * np.sin(2 * np.pi * 110 * t) + 0.3 * np.sin(2 * np.pi * 880 * t)) * 32767).astype('<i2')
        src = os.path.join(work, 'in.wav')
        with wave.open(src, 'wb') as w:
            w.setnchannels(1); w.setsampwidth(2); w.setframerate(forge.RATE); w.writeframes(pcm.tobytes())
        base = f'http://127.0.0.1:{forge.PORT}'
        for _ in range(50):
            try:
                hello = json.loads(urllib.request.urlopen(base + '/hello', timeout=2).read())
                break
            except OSError:
                time.sleep(0.2)
        assert hello['app'] == 'cobra-keys-forge' and hello['paired'] is False
        code = json.load(open(os.path.join(work, 'config.json')))['code']
        try:
            http('GET', base + '/jobs/x', '000000')
            assert False, 'a wrong code must be refused'
        except urllib.error.HTTPError as e:
            assert e.code == 401
        job = json.loads(http('POST', base + '/upload?title=Test&ext=wav', code, open(src, 'rb').read()))
        for _ in range(100):
            job = json.loads(http('GET', f'{base}/jobs/{job["id"]}', code))
            if job['state'] in ('done', 'error'):
                break
            time.sleep(0.2)
        assert job['state'] == 'done', job
        names = sorted(s['name'] for s in job['stems'])
        assert names == ['bass', 'other'], names          # the silent parts are left out
        assert len(http('GET', f'{base}/jobs/{job["id"]}/file/{job["song"]}', code)) == os.path.getsize(src)
        assert len(http('GET', f'{base}/jobs/{job["id"]}/file/bass.opus', code)) > 1000
        # Asking again is answered from what is already done.
        again = json.loads(http('POST', base + '/upload?title=Test&ext=wav', code, open(src, 'rb').read()))
        time.sleep(0.5)
        again = json.loads(http('GET', f'{base}/jobs/{again["id"]}', code))
        assert again['state'] == 'done'
        # A phone that only wants the song gets no instruments, and the song is not split.
        import shutil
        folder = os.path.join(work, 'songs', 'yt-abc')
        os.makedirs(folder)
        shutil.copy(src, os.path.join(folder, 'song.wav'))
        json.dump({'song': 'song.wav', 'stems': [], 'split': False}, open(os.path.join(folder, 'done.json'), 'w'))
        body = {'title': 'T', 'artist': 'A', 'key': 'abc', 'split': False}
        plain = json.loads(http('POST', base + '/jobs', code, json.dumps(body).encode()))
        time.sleep(0.5)
        plain = json.loads(http('GET', f'{base}/jobs/{plain["id"]}', code))
        assert plain['state'] == 'done' and plain['stems'] == [] and plain['song'] == 'song.wav', plain
        # Asked later for the instruments too, it splits the song it already has instead of fetching it again.
        body['split'] = True
        full = json.loads(http('POST', base + '/jobs', code, json.dumps(body).encode()))
        for _ in range(100):
            full = json.loads(http('GET', f'{base}/jobs/{full["id"]}', code))
            if full['state'] in ('done', 'error'):
                break
            time.sleep(0.2)
        assert full['state'] == 'done' and sorted(x['name'] for x in full['stems']) == ['bass', 'other'], full
        # The "is there a PC here?" shout gets an answer.
        import socket
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.settimeout(3)
        s.sendto(b'COBRA_KEYS_FIND', ('127.0.0.1', forge.PORT))
        assert json.loads(s.recvfrom(256)[0])['port'] == forge.PORT
    finally:
        proc.terminate()
        proc.wait(5)
        shutil.rmtree(work, ignore_errors=True)
