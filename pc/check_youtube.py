"""Run by the automatic check, as information only: tries the real thing against YouTube with a freely
licensed tune (Kevin MacLeod, CC BY). YouTube often refuses GitHub's machines, so a failure here says
little; a success proves search, matching and download work with the installed yt-dlp."""
import os
import sys
import tempfile
from pathlib import Path

sys.path.insert(0, os.path.join(os.environ['LOCALAPPDATA'], 'Cobra Keys Forge'))
import forge  # noqa: E402

match = forge.search('Carefree', 'Kevin MacLeod', 205, lambda *a: None)
print('match:', match)
folder = Path(tempfile.mkdtemp())
song = forge.download(match['url'], folder, lambda m, p=None: None)
print('downloaded', song.name, song.stat().st_size, 'bytes')
assert song.stat().st_size > 500_000
