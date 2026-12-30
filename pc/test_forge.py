"""Checks the PC helper's song matching and its conversation with the phone.

Run: python -m pytest pc/test_forge.py   (needs numpy and ffmpeg; uses a stand-in splitter, not Demucs)
"""
import json
import os
import shutil
import socket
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
    env = {**os.environ, 'COBRA_FORGE_HOME': work, 'COBRA_FORGE_FAKE_SPLIT': '1', 'COBRA_FORGE_NO_GUI': '1'}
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
        json.dump({'song': 'song.wav', 'stems': [], 'split': False, 'video': 'abc', 'sources': []}, open(os.path.join(folder, 'done.json'), 'w'))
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
        # Started again while it is running (Windows does this every few minutes, to bring it back if it
        # was closed): the second copy leaves at once, without a word, and the first carries on.
        second = subprocess.run([sys.executable, os.path.join(HERE, 'forge.py')], env=env, capture_output=True, timeout=30)
        assert second.returncode == 0 and second.stdout == b'' and second.stderr == b''
        assert proc.poll() is None and json.loads(http('GET', base + '/hello', code))['paired'] is True
        assert open(os.path.join(work, 'forge.log'), encoding='utf-8').read().count('is running') == 1
        # Nothing on the network can reach it, only this PC.
        import socket
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        try:
            s.connect(('10.255.255.255', 1))
            mine = s.getsockname()[0]
        except OSError:
            mine = '127.0.0.1'
        s.close()
        if not mine.startswith('127.'):
            with pytest.raises(OSError):
                socket.create_connection((mine, forge.PORT), timeout=2)
    finally:
        proc.terminate()
        proc.wait(5)
        shutil.rmtree(work, ignore_errors=True)


# ---------------------------------------------------------------------------------------------------
# Links, .m4a for the web game, and the song library on GitHub. These run the helper inside the test
# itself on a spare port, with stand-ins for Spotify, YouTube, ffmpeg and GitHub: nothing here can
# reach the network.

import base64  # noqa: E402
import hashlib  # noqa: E402
import threading  # noqa: E402
from http.client import HTTPConnection  # noqa: E402
from http.server import ThreadingHTTPServer  # noqa: E402

import pytest  # noqa: E402

TOKEN = 'github_pat_11ABCDEFG0aBcDeFgHiJkL_secretSECRETsecret9876'


class Pc:
    """A helper running for one test."""

    def __init__(self, folder):
        self.folder = str(folder)
        self.server = ThreadingHTTPServer(('127.0.0.1', 0), forge.Handler)
        self.server.daemon_threads = True
        self.port = self.server.server_address[1]
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        self.code = forge.config()['code']

    def ask(self, method, path, code=None, body=None, headers=None):
        """Returns (status, headers, body)."""
        headers = dict(headers or {})
        c = HTTPConnection('127.0.0.1', self.port, timeout=20)
        try:
            c.putrequest(method, path, skip_host='Host' in headers)
            if code is not None:
                c.putheader('X-Cobra-Code', code)
            if isinstance(body, (dict, list)):
                body = json.dumps(body).encode()
            if body is not None:
                headers.setdefault('Content-Length', str(len(body)))
            for name, value in headers.items():
                c.putheader(name, value)
            c.endheaders()
            if body:
                c.send(body)
            r = c.getresponse()
            return r.status, {k.lower(): v for k, v in r.getheaders()}, r.read()
        finally:
            c.close()

    def json(self, method, path, code=None, body=None, **more):
        status, _, data = self.ask(method, path, code, body, **more)
        return status, json.loads(data)

    def log(self):
        try:
            return open(os.path.join(self.folder, 'forge.log'), encoding='utf-8').read()
        except OSError:
            return ''


class Fakes:
    """Stand-ins for YouTube and ffmpeg. Jobs run on the spot instead of waiting for the worker."""

    def __init__(self):
        self.downloads, self.ffmpeg, self.gives, self.fail_titles, self.sound = [], [], 'song.m4a', set(), {}
        self.silent = 0.0

    def look(self, video):
        return {'id': video, 'title': 'Never Gonna', 'channel': 'Rick', 'duration': 212, 'url': 'https://www.youtube.com/watch?v=' + video}

    clip_seconds = 45

    def look_clip(self, url):
        return {'title': 'Big Tune', 'channel': 'Maker', 'duration': self.clip_seconds, 'url': url}

    def search(self, title, artist, seconds, say):
        if title in self.fail_titles:
            raise RuntimeError('No good match on YouTube for this song.')
        vid = title.replace(' ', '_')
        return {'id': vid, 'title': title, 'channel': artist, 'duration': round(seconds) or 200,
                'url': 'https://www.youtube.com/watch?v=' + vid, 'score': 95, 'sources': [
                    {'video': vid, 'title': title, 'channel': artist, 'seconds': round(seconds) or 200},
                    {'video': vid + '-live', 'title': title + ' (Live)', 'channel': artist, 'seconds': 250},
                    {'video': vid + '-vid', 'title': title + ' (Official Video)', 'channel': 'Vevo', 'seconds': None}]}

    def download(self, url, folder, say, m4a=False, clip=False):
        self.downloads.append((url, m4a))
        say('Downloading the song', 0.5)
        (folder / self.gives).write_bytes(self.sound.get(url, b'SOUND of ' + url.encode()))
        return folder / self.gives

    def run_ffmpeg(self, args):
        self.ffmpeg.append(args)
        open(args[-1], 'wb').write(b'AAC made from ' + open(args[args.index('-i') + 1], 'rb').read())

    def silent_share(self, song):
        return self.silent

    def add_job(self, job):
        forge.JOBS[job.id] = job
        try:
            forge.run(job)
        except Exception as e:  # noqa: BLE001 - as the worker does
            job.state, job.error, job.message = 'error', str(e), str(e)
        return job


@pytest.fixture
def pc(tmp_path, monkeypatch):
    monkeypatch.setenv('COBRA_FORGE_HOME', str(tmp_path))
    monkeypatch.setattr(forge, 'JOBS', {})
    monkeypatch.setattr(forge, 'LIBRARY', {'ok': None, 'message': 'Not checked yet.', 'at': 0.0})
    monkeypatch.setattr(forge, '_CLEAN', {'on': False, 'next': None, 'seen': None})     # only its own test clears out songs
    monkeypatch.setattr(forge, '_BOX', {'etag': None, 'repo_ok': None, 'active': set(), 'tries': {}, 'given_up': set(),
                                        'cleaned': time.time(), 'for': None, 'trouble': None})
    monkeypatch.setattr(forge, 'CONFLICT_PAUSE', 0)
    monkeypatch.setattr(forge, 'silent_share', lambda song: 0.0)      # the made-up songs hold no real sound; measuring has its own test
    monkeypatch.setattr(forge, 'add_job', lambda job: forge.JOBS.setdefault(job.id, job))      # jobs just wait

    def no_network(*a, **k):
        raise AssertionError('a test tried to reach the network')
    for name in ('spotify_get', 'search', 'look', 'look_clip', 'download', 'github'):
        monkeypatch.setattr(forge, name, no_network)
    p = Pc(tmp_path)
    yield p
    p.server.shutdown()
    p.server.server_close()


@pytest.fixture
def fakes(pc, monkeypatch):
    f = Fakes()
    for name in ('look', 'look_clip', 'search', 'download', 'run_ffmpeg', 'add_job', 'silent_share'):
        monkeypatch.setattr(forge, name, getattr(f, name))
    return f


# ---- the home listener is as it was

def test_the_home_listener_is_unchanged(pc):
    s, h, body = pc.ask('GET', '/hello')
    assert s == 200 and set(json.loads(body)) == {'app', 'version', 'name', 'paired', 'device'}
    assert json.loads(body)['paired'] is False and json.loads(body)['version'] == 1
    assert pc.json('GET', '/hello', pc.code)[1]['paired'] is True
    assert pc.json('GET', '/jobs/x', 'nope') == (401, {'error': 'wrong code'})
    assert pc.json('POST', '/jobs', 'nope', {'title': 'x'}) == (401, {'error': 'wrong code'})
    assert pc.json('GET', '/jobs/x', pc.code) == (404, {'error': 'no such job'})
    assert pc.json('GET', '/nothing', pc.code) == (404, {'error': 'not found'})
    assert pc.json('POST', '/nothing', pc.code, b'') == (404, {'error': 'not found'})
    assert not any(k.startswith('access-control') for k in h)          # no web page is invited in
    assert pc.ask('OPTIONS', '/hello')[0] == 501                         # as before: not a thing this helper does
    for gone in ('/library', '/people', '/library/abcd'):
        assert pc.ask('GET', gone, pc.code)[0] == 404
    s, job = pc.json('POST', '/jobs', pc.code, {'title': 'Halo', 'artist': 'Beyoncé', 'seconds': 261.6, 'key': 'abc', 'split': False})
    assert s == 200 and job['state'] == 'waiting' and forge.JOBS[job['id']].key == 'yt-abc'
    assert set(job) == {'id', 'state', 'message', 'progress', 'title', 'artist'}
    assert pc.json('POST', '/jobs', pc.code, {'artist': 'no title'}) == (400, {'error': 'bad request'})
    assert pc.json('POST', '/jobs', pc.code, b'[1]') == (400, {'error': 'bad request'})
    assert pc.json('POST', '/jobs', pc.code, b'{"title": "x", "pad": "' + b'x' * 70000 + b'"}')[0] == 400
    # The status page: no code on it any more, and nothing about a token that is not there.
    page = pc.ask('GET', '/')[2].decode()
    assert pc.code not in page and 'no token yet' in page


# ---- links

def embed_page(doc, wrap=False):
    data = json.dumps({'props': {'pageProps': {'state': {'data': {'entity': doc}}}}})
    if wrap:
        data = base64.b64encode(data.encode()).decode()
    return f'<html><head><title>Spotify</title><script>var a=1;</script></head><body><script id="__NEXT_DATA__" type="application/json">{data}</script></body></html>'


TRACK_ID = '4cOdK2wGLETKBW3PvgPWqT'
TRACK = {'type': 'track', 'name': 'Halo', 'uri': 'spotify:track:' + TRACK_ID, 'title': 'Halo', 'duration': 261640,
         'artists': [{'name': 'Beyoncé'}, {'name': 'Someone\u00a0Else'}], 'audioPreview': {'url': 'https://p.scdn.co/x'}}


def playlist(count):
    return {'type': 'playlist', 'name': 'Mix', 'trackList': [
        {'uri': f'spotify:track:{i:022d}', 'title': f'Song {i}', 'subtitle': f'Artist\u00a0{i}', 'duration': 180000 + i}
        for i in range(count)]}


def test_spotify_pages_are_read_like_the_android_app_reads_them():
    assert forge.spotify_ref('https://open.spotify.com/track/' + TRACK_ID + '?si=abc') == ('track', TRACK_ID)
    assert forge.spotify_ref('look: https://open.spotify.com/intl-de/album/' + TRACK_ID) == ('album', TRACK_ID)
    assert forge.spotify_ref('https://open.spotify.com/embed/playlist/' + TRACK_ID) == ('playlist', TRACK_ID)
    assert forge.spotify_ref('spotify:track:' + TRACK_ID) == ('track', TRACK_ID)
    assert forge.spotify_ref('https://open.spotify.com/artist/' + TRACK_ID) is None
    assert forge.spotify_ref('https://open.spotify.com/track/short') is None
    assert forge.looks_like_spotify('https://spotify.link/AbC123') and not forge.looks_like_spotify('https://youtu.be/dQw4w9WgXcQ')

    want = [{'id': TRACK_ID, 'title': 'Halo', 'artist': 'Beyoncé, Someone Else', 'durationMs': 261640}]
    assert forge.parse_embed(embed_page(TRACK), 'track', TRACK_ID) == want
    assert forge.parse_embed(embed_page(TRACK, wrap=True), 'track', TRACK_ID) == want       # the base64 kind of page
    # Found by its address when the page has no preview clip; the id is the link's when the page gives none.
    no_clip = {k: v for k, v in TRACK.items() if k != 'audioPreview'}
    assert forge.parse_embed(embed_page(no_clip), 'track', TRACK_ID) == want
    no_uri = {'name': 'Halo', 'subtitle': 'Beyoncé', 'audioPreview': {'url': 'https://p.scdn.co/x'}, 'duration': '261640'}
    assert forge.parse_embed(embed_page(no_uri), 'track', TRACK_ID) == [{**want[0], 'artist': 'Beyoncé'}]
    # A page whose data cannot be read still gives the song's name from its title.
    raw = '<html><title> Halo - song by Beyoncé </title><script>window.x = {"audioPreview": {"url": "https:\\/\\/p.scdn.co\\/x"}};</script></html>'
    assert forge.parse_embed(raw, 'track', TRACK_ID) == [{'id': TRACK_ID, 'title': 'Halo - song by Beyoncé', 'artist': '', 'durationMs': 0}]
    songs = forge.parse_embed(embed_page(playlist(3)), 'playlist', 'x' * 22)
    assert [s['title'] for s in songs] == ['Song 0', 'Song 1', 'Song 2'] and songs[2] == {
        'id': f'{2:022d}', 'title': 'Song 2', 'artist': 'Artist 2', 'durationMs': 180002}
    assert forge.parse_embed('<html><script>nothing useful here at all, just some words to be long enough</script></html>', 'track', TRACK_ID) == []
    assert forge.parse_embed(embed_page(playlist(0)), 'playlist', 'x' * 22) == []


def test_only_spotify_is_ever_fetched():
    ok = forge.spotify_address_ok
    assert ok('https://open.spotify.com/embed/track/x') and ok('https://spotify.link/abc') and ok('https://spotify.app.link/abc')
    for bad in ('http://open.spotify.com/x', 'https://localhost:47707/', 'https://127.0.0.1/', 'https://evilspotify.com/x',
                'https://spotify.com.evil.example/x', 'https://open.spotify.com@evil.example/x', 'file:///etc/passwd',
                'https://open.spotify.com:8443/x', 'https://192.168.1.1/'):
        assert not ok(bad), bad
    with pytest.raises(OSError):
        forge.spotify_get('https://evil.example/track')                 # refused before any connection


def test_a_spotify_song_link_becomes_a_job(pc, monkeypatch):
    asked = []

    def fake_get(address):
        asked.append(address)
        return address, embed_page(TRACK)
    monkeypatch.setattr(forge, 'spotify_get', fake_get)
    link = 'Listen to this! https://open.spotify.com/track/' + TRACK_ID + '?si=xyz'
    s, got = pc.json('POST', '/jobs', pc.code, {'link': link, 'split': False})
    assert s == 200 and len(got['jobs']) == 1 and got['skipped'] == 0
    job = got['jobs'][0]
    assert asked[0] == 'https://open.spotify.com/embed/track/' + TRACK_ID
    assert all(forge.spotify_address_ok(a) for a in asked) and len(asked) <= 2      # (the second asks for a cover picture)
    assert job['title'] == 'Halo' and job['artist'] == 'Beyoncé, Someone Else' and job['state'] == 'waiting'
    assert job['source'] == 'spotify:track:' + TRACK_ID
    made = forge.JOBS[job['id']]
    assert made.key == 'yt-' + TRACK_ID + '-m4a' and made.m4a and made.split is False and abs(made.seconds - 261.64) < 0.01
    assert pc.json('GET', '/jobs/' + job['id'], pc.code)[1] == job
    # The Android app asking for the same song keeps its own (Opus) copy, under the key it always used.
    s, old = pc.json('POST', '/jobs', pc.code, {'title': 'Halo', 'artist': 'Beyoncé', 'seconds': 261.6, 'key': TRACK_ID, 'split': False})
    assert s == 200 and 'jobs' not in old and forge.JOBS[old['id']].key == 'yt-' + TRACK_ID and not forge.JOBS[old['id']].m4a
    s, new = pc.json('POST', '/jobs', pc.code, {'title': 'Halo', 'artist': 'Beyoncé', 'key': TRACK_ID, 'format': 'm4a'})
    assert forge.JOBS[new['id']].key == 'yt-' + TRACK_ID + '-m4a' and forge.JOBS[new['id']].m4a


def test_a_spotify_short_link_is_followed(pc, monkeypatch):
    def fake_get(address):
        if address.startswith('https://spotify.link/'):
            return 'https://open.spotify.com/track/' + TRACK_ID + '?si=1', '<html></html>'
        return address, embed_page(TRACK)
    monkeypatch.setattr(forge, 'spotify_get', fake_get)
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'https://spotify.link/AbCd123'})
    assert s == 200 and got['jobs'][0]['source'] == 'spotify:track:' + TRACK_ID


def test_a_playlist_gives_at_most_fifty_songs(pc, monkeypatch):
    songs = playlist(60)
    songs['trackList'][3]['duration'] = 11 * 60 * 1000                  # longer than ten minutes: left out
    monkeypatch.setattr(forge, 'spotify_get', lambda address: (address, embed_page(songs)))
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'https://open.spotify.com/playlist/' + 'p' * 22, 'split': False})
    assert s == 200 and len(got['jobs']) == 50 and got['skipped'] == 10
    assert [j['title'] for j in got['jobs'][:5]] == ['Song 0', 'Song 1', 'Song 2', 'Song 4', 'Song 5']
    assert got['jobs'][0]['artist'] == 'Artist 0' and len({j['id'] for j in got['jobs']}) == 50
    assert all(forge.JOBS[j['id']].m4a for j in got['jobs'])
    # An album works the same way.
    monkeypatch.setattr(forge, 'spotify_get', lambda address: (address, embed_page(playlist(2))))
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'spotify:album:' + 'a' * 22})
    assert s == 200 and len(got['jobs']) == 2


