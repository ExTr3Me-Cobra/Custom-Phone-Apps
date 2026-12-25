#!/usr/bin/env python3
"""Writes sw-files.js: the list of files the app keeps for offline use, and a version that changes whenever any of them does.
Run it after every change, before pushing:  python3 tools/build_sw.py"""
import hashlib, json, os
root = os.path.join(os.path.dirname(__file__), '..')
keep = ('index.html', 'style.css', 'manifest.webmanifest')
dirs = ('js', 'css', 'data', 'img')          # pictures/ (18 MB) is kept only as you look at each one
files = [f for f in keep]
for d in dirs:
    for base, _, names in os.walk(os.path.join(root, d)):
        files += [os.path.relpath(os.path.join(base, n), root).replace(os.sep, '/') for n in names if not n.startswith('.')]
files.sort()
h = hashlib.sha256()
for f in files:
    h.update(f.encode()); h.update(open(os.path.join(root, f), 'rb').read())
open(os.path.join(root, 'sw-files.js'), 'w').write(f"// Made by tools/build_sw.py. Don't edit.\nconst VERSION = 'loadout-{h.hexdigest()[:12]}';\nconst FILES = {json.dumps(['./'] + [f for f in files if f != 'index.html'])};\n")
print(len(files), 'files')
