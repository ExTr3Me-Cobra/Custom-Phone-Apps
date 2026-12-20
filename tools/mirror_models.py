"""Copies every one-time download the app uses into the 'basilisk-models' release of this repository.

Run by .github/workflows/mirror-basilisk-models.yml. Each file is downloaded from where it is published,
checked against the checksum in packs.py, and uploaded under a name that starts with that checksum, so a
file already there is skipped and a changed file never replaces an old one.
"""
import hashlib
import json
import os
import subprocess
import sys
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
import packs  # noqa: E402

TAG = 'basilisk-models'
NOTES = ('Model files Basilisk 7 downloads on first use, copied here unchanged from their publishers. '
         'Licences and sources are listed in THIRD-PARTY.md on the claude/video-grabber-app branch. '
         'The upscaler models (2xLiveActionV1, AnimeJaNai) are CC BY-NC-SA 4.0: non-commercial use only.')


def gh(*args, check=True):
    return subprocess.run(['gh', *args], check=check, capture_output=True, text=True)


def main():
    if gh('release', 'view', TAG, check=False).returncode != 0:
        gh('release', 'create', TAG, '--title', 'Basilisk 7 model files', '--notes', NOTES, '--latest=false')
    have = {a['name'] for a in json.loads(gh('release', 'view', TAG, '--json', 'assets').stdout)['assets']}
    work = Path('mirror-tmp')
    work.mkdir(exist_ok=True)
    for name, (_folder, files) in packs.FILES.items():
        for file, url, size, sha in files:
            asset = packs.mirror_name(file, sha)
            if asset in have:
                print('already there:', asset)
                continue
            dest = work / asset
            h, got = hashlib.sha256(), 0
            req = urllib.request.Request(url, headers={'User-Agent': 'Basilisk7'})
            with urllib.request.urlopen(req, timeout=120) as r, open(dest, 'wb') as f:
                for block in iter(lambda: r.read(1 << 20), b''):
                    f.write(block)
                    h.update(block)
                    got += len(block)
            if got != size or h.hexdigest() != sha:
                raise SystemExit(f'{name}/{file}: not the expected file ({got} bytes, {h.hexdigest()})')
            gh('release', 'upload', TAG, str(dest))
            dest.unlink()
            print('copied:', asset, f'{size:,} bytes')


if __name__ == '__main__':
    main()