def test_youtube_and_unknown_links(pc, monkeypatch):
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'watch this https://youtu.be/dQw4w9WgXcQ?si=abc ok', 'split': False})
    assert s == 200 and len(got['jobs']) == 1
    made = forge.JOBS[got['jobs'][0]['id']]
    assert made.video == 'dQw4w9WgXcQ' and made.key == 'ytv-dQw4w9WgXcQ-m4a' and made.m4a and made.split is False
    assert got['jobs'][0]['source'] == 'youtube:dQw4w9WgXcQ'
    # The form the Android app uses is unchanged: one job, the Opus copy.
    s, old = pc.json('POST', '/jobs', pc.code, {'url': 'https://www.youtube.com/watch?v=dQw4w9WgXcQ', 'split': False})
    assert s == 200 and forge.JOBS[old['id']].key == 'ytv-dQw4w9WgXcQ' and not forge.JOBS[old['id']].m4a
    assert pc.json('POST', '/jobs', pc.code, {'url': 'https://example.com/x'}) == (400, {'error': 'That is not a link to a YouTube video.'})

    for text in ('hello there', 'https://example.com/watch?v=dQw4w9WgXcQ', 'https://www.youtube.com/playlist?list=PL123',
                 'file:///etc/passwd', 'http://localhost:47707/'):
        s, got = pc.json('POST', '/jobs', pc.code, {'link': text})
        assert s == 400 and got['error'] == 'That is not a Spotify or YouTube link.', text
    assert pc.json('POST', '/jobs', pc.code, {'link': 'https://open.spotify.com/artist/' + 'a' * 22})[0] == 400

    # Spotify not answering, or answering with nothing, is said in plain words.
    def down(address):
        raise OSError('no route')
    monkeypatch.setattr(forge, 'spotify_get', down)
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'https://open.spotify.com/track/' + TRACK_ID})
    assert s == 502 and 'Spotify' in got['error']
    monkeypatch.setattr(forge, 'spotify_get', lambda address: (address, '<html></html>'))
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'https://open.spotify.com/album/' + 'a' * 22})
    assert s == 400 and 'No songs' in got['error']
    too_long = {**TRACK, 'duration': 700000}
    monkeypatch.setattr(forge, 'spotify_get', lambda address: (address, embed_page(too_long)))
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'https://open.spotify.com/track/' + TRACK_ID})
    assert s == 400 and '10 minutes' in got['error']


def test_clip_links():
    plain = 'https://www.tiktok.com/@_/video/7106798200794926362'
    for url in ('https://www.tiktok.com/@some.one_1/video/7106798200794926362?is_from_webapp=1&x=2', 'https://m.tiktok.com/v/7106798200794926362.html',
                'https://tiktok.com/@a/photo/7106798200794926362', 'look at this https://www.tiktok.com/@a/video/7106798200794926362 wow'):
        assert forge.link_clip(url) == plain, url
    assert forge.link_clip('https://vm.tiktok.com/ZTR45GpSF/') == 'https://vm.tiktok.com/ZTR45GpSF'
    assert forge.link_clip('https://www.tiktok.com/t/ZTRC5xgJp/?a=b') == 'https://www.tiktok.com/t/ZTRC5xgJp'
    for url in ('https://www.tiktok.com/@someone', 'https://www.tiktok.com/@someone/live', 'https://www.tiktok.com/music/x-123456', 'https://tiktok.com.evil.com/@a/video/7106798200794926362',
                'https://evil.com/@a/video/7106798200794926362', 'file://www.tiktok.com/@a/video/7106798200794926362', 'https://vm.tiktok.com/', 'hello'):
        assert forge.link_clip(url) is None, url


def test_clip_names():
    assert forge.clip_name({'track': 'Big Fun', 'artists': ['A', 'B'], 'uploader': 'x'}) == ('Big Fun', 'A, B')
    assert forge.clip_name({'track': 'original sound - x', 'title': 'So good #fyp  @bob', 'channel': 'Xavier'}) == ('So good', 'Xavier')
    assert forge.clip_name({'title': 'TikTok video #123', 'uploader': 'x'}) == ('Clip by x', 'x')
    assert forge.clip_name({}) == ('Clip', '')


def test_a_clip_becomes_a_song(pc, fakes):
    fakes.gives = 'song.mp4'
    link = {'link': 'https://www.tiktok.com/@a/video/7106798200794926362', 'split': False}
    for turn in range(2):               # the second time it is still here
        job = pc.json('POST', '/jobs', pc.code, link)[1]['jobs'][0]
        assert job['state'] == 'done' and job['song'] == 'song.m4a' and job['title'] == 'Big Tune' and job['artist'] == 'Maker' and job['seconds'] == 45
        assert not job.get('video') and 'source' not in job and len(fakes.downloads) == 1


@pytest.mark.parametrize('seconds,ok', [(300, True), (302, False)])
def test_a_clip_has_a_longest_length(pc, fakes, seconds, ok):
    fakes.clip_seconds = seconds
    job = pc.json('POST', '/jobs', pc.code, {'link': 'https://vm.tiktok.com/ZTR45GpSF/'})[1]['jobs'][0] if ok else None
    if not ok:
        job = pc.json('POST', '/jobs', pc.code, {'link': 'https://vm.tiktok.com/ZTR45GpSF/', 'split': False})[1]['jobs'][0]
        assert job['state'] == 'error' and job['error'] == 'That video is longer than 5 minutes.' and not fakes.downloads
    else:
        assert fakes.downloads


@pytest.mark.parametrize('seconds,ok', [(7, False), (10, True), (None, True)])
def test_a_clip_has_a_shortest_length(pc, fakes, seconds, ok):
    fakes.clip_seconds = seconds
    job = pc.json('POST', '/jobs', pc.code, {'link': 'https://vm.tiktok.com/ZTR45GpSF/', 'split': False})[1]['jobs'][0]
    assert bool(fakes.downloads) is ok
    if not ok:
        assert job['state'] == 'error' and job['error'] == 'That video is shorter than 10 seconds.'


def test_a_clip_that_fails_says_so_plainly(pc, fakes, monkeypatch):
    def down(url):
        raise RuntimeError('ERROR: [TikTok] 123: Your IP address is blocked')
    monkeypatch.setattr(forge, 'look_clip', down)
    job = pc.json('POST', '/jobs', pc.code, {'link': 'https://vm.tiktok.com/ZTR45GpSF/', 'split': False})[1]['jobs'][0]
    assert job['state'] == 'error' and 'could not be fetched' in job['error'] and 'iktok' not in job['error'].lower()


def test_the_web_gets_m4a_and_android_keeps_opus(pc, fakes):
    """YouTube handed over Opus: for the web game it is converted to AAC in .m4a; for Android it is left alone."""
    fakes.gives = 'song.webm'
    s, got = pc.json('POST', '/jobs', pc.code, {'link': 'https://youtu.be/dQw4w9WgXcQ', 'split': False})
    job = forge.JOBS[got['jobs'][0]['id']]
    args = fakes.ffmpeg[0]
    assert [m for _, m in fakes.downloads] == [True] and len(fakes.ffmpeg) == 1
    assert args[args.index('-c:a') + 1] == 'aac' and args[args.index('-b:a') + 1] == '160k' and args[args.index('-ac') + 1] == '2'
    assert args[-1].endswith('song.m4a') and sorted(os.listdir(job.folder)) == ['done.json', 'song.m4a']
    done = got['jobs'][0]
    assert done == pc.json('GET', '/jobs/' + job.id, pc.code)[1]
    assert done['state'] == 'done' and done['song'] == 'song.m4a' and done['audioType'] == 'audio/mp4'
    assert done['title'] == 'Never Gonna' and done['artist'] == 'Rick' and done['seconds'] == 212 and done['durationMs'] == 212000
    s, h, sound = pc.ask('GET', f'/jobs/{job.id}/file/song.m4a', pc.code)
    assert s == 200 and sound.startswith(b'AAC made from SOUND of ')
    # Asked again, the finished .m4a is handed back without another download or conversion.
    s, again = pc.json('POST', '/jobs', pc.code, {'url': 'https://youtu.be/dQw4w9WgXcQ', 'split': False, 'format': 'm4a'})
    assert again['state'] == 'done' and again['song'] == 'song.m4a' and len(fakes.downloads) == 1 and len(fakes.ffmpeg) == 1

    # The Android app's request for the very same video: its own folder, Opus as before, nothing converted.
    s, old = pc.json('POST', '/jobs', pc.code, {'url': 'https://youtu.be/dQw4w9WgXcQ', 'split': False})
    android = forge.JOBS[old['id']]
    assert android.folder != job.folder and [m for _, m in fakes.downloads] == [True, False] and len(fakes.ffmpeg) == 1
    assert old['song'] == 'song.webm' and old['audioType'] == 'audio/webm' and old['stems'] == []

    # YouTube's own m4a is kept exactly as it came.
    fakes.gives = 'song.m4a'
    s, got = pc.json('POST', '/jobs', pc.code, {'title': 'Halo', 'artist': 'Beyoncé', 'seconds': 261.6, 'key': TRACK_ID,
                                                'split': False, 'format': 'm4a'})
    assert got['song'] == 'song.m4a' and len(fakes.ffmpeg) == 1 and got['seconds'] == 262
    assert (forge.JOBS[got['id']].folder / 'song.m4a').read_bytes().startswith(b'SOUND of ')


# ---- the song library on GitHub

class FakeGitHub:
    """A private repository on GitHub, as far as the helper can tell. Stands in for forge.github."""

    def __init__(self, repo=forge.DEFAULT_REPO, token=TOKEN):
        self.repo, self.token, self.files, self.calls, self.commits = repo, token, {}, [], []
        self.conflicts = 0          # the next so many changes are answered "409: someone else got there first"
        self.down = False           # no network
        self.read_only = False
        self.hide_permissions = False
        self.version = 0

    def put(self, path, doc):
        self.files[path] = doc if isinstance(doc, bytes) else json.dumps(doc).encode()
        self.version += 1

    def get(self, path):
        return json.loads(self.files[path])

    @staticmethod
    def sha(data):
        return hashlib.sha1(b'blob ' + data).hexdigest()

    def __call__(self, method, path, token, body=None, headers=None, timeout=30):
        self.calls.append((method, path))
        assert timeout and 'Bearer' not in path
        if self.down:
            raise OSError('Network is unreachable')
        if token != self.token:
            return 401, {}, b'{"message": "Bad credentials"}'
        base = f'/repos/{self.repo}'
        if not path.startswith(base):
            return 404, {}, b'{"message": "Not Found"}'
        rest = path[len(base):]
        if rest == '':
            about = {'full_name': self.repo, **({} if self.hide_permissions else {'permissions': {'push': not self.read_only}})}
            return 200, {}, json.dumps(about).encode()
        if rest.startswith('/git/blobs/') and method == 'GET':
            for data in self.files.values():
                if self.sha(data) == rest[len('/git/blobs/'):]:
                    return 200, {}, json.dumps({'encoding': 'base64', 'content': base64.encodebytes(data).decode()}).encode()
            return 404, {}, b'{"message": "Not Found"}'
        if rest.startswith('/git/matching-refs/heads/online/') and method == 'GET':
            who = rest.rsplit('/', 1)[1]
            on = getattr(self, 'online', {})
            return 200, {}, json.dumps([{'ref': 'refs/heads/online/' + w, 'object': {'sha': o[0]}} for w, o in on.items() if w.startswith(who)]).encode()
        if rest.startswith('/git/commits/') and method == 'GET' and any(o[0] == rest.rsplit('/', 1)[1] for o in getattr(self, 'online', {}).values()):
            at = next(o[1] for o in self.online.values() if o[0] == rest.rsplit('/', 1)[1])
            return 200, {}, json.dumps({'committer': {'date': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime(at))}}).encode()
        assert rest.startswith('/contents'), rest
        name = rest[len('/contents'):].split('?')[0].lstrip('/')
        deep = name + '/' if name else ''
        if method == 'GET':
            assert rest.endswith('?ref=main'), rest
            etag = f'"v{self.version}-{name}"'
            if (headers or {}).get('If-None-Match') == etag:
                return 304, {'etag': etag}, b''
            if name in self.files:
                data = self.files[name]
                return 200, {'etag': etag}, json.dumps({'type': 'file', 'name': name.split('/')[-1], 'sha': self.sha(data), 'size': len(data),
                                                        'content': base64.encodebytes(data).decode() if len(data) < 1_000_000 else '',
                                                        'encoding': 'base64'}).encode()
            inside = [p for p in self.files if p.startswith(deep) and '/' not in p[len(deep):]]
            folders = {p[len(deep):].split('/')[0] for p in self.files if p.startswith(deep) and '/' in p[len(deep):]}
            if not inside and not folders and name:
                return 404, {}, b'{"message": "Not Found"}'
            listing = [{'type': 'file', 'name': p.split('/')[-1], 'sha': self.sha(self.files[p]), 'size': len(self.files[p])} for p in sorted(inside)]
            listing += [{'type': 'dir', 'name': d, 'sha': hashlib.sha1(repr(sorted((p, self.sha(v)) for p, v in self.files.items() if p.startswith(deep + d + '/'))).encode()).hexdigest()} for d in sorted(folders)]
            return 200, {'etag': etag}, json.dumps(listing).encode()
        assert body['branch'] == 'main' and body['message']
        if self.read_only:
            return 403, {}, b'{"message": "Resource not accessible by personal access token"}'
        if self.conflicts:
            self.conflicts -= 1
            return 409, {}, b'{"message": "is at abc but expected def"}'
        have = self.sha(self.files[name]) if name in self.files else None
        if method == 'PUT':
            if have and 'sha' not in body:
                return 422, {}, b'{"message": "Invalid request. \\"sha\\" wasn\'t supplied."}'
            if body.get('sha') != have:
                return 409, {}, b'{"message": "does not match"}'
            self.put(name, base64.b64decode(body['content']))
            self.commits.append(('PUT', name))
            return (200 if have else 201), {}, json.dumps({'content': {'sha': self.sha(self.files[name])}}).encode()
        if method == 'DELETE':
            if not have:
                return 404, {}, b'{"message": "Not Found"}'
            if body.get('sha') != have:
                return 409, {}, b'{"message": "does not match"}'
            del self.files[name]
            self.version += 1
            self.commits.append(('DELETE', name))
            return 200, {}, b'{}'
        raise AssertionError(method)


@pytest.fixture
def hub(pc, fakes, monkeypatch):
    h = FakeGitHub()
    monkeypatch.setattr(forge, 'github', h)
    h.real_push_keys = forge.push_keys
    monkeypatch.setattr(forge, 'push_keys', lambda: None)      # notifications are off unless a test asks for them
    assert forge.set_library_token(TOKEN) == ''
    return h


def web_id(data):
    return 'web' + hashlib.sha1(data).hexdigest()[:16]


def test_a_youtube_request_end_to_end(pc, fakes, hub):
    fakes.sound['https://www.youtube.com/watch?v=dQw4w9WgXcQ'] = sound = b'\x00\x01M4A bytes of the song' * 500
    hub.put('requests/req_1234.json', {'link': 'https://youtu.be/dQw4w9WgXcQ?si=x', 'by': 'Sam', 'at': 1700000000000})
    before = int(time.time() * 1000)
    assert forge.check_mailbox(threads=False) == forge.POLL_SECONDS

    sid = web_id(sound)
    assert sid == 'web' + hashlib.sha1(sound).hexdigest()[:16] and len(sid) == 19
    assert hub.files[f'songs/{sid}/audio.m4a'] == sound
    meta = hub.get(f'songs/{sid}/meta.json')
    assert meta.pop('added') >= before
    assert meta == {'id': sid, 'title': 'Never Gonna', 'artist': 'Rick', 'durationMs': 212000, 'audioType': 'audio/mp4', 'by': 'Sam',
                    'video': 'dQw4w9WgXcQ'}                              # no cover: it did not come from Spotify
    status = hub.get('status/req_1234.json')
    assert status['state'] == 'done' and status['songs'] == [
        {'id': sid, 'title': 'Never Gonna', 'artist': 'Rick', 'video': 'dQw4w9WgXcQ', 'sources': []}]      # a direct link: no choice to offer
    assert status['message'] and status['at'] >= before and 'error' not in status
    assert 'requests/req_1234.json' not in hub.files                    # taken out of the mailbox
    assert f'songs/{sid}/levels.json' not in hub.files                  # levels are the phones' business
    # In order: said "working" first, then the song, then "done", then the request was removed. Few commits.
    assert hub.commits[0] == ('PUT', 'status/req_1234.json') and hub.commits[-1] == ('DELETE', 'requests/req_1234.json')
    assert hub.commits[-2] == ('PUT', 'status/req_1234.json')
    assert hub.commits.index(('PUT', f'songs/{sid}/audio.m4a')) < hub.commits.index(('PUT', f'songs/{sid}/meta.json'))
    assert len(hub.commits) <= 7
    assert fakes.downloads == [('https://www.youtube.com/watch?v=dQw4w9WgXcQ', True)]       # asked for as .m4a
    assert forge.LIBRARY['ok'] is True

    # Nothing new: the next looks are answered "nothing changed" and change nothing.
    hub.calls.clear()
    commits = len(hub.commits)
    forge.check_mailbox(threads=False)
    forge.check_mailbox(threads=False)
    assert len(hub.commits) == commits and len(fakes.downloads) == 1
    assert [c[1] for c in hub.calls] == [f'/repos/{forge.DEFAULT_REPO}/contents?ref=main'] * 2      # two free "nothing changed"s


