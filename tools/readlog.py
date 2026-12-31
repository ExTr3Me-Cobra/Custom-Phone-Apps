"""Reads the game's diagnostic logs out of a clone of the private song library (git fetch first).

    python3 tools/readlog.py <clone>                    who has a log, and from when
    python3 tools/readlog.py <clone> <player> [lines]   what that player's phones did last, and a summary of their last songs
    python3 tools/readlog.py <clone> <player> touches   every touch of their last songs, and what became of it

Only reads. What it prints is private: do not put it anywhere public.
"""
import datetime
import gzip
import json
import subprocess
import sys


def git(clone, *args):
    return subprocess.run(['git', '-C', clone, *args], capture_output=True, check=True).stdout


def when(ms):
    return datetime.datetime.fromtimestamp(ms / 1000, datetime.timezone.utc).strftime('%m-%d %H:%M:%S')


def main():
    if len(sys.argv) < 2:
        return print(__doc__)
    clone, who, what = (sys.argv[1:] + [None, None])[:3]
    paths = git(clone, 'ls-tree', '-r', '--name-only', 'origin/main', 'logs/').decode().split('\n')

    def load(path):
        raw = git(clone, 'show', 'origin/main:' + path)
        return json.loads(gzip.decompress(raw) if path.endswith('.gz') else raw)

    for path in paths:
        if '.tail.json' in path:        # the newest lines, sent more often than a whole log: they join it below
            continue
        if not path or (who and path.split('/')[1] != who.lower()):
            continue
        doc = load(path)
        for tail in (load(p) for p in paths if p.startswith(path.split('.json')[0] + '.tail.json')):
            if tail['at'] > doc['at']:
                have = {(x[0], x[1], x[2]) for x in tail['lines']}
                doc['lines'] = sorted([x for x in doc['lines'] if (x[0], x[1], x[2]) not in have] + tail['lines'], key=lambda x: x[0])
                doc['at'], doc['v'] = tail['at'], tail['v']
        print(f"== {path} · version {doc['v']} · sent {when(doc['at'])} UTC · {doc.get('phone')} · as an app: {doc.get('app')}")
        if not who:
            continue
        for run in doc['runs']:
            t = [run['t'][i:i + 8] for i in range(0, len(run['t']), 8)]
            down = [x for x in t if x[1] == 1]
            print(f"\n-- {when(run['at'])} {run['title']} {run['key']} {run['how']} ({run['result']}): score {run['score']}, missed {run['missed']}, wrong {run['wrong']}, {run['fps']} frames a second")
            for name, some in (('one finger down', [x for x in down if x[3] <= 1]), ('another finger held', [x for x in down if x[3] > 1])):
                late = sorted(x[6] for x in some)
                if late:
                    print(f"   {name}: {len(some)} taps, {sum(x[7] == 0 for x in some)} wrong; late by {late[len(late) // 2]} ms mostly, {late[int(len(late) * .95)]} ms at worst in 95%, {late[-1]} ms the latest")
            if 'fixed' in run:        # (an iPhone gives a second finger the first one's time: 'late' above is what the phone said, not what was used)
                print(f"   touches with a wrong time, put right: {run['fixed']}")
            print(f"   taken away by the phone: {sum(x[1] == 2 for x in t)}; never passed on: {run['lost']}; stutters: {run['gaps'][:30]}; attacks: {run['hex']}")
            if what == 'touches':
                for x in t:
                    print('   ', x[0], ('up', 'down', 'cancelled')[x[1]], 'finger', x[2], 'fingers down', x[3], 'at', x[4], x[5], 'late', x[6], ('wrong', 'hit', '')[x[7]] if x[1] == 1 else '')
                print('    mistakes [ms, column, cost]:', run['m'])
        if what != 'touches':
            print()
            for line in doc['lines'][-int(what or 150):]:
                print(when(line[0]), line[1].ljust(8), line[2], f'(x{line[3]})' if len(line) > 3 else '')


main()
