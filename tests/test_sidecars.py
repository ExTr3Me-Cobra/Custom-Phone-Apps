"""Subtitle files saved next to a video, for players that don't read the tracks inside it. Synthetic data only:
- the English subtitle becomes "Name.srt", the rest "Name.<language>.srt", two of a language "Name.fra.2.srt";
- they are real SRT files with the cues of the originals;
- a file already there is left alone; a video with no subtitles gets none;
- renaming the video in the library renames them too; deleting it from the library sends them to the Recycle Bin.
Run: python tests/test_sidecars.py"""
import os, subprocess, sys, tempfile, types
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))
tmp = Path(tempfile.mkdtemp())
os.environ['APPDATA'] = str(tmp / 'appdata')
os.environ['LOCALAPPDATA'] = str(tmp / 'local')
import core  # noqa: E402
import applog  # noqa: E402
applog.setup('test')

folder = tmp / 'Videos'
folder.mkdir()
video = folder / 'Episode One.mp4'
subprocess.run([core.tool('ffmpeg'), '-v', 'error', '-y', '-f', 'lavfi', '-i', 'testsrc=s=160x90:d=3:r=10',
                '-c:v', 'libx264', str(video)], check=True)
subs = []
for i, (lang, text) in enumerate([('fr', 'Bonjour'), ('en-US', 'Hello there'), ('de', 'Hallo'), ('fra', 'Salut')]):
    f = tmp / f's{i}.vtt'
    f.write_text(f'WEBVTT\n\n00:00:00.500 --> 00:00:01.500\n{text}\n', encoding='utf-8')
    subs.append((str(f), lang, None))

out = core.write_sidecars(video, subs)
names = sorted(p.name for p in out)
assert names == ['Episode One.deu.srt', 'Episode One.fra.2.srt', 'Episode One.fra.srt', 'Episode One.srt'], names
main = (folder / 'Episode One.srt').read_text('utf-8')
assert '00:00:00,500 --> 00:00:01,500' in main and 'Hello there' in main, main
assert 'Bonjour' in (folder / 'Episode One.fra.srt').read_text('utf-8')
assert 'Salut' in (folder / 'Episode One.fra.2.srt').read_text('utf-8')
print('ok   English as Name.srt, the rest by language, real SRT with the same cues')

(folder / 'Episode One.srt').write_text('mine', encoding='utf-8')
assert core.write_sidecars(video, subs[1:2]) == [] and (folder / 'Episode One.srt').read_text() == 'mine'
other = folder / 'Episode Two.mp4'
other.write_bytes(video.read_bytes())
assert core.write_sidecars(other, []) == [] and core.sidecars(other) == []
(folder / 'Episode One extra.srt').write_text('x')   # another video's file, not this one's
assert len(core.sidecars(video)) == 4, core.sidecars(video)
print('ok   a file already there is left alone; no subtitles, no files; other names are not counted')

import app  # noqa: E402
trashed = []
sys.modules['send2trash'] = types.SimpleNamespace(send2trash=lambda p: (trashed.append(Path(p).name), os.remove(p)))
api = app.Api.__new__(app.Api)
entry = {'id': 'e1', 'path': str(video), 'title': 'Episode One'}
api._lib = types.SimpleNamespace(entries=[entry], lock=__import__('threading').Lock(), save=lambda: None,
                                 drop_thumbs=lambda i: None)
api._entry = lambda i: entry
api._ok = lambda e: {'ok': True}
assert api.rename('e1', 'Pilot')['ok']
assert sorted(p.name for p in core.sidecars(folder / 'Pilot.mp4')) == \
    sorted(['Pilot.fra.2.srt', 'Pilot.fra.srt', 'Pilot.deu.srt', 'Pilot.srt']), list(folder.iterdir())
assert (folder / 'Episode One extra.srt').exists()
print('ok   renaming the video renames its subtitle files, and only those')
assert api.remove('e1', True)['ok']
assert sorted(trashed) == sorted(['Pilot.fra.2.srt', 'Pilot.fra.srt', 'Pilot.deu.srt', 'Pilot.mp4', 'Pilot.srt']), trashed
assert (folder / 'Episode One extra.srt').exists()
print('ok   deleting the video sends its subtitle files to the Recycle Bin too')
print('SIDECAR TESTS PASSED')
