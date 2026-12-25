#!/usr/bin/env python3
"""PERSONAL-USE (removable): writes data/personal/standards.json, the rank table the Android app uses by default.

It is the Android app's purged table, plus the exercises it never had from the personal-use table (purged numbers
are never replaced), as StandardsData.kt does it. Anything still missing keeps its V1 standard (js/app.js).
Run: python3 tools/build_standards.py <path to the Android app's assets folder>
To remove it: delete data/personal/ and run tools/build_sw.py; the site then ranks with V1 (data/standards.json).
"""
import json, sys, pathlib
src = pathlib.Path(sys.argv[1]) / 'personal'
purged = json.load(open(src / 'standards_purged.json'))
have = {s['i'] for s in purged}
extra = [s for s in json.load(open(src / 'standards_personal.json')) if s['i'] not in have]
out = pathlib.Path(__file__).resolve().parent.parent / 'data' / 'personal' / 'standards.json'
out.parent.mkdir(exist_ok=True)
json.dump(purged + extra, open(out, 'w'), separators=(',', ':'), ensure_ascii=False)
print(len(purged), 'purged +', len(extra), 'personal-use ->', out, out.stat().st_size // 1024, 'KB')