def test_each_step_of_a_single_song_is_said_once(pc, fakes, hub, monkeypatch):
    said = []
    real = forge.gh_write

    def spy(path, data, message, **more):
        if path.startswith('status/'):
            said.append((json.loads(data)['state'], json.loads(data)['message']))
        return real(path, data, message, **more)
    monkeypatch.setattr(forge, 'gh_write', spy)
    hub.put('requests/abcd.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert said == [('working', 'Finding it'), ('working', 'Saving to your library'), ('done', 'Your song is in your library.')]


def test_a_playlist_with_one_song_that_fails(pc, fakes, hub, monkeypatch):
    monkeypatch.setattr(forge, 'spotify_get', lambda address: (address, embed_page(playlist(3))))
    fakes.fail_titles = {'Song 1'}
    hub.put('requests/list-1.json', {'link': 'https://open.spotify.com/playlist/' + 'p' * 22, 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    status = hub.get('status/list-1.json')
    assert status['state'] == 'done' and [s['title'] for s in status['songs']] == ['Song 0', 'Song 2']
    assert 'Song 1' in status['message'] and '2 of 3' in status['message'] and 'No good match' in status['message']
    for song in status['songs']:
        assert song['id'].startswith('web') and hub.get(f'songs/{song["id"]}/meta.json')['title'] == song['title']
        assert f'songs/{song["id"]}/audio.m4a' in hub.files
    assert hub.get(f'songs/{status["songs"][0]["id"]}/meta.json')['artist'] == 'Artist 0'
    assert hub.get(f'songs/{status["songs"][0]["id"]}/meta.json')['durationMs'] == 180000
    assert len([p for p in hub.files if p.endswith('audio.m4a')]) == 2 and 'requests/list-1.json' not in hub.files
    # Every song of the list failing is an error, said plainly.
    fakes.fail_titles = {'Song 0', 'Song 1', 'Song 2'}
    forge.JOBS.clear()
    for folder in os.listdir(os.path.join(pc.folder, 'songs')):
        shutil.rmtree(os.path.join(pc.folder, 'songs', folder))
    hub.put('requests/list-2.json', {'link': 'https://open.spotify.com/playlist/' + 'p' * 22, 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    status = hub.get('status/list-2.json')
    assert status['state'] == 'error' and status['songs'] == [] and 'Song 2' in status['error'] and 'requests/list-2.json' not in hub.files


def test_a_bad_link_is_answered_and_removed(pc, fakes, hub):
    hub.put('requests/bad-link.json', {'link': 'https://example.com/not-a-song', 'by': 'me', 'at': 1})
    hub.put('requests/no-link.json', {'by': 'me'})
    hub.put('requests/not-json.json', b'this is not json')
    hub.put('requests/a-list.json', [1, 2, 3])
    forge.check_mailbox(threads=False)
    forge.check_mailbox(threads=False)                                   # (three at a time)
    bad = hub.get('status/bad-link.json')
    assert bad['state'] == 'error' and bad['error'] == bad['message'] == 'That is not a Spotify or YouTube link.' and bad['songs'] == []
    for name in ('no-link', 'not-json', 'a-list'):
        assert hub.get(f'status/{name}.json')['state'] == 'error' and hub.get(f'status/{name}.json')['error']
    assert not [p for p in hub.files if p.startswith('requests/') or p.startswith('songs/')]
    assert fakes.downloads == []


def test_request_names_that_are_not_proper_are_left_alone(pc, fakes, hub):
    odd = ['requests/abc.json', 'requests/' + 'x' * 41 + '.json', 'requests/has space.json', 'requests/dots..json',
           'requests/semi;x.json', 'requests/good-one.txt', 'requests/README.md', 'requests/abcd', 'requests/sub/abcd.json',
           'requests/caf\u00e9s.json', 'requests/..json']
    for path in odd:
        hub.put(path, {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert sorted(p for p in hub.files) == sorted(odd) and hub.commits == [] and fakes.downloads == []
    assert forge.REQUEST_ID.fullmatch('abcd') and forge.REQUEST_ID.fullmatch('A-b_9' * 8) and not forge.REQUEST_ID.fullmatch('abcd\n')
    # A proper one next to them is handled.
    hub.put('requests/good_one-1.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert hub.get('status/good_one-1.json')['state'] == 'done' and 'requests/good_one-1.json' not in hub.files
    assert sorted(p for p in hub.files if p.startswith('requests/')) == sorted(odd)


def test_a_song_already_in_the_library_is_not_uploaded_twice(pc, fakes, hub):
    sound = b'SOUND of https://www.youtube.com/watch?v=dQw4w9WgXcQ'
    sid = web_id(sound)
    hub.put(f'songs/{sid}/audio.m4a', sound)
    hub.put(f'songs/{sid}/meta.json', {'id': sid, 'title': 'Named by a phone', 'artist': 'X', 'by': 'Sam'})
    hub.put(f'songs/{sid}/levels.json', {'maker': 3})
    hub.put('requests/again.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert not [c for c in hub.commits if c[1].startswith('songs/')]    # nothing about the song was written
    assert hub.get(f'songs/{sid}/meta.json')['title'] == 'Named by a phone' and hub.get(f'songs/{sid}/levels.json') == {'maker': 3}
    status = hub.get('status/again.json')
    assert status['state'] == 'done' and status['songs'][0]['id'] == sid
    # The sound is there but its details are not: only the details are added.
    del hub.files[f'songs/{sid}/meta.json']
    hub.commits.clear()
    hub.put('requests/again2.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert [c for c in hub.commits if c[1].startswith('songs/')] == [('PUT', f'songs/{sid}/meta.json')]
    assert hub.files[f'songs/{sid}/audio.m4a'] == sound and len(fakes.downloads) == 1
    # A phone put the very same file there in the instant between the look and the save: kept, not an error.
    assert forge.gh_write(f'songs/{sid}/audio.m4a', b'other', 'x') is False and hub.files[f'songs/{sid}/audio.m4a'] == sound


def test_when_someone_else_changes_the_library_at_the_same_moment(pc, fakes, hub):
    hub.conflicts = 3                                                     # three "409"s, then it goes through
    hub.put('requests/busy.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert hub.get('status/busy.json')['state'] == 'done' and 'requests/busy.json' not in hub.files
    assert len([p for p in hub.files if p.endswith('audio.m4a')]) == 1 and hub.conflicts == 0
    # It does not try for ever: the request stays, and is tried again later rather than at once.
    hub.conflicts = 10 ** 6
    hub.put('requests/stuck.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert 'requests/stuck.json' in hub.files and forge._BOX['tries']['stuck'][0] == 1 and not forge._BOX['active']
    calls = len(hub.calls)
    forge.check_mailbox(threads=False)
    assert len(hub.calls) <= calls + 2                                   # a look, but no new attempt yet
    hub.conflicts = 0
    forge._BOX['tries']['stuck'] = (1, time.time() - 1)                   # the wait is over
    forge.check_mailbox(threads=False)
    assert hub.get('status/stuck.json')['state'] == 'done' and 'requests/stuck.json' not in hub.files
    assert len(fakes.downloads) == 1                                     # and the song was not fetched twice


def test_trouble_with_github_never_stops_the_helper(pc, fakes, hub):
    hub.put('requests/wait.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    # No network.
    hub.down = True
    assert forge.check_mailbox(threads=False) >= 30
    assert forge.LIBRARY['ok'] is False and 'could not reach GitHub' in forge.LIBRARY['message']
    assert 'could not reach GitHub' in pc.ask('GET', '/')[2].decode()
    hub.down = False
    # A token GitHub does not accept.
    hub.token = 'another-token'
    assert forge.check_mailbox(threads=False) >= 60
    assert forge.LIBRARY['ok'] is False and 'did not accept the token' in forge.LIBRARY['message']
    assert 'did not accept the token' in pc.ask('GET', '/')[2].decode()
    hub.token = TOKEN
    # The repository is not there (or the token is for another one).
    hub.repo = 'someone/else'
    forge.check_mailbox(threads=False)
    assert forge.LIBRARY['ok'] is False and 'cannot find the library' in forge.LIBRARY['message']
    hub.repo = forge.DEFAULT_REPO
    # A token that may only read.
    hub.read_only = True
    forge._BOX['repo_ok'] = None
    forge.check_mailbox(threads=False)
    assert forge.LIBRARY['ok'] is False and 'but not change it' in forge.LIBRARY['message']
    hub.hide_permissions = True                                          # GitHub does not always say so beforehand
    forge.check_mailbox(threads=False)
    assert forge._BOX['trouble'] and 'not allowed to change' in forge._BOX['trouble'][0]
    assert 'not allowed to change' in pc.ask('GET', '/')[2].decode() and 'requests/wait.json' in hub.files
    hub.hide_permissions = False
    hub.read_only = False
    # GitHub says "slow down", or answers nonsense, or the stand-in itself blows up.
    for answer, least in (((403, {'x-ratelimit-remaining': '0', 'x-ratelimit-reset': str(int(time.time()) + 900)}, b'{}'), 600),
                          ((429, {'retry-after': '120'}, b'{}'), 120), ((500, {}, b'<html>oops'), 30), ((200, {}, b'not json'), 0)):
        forge.github = lambda *a, _answer=answer, **k: _answer
        assert forge.check_mailbox(threads=False) >= least
    assert forge.LIBRARY['ok'] is True                                   # nonsense with a 200 reads as "no requests"

    def explode(*a, **k):
        raise ValueError('something nobody expected, with ' + TOKEN)
    forge.github = explode
    assert forge.check_mailbox(threads=False) >= 30 and forge.LIBRARY['ok'] is False
    # Afterwards everything works again, and the request that waited all this time is done.
    forge.github = hub
    forge._BOX['tries'].clear()
    forge.check_mailbox(threads=False)
    assert forge.LIBRARY['ok'] is True and hub.get('status/wait.json')['state'] == 'done' and 'requests/wait.json' not in hub.files
    # The token was never written to the log or shown on the page.
    assert TOKEN not in pc.log() and TOKEN[-12:] not in pc.log() and TOKEN not in pc.ask('GET', '/')[2].decode()


def test_the_pc_looks_less_often_when_the_allowance_runs_low(pc, fakes, hub, monkeypatch):
    """The phones use the same key. What is left of the hour is theirs first; once it is full again the PC is as quick as before."""
    left, reset, limit = [5000], [time.time() + 900], '5000'

    def answer(*a, **k):
        status, headers, data = hub(*a, **k)
        return status, {**headers, 'x-ratelimit-limit': limit, 'x-ratelimit-remaining': str(left[0]), 'x-ratelimit-reset': str(int(reset[0]))}, data
    monkeypatch.setattr(forge, 'github', answer)
    monkeypatch.setattr(forge, '_LEFT', {'share': 1.0, 'reset': 0.0})
    waits = []
    for n in (5000, 2100, 1900, 900, 400, 1):
        left[0] = n
        waits.append(forge.check_mailbox(threads=False) / forge.POLL_SECONDS)
    assert waits == [1, 1, 3, 8, 20, 20]
    reset[0] = time.time() - 1                                           # a new hour
    assert forge.check_mailbox(threads=False) == forge.POLL_SECONDS
    forge.note_left({}), forge.note_left({'x-ratelimit-limit': 'x', 'x-ratelimit-remaining': '1'})       # answers that say nothing change nothing
    assert forge.pace() == forge.POLL_SECONDS


def test_no_token_means_no_calls(pc, fakes, monkeypatch):
    def nothing(*a, **k):
        raise AssertionError('GitHub must not be called without a token')
    monkeypatch.setattr(forge, 'github', nothing)
    assert forge.check_mailbox(threads=False) == forge.POLL_SECONDS
    assert forge.LIBRARY['ok'] is None and forge.library_config() == (forge.DEFAULT_REPO, '')
    assert 'Not connected: no token yet' in pc.ask('GET', '/')[2].decode()


def test_songs_over_40_mb_are_refused(pc, fakes, hub, monkeypatch):
    monkeypatch.setattr(forge, 'MAX_LIBRARY_AUDIO', 1000)                # the same rule, with a small number
    fakes.sound['https://www.youtube.com/watch?v=dQw4w9WgXcQ'] = b'x' * 1001
    hub.put('requests/huge.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    status = hub.get('status/huge.json')
    assert status['state'] == 'error' and 'too big for the library (over 40 MB)' in status['error'] and status['songs'] == []
    assert not [p for p in hub.files if p.startswith('songs/')] and 'requests/huge.json' not in hub.files
    # Exactly at the limit is fine.
    fakes.sound['https://www.youtube.com/watch?v=dQw4w9WgXcQ'] = b'y' * 1000
    forge.JOBS.clear()
    shutil.rmtree(os.path.join(pc.folder, 'songs'))
    hub.put('requests/fits.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    forge.check_mailbox(threads=False)
    assert hub.get('status/fits.json')['state'] == 'done'


def test_the_real_limit_is_40_mb():
    assert forge.MAX_LIBRARY_AUDIO == 40_000_000


def test_old_status_notes_are_removed(pc, fakes, hub):
    now = int(time.time() * 1000)
    hub.put('status/old-one.json', {'state': 'done', 'message': 'x', 'songs': [], 'at': now - 25 * 3600 * 1000})
    hub.put('status/new-one.json', {'state': 'done', 'message': 'x', 'songs': [], 'at': now - 23 * 3600 * 1000})
    hub.put('status/no-time.json', {'state': 'done'})
    hub.put('status/README.md', b'notes')
    forge._BOX['cleaned'] = 0                                            # it is time for the hourly tidy
    forge.check_mailbox(threads=False)
    assert sorted(p for p in hub.files) == ['status/README.md', 'status/new-one.json', 'status/no-time.json']
    assert hub.commits == [('DELETE', 'status/old-one.json')]


def test_the_token_form_is_for_this_pc_only_and_never_shows_the_token(pc, fakes, monkeypatch):
    hub = FakeGitHub()
    monkeypatch.setattr(forge, 'github', hub)
    form = {'Content-Type': 'application/x-www-form-urlencoded'}
    local = {**form, 'Host': f'localhost:{pc.port}', 'Origin': f'http://localhost:{pc.port}'}
    body = ('token=' + TOKEN).encode()

    # Not from another web site through the owner's browser, not through a proxy, not under another name.
    for sneaky in ({**form, 'Host': f'localhost:{pc.port}', 'Origin': 'https://evil.example'},
                   {**form, 'Host': f'localhost:{pc.port}', 'Origin': 'null'},
                   {**form, 'Host': f'localhost:{pc.port}', 'Sec-Fetch-Site': 'cross-site'},
                   {**form, 'Host': 'evil.example'}, {**form, 'Host': '192.168.1.10:47707'},
                   {**local, 'X-Forwarded-For': '203.0.113.9'}):
        assert pc.json('POST', '/library-token', pc.code, body, headers=sneaky) == (403, {'error': 'open this page on the PC itself'})
    assert forge.library_config()[1] == ''

    # Another device on the home network is refused whatever it says about itself.
    def handler(address, headers):
        h = forge.Handler.__new__(forge.Handler)
        h.client_address, h.headers = (address, 5555), headers
        return h
    assert handler('127.0.0.1', {'Host': 'localhost:47707'}).on_this_pc()
    assert handler('127.0.0.1', {'Host': '127.0.0.1:47707', 'Origin': 'http://127.0.0.1:47707'}).on_this_pc()
    assert not handler('192.168.1.20', {'Host': 'localhost:47707'}).on_this_pc()
    assert not handler('192.168.1.20', {'Host': '127.0.0.1:47707', 'Origin': 'http://localhost:47707'}).on_this_pc()
    assert not handler('127.0.0.1', {}).on_this_pc()

    # From the page itself it is kept. No code is needed (it is a form in a browser), and nothing echoes it.
    s, h, answer = pc.ask('POST', '/library-token', None, body, headers=local)
    assert s == 303 and h['location'] == '/' and answer == b'' and TOKEN not in str(h)
    assert forge.library_config() == (forge.DEFAULT_REPO, TOKEN)
    assert json.load(open(os.path.join(pc.folder, 'config.json')))['code'] == pc.code       # the code is untouched
    page = pc.ask('GET', '/')[2].decode()
    assert TOKEN not in page and TOKEN[-5:] not in page and 'ending in ' + TOKEN[-4:] in page
    forge.check_mailbox(threads=False)
    page = pc.ask('GET', '/')[2].decode()
    assert 'Connected.' in page and TOKEN not in page and TOKEN[-5:] not in page
    for path in ('/hello', '/jobs/x'):
        assert TOKEN[-4:] not in pc.ask('GET', path, pc.code)[2].decode()
    assert TOKEN not in pc.log()

    # Something that is not a token is refused with a note that does not repeat it; the old one stays.
    s, h, answer = pc.ask('POST', '/library-token', None, b'token=hello+there%3Cscript%3E', headers=local)
    assert s == 303 and h['location'].startswith('/?note=') and 'hello' not in h['location'] and answer == b''
    assert 'does not look like a GitHub token' in pc.ask('GET', h['location'])[2].decode()
    assert pc.ask('POST', '/library-token', None, b'token=' + b'x' * 5000, headers=local)[0] == 400
    assert forge.library_config()[1] == TOKEN
    # An empty box forgets it.
    assert pc.ask('POST', '/library-token', None, b'token=', headers=local)[0] == 303
    assert forge.library_config()[1] == '' and 'no token yet' in pc.ask('GET', '/')[2].decode()


def test_the_token_only_ever_goes_to_github(pc, monkeypatch):
    """The real forge.github: where it sends the token, and what it sends with it."""
    sent = []

    class Answer:
        status, headers = 200, {'ETag': '"abc"'}

        def read(self, *a):
            return b'[]'

        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

    class Opener:
        def open(self, req, timeout=None):
            sent.append(req)
            return Answer()
    monkeypatch.undo()                                                    # the real forge.github again
    monkeypatch.setattr(forge.urllib.request, 'build_opener', lambda *handlers: sent.append(handlers) or Opener())
    status, headers, data = forge.github('GET', '/repos/a/b/contents/requests?ref=main', TOKEN, headers={'If-None-Match': '"x"'})
    assert (status, headers, data) == (200, {'etag': '"abc"'}, b'[]')
    handlers, req = sent
    assert handlers == (forge._NoRedirect,)                              # a redirect is never followed with the token
    assert req.full_url == 'https://api.github.com/repos/a/b/contents/requests?ref=main' and req.get_method() == 'GET'
    got = {k.lower(): v for k, v in req.header_items()}
    assert got['authorization'] == 'Bearer ' + TOKEN and got['accept'] == 'application/vnd.github+json'
    assert got['x-github-api-version'] == '2022-11-28' and got['user-agent'].startswith('cobra-keys-forge')
    assert got['if-none-match'] == '"x"'


def test_the_mailbox_with_the_real_queue_and_threads(pc, fakes, hub, monkeypatch):
    """As it runs for real: requests in their own threads, songs through the worker, each step said once."""
    monkeypatch.undo()
    monkeypatch.setenv('COBRA_FORGE_HOME', pc.folder)
    monkeypatch.setattr(forge, 'CONFLICT_PAUSE', 0)
    monkeypatch.setattr(forge, 'silent_share', lambda song: 0.0)      # its song is made up
    monkeypatch.setattr(forge, 'github', hub)
    monkeypatch.setattr(forge, '_CLEAN', {'on': False, 'next': None, 'seen': None})     # only its own test clears out songs
    monkeypatch.setattr(forge, '_BOX', {'etag': None, 'repo_ok': None, 'active': set(), 'tries': {}, 'given_up': set(),
                                        'cleaned': time.time(), 'for': None, 'trouble': None})
    go = threading.Event()

    def slow_download(url, folder, say, m4a=False):
        say('Downloading the song', 0.1)
        assert go.wait(20)
        (folder / 'song.m4a').write_bytes(b'SOUND of ' + url.encode())
        return folder / 'song.m4a'
    monkeypatch.setattr(forge, 'look', fakes.look)
    monkeypatch.setattr(forge, 'download', slow_download)
    threading.Thread(target=forge.worker, daemon=True).start()
    hub.put('requests/real-1.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'me', 'at': 1})
    hub.put('requests/real-2.json', {'link': 'not a link', 'by': 'me', 'at': 1})
    assert forge.check_mailbox() == forge.POLL_SECONDS                  # comes straight back: the work is elsewhere

    def until(test):
        for _ in range(200):
            if test():
                return True
            time.sleep(0.05)
        return False
    assert until(lambda: 'status/real-1.json' in hub.files and hub.get('status/real-1.json')['message'] == 'Downloading')
    assert hub.get('status/real-1.json')['state'] == 'working' and 'requests/real-1.json' in hub.files
    forge.check_mailbox()                                                # looking again does not start it twice
    go.set()
    assert until(lambda: not [p for p in hub.files if p.startswith('requests/')] and not forge._BOX['active'])
    assert hub.get('status/real-1.json')['state'] == 'done' and hub.get('status/real-2.json')['state'] == 'error'
    assert len([p for p in hub.files if p.endswith('audio.m4a')]) == 1
    said = [c for c in hub.commits if c == ('PUT', 'status/real-1.json')]
    assert len(said) == 4                                                # finding, downloading, saving, done


# ---- the icon by the clock and the window (what can be checked without a screen)

def test_nothing_for_the_window_is_loaded_unless_it_is_shown():
    code = ("import sys, forge; bad = [m for m in ('tkinter', 'pystray', 'PIL', 'webbrowser') if m in sys.modules]; "
            "print(bad, forge.wants_gui())")
    env = {k: v for k, v in os.environ.items() if not k.startswith('COBRA_FORGE_')}
    out = subprocess.run([sys.executable, '-c', code], cwd=HERE, env=env, capture_output=True, text=True, timeout=60)
    assert out.stdout.strip() == f"[] {os.name == 'nt'}", out.stdout + out.stderr
    for extra, want in (({'COBRA_FORGE_GUI': '1'}, True), ({'COBRA_FORGE_NO_GUI': '1'}, False),
                        ({'COBRA_FORGE_GUI': '1', 'COBRA_FORGE_NO_GUI': '1'}, False)):
        out = subprocess.run([sys.executable, '-c', 'import forge; print(forge.wants_gui())'], cwd=HERE,
                             env={**env, **extra}, capture_output=True, text=True, timeout=60)
        assert out.stdout.strip() == str(want)


def test_the_icon_says_how_things_stand(pc, monkeypatch):
    def state():
        s = forge.helper_state()
        return s['kind'], s['words']
    assert state() == ('off', 'Cobra Keys helper: library not connected')              # no token yet
    monkeypatch.setattr(forge, 'github', FakeGitHub())
    forge.set_library_token(TOKEN)
    assert state() == ('ok', 'Cobra Keys helper: checking the library')
    forge.LIBRARY.update(ok=True, message='Connected.')
    assert state() == ('ok', 'Cobra Keys helper: connected')
    assert forge.library_words() == (f'Connected.  (token ending in {TOKEN[-4:]})', True)
    assert forge.job_lines() == 'No songs asked for yet.'
    one = forge.Job('yt-one', 'Halo', 'Beyoncé', 261)
    forge.JOBS[one.id] = one
    assert state() == ('busy', 'Cobra Keys helper: working on 1 song')
    two = forge.Job('yt-two', 'Song Two', '', 100)
    two.state, two.message, two.progress = 'working', 'Downloading the song', 0.42
    forge.JOBS[two.id] = two
    assert state() == ('busy', 'Cobra Keys helper: working on 2 songs')
    assert 'Song Two\n    Downloading the song (42%)' in forge.job_lines() and 'Halo  -  Beyoncé\n    Waiting for its turn' in forge.job_lines()
    forge.LIBRARY.update(ok=False, message='GitHub did not accept the token. It may have expired: paste a new one.')
    assert state() == ('off', 'Cobra Keys helper: working on 2 songs, library not connected')
    words, good = forge.library_words()
    assert good is False and words.startswith('Not working: GitHub did not accept the token') and TOKEN[-5:] not in words
    one.state = two.state = 'done'
    assert state() == ('off', 'Cobra Keys helper: library not connected')
    assert all(len(w) < 64 for w in ('Cobra Keys helper: working on 50 songs, library not connected',))     # Windows cuts tooltips


def test_the_icon_is_drawn_in_code():
    pytest.importorskip('PIL')
    pictures = {kind: forge.make_icon(kind) for kind in ('ok', 'busy', 'off')}
    assert all(p.size == (64, 64) and p.mode == 'RGBA' for p in pictures.values())
    assert len({p.tobytes() for p in pictures.values()}) == 3                 # each state looks different
    assert pictures['ok'].getpixel((32, 4))[:3] == (0x2e, 0xe6, 0x6b)         # green ring
    assert pictures['off'].getpixel((32, 4))[:3] == (0xf5, 0xa5, 0x47)        # orange ring
    assert pictures['busy'].getpixel((51, 51))[:3] == (0xf5, 0xd5, 0x47)      # yellow dot
    assert pictures['ok'].getpixel((0, 0))[3] == 0                            # see-through corners
    assert forge.make_icon('ok', 16).size == (16, 16)


def test_asking_the_running_helper_to_show_its_window(pc, monkeypatch):
    monkeypatch.setattr(forge, 'SHOW', threading.Event())
    form = {'Host': f'localhost:{pc.port}'}
    # Only from this PC itself, exactly like the token form.
    for sneaky in ({**form, 'Origin': 'https://evil.example'}, {**form, 'Sec-Fetch-Site': 'cross-site'},
                   {'Host': 'evil.example'}, {'Host': '192.168.1.10:47707'}, {**form, 'X-Forwarded-For': '203.0.113.9'}):
        assert pc.json('POST', '/show', pc.code, b'', headers=sneaky) == (403, {'error': 'open this page on the PC itself'})
    assert not forge.SHOW.is_set()
    assert pc.json('GET', '/show', pc.code)[0] == 404
    assert pc.json('POST', '/show', None, b'', headers=form) == (200, {'ok': True}) and forge.SHOW.is_set()
    # What a second start with --open does.
    forge.SHOW.clear()
    monkeypatch.setattr(forge, 'PORT', pc.port)
    assert forge.ask_running_helper_to_show() is True and forge.SHOW.is_set()
    pc.server.shutdown()
    pc.server.server_close()
    assert forge.ask_running_helper_to_show() is False                         # nobody there: said, not raised


def test_without_the_window_parts_it_falls_back_to_the_status_page(pc, monkeypatch):
    """A PC with no tkinter and no pystray: the helper runs on, and "show" opens the page in the browser."""
    import builtins
    import webbrowser
    real_import = builtins.__import__

    def no_gui(name, *a, **k):
        if name.split('.')[0] in ('tkinter', 'pystray', 'PIL'):
            raise ImportError('No module named ' + name)
        return real_import(name, *a, **k)
    opened = []
    monkeypatch.setenv('COBRA_FORGE_GUI', '1')
    monkeypatch.delenv('COBRA_FORGE_NO_GUI', raising=False)
    monkeypatch.setattr(builtins, '__import__', no_gui)
    monkeypatch.setattr(webbrowser, 'open', lambda url: opened.append(url))
    monkeypatch.setattr(forge, 'SHOW', threading.Event())
    monkeypatch.setattr(forge, 'RESTART', threading.Event())
    restarted = []
    monkeypatch.setattr(forge, 'restart_helper', lambda tray=None: restarted.append(tray))
    threading.Thread(target=forge.foreground, daemon=True).start()
    forge.SHOW.set()
    forge.RESTART.set()
    for _ in range(100):
        if opened and restarted:
            break
        time.sleep(0.05)
    assert opened == [f'http://localhost:{forge.PORT}'] and restarted == [None]
    assert not forge.SHOW.is_set() and pc.json('GET', '/hello', pc.code)[1]['paired'] is True
    log = pc.log()
    assert 'no icon by the clock' in log and 'no window, the status page is used instead' in log


# ---- the best three YouTube sources, cover pictures, and swapping a song for another source

def test_search_keeps_the_best_three(pc, monkeypatch):
    import types
    results = {
        'music': [{'id': 'aaaaaaaaaaa', 'title': 'Halo', 'channel': 'Beyoncé - Topic', 'duration': 262},
                  {'id': 'bbbbbbbbbbb', 'title': 'Halo (Live at Wembley)', 'channel': 'Beyoncé', 'duration': 301},
                  {'id': 'toolong0000', 'title': 'Halo', 'channel': 'Beyoncé', 'duration': 601}],
        'plain': [{'id': 'ccccccccccc', 'title': 'Beyoncé - Halo (Official Video)', 'channel': 'Beyoncé', 'duration': 225},
                  {'id': 'aaaaaaaaaaa', 'title': 'Halo', 'channel': 'Beyoncé - Topic', 'duration': 262},
                  {'id': 'ddddddddddd', 'title': 'Something else entirely', 'channel': 'Nobody', 'duration': 262},
                  {'id': 'eeeeeeeeeee', 'title': 'Halo', 'channel': 'Beyoncé', 'duration': 263},
                  None, {'title': 'no id'}],
    }

    class FakeYDL:
        def __init__(self, opts):
            pass

        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

        def extract_info(self, where, download=False):
            asked.append('music' if 'music.youtube.com' in where else 'plain')
            return {'entries': results[asked[-1]]}
    asked = []
    monkeypatch.undo()                                                    # the real forge.search
    monkeypatch.setenv('COBRA_FORGE_HOME', pc.folder)
    monkeypatch.setitem(sys.modules, 'yt_dlp', types.SimpleNamespace(YoutubeDL=FakeYDL))
    found = forge.search('Halo', 'Beyoncé', 261.6, lambda *a: None)
    assert found['id'] == 'aaaaaaaaaaa' and found['url'].endswith('aaaaaaaaaaa')
    assert found['sources'][0] == {'video': 'aaaaaaaaaaa', 'title': 'Halo', 'channel': 'Beyoncé', 'seconds': 262}
    # An excellent match, but only two to choose from in the first place searched: the second is searched too.
    assert len(found['sources']) == 3 and asked == ['music', 'plain']
    # With three good ones in the first place it looks no further.
    results['music'].append({'id': 'fffffffffff', 'title': 'Halo', 'channel': 'Beyoncé', 'duration': 259})
    del asked[:]
    found = forge.search('Halo', 'Beyoncé', 261.6, lambda *a: None)
    assert asked == ['music'] and [s['video'] for s in found['sources']] == ['aaaaaaaaaaa', 'fffffffffff', 'bbbbbbbbbbb']
    # A less certain best match: both places are searched, and the three best are kept in order.
    results['music'][0]['duration'] = 270
    found = forge.search('Halo', 'Beyoncé', 261.6, lambda *a: None)
    videos = [s['video'] for s in found['sources']]
    assert videos[0] == found['id'] and len(videos) == 3 and len(set(videos)) == 3
    assert 'toolong0000' not in videos and 'ddddddddddd' not in videos    # over ten minutes; not this song
    assert set(found['sources'][1]) == {'video', 'title', 'channel', 'seconds'}
    scores = [forge.score({'title': s['title'], 'channel': s['channel'], 'duration': s['seconds']}, 'Halo', 'Beyoncé', 261.6)
              for s in found['sources'][1:]]
    assert scores == sorted(scores, reverse=True)


def test_a_searched_job_reports_its_sources(pc, fakes):
    s, job = pc.json('POST', '/jobs', pc.code, {'title': 'Halo', 'artist': 'Beyoncé', 'seconds': 261.6, 'key': 'k1', 'split': False, 'format': 'm4a'})
    assert job['state'] == 'done' and job['video'] == 'Halo'
    assert [x['video'] for x in job['sources']] == ['Halo', 'Halo-live', 'Halo-vid'] and job['sources'][2]['seconds'] is None
    assert job['sources'][0] == {'video': 'Halo', 'title': 'Halo', 'channel': 'Beyoncé', 'seconds': 262}
    # Asked again it is answered from what is kept, sources and all.
    s, again = pc.json('POST', '/jobs', pc.code, {'title': 'Halo', 'artist': 'Beyoncé', 'key': 'k1', 'split': False, 'format': 'm4a'})
    assert again['sources'] == job['sources'] and again['video'] == 'Halo' and len(fakes.downloads) == 1
    # A direct YouTube link: that video, and no choice.
    s, direct = pc.json('POST', '/jobs', pc.code, {'url': 'https://youtu.be/dQw4w9WgXcQ', 'split': False})
    assert direct['video'] == 'dQw4w9WgXcQ' and direct['sources'] == []
    # Something kept from before this was added has neither field: it is looked for afresh, so it gets them.
    folder = os.path.join(pc.folder, 'songs', 'yt-old')
    os.makedirs(folder)
    open(os.path.join(folder, 'song.webm'), 'wb').write(b'x')
    json.dump({'song': 'song.webm', 'stems': [], 'split': False}, open(os.path.join(folder, 'done.json'), 'w'))
    s, old = pc.json('POST', '/jobs', pc.code, {'title': 'Old', 'key': 'old', 'split': False})
    assert old['state'] == 'done' and old['video'] and 'sources' in old and len(fakes.downloads) == 3


COVER = 'https://i.scdn.co/image/ab67616d00001e02abcdef'


def test_cover_pictures_come_from_spotify_only():
    ok = forge.clean_cover
    assert ok(COVER) == COVER and ok('https://image-cdn-ak.spotifycdn.com/image/abc') and ok('https://mosaic.scdn.co/300/abc')
    for bad in ('http://i.scdn.co/image/abc', 'https://evil.example/i.scdn.co/x.jpg', 'https://i.scdn.co.evil.example/x',
                'https://scdn.co.evil/x', 'https://user@i.scdn.co/x', 'https://i.scdn.co:8443/x', 'javascript:alert(1)',
                'data:image/png;base64,AAAA', '', None, 5, 'https://i.scdn.co/' + 'x' * 600, 'https://i.scdn.co/a"b'):
        assert ok(bad) is None, bad
    # The picture nearest 300 wide is taken, as the Android app does.
    track = {**TRACK, 'visualIdentity': {'image': [{'url': 'https://i.scdn.co/image/small', 'maxWidth': 64},
                                                   {'url': COVER, 'maxWidth': 300},
                                                   {'url': 'https://i.scdn.co/image/big', 'maxWidth': 640},
                                                   {'url': 'https://evil.example/x.jpg', 'maxWidth': 300}]}}
    assert forge.parse_embed(embed_page(track), 'track', TRACK_ID)[0]['cover'] == COVER
    # An album's songs share its cover unless they have their own.
    album = playlist(2)
    album['coverArt'] = {'sources': [{'url': 'https://i.scdn.co/image/album', 'width': 300}]}
    album['trackList'][1]['images'] = [{'url': 'https://i.scdn.co/image/own'}]
    assert [s.get('cover') for s in forge.parse_embed(embed_page(album), 'album', 'a' * 22)] == [
        'https://i.scdn.co/image/album', 'https://i.scdn.co/image/own']
    assert 'cover' not in forge.parse_embed(embed_page(TRACK), 'track', TRACK_ID)[0]


def test_a_spotify_song_keeps_its_cover_and_its_three_sources(pc, fakes, hub, monkeypatch):
    def fake_get(address):
        if '/oembed' in address:                                         # the page has no picture: the preview service has
            return address, json.dumps({'title': 'Halo', 'thumbnail_url': COVER})
        return address, embed_page(TRACK)
    monkeypatch.setattr(forge, 'spotify_get', fake_get)
    hub.put('requests/spot-1.json', {'link': 'https://open.spotify.com/track/' + TRACK_ID, 'by': 'Sam', 'at': 1,
                                     'replaces': '../../etc', 'title': 'Ignored', 'cover': 'https://i.scdn.co/image/ignored'})
    forge.check_mailbox(threads=False)
    status = hub.get('status/spot-1.json')
    assert status['state'] == 'done' and len(status['songs']) == 1
    song = status['songs'][0]
    assert song['title'] == 'Halo' and song['artist'] == 'Beyoncé, Someone Else' and song['video'] == 'Halo' and song['cover'] == COVER
    assert [x['video'] for x in song['sources']] == ['Halo', 'Halo-live', 'Halo-vid'] and 'replaced' not in song
    assert set(song['sources'][0]) == {'video', 'title', 'channel', 'seconds'}
    meta = hub.get(f'songs/{song["id"]}/meta.json')
    assert meta['video'] == 'Halo' and meta['cover'] == COVER and meta['title'] == 'Halo' and meta['by'] == 'Sam'
    assert 'sources' not in meta                                         # the choice is for the phone that asked, not kept for ever
    # A cover from anywhere but Spotify is dropped.
    monkeypatch.setattr(forge, 'spotify_get', lambda a: (a, json.dumps({'thumbnail_url': 'https://evil.example/x.jpg'}) if '/oembed' in a
                                                         else embed_page({**TRACK, 'uri': 'spotify:track:' + 'z' * 22, 'name': 'Other', 'title': 'Other'})))
    hub.put('requests/spot-2.json', {'link': 'https://open.spotify.com/track/' + 'z' * 22, 'by': 'Sam', 'at': 1})
    forge.check_mailbox(threads=False)
    other = hub.get('status/spot-2.json')['songs'][0]
    assert 'cover' not in other and 'cover' not in hub.get(f'songs/{other["id"]}/meta.json')


def old_song(hub, sid='web0123456789abcdef'):
    hub.put(f'songs/{sid}/audio.m4a', b'the first source')
    hub.put(f'songs/{sid}/meta.json', {'id': sid, 'title': 'Halo', 'artist': 'Beyoncé', 'video': 'Halo'})
    hub.put(f'songs/{sid}/levels.json', {'maker': 3})
    hub.put(f'songs/{sid}/extra/notes.txt', b'anything else that is there')
    return sid


def test_replacing_a_song_with_another_source(pc, fakes, hub):
    old = old_song(hub)
    hub.put('songs/webffffffffffffffff/audio.m4a', b'someone else entirely')
    hub.conflicts = 2                                                     # the library is busy: it keeps at it
    hub.put('requests/swap-1.json', {'link': 'https://www.youtube.com/watch?v=dQw4w9WgXcQ', 'by': 'Sam', 'at': 1, 'replaces': old,
                                     'title': 'Halo', 'artist': 'Beyoncé', 'cover': COVER})
    forge.check_mailbox(threads=False)
    status = hub.get('status/swap-1.json')
    assert status['state'] == 'done' and len(status['songs']) == 1
    song = status['songs'][0]
    new = web_id(b'SOUND of https://www.youtube.com/watch?v=dQw4w9WgXcQ')
    assert song == {'id': new, 'title': 'Halo', 'artist': 'Beyoncé', 'video': 'dQw4w9WgXcQ', 'sources': [], 'cover': COVER, 'replaced': old}
    meta = hub.get(f'songs/{new}/meta.json')
    assert meta['title'] == 'Halo' and meta['artist'] == 'Beyoncé' and meta['video'] == 'dQw4w9WgXcQ' and meta['cover'] == COVER
    assert meta['durationMs'] == 212000 and meta['by'] == 'Sam' and f'songs/{new}/audio.m4a' in hub.files
    assert not [p for p in hub.files if p.startswith(f'songs/{old}/')]   # sound, details, levels and the rest: all gone
    assert 'songs/webffffffffffffffff/audio.m4a' in hub.files and 'requests/swap-1.json' not in hub.files
    # The new one was safely there before anything of the old one was touched.
    order = [c for c in hub.commits if c[1].startswith('songs/')]
    last_put = max(i for i, c in enumerate(order) if c[0] == 'PUT')
    first_delete = min(i for i, c in enumerate(order) if c[0] == 'DELETE')
    assert last_put < first_delete and len([c for c in order if c[0] == 'DELETE']) == 4
    # Without a title of its own, the video's is used.
    old2 = old_song(hub, 'web1111111111111111')
    fakes.sound['https://www.youtube.com/watch?v=abcdefghijk'] = b'yet another source'
    hub.put('requests/swap-2.json', {'link': 'https://youtu.be/abcdefghijk', 'by': 'Sam', 'at': 1, 'replaces': old2, 'title': '  ',
                                     'artist': 7, 'cover': 'https://evil.example/x.jpg'})
    forge.check_mailbox(threads=False)
    song = hub.get('status/swap-2.json')['songs'][0]
    assert song['title'] == 'Never Gonna' and song['artist'] == 'Rick' and 'cover' not in song and song['replaced'] == old2


def test_a_replacement_has_to_be_a_youtube_link(pc, fakes, hub, monkeypatch):
    monkeypatch.setattr(forge, 'spotify_get', lambda address: (address, embed_page(TRACK)))
    old = old_song(hub)
    before = dict(hub.files)
    for n, link in enumerate(('https://open.spotify.com/track/' + TRACK_ID, 'https://example.com/song', 'not a link',
                              'https://spotify.link/AbCd123')):
        hub.put(f'requests/nope-{n}.json', {'link': link, 'by': 'Sam', 'at': 1, 'replaces': old})
    forge.check_mailbox(threads=False)
    forge.check_mailbox(threads=False)
    for n in range(4):
        status = hub.get(f'status/nope-{n}.json')
        assert status['state'] == 'error' and status['error'] == status['message'] == 'A replacement has to be a YouTube link.'
        assert status['songs'] == []
    assert {p: d for p, d in hub.files.items() if p.startswith('songs/')} == before and fakes.downloads == []
    assert not [p for p in hub.files if p.startswith('requests/')]


def test_a_replacement_that_fails_leaves_the_old_song(pc, fakes, hub, monkeypatch):
    old = old_song(hub)
    before = {p: d for p, d in hub.files.items() if p.startswith('songs/')}

    def broken(url, folder, say, m4a=False):
        raise RuntimeError('Video unavailable')
    monkeypatch.setattr(forge, 'download', broken)
    hub.put('requests/fail-1.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'Sam', 'at': 1, 'replaces': old, 'title': 'Halo'})
    forge.check_mailbox(threads=False)
    status = hub.get('status/fail-1.json')
    assert status['state'] == 'error' and 'Video unavailable' in status['error'] and status['songs'] == []
    assert {p: d for p, d in hub.files.items() if p.startswith('songs/')} == before
    # Too big for the library: the same.
    monkeypatch.setattr(forge, 'download', fakes.download)
    monkeypatch.setattr(forge, 'MAX_LIBRARY_AUDIO', 10)
    hub.put('requests/fail-2.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'Sam', 'at': 1, 'replaces': old})
    forge.check_mailbox(threads=False)
    assert hub.get('status/fail-2.json')['state'] == 'error'
    assert {p: d for p, d in hub.files.items() if p.startswith('songs/')} == before
    # GitHub getting in the way while the new one is saved: nothing of the old one is touched, and it is tried again later.
    monkeypatch.setattr(forge, 'MAX_LIBRARY_AUDIO', 40_000_000)
    hub.conflicts = 10 ** 6
    hub.put('requests/fail-3.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'Sam', 'at': 1, 'replaces': old})
    forge.check_mailbox(threads=False)
    assert {p: d for p, d in hub.files.items() if p.startswith('songs/')} == before and 'requests/fail-3.json' in hub.files


def test_an_invalid_replaces_is_ignored_and_the_same_song_is_not_deleted(pc, fakes, hub):
    old = old_song(hub)
    kept = {p: d for p, d in hub.files.items() if p.startswith('songs/')}
    for n, bad in enumerate(('../' + old, 'abc', 'songs/' + old, old + '/audio.m4a', '', None, 7, ['x'], 'a' * 65, 'web 0123')):
        hub.put(f'requests/bad-{n:02d}.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'Sam', 'at': 1, 'replaces': bad,
                                               'title': 'Not used', 'artist': 'Not used', 'cover': COVER})
    for _ in range(5):
        forge.check_mailbox(threads=False)
    new = web_id(b'SOUND of https://www.youtube.com/watch?v=dQw4w9WgXcQ')
    for n in range(10):
        song = hub.get(f'status/bad-{n:02d}.json')['songs'][0]            # handled as an ordinary request
        assert song['id'] == new and song['title'] == 'Never Gonna' and 'replaced' not in song and 'cover' not in song
    assert {p: d for p, d in hub.files.items() if p.startswith(f'songs/{old}/')} == kept
    assert not [c for c in hub.commits if c[0] == 'DELETE' and c[1].startswith('songs/')]
    # Replacing a song with the very same sound: it stays, levels and all.
    hub.put(f'songs/{new}/levels.json', {'maker': 5})
    hub.commits.clear()
    hub.put('requests/same.json', {'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'Sam', 'at': 1, 'replaces': new})
    forge.check_mailbox(threads=False)
    song = hub.get('status/same.json')['songs'][0]
    assert song['id'] == new and 'replaced' not in song and hub.get(f'songs/{new}/levels.json') == {'maker': 5}
    assert not [c for c in hub.commits if c[1].startswith('songs/')]
    # Replacing a song that is not in the library: the new one is added, and nothing is said to be replaced.
    fakes.sound['https://www.youtube.com/watch?v=abcdefghijk'] = b'a third source'
    hub.put('requests/gone.json', {'link': 'https://youtu.be/abcdefghijk', 'by': 'Sam', 'at': 1, 'replaces': 'webdeadbeefdeadbeef'})
    forge.check_mailbox(threads=False)
    assert 'replaced' not in hub.get('status/gone.json')['songs'][0] and hub.get('status/gone.json')['state'] == 'done'


def test_a_single_song_gets_samples_of_its_other_sources(pc, fakes, hub, monkeypatch):
    monkeypatch.setattr(forge, 'spotify_get', lambda a: (a, json.dumps({'title': 'Halo'}) if '/oembed' in a else embed_page(TRACK)))
    hub.put('requests/prev-1.json', {'link': 'https://open.spotify.com/track/' + TRACK_ID, 'by': 'Sam', 'at': 1})
    forge.check_mailbox(threads=False)
    song = hub.get('status/prev-1.json')['songs'][0]
    assert song['video'] == 'Halo'
    # The two sources that are not in use each have a sample; the one in use does not need one.
    assert sorted(p for p in hub.files if p.startswith('previews/')) == ['previews/Halo-live.m4a', 'previews/Halo-vid.m4a']
    assert ('https://www.youtube.com/watch?v=Halo-live', True) in fakes.downloads
    cut = [a for a in fakes.ffmpeg if a[-1].endswith('preview.m4a')]
    assert len(cut) == 2 and cut[0][cut[0].index('-t') + 1] == '30' and cut[0][cut[0].index('-ss') + 1] == '75.0'   # 30% into 250 s
    assert cut[1][cut[1].index('-ss') + 1] == '0'                        # a source of unknown length: from its start
    assert not list(forge.home().glob('preview-*'))                         # nothing is left on the PC
    # Asking again makes no second copy.
    before = len(fakes.downloads)
    forge.make_previews(song)
    assert len(fakes.downloads) == before
    # A preview that cannot be made does not fail anything.
    monkeypatch.setattr(forge, 'download', lambda *a, **k: (_ for _ in ()).throw(RuntimeError('no')))
    forge.make_previews({'video': 'a1b2', 'sources': [{'video': 'zzzz9', 'seconds': 10}, {'video': '../bad'}, 'junk']})
    assert 'previews/zzzz9.m4a' not in hub.files
    # When the note about the request is tidied away a day later, its samples go too.
    doc = hub.get('status/prev-1.json')
    hub.put('status/prev-1.json', {**doc, 'at': int(time.time() * 1000) - 25 * 3600 * 1000})
    forge._BOX['cleaned'] = 0
    forge.check_mailbox(threads=False)
    assert not [p for p in hub.files if p.startswith('previews/') or p.startswith('status/')]


# ------------------------------------------------------------------ notifications

REAL_DELIVER = forge.deliver
SUB = {'endpoint': 'https://fcm.googleapis.com/fcm/send/abc', 'keys': {'p256dh': 'BKey', 'auth': 'secret'}}


@pytest.fixture
def pushes(hub, monkeypatch):
    sent = []
    monkeypatch.setattr(forge, 'push_keys', hub.real_push_keys)
    forge._PUSH.update(state=None, subs={}, sub_docs={}, subs_tree=None, duels_tree=None, key_ok=False, said={}, invited={}, busy={}, held={})
    monkeypatch.setattr(forge, 'deliver', lambda sub, payload, key: (sent.append((sub['endpoint'], payload['title'], payload['body'])), 201)[1])
    return sent


def test_a_phone_in_a_song_is_told_afterwards(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    hub.put('push/subs/puffy/tablet.json', {**SUB, 'endpoint': 'https://fcm.googleapis.com/fcm/send/tablet'})
    hub.put('push/busy/puffy/phone1.json', {'for': 100000, 'at': time.time() * 1000})
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD'})
    hub.put('duels/cobra.puffy.gone123/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Gone', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert [p[0][-6:] for p in pushes] == ['tablet', 'tablet']                 # the phone that is not in a song hears at once
    hub.files.pop('duels/cobra.puffy.gone123/invite.json')                      # taken back during the song
    forge.check_mailbox(threads=False)
    assert len(pushes) == 2
    hub.put('push/busy/puffy/phone1.json', {'for': 0, 'at': time.time() * 1000})        # the song was left early
    forge.check_mailbox(threads=False)
    forge.check_mailbox(threads=False)
    assert pushes[2:] == [(SUB['endpoint'], 'Cobra invited you to a 1v1', '')]
    # The song simply runs out: nothing more is written, and the time says so.
    hub.put('push/busy/puffy/phone1.json', {'for': 60000, 'at': time.time() * 1000})
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {'ready': 5})
    forge.check_mailbox(threads=False)
    assert len(pushes) == 4 and pushes[3][0].endswith('tablet')
    real = time.time
    monkeypatch.setattr(forge.time, 'time', lambda: real() + 61)
    forge.check_mailbox(threads=False)
    assert len(pushes) == 5 and pushes[4][0] == SUB['endpoint'] and 'is ready' in pushes[4][1]
    # One left behind from long ago keeps nobody quiet.
    monkeypatch.setattr(forge.time, 'time', real)
    hub.put('push/busy/puffy/phone1.json', {'for': 90000, 'at': (real() - 9000) * 1000})
    hub.put('duels/cobra.puffy.new1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'New', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert len(pushes) == 7


def test_phones_are_told_about_invites_and_ready_ups(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    hub.put('push/subs/cobra/phone9.json', {**SUB, 'endpoint': 'https://fcm.googleapis.com/fcm/send/cobra'})
    # A 1v1 from before the helper started is not announced.
    hub.put('duels/cobra.puffy.oldone1/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Old', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert pushes == []
    assert len(hub.get('push/key.json')['key']) > 80 and (forge.home() / 'push-key.pem').exists()      # the public half is in the library, the private half stays here
    assert hub.get('push/here.json') == {'here': 1}                         # the phones may leave out what they say about songs going on
    key = hub.get('push/key.json')['key']
    # A new invite: the invited player's phone is told, and nobody else's.
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert pushes == [('https://fcm.googleapis.com/fcm/send/abc', 'Cobra invited you to a 1v1', '')]
    forge.check_mailbox(threads=False)
    assert len(pushes) == 1                                                  # said once
    # The invited player readies up first: the one who sent the invite is told.
    hub.put('duels/cobra.puffy.abc1234/puffy.json', {'ready': 123})
    forge.check_mailbox(threads=False)
    assert pushes[-1] == ('https://fcm.googleapis.com/fcm/send/cobra', 'Puffy is ready for your 1v1', '') and len(pushes) == 2
    # The other one readies up too: both are there, so nothing more is said. Nor when their files change while they connect.
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {'ready': 124})
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {'ready': 124, 'offer': 'x', 'n': 'a'})
    forge.check_mailbox(threads=False)
    assert len(pushes) == 2
    # Ready taken away and given again within moments is not said twice; later it is.
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {})
    hub.put('duels/cobra.puffy.abc1234/puffy.json', {})
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/puffy.json', {'ready': 200})
    forge.check_mailbox(threads=False)
    assert len(pushes) == 2
    forge._PUSH['said'].clear()
    hub.put('duels/cobra.puffy.abc1234/puffy.json', {})
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {'ready': 300})
    forge.check_mailbox(threads=False)
    assert pushes[-1][:2] == ('https://fcm.googleapis.com/fcm/send/abc', 'Cobra is ready for your 1v1') and len(pushes) == 3
    assert hub.get('push/key.json')['key'] == key                           # the key is made once


def test_nobody_in_the_game_gets_a_notification(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', {**SUB, 'endpoint': 'https://web.push.apple.com/puffy'})
    hub.put('push/subs/luis/phone1.json', {**SUB, 'endpoint': 'https://fcm.googleapis.com/fcm/send/luis'})
    forge.check_mailbox(threads=False)
    clock = [time.time()]
    monkeypatch.setattr(forge.time, 'time', lambda: clock[0])
    invite = lambda who, n: hub.put(f'duels/cobra.{who}.abc123{n}/invite.json', {'fromName': 'Cobra', 'toName': who, 'title': 'Fuel', 'key': 'HARD'})
    look = lambda s=0: (clock.__setitem__(0, clock[0] + s), forge.check_mailbox(threads=False))
    # An iPhone with the game open: nothing, and still nothing once its mark was renewed or taken away. (Someone with a longer name is someone else.)
    hub.online = {'puffy': ('a' * 40, clock[0] - 100), 'puffy2': ('f' * 40, clock[0])}
    invite('puffy', 1); look()
    hub.online['puffy'] = ('b' * 40, clock[0]); look(25); look(200)
    assert pushes == []
    hub.online['puffy'] = ('b' * 40, clock[0]); invite('puffy', 2); look(); del hub.online['puffy']; look(25); look(300)
    assert pushes == []
    # The game was closed the hard way: the mark just grows old, and the phone is told after all, once.
    hub.online['puffy'] = ('c' * 40, clock[0]); invite('puffy', 3); look(); look(25)
    assert pushes == []
    look(150); look(30)
    assert len(pushes) == 1
    # Not in the game: told at once. An old mark is no mark. Other phones keep quiet by themselves, and are always told.
    invite('puffy', 4); look()
    assert len(pushes) == 2
    hub.online['luis'] = ('d' * 40, clock[0]); invite('luis', 1); look()
    assert len(pushes) == 3


def test_notifications_use_the_names_set_in_settings(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    for who in ('puffy', 'luis', 'cobra'):
        hub.put(f'push/subs/{who}/phone1.json', {**SUB, 'endpoint': 'https://fcm.googleapis.com/fcm/send/' + who})
    hub.put('mod/names.json', {'seen': {'puffy': 'Cobra'}, 'names': {'puffy': 'Puff Man'}})
    forge.check_mailbox(threads=False)
    said = lambda: (pushes[-1][0].rsplit('/', 1)[1], pushes[-1][1])
    # What the sender's phone wrote is old: the settings win, for each player their own.
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Theron', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert said() == ('puffy', 'Cobra invited you to a 1v1')
    hub.put('duels/cobra.luis.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Luis', 'title': 'Fuel', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert said() == ('luis', 'Theron invited you to a 1v1')
    hub.put('duels/cobra.puffy.abc1234/puffy.json', {'ready': 100})
    forge.check_mailbox(threads=False)
    assert said() == ('cobra', 'Puff Man is ready for your 1v1')
    # A change in the settings counts from the next notification on.
    hub.put('mod/names.json', {'seen': {'luis': 'Cobra'}})
    hub.put('challenges/cobra.luis.new12345/run.json', {})
    hub.put('challenges/cobra.luis.new12345/challenge.json', {'fromName': 'Theron', 'title': 'Fuel', 'key': 'HARD', 'score': 500})
    hub.put('challenges/full/cobra.puffy.json', {'fromName': 'Cobra', 'title': 'Fuel', 'at': 2})
    forge.check_mailbox(threads=False)
    got = {(a.rsplit('/', 1)[1], b) for a, b, _ in pushes[-2:]}
    assert got == {('luis', 'Cobra challenged you'), ('puffy', 'Your challenge inbox is full')}
    assert any('Theron tried to challenge you' in str(p[2]) for p in pushes[-2:])


def test_phones_are_told_about_1v1v1s(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    for who in ('puffy', 'luis', 'cobra'):
        hub.put(f'push/subs/{who}/phone1.json', {**SUB, 'endpoint': 'https://fcm.googleapis.com/fcm/send/' + who})
    forge.check_mailbox(threads=False)
    told = lambda: sorted((a.rsplit('/', 1)[1], b) for a, b, _ in pushes)
    # Both invited players are told, each with the name they know the host by.
    d = 'parties/cobra.puffy.luis.abc1234/'
    hub.put(d + 'invite.json', {'party': 1, 'names': {'puffy': {'cobra': 'Cobra'}, 'luis': {'cobra': 'Theron', 'puffy': 'Puffy'}, 'cobra': {'puffy': 'Puff'}}, 'title': 'Fuel', 'key': 'HARD', 'mode': 'battle'})
    forge.check_mailbox(threads=False)
    assert told() == [('luis', 'Theron invited you to a Battle Free-For-All'), ('puffy', 'Cobra invited you to a Battle Free-For-All')]
    # One is ready: the other two hear of it. The second one: only the one still missing. The last one: nobody.
    pushes.clear()
    hub.put(d + 'puffy.json', {'ready': 1})
    forge.check_mailbox(threads=False)
    assert told() == [('cobra', 'Puff is ready for your Battle Free-For-All'), ('luis', 'Puffy is ready for your Battle Free-For-All')]
    pushes.clear()
    hub.put(d + 'luis.json', {'ready': 2})
    forge.check_mailbox(threads=False)
    assert told() == [('cobra', 'luis is ready for your Battle Free-For-All')]
    hub.put(d + 'cobra.json', {'ready': 3})
    forge.check_mailbox(threads=False)
    assert len(pushes) == 1
    # With a bot there is one invited player.
    pushes.clear()
    hub.put('parties/cobra.puffy.def5678/invite.json', {'party': 1, 'names': {'puffy': {'cobra': 'Cobra'}}, 'bots': ['bot:1'], 'title': 'Numb', 'key': 'NORMAL@climb', 'mode': 'climb'})
    forge.check_mailbox(threads=False)
    assert told() == [('puffy', 'Cobra invited you to a Speed Climb Free-For-All')]


def test_a_phone_that_stopped_taking_notifications_is_forgotten(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    forge.check_mailbox(threads=False)
    monkeypatch.setattr(forge, 'deliver', lambda sub, payload, key: 410)
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert 'push/subs/puffy/phone1.json' not in hub.files
    # And a notification that cannot be sent at all never stops the helper's other work.
    monkeypatch.setattr(forge, 'deliver', lambda *a: (_ for _ in ()).throw(RuntimeError('no network')))
    hub.put('push/subs/puffy/phone2.json', SUB)
    hub.put('duels/cobra.puffy.def5678/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD'})
    assert forge.check_mailbox(threads=False) == forge.POLL_SECONDS and forge.LIBRARY['ok'] is True


def test_a_real_notification_is_signed_and_can_be_opened_by_the_phone(pc, hub, pushes, monkeypatch):
    """The real sending code against a stand-in for the phone maker's service on this machine."""
    pytest.importorskip('pywebpush')
    import http_ece
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from http.server import BaseHTTPRequestHandler, HTTPServer
    got = {}

    class Service(BaseHTTPRequestHandler):
        def do_POST(self):
            got['headers'] = {k.lower(): v for k, v in self.headers.items()}
            got['body'] = self.rfile.read(int(self.headers['Content-Length']))
            self.send_response(201)
            self.end_headers()

        def log_message(self, *a):
            pass

    srv = HTTPServer(('127.0.0.1', 0), Service)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    monkeypatch.setenv('NO_PROXY', '127.0.0.1')
    monkeypatch.setenv('no_proxy', '127.0.0.1')
    phone, auth = ec.generate_private_key(ec.SECP256R1()), os.urandom(16)
    pub = phone.public_key().public_bytes(serialization.Encoding.X962, serialization.PublicFormat.UncompressedPoint)
    enc = lambda b: base64.urlsafe_b64encode(b).rstrip(b'=').decode()      # noqa: E731
    sub = {'endpoint': f'http://127.0.0.1:{srv.server_port}/send/abc', 'keys': {'p256dh': enc(pub), 'auth': enc(auth)}}
    keys = forge.push_keys()
    try:
        assert REAL_DELIVER(sub, {'title': 'Cobra invited you to a 1v1', 'body': 'Fuel'}, keys[0]) == 201
    finally:
        srv.shutdown()
    assert got['headers']['content-encoding'] == 'aes128gcm' and got['headers']['ttl'] == '120'
    assert got['headers']['authorization'].startswith('vapid t=') and 'k=' + keys[1] in got['headers']['authorization']
    assert json.loads(http_ece.decrypt(got['body'], private_key=phone, auth_secret=auth)) == {'title': 'Cobra invited you to a 1v1', 'body': 'Fuel'}


def test_only_the_phone_makers_services_are_ever_sent_to(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    ok = forge.push_address_ok
    assert ok('https://fcm.googleapis.com/fcm/send/x') and ok('https://web.push.apple.com/abc') and ok('https://updates.push.services.mozilla.com/wpush/v2/x')
    assert ok('https://db5p.notify.windows.com/w/?token=x')
    for bad in ('http://fcm.googleapis.com/x', 'https://127.0.0.1:47707/jobs', 'https://192.168.1.1/', 'https://evil.example/x', 'https://fcm.googleapis.com.evil.example/x',
                'https://fcm.googleapis.com:8443/x', 'https://user@fcm.googleapis.com/x', 'https://[::1]/x', 'file:///c:/x', '', None, 5, 'https://exampleapple.com/'):
        assert not ok(bad), bad
    # An address in the library that points elsewhere is simply not used, and a player has at most five phones.
    hub.put('push/subs/puffy/bad.json', {**SUB, 'endpoint': 'https://192.168.1.1/router'})
    for i in range(8):
        hub.put(f'push/subs/cobra/p{i}.json', {**SUB, 'endpoint': f'https://fcm.googleapis.com/fcm/send/c{i}'})
    forge.check_mailbox(threads=False)
    assert 'puffy' not in forge._PUSH['subs'] and len(forge._PUSH['subs']['cobra']) == forge.PHONES_MOST


def test_an_odd_1v1_in_the_library_does_not_stop_the_others(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    forge.check_mailbox(threads=False)
    hub.put('duels/aaa.puffy.broken1/invite.json', [1, 2])                  # not what an invite looks like
    hub.put('duels/bbb.puffy.broken2/invite.json', {'fromName': 5, 'title': ['x'], 'key': None})
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD'})
    assert forge.check_mailbox(threads=False) == forge.POLL_SECONDS and forge.LIBRARY['ok'] is True
    assert ('https://fcm.googleapis.com/fcm/send/abc', 'Cobra invited you to a 1v1', '') in pushes
    n = len(pushes)
    forge.check_mailbox(threads=False)
    assert len(pushes) == n                                                  # and nothing is said twice
    # Someone making invite after invite: the phone hears of a few, not of all.
    for i in range(20):
        hub.put(f'duels/zed.puffy.flood{i:03d}/invite.json', {'fromName': 'Zed', 'toName': 'Puffy', 'title': 'S', 'key': 'HARD'})
    forge.check_mailbox(threads=False)
    assert len(pushes) <= n + forge.INVITES_A_MINUTE


def test_an_invite_is_not_sent_twice_when_github_stumbles_half_way(pc, fakes, hub, pushes, monkeypatch):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.aaa1111/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'One', 'key': 'HARD'})
    hub.put('duels/cobra.puffy.bbb2222/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Two', 'key': 'HARD'})
    real = forge.gh_dir

    def stumble(folder):
        if folder == 'duels/cobra.puffy.bbb2222':
            raise forge.GitHubError('GitHub is having trouble (error 502). It will try again.')
        return real(folder)
    monkeypatch.setattr(forge, 'gh_dir', stumble)
    forge.check_mailbox(threads=False)
    assert len(pushes) == 1
    monkeypatch.setattr(forge, 'gh_dir', real)
    forge.check_mailbox(threads=False)
    assert len(pushes) == 2        # the second one arrives, the first is not repeated


def test_the_code_cannot_be_found_by_trying_them_all(pc):
    forge.WRONG.clear()
    paired = lambda code: json.loads(pc.ask('GET', '/hello', code=code)[2])['paired']      # noqa: E731
    wrong = '000000' if pc.code != '000000' else '111111'
    for i in range(10):
        assert pc.ask('GET', '/jobs/x', code=wrong)[0] == 401
    assert paired(pc.code) is False                 # even the right code now has to wait
    forge.WRONG.clear()
    assert paired(pc.code) is True
    for i in range(30):                             # looking for the PC without a code is never counted
        pc.ask('GET', '/hello')
    assert paired(pc.code) is True
    # The status page is only for this PC itself, not for a web site that points its name here.
    assert pc.ask('GET', '/', headers={'Host': 'evil.example:47707'})[0] == 403
    assert pc.ask('GET', '/', headers={'Host': f'localhost:{pc.port}'})[0] == 200
    # A size that is not a number is refused, not crashed on.
    assert pc.ask('POST', '/jobs', code=pc.code, headers={'Content-Length': 'abc'})[0] == 400
    forge.WRONG.clear()


def test_a_song_in_the_library_is_split_into_its_instruments_for_cobra(pc, fakes, hub, monkeypatch, tmp_path):
    made = {}

    def stems(src, folder, say):
        made['bytes'] = src.read_bytes()
        say('Splitting into instruments on the test bench', None)
        out = []
        for name in ('drums', 'vocals'):
            (folder / f'{name}.opus').write_bytes(b'OggS-' + name.encode() * 50)
            out.append({'name': name, 'file': f'{name}.opus', 'level': 0.5})
        return out
    monkeypatch.setattr(forge, 'make_stems', stems)
    song = b'm4a' * 700_000                                      # bigger than GitHub hands over in one ordinary read
    hub.put('songs/webaaaa1111/audio.m4a', song)
    # Someone else asking is turned down.
    hub.put('requests/r0000001.json', {'stems': 'webaaaa1111', 'by': 'Puffy'})
    forge.check_mailbox(threads=False)
    assert hub.get('status/r0000001.json')['state'] == 'error' and 'Only Cobra' in hub.get('status/r0000001.json')['error']
    assert not any(p.startswith('stems/') for p in hub.files)
    # Cobra asking: the whole song reaches the splitter, and each instrument lands in the library, the index last.
    hub.put('requests/r0000002.json', {'stems': 'webaaaa1111', 'by': 'Cobra'})
    forge.check_mailbox(threads=False)
    assert hub.get('status/r0000002.json')['state'] == 'done' and made['bytes'] == song
    assert sorted(p for p in hub.files if p.startswith('stems/')) == ['stems/webaaaa1111/drums.opus', 'stems/webaaaa1111/index.json', 'stems/webaaaa1111/vocals.opus']
    assert [s['name'] for s in hub.get('stems/webaaaa1111/index.json')['stems']] == ['drums', 'vocals']
    assert [c for c in hub.commits if c[1].startswith('stems/')][-1] == ('PUT', 'stems/webaaaa1111/index.json')
    assert hub.files['songs/webaaaa1111/audio.m4a'] == song and 'requests/r0000002.json' not in hub.files
    assert not (tmp_path / 'stems' / 'webaaaa1111').exists()                          # nothing is left on the PC
    # Asked again: nothing is split a second time.
    made.clear()
    hub.put('requests/r0000003.json', {'stems': 'webaaaa1111', 'by': 'cobra'})
    forge.check_mailbox(threads=False)
    assert hub.get('status/r0000003.json')['state'] == 'done' and not made
    # A song that is not there, and a request that is not a song at all.
    hub.put('requests/r0000004.json', {'stems': 'webnothere00', 'by': 'Cobra'})
    hub.put('requests/r0000005.json', {'stems': '../../etc', 'by': 'Cobra'})
    forge.check_mailbox(threads=False)
    assert hub.get('status/r0000004.json')['state'] == 'error' and hub.get('status/r0000005.json')['state'] == 'error'


class HistoryGitHub(FakeGitHub):
    """The same stand-in, which also keeps a history the way GitHub does."""

    def __init__(self):
        super().__init__()
        self.history, self.trees, self.late, self.refuse = {}, {}, None, False      # late: something saved at the worst moment
        self.head = None
        self.snap()

    def snap(self):
        tree, head = 't%d' % len(self.trees), 'c%d' % len(self.history)
        self.trees[tree] = dict(self.files)
        self.history[head] = {'tree': {'sha': tree}, 'parents': [{'sha': self.head}] if self.head else []}
        self.head = head

    def everything(self):
        """Every file that can still be reached, from the newest entry all the way back."""
        found, at = [], self.head
        while at:
            found += self.trees[self.history[at]['tree']['sha']].items()
            at = self.history[at]['parents'][0]['sha'] if self.history[at]['parents'] else None
        return found

    def put(self, path, doc):
        super().put(path, doc)
        self.snap()

    def drop(self, *paths):
        for p in paths:
            del self.files[p]
        self.version += 1
        self.snap()

    def __call__(self, method, path, token, body=None, headers=None, timeout=30):
        base = f'/repos/{self.repo}'

        def answer(status, doc):
            return status, {}, json.dumps(doc).encode()
        if path == '/graphql':
            assert token == self.token
            up = body['variables']['i']['refUpdates'][0]
            assert body['variables']['i']['repositoryId'] == 'NODE' and up['force'] is True and up['name'] == 'refs/heads/main'
            if self.refuse:
                return answer(200, {'errors': [{'message': 'no'}]})
            if self.late:
                late, self.late = self.late, None
                self.put(*late)
            if up['beforeOid'] != self.head:
                return answer(200, {'data': {'updateRefs': None}, 'errors': [{'message': 'is at another commit'}]})
            self.head = up['afterOid']
            self.version += 1
            return answer(200, {'data': {'updateRefs': {'clientMutationId': None}}})
        if path == base:
            return answer(200, {'full_name': self.repo, 'node_id': 'NODE', 'permissions': {'push': True}})
        if path == base + '/git/ref/heads/main':
            return answer(200, {'object': {'sha': self.head}})
        if path.startswith(base + '/git/commits'):
            if method == 'POST':
                sha = 'c%d' % len(self.history)
                self.history[sha] = {'tree': {'sha': body['tree']}, 'parents': body['parents']}
                return answer(201, {'sha': sha})
            return answer(200, self.history[path.rsplit('/', 1)[1]])
        if path == base + '/git/trees/main?recursive=1':
            return answer(200, {'tree': [{'path': p, 'type': 'blob', 'sha': self.sha(d)} for p, d in self.files.items()], 'truncated': False})
        if path.startswith(base + '/git/trees/'):
            return answer(200, {'tree': [{'path': p[6:], 'type': 'blob'} for p in self.files if p.startswith('songs/')]})
        had = dict(self.files)
        out = super().__call__(method, path, token, body, headers, timeout)
        if had != self.files:
            self.snap()
        return out


@pytest.fixture
def past(pc, fakes, hub, monkeypatch):
    lib = HistoryGitHub()
    monkeypatch.setattr(forge, 'github', lib)
    monkeypatch.setattr(forge, 'CLEAN_AFTER', 0)
    monkeypatch.setattr(forge, 'CONFLICT_PAUSE', 0)
    forge._CLEAN['on'] = True

    def song(i, sound):
        lib.put(f'songs/{i}/audio.m4a', sound)
        lib.put(f'songs/{i}/meta.json', {'title': 'T ' + i, 'artist': 'A'})
        lib.put(f'songs/{i}/levels.json', {'n': i})
        lib.put(f'scores/{i}/puffy.json', {'name': 'Puffy', 'levels': 'L', 'best': {'HARD': 500, 'EXPERT': 9}, 'era': 2})
        lib.put(f'ghosts/{i}/puffy/HARD.json', {'run': [1, 2]})

    def look():
        forge._BOX['etag'] = None
        forge.check_mailbox(threads=False)
    lib.song, lib.look = song, look
    song('webkeep00001', b'KEEP-SOUND')
    song('webgone00001', b'GONE-SOUND')
    return lib


def test_the_old_history_goes_once_and_then_only_after_a_delete(past):
    before = dict(past.files)
    past.look()
    assert past.files == before and past.history[past.head]['parents'] == []
    assert forge.clean_state()['songs'] == ['webgone00001', 'webkeep00001']
    past.put('people/puffy.json', {'name': 'Puffy'})
    past.song('webnew000001', b'NEW')
    past.look()
    assert past.history[past.head]['parents']                    # nothing was deleted: the history is left alone
    assert 'webnew000001' in forge.clean_state()['songs']


def test_a_deleted_song_is_gone_for_good_and_its_scores_are_kept(past):
    past.look()
    past.put('songs/webgone00001-acc/audio.m4a', b'GONE-COPY')
    past.put('stems/webgone00001/drums.opus', b'GONE-DRUMS')
    cached = forge.home() / 'songs' / 'cached'
    cached.mkdir(parents=True)
    (cached / 'audio.m4a').write_bytes(b'GONE-SOUND')
    # A phone deletes it and leaves some of it behind, and someone saves a game at the very moment of the swap.
    past.drop(*[f'songs/webgone00001/{n}' for n in ('audio.m4a', 'meta.json', 'levels.json')])
    past.late = ('plays/cobra/2026-12.json', [{'score': 77}])
    past.look()
    now = past.trees[past.history[past.head]['tree']['sha']]
    assert past.late is None and json.loads(now['plays/cobra/2026-12.json']) == [{'score': 77}]       # that game is not lost
    assert past.history[past.head]['parents'] == []
    assert [p for p in now if 'webgone' in p] == ['plays/puffy/deleted-webgone00001.json']
    assert past.get('plays/puffy/deleted-webgone00001.json')['best'] == {'HARD': 500, 'EXPERT': 9}
    sounds = [d for _, d in past.everything()]
    assert not [d for d in sounds if b'GONE-' in d] and b'KEEP-SOUND' in sounds
    assert not cached.exists() and past.get('scores/webkeep00001/puffy.json')['best']['HARD'] == 500
    assert forge.clean_state()['songs'] == ['webkeep00001'] and forge._CLEAN['next'] is None


def test_scores_a_phone_already_kept_are_not_written_over(past):
    past.look()
    past.put('plays/puffy/deleted-webgone00001.json', {'song': 'webgone00001', 'best': {'HARD': 999}})
    past.drop('songs/webgone00001/audio.m4a')
    past.look()
    assert past.get('plays/puffy/deleted-webgone00001.json')['best'] == {'HARD': 999}
    assert 'scores/webgone00001/puffy.json' not in past.files


def test_a_swap_github_refuses_is_tried_again_later(past):
    past.look()
    past.drop('songs/webgone00001/audio.m4a')
    past.refuse = True
    past.look()
    assert past.history[past.head]['parents'] and forge._CLEAN['next'] > time.time() + 500 and forge.LIBRARY['ok'] is True
    past.refuse = False
    forge._CLEAN['next'] = 0
    past.look()
    assert past.history[past.head]['parents'] == [] and forge._CLEAN['next'] is None


def test_nothing_is_cleared_while_a_song_is_being_added(past):
    past.look()
    past.drop('songs/webgone00001/audio.m4a')
    forge._BOX['active'].add('someone')
    head = past.head
    past.look()
    assert past.head == head and forge._CLEAN['next'] is not None


def test_a_battle_1v1_is_called_that_in_its_notifications(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'HARD', 'mode': 'battle'})
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {'ready': 1})
    forge.check_mailbox(threads=False)
    assert [p[1] for p in pushes] == ['Cobra invited you to a Battle 1v1', 'Cobra is ready for your Battle 1v1']


# ---- silence

def tone_file(path, plan):
    """A .wav made of (seconds, loudness) pieces."""
    import numpy as np
    parts = [np.sin(np.arange(int(sec * 22050)) * 0.12) * loud for sec, loud in plan]
    with wave.open(str(path), 'wb') as w:
        w.setnchannels(1), w.setsampwidth(2), w.setframerate(22050)
        w.writeframes((np.concatenate(parts) * 32767).astype('<i2').tobytes())
    return path


def test_silence_is_measured(tmp_path):
    share = lambda plan: forge.silent_share(tone_file(tmp_path / 'a.wav', plan))
    assert share([(20, 0)]) == 1
    assert share([(20, 0.3)]) == 0
    assert abs(share([(8, 0.3), (12, 0)]) - 0.6) < 0.02
    assert abs(share([(12, 0.3), (8, 0)]) - 0.4) < 0.02
    assert share([(0.1, 0.3), (0.6, 0)] * 30) == 0                 # gaps between notes are music
    assert share([(20, 0.02)]) == 0                                # a quiet song is still a song
    assert os.listdir(tmp_path) == ['a.wav']
    for plan, word in (([(20, 0)], 'completely silent'), ([(8, 0.3), (12, 0)], '60%')):
        with pytest.raises(RuntimeError, match=word):
            forge.refuse_silence(tone_file(tmp_path / 'a.wav', plan))
    forge.refuse_silence(tone_file(tmp_path / 'a.wav', [(12, 0.3), (8, 0)]))


def test_a_mostly_silent_song_never_reaches_the_library(pc, fakes, hub):
    fakes.silent = 0.7
    hub.files['requests/rquiet1.json'] = json.dumps({'link': 'https://youtu.be/dQw4w9WgXcQ', 'by': 'Cobra', 'at': 1}).encode()
    forge.check_mailbox(threads=False)
    said = json.loads(hub.files['status/rquiet1.json'])
    assert said['state'] == 'error' and 'silence (70%)' in said['error']
    assert not [p for p in hub.files if p.startswith(('songs/', 'requests/'))]
def test_a_speed_climb_is_called_that_in_its_notifications(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/invite.json', {'fromName': 'Cobra', 'toName': 'Puffy', 'title': 'Fuel', 'key': 'NORMAL@climb', 'mode': 'climb'})
    forge.check_mailbox(threads=False)
    hub.put('duels/cobra.puffy.abc1234/cobra.json', {'ready': 1})
    forge.check_mailbox(threads=False)
    assert [p[1] for p in pushes] == ['Cobra invited you to a Speed Climb 1v1', 'Cobra is ready for your Speed Climb 1v1']


def test_a_full_challenge_inbox_is_told(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    hub.put('challenges/full/zedd.puffy.json', {'fromName': 'Zedd', 'at': 1})
    forge.check_mailbox(threads=False)
    assert not pushes                                               # from before the helper started
    hub.put('challenges/full/cobra.puffy.json', {'fromName': 'Theron', 'title': 'Demonberry', 'at': 2})
    forge.check_mailbox(threads=False)
    forge.check_mailbox(threads=False)
    hub.put('challenges/full/cobra.puffy.json', {'fromName': 'Theron', 'title': 'Demonberry', 'at': 3})
    forge.check_mailbox(threads=False)                              # tried again right away: not told twice
    assert [p[1:3] for p in pushes] == [('Your challenge inbox is full', 'Theron tried to challenge you')]


def test_cobra_is_told_who_wants_their_money(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/cobra/phone1.json', SUB)
    now = int(time.time() * 1000)
    hub.put('asks/puffy.json', {'dollars': 25, 'at': now})          # asked while this PC was off: still told
    hub.put('asks/old.json', {'dollars': 5, 'at': now - 9 * 86400000})
    hub.put('asks/cobra.json', {'dollars': 5, 'at': now})
    hub.put('asks/odd.json', {'dollars': 'a lot', 'at': now})
    forge.check_mailbox(threads=False)
    forge.check_mailbox(threads=False)
    assert [p[1:3] for p in pushes] == [('Puffy wants their money', '$25 won from bounties')]
    forge._PUSH.pop('asks_tree')                                    # the helper starts again: not told twice
    hub.put('asks/puffy.json', {'dollars': 40.5, 'at': now + 5})
    forge.check_mailbox(threads=False)
    forge._PUSH.pop('asks_tree')
    forge.check_mailbox(threads=False)
    assert [p[2] for p in pushes] == ['$25 won from bounties', '$40.50 won from bounties']


def test_a_player_challenge_is_told_once(pc, fakes, hub, pushes):
    pytest.importorskip('py_vapid')
    hub.put('push/subs/puffy/phone1.json', SUB)
    hub.put('challenges/cobra.puffy.old12345/challenge.json', {'fromName': 'Cobra', 'title': 'Old', 'key': 'HARD', 'score': 5})
    forge.check_mailbox(threads=False)
    assert not pushes                                               # what was there before the helper started is not announced
    hub.put('challenges/cobra.puffy.abc1234/run.json', {'run': []})
    forge.check_mailbox(threads=False)
    assert not pushes                                               # only the run so far
    doc = {'fromName': 'Cobra', 'title': 'Demonberry', 'key': 'HARD@1.5', 'score': 114684}
    hub.put('challenges/cobra.puffy.abc1234/challenge.json', doc)
    forge.check_mailbox(threads=False)
    hub.put('challenges/cobra.puffy.abc1234/challenge.json', {**doc, 'tried': 90000})
    forge.check_mailbox(threads=False)
    assert [p[1:3] for p in pushes] == [('Cobra challenged you', '')]


# ------------------------------------------------------------------ the hub for phones

def _on(check, secs=5):
    end = time.time() + secs
    while time.time() < end:
        if check():
            return True
        time.sleep(0.02)
    return False


class Line:
    """A phone's line to the hub."""

    def __init__(self, port, origin=forge.PUSH_SITE, source='100.64.0.1', path='/'):
        from websockets.sync.client import connect
        self.ws = connect(f'ws://127.0.0.1:{port}{path}', origin=origin, additional_headers={'X-Forwarded-For': source}, open_timeout=5, proxy=None)
        self.hello = self.get()

    def get(self, secs=3):
        return json.loads(self.ws.recv(timeout=secs))

    def say(self, **doc):
        self.ws.send(json.dumps(doc))

    def proof(self, who='sam', key=TOKEN, m=0):
        c = 'c' * 32
        return {'t': 'login', 'who': who, 'c': c, 'm': m, 'mac': forge.hub_proof(key, 'phone', self.hello['n'], c, who)}

    def login(self, who='sam', **more):
        self.say(**self.proof(who, **more))
        ok = self.get()
        assert ok['t'] == 'ok' and ok['mac'] == forge.hub_proof(TOKEN, 'hub', 'c' * 32, self.hello['n'], who)
        self.ok = ok
        self.until('on')
        return self

    def until(self, kind, secs=3, **want):
        """The next message of a kind, whatever comes before it."""
        end = time.time() + secs
        while True:
            doc = self.get(max(0.01, end - time.time()))
            if doc['t'] == kind and all(doc.get(k) == v for k, v in want.items()):
                return doc

    def closed(self, secs=5):
        """The code the hub hung up with."""
        from websockets.exceptions import ConnectionClosed
        end = time.time() + secs
        while time.time() < end:
            try:
                self.ws.recv(timeout=max(0.01, end - time.time()))
            except ConnectionClosed as e:
                return e.rcvd.code if e.rcvd else 0
            except TimeoutError:
                break
        return None


@pytest.fixture
def line(hub, monkeypatch):
    import threading
    pytest.importorskip('websockets')
    h = forge.Hub(0)
    threading.Thread(target=h.run, daemon=True).start()
    assert _on(lambda: h.up)
    monkeypatch.setattr(forge, 'HUB', h)
    forge.LIBRARY.update(ok=True, at=time.time())
    forge._WAKE.clear()
    h.gh = hub
    yield h
    h.loop.call_soon_threadsafe(h.stop.set)
    assert _on(lambda: not h.up)


def _turned_away(port, **more):
    from websockets.exceptions import InvalidStatus
    try:
        got = Line(port, **more)
    except InvalidStatus as e:
        assert not e.response.body
        return e.response.status_code
    got.ws.close()
    return None


def test_the_hub_lets_in_only_who_has_the_key(line, capsys):
    a = Line(line.port)
    assert set(a.hello) == {'t', 'v', 'n'} and len(a.hello['n']) == 32
    a.login('sam')
    assert a.ok['fresh'] is True and line.online('sam') and not line.online('puffy')
    wrong = Line(line.port)
    wrong.say(**wrong.proof(key='github_pat_somebody_elses_key'))
    assert wrong.closed() == 4003
    # An answer that was good once is worth nothing on another connection, nor twice on its own.
    old = a.proof('sam')
    again = Line(line.port)
    assert again.hello['n'] != a.hello['n']
    again.say(**old)
    assert again.closed() == 4003
    a.say(**old)
    assert a.closed() == 1008
    # An answer made for one name does not do for another, and the hub's own proof is no login.
    other = Line(line.port)
    other.say(**{**other.proof('sam'), 'who': 'cobra'})
    assert other.closed() == 4003
    back = Line(line.port)
    back.say(t='login', who='sam', c='c' * 32, m=0, mac=forge.hub_proof(TOKEN, 'hub', back.hello['n'], 'c' * 32, 'sam'))
    assert back.closed() == 4003
    # Without logging in nothing is heard, and nothing is listened to.
    mute = Line(line.port)
    mute.say(t='news', k='lib')
    assert mute.closed() == 4003 and not forge._WAKE.is_set()
    assert _on(lambda: not line.phones and not line.knocking) and line.refused == 5
    words = capsys.readouterr().out + ((forge.home() / 'forge.log').read_text() if (forge.home() / 'forge.log').exists() else '')
    assert TOKEN not in words and '100.64.0.1' not in words


def test_the_hub_answers_only_pages_of_the_game(line):
    assert _turned_away(line.port, origin='https://evil.example') == 403
    assert _turned_away(line.port, origin=None) == 403
    assert _turned_away(line.port, path='/library-token') == 404
    assert _turned_away(line.port, path='/..%2fconfig.json') == 404
    # An ordinary browser visit gets nothing of the status page either.
    for path in ('/', '/jobs', '/show'):
        try:
            with urllib.request.urlopen(f'http://127.0.0.1:{line.port}{path}', timeout=5) as r:
                raise AssertionError(r.status)
        except urllib.error.HTTPError as e:
            assert e.code in (403, 404) and b'Cobra' not in e.read()


def test_the_hub_hangs_up_on_what_it_does_not_know(line):
    odd = ['', 'x', '[]', '1', 'null', '{"t":"run","cmd":"dir"}', '{"t":"ping"}', '{"t":"ping","m":2}', '{"t":"ping","m":true}', '{"t":"ping","m":0,"x":1}',
           '{"t":"news","k":"score"}', '{"t":"news","k":"lib","d":"x"}', '{"t":"news","k":"ready","d":"duels/../x"}', '{"t":"news","k":"ready","d":["duels"]}',
           '{"t":"news","k":"ready","d":"songs/sam.puffy.abc1234"}', '[' * 400, '{"t":["ping"],"m":0}',
           '{"t":"news","k":"ready","d":"duels/luis.puffy.abc1234"}']       # a match this player is not in
    for i, text in enumerate(odd):
        a = Line(line.port, source=f'100.64.1.{i}').login('sam')
        a.ws.send(text)
        assert a.closed() == 1008, text
    a = Line(line.port).login('sam')
    a.ws.send(b'{"t":"ping","m":0}')            # bytes, not words
    assert a.closed() == 1008
    a = Line(line.port).login('sam')
    a.ws.send('{"t":"ping","m":0,"x":"' + 'y' * 5000 + '"}')
    assert a.closed() == 1009                   # too big: not even read
    b = Line(line.port)
    b.ws.send('z' * 100_000)
    assert b.closed() in (1009, 0)
    assert Line(line.port).login('sam').ok        # and it goes on for everyone else


def test_the_hub_survives_a_flood(line, monkeypatch):
    good = Line(line.port, source='100.64.9.9').login('puffy')
    a = Line(line.port).login('sam')
    try:
        for _ in range(500):
            a.say(t='news', k='lib')
    except Exception:  # noqa: BLE001 - it is cut off while still talking
        pass
    assert a.closed() == 1008
    good.say(t='ping', m=0)
    assert good.until('pong')['fresh'] is True
    # Knocking without logging in: four from one address, twenty in all, and never in the way of who is inside.
    held = [Line(line.port, source='100.64.2.2') for _ in range(forge.HUB_KNOCKING_ONE)]
    assert _turned_away(line.port, source='100.64.2.2') == 503
    held += [Line(line.port, source=f'100.64.3.{i}') for i in range(forge.HUB_KNOCKING - len(held))]
    assert _turned_away(line.port, source='100.64.4.4') == 503
    good.say(t='ping', m=0)
    assert good.until('pong')
    for h in held:
        h.ws.close()
    assert _on(lambda: not line.knocking)
    # Wrong keys over and over: after twenty in a minute the address is not heard any more. Others still are.
    for _ in range(forge.HUB_TRIES):
        w = Line(line.port, source='100.64.5.5')
        w.say(**w.proof(key='wrong_wrong_wrong_wrong'))
        assert w.closed() == 4003
    assert _turned_away(line.port, source='100.64.5.5') == 429
    # Logging in properly often (the app opened and closed) does not count.
    for _ in range(forge.HUB_TRIES + 5):
        Line(line.port, source='100.64.6.6').login('luis').ws.close()
    # Half a handshake, or rubbish, takes no place for long.
    for i in range(30):
        s = socket.create_connection(('127.0.0.1', line.port))
        s.sendall(b'GET / HTTP/1.1\r\nHost: x\r\nOrigin: ' + forge.PUSH_SITE.encode() + b'\r\nX-Forwarded-For: 100.65.0.' + str(i).encode() + b'\r\n\r\n')
        s.close()
    assert Line(line.port, source='100.64.7.7').login('sam').ok


def test_the_hub_has_room_for_so_many(line, monkeypatch):
    monkeypatch.setattr(forge, 'HUB_PHONES', 7)
    phones = [Line(line.port, source=f'100.64.0.{i}').login('sam') for i in range(forge.HUB_SAME)]
    more = Line(line.port)
    more.say(**more.proof('sam'))
    assert more.closed() == 4009                # five phones of one player are enough
    phones += [Line(line.port, source=f'100.64.1.{i}').login(f'p{i}') for i in range(2)]
    more = Line(line.port)
    more.say(**more.proof('zed'))
    assert more.closed() == 4009
    phones[0].ws.close()
    assert _on(lambda: len(line.phones) == 6)
    assert Line(line.port).login('zed').ok


def test_the_hub_does_not_wait_for_the_silent(line, monkeypatch):
    monkeypatch.setattr(forge, 'HUB_LOGIN', 0.5)
    monkeypatch.setattr(forge, 'HUB_IDLE', 1)
    assert Line(line.port).closed() == 1008
    a = Line(line.port).login('sam')
    began = time.time()
    assert a.closed() == 1008 and time.time() - began < 3
    assert _on(lambda: not line.phones)


def test_invites_and_changes_reach_the_right_phones(line):
    cobra, puffy, luis = (Line(line.port, source=f'100.64.0.{i}').login(w) for i, w in enumerate(('cobra', 'puffy', 'luis')))
    forge._WAKE.clear()
    cobra.say(t='news', k='invite', d='duels/cobra.puffy.abc1234')
    assert puffy.until('news') == {'t': 'news', 'k': 'invite', 'd': 'duels/cobra.puffy.abc1234'}
    assert _on(forge._WAKE.is_set)              # this PC looks at once, so the notification goes out at once
    # The library changed, whoever did it: everyone hears it, once for each change.
    line.gh.put('songs/x/meta.json', {'id': 'x'})
    forge.check_mailbox(threads=False)
    for p in (cobra, puffy, luis):
        assert p.until('news') == {'t': 'news', 'k': 'lib'}
    forge.check_mailbox(threads=False)
    forge._BOX['etag'] = None
    forge.check_mailbox(threads=False)          # asked again in full, but nothing is different
    luis.say(t='ping', m=0)
    assert luis.get()['t'] == 'pong'            # and neither the invite nor a second change came to this phone
    # While GitHub wants to be left alone, no phone can make this PC ask.
    forge.LIBRARY.update(ok=False)
    time.sleep(0.4)
    forge._WAKE.clear()
    cobra.say(t='news', k='lib')
    cobra.say(t='ping', m=0)
    assert cobra.until('pong')['fresh'] is False and not forge._WAKE.is_set()


def test_the_hub_knows_who_is_on_and_who_is_not_on_the_hub(line):
    know, gh = {}, line.gh
    a = Line(line.port).login('sam')
    line.look_marks(know)
    assert a.until('on', far=[])['who'] == ['sam']
    gh.online = {'old': ('a' * 40, time.time() - 5), 'gone': ('b' * 40, time.time() - 400)}
    line.look_marks(know)
    assert a.until('on', far=['old'])           # a phone with an older version: marks are needed
    b = Line(line.port).login('old')
    assert a.until('on')['who'] == ['old', 'sam']
    b.ws.close()
    assert a.until('on', who=['sam'])['far'] == []      # it was here and left; its mark from before says nothing
    gh.online['old'] = ('c' * 40, time.time() + 2)      # and is back without the hub
    line.look_marks(know)
    assert a.until('on', far=['old'])
    line.marks_at = 0                           # GitHub has not said for a while: not known, which is something else than nobody
    assert a.until('on', secs=5)['far'] is None
    # A player with two phones: the one on the hub keeps no mark, so the mark is of the other one.
    line.marks, line.marks_at = {'sam': time.time()}, time.time()
    assert line.far() == ['sam']
    a.say(t='ping', m=1)
    a.until('pong')
    assert line.far() == []


def test_a_notification_waits_for_someone_who_is_on_the_hub(line, monkeypatch):
    sent, held = [], forge._PUSH
    monkeypatch.setattr(forge, 'push_keys', lambda: ('k', 'p'))
    monkeypatch.setattr(forge, 'deliver', lambda sub, doc, key: sent.append(doc['title']) or 201)
    monkeypatch.setitem(held, 'subs', {'sam': {'a.json': {'endpoint': 'https://web.push.apple.com/x'}}})
    for name in ('seen', 'held', 'busy'):
        monkeypatch.setitem(held, name, {})
    monkeypatch.setitem(held, 'state', {'duels/n1': {}, 'duels/n2': {}})
    a = Line(line.port).login('sam')
    assert forge.push_to('sam', 'one', '', 'duel-n1') == 0 and not sent
    now = time.time()
    a.say(t='ping', m=0)                        # still there
    a.until('pong')
    monkeypatch.setattr(forge.time, 'time', lambda: now + 21)
    line.heard['sam'] = now + 5
    forge.send_missed()
    forge.send_held()
    assert not sent and not held['seen']
    # Closed the hard way right after: nothing more is heard, so they are told after all, once.
    line.heard['sam'] = now + 20
    assert forge.push_to('sam', 'two', '', 'duel-n2') == 0
    monkeypatch.setattr(forge.time, 'time', lambda: now + 50)
    for _ in range(3):
        forge.send_missed()
        forge.send_held()
    assert sent == ['two']


FUNNEL_ON = '''
# Funnel on:
#     - https://some-pc.tail0a1b2.ts.net:8443

https://some-pc.tail0a1b2.ts.net (tailnet only)
|-- /        proxy http://127.0.0.1:7420
|-- /lo/wake proxy http://127.0.0.1:7421

https://some-pc.tail0a1b2.ts.net:8443 (Funnel on)
|-- / proxy http://127.0.0.1:47717
'''


def _config(port=8443, to='http://127.0.0.1:47717', funnel=True, path='/'):
    host = 'some-pc.tail0a1b2.ts.net'
    return {'TCP': {'443': {'HTTPS': True}, str(port): {'HTTPS': True}},
            'Web': {host + ':443': {'Handlers': {'/': {'Proxy': 'http://127.0.0.1:7420'}}}, f'{host}:{port}': {'Handlers': {path: {'Proxy': to}}}},
            **({'AllowFunnel': {f'{host}:{port}': True}} if funnel else {})}


def test_the_address_is_only_taken_when_funnel_brings_our_port():
    host = 'some-pc.tail0a1b2.ts.net'
    assert forge.funnel_json(_config(), 47717) == host
    assert forge.funnel_json({'Foreground': {'x': _config()}}, 47717) == host
    for doc in (_config(funnel=False), _config(to='http://127.0.0.1:7420'), _config(port=10000), _config(path='/x'), {}, None, [], {'Web': None}):
        assert forge.funnel_json(doc, 47717) == '', doc
    assert forge.funnel_text(FUNNEL_ON, 47717) == host
    assert forge.funnel_text(FUNNEL_ON.replace('8443 (Funnel on)', '8443 (tailnet only)'), 47717) == ''
    assert forge.funnel_text(FUNNEL_ON.replace('47717', '7420'), 47717) == ''
    assert forge.funnel_text(FUNNEL_ON.split('https://some-pc.tail0a1b2.ts.net:8443 (')[0], 47717) == ''
    assert forge.funnel_text('No serve config', 47717) == ''


def test_tailscale_is_only_ever_asked(monkeypatch, tmp_path):
    asked = []

    def run(args, **more):
        asked.append(args[1:])
        old = '--json' in args and len(asked) == 1
        return subprocess.CompletedProcess(args, 1 if old else 0, FUNNEL_ON if '--json' not in args else json.dumps(_config()), '')

    monkeypatch.setattr(forge, 'tailscale_exe', lambda: '/usr/bin/tailscale')
    monkeypatch.setattr(forge.subprocess, 'run', run)
    assert forge.ask_funnel(47717) == forge.ask_funnel(47717) == 'some-pc.tail0a1b2.ts.net'
    assert asked == [['funnel', 'status', '--json'], ['funnel', 'status'], ['funnel', 'status', '--json']]
    monkeypatch.setattr(forge, 'tailscale_exe', lambda: None)
    assert forge.ask_funnel(47717) == ''


def test_the_address_goes_in_the_library_and_out_again(hub):
    forge.publish_hub('some-pc.tail0a1b2.ts.net')
    assert hub.get('push/hub.json') == {'v': 1, 'host': 'some-pc.tail0a1b2.ts.net', 'port': 8443}
    forge.publish_hub('some-pc.tail0a1b2.ts.net')
    assert len(hub.commits) == 1                # nothing new, nothing written
    forge.publish_hub('')
    forge.publish_hub('')
    assert 'push/hub.json' not in hub.files and len(hub.commits) == 2


@pytest.mark.parametrize('how', ['off', 'missing'])
def test_the_helper_runs_without_the_hub(hub, monkeypatch, how):
    hub.put('push/hub.json', {'v': 1, 'host': 'x', 'port': 8443})
    monkeypatch.setattr(forge, 'HUB', None)
    if how == 'off':
        monkeypatch.setattr(forge, 'HUB_ON', False)
    else:
        monkeypatch.setitem(sys.modules, 'websockets.asyncio.server', None)

    class Enough(Exception):
        pass

    def stop(secs):
        raise Enough

    monkeypatch.setattr(forge.time, 'sleep', stop)
    with pytest.raises(Enough):
        forge.keep_hub()
    assert forge.HUB is None and 'push/hub.json' not in hub.files and 'phones' not in forge.hub_line()
    forge.check_mailbox(threads=False)
    assert forge.LIBRARY['ok'] and forge.in_game('sam') == ''


# ---- the players without a phone

def test_two_visits_a_day_at_times_that_differ():
    day, seen = forge.datetime.date(2027, 1, 1), set()
    for n in range(400):
        on = day + forge.datetime.timedelta(days=n)
        times = {who: forge.visits(who, on) for who in forge.REGULARS}
        assert times == {who: forge.visits(who, on) for who in forge.REGULARS}        # a restart changes nothing
        assert times['clyde'] != times['jason']
        for who, (a, b) in times.items():
            assert b - a >= forge.REGULAR_APART - 3600                                 # (an hour for the clocks changing)
            for at in (a, b):
                assert 9 <= forge.datetime.datetime.fromtimestamp(at).hour <= 23
                assert forge.visiting(who, at) and forge.visiting(who, at + 3599)
                assert not forge.visiting(who, at - 1) and not forge.visiting(who, at + 3600)
                seen.add(forge.datetime.datetime.fromtimestamp(at).strftime('%H:%M'))
    assert len(seen) > 500


class Marks:
    """The online marks on GitHub, for the players without a phone and the ones with one."""

    def __init__(self):
        self.refs, self.made, self.calls, self.now, self.free = {}, {}, [], 0, 0

    def put(self, who):
        sha = f'{len(self.made):040x}'
        self.made[sha], self.refs['heads/online/' + who] = self.now, sha

    def gh(self, method, path, body=None, etag=None, timeout=30):
        self.calls.append((method, path))
        if path == '/git/matching-refs/heads/online/':
            tag = repr(sorted(self.refs.items()))
            if etag == tag:
                self.free += 1
                return 304, {}, None
            return 200, {'etag': tag}, [{'ref': 'refs/' + r, 'object': {'sha': s}} for r, s in self.refs.items()]
        if path == '/git/trees':
            return 201, {}, {'sha': 'tree'}
        if path == '/git/commits':
            assert body == {'message': 'online', 'tree': 'tree', 'parents': []}
            sha = f'{len(self.made):040x}'
            self.made[sha] = self.now
            return 201, {}, {'sha': sha}
        if method == 'GET':
            at = forge.datetime.datetime.fromtimestamp(self.made[path.rsplit('/', 1)[1]], forge.datetime.timezone.utc)
            return 200, {}, {'committer': {'date': at.strftime('%Y-%m-%dT%H:%M:%SZ')}}
        name = body['ref'][5:] if path == '/git/refs' else path[len('/git/refs/'):]
        if method == 'POST':
            assert name not in self.refs
        elif name not in self.refs:
            return 422, {}, {}
        if method == 'DELETE':
            self.refs.pop(name)
            return 204, {}, None
        self.refs[name] = body['sha']
        return 201 if method == 'POST' else 200, {}, {}


def test_a_visit_keeps_the_mark_up_for_an_hour(monkeypatch):
    marks, on, seen, renewed = Marks(), {}, {}, set()
    monkeypatch.setattr(forge, 'gh', marks.gh)
    start = int(forge.visits('clyde', forge.datetime.date(2027, 1, 5))[0])
    for t in range(-60, 3700, 5):
        marks.now = start + t
        if t % 120 == 0:
            marks.put('cobra')                  # one of the two alone changes nothing
        forge.regulars_step(on, seen, marks.now)
        assert ('heads/online/clyde' in marks.refs) == (0 <= t < 3600)
        renewed.add(marks.refs.get('heads/online/clyde'))
    assert 29 <= len(renewed) <= 34
    assert marks.free > 600                     # looking costs nothing while nothing changes


def test_nobody_comes_while_cobra_and_puffy_are_both_there(monkeypatch):
    marks, on, seen = Marks(), {}, {}
    monkeypatch.setattr(forge, 'gh', marks.gh)
    start = int(forge.visits('jason', forge.datetime.date(2027, 1, 5))[0])
    for t in range(0, 3600, 5):
        marks.now = start + t
        if t % 120 == 0:
            marks.put('cobra')
            if 1200 <= t < 1800:
                marks.put('puffy')              # comes at 20 minutes, and is closed the hard way: the last mark stays, and grows old
        forge.regulars_step(on, seen, marks.now)
        up = 'heads/online/jason' in marks.refs
        if t < 1200:
            assert up
        elif t < 1680 + forge.MARK_GONE + forge.REGULAR_AFTER - 10:
            assert not up, t
        elif t > 1680 + forge.MARK_GONE + forge.REGULAR_AFTER + 10:
            assert up, t


def test_nobody_comes_when_it_cannot_be_told_who_is_there(monkeypatch):
    marks = Marks()
    monkeypatch.setattr(forge, 'gh', lambda *a, **k: (404, {}, None) if 'matching' in a[1] else marks.gh(*a, **k))
    with pytest.raises(forge.GitHubError):
        forge.regulars_step({}, {}, forge.visits('jason', forge.datetime.date(2027, 1, 5))[0] + 5)
    assert not marks.refs


# ---- the two together: who is on the hub, and the players without a phone

def _visit(line, monkeypatch, who='jason'):
    """A visit under way at GitHub's stand-in, by the real clock. Gives a function that takes one step."""
    marks, on, seen = Marks(), {}, {}
    monkeypatch.setattr(forge, 'gh', marks.gh)
    monkeypatch.setattr(forge, 'visiting', lambda w, now: w == who)

    def step(ahead=0):
        marks.now = time.time() + ahead
        forge.regulars_step(on, seen, marks.now)

    return marks, step


def test_a_visit_shows_on_the_hub_like_anyone_else(line, monkeypatch):
    marks, step = _visit(line, monkeypatch)
    a = Line(line.port).login('cobra')
    know = {}
    line.look_marks(know)
    step()
    line.look_marks(know)
    # Just a name in the list, exactly like a player with a phone on the hub, and nobody has to keep a mark for it.
    assert a.until('on', who=['cobra', 'jason']) == {'t': 'on', 'who': ['cobra', 'jason'], 'far': []}
    Line(line.port).login('luis')
    assert a.until('on') == {'t': 'on', 'who': ['cobra', 'jason', 'luis'], 'far': []}
    monkeypatch.setattr(forge, 'visiting', lambda w, now: False)
    step()                                      # the hour is over
    assert a.until('on') == {'t': 'on', 'who': ['cobra', 'luis'], 'far': []}


@pytest.mark.parametrize('second', ['hub', 'mark'])
def test_a_visit_ends_when_the_second_of_the_two_comes(line, monkeypatch, second):
    marks, step = _visit(line, monkeypatch)
    a, know = Line(line.port).login('cobra'), {}
    line.look_marks(know)
    step()
    assert a.until('on', who=['cobra', 'jason']) and 'heads/online/jason' in marks.refs
    forge._REGULARS_WAKE.clear()
    if second == 'hub':
        b = Line(line.port).login('puffy')
        assert a.until('on')['who'] == ['cobra', 'puffy']      # in the very message that says puffy came
        assert forge._REGULARS_WAKE.is_set()    # and the mark at GitHub goes now, not at the next look
        assert not any(r.endswith(('cobra', 'puffy')) for r in marks.refs)
    else:
        marks.now = time.time() + 1
        marks.put('puffy')                      # an older version, or no way to the hub
        line.look_marks(know)
        doc = a.until('on')
        assert doc['who'] == ['cobra'] and doc['far'] == ['puffy']
    step()
    assert 'heads/online/jason' not in marks.refs
    # Puffy leaves again: nobody is back until that has been over for a while.
    if second == 'hub':
        b.ws.close()
        assert _on(lambda: not line.has('puffy'))
    else:
        marks.refs.pop('heads/online/puffy')
        line.look_marks(know)
    step()
    assert 'heads/online/jason' not in marks.refs and 'jason' not in line.who_message()['who']
    step(forge.REGULAR_AFTER + 10)
    assert 'heads/online/jason' in marks.refs


def test_nobody_comes_when_the_two_are_only_known_through_the_hub(line, monkeypatch):
    marks, step = _visit(line, monkeypatch)
    a, b = Line(line.port).login('cobra'), Line(line.port, source='100.64.0.2').login('puffy')
    step()
    assert not marks.refs and forge.both_there({}, time.time())
    b.ws.close()
    assert _on(lambda: not line.has('puffy')) and not forge.both_there({}, time.time())
    marks.now = time.time()
    marks.put('puffy')                          # one on the hub, the other by a mark
    assert forge.both_there({}, time.time())
    a.ws.close()
    assert _on(lambda: not line.has('cobra')) and not forge.both_there({}, time.time())


def test_a_visit_nobody_can_renew_goes_out_on_the_hub_too(line):
    line.guests = {'clyde': time.time() - forge.MARK_GONE - 1}
    assert 'clyde' not in line.who_message()['who']
