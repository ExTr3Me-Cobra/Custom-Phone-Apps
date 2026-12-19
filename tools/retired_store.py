"""retired.json = Red page entries that a hand recrop replaced (t, p, s, k). The scratch review folder can vanish, so the
repo keeps the durable copy: training/owner_review/retired.json. Readers take the union of both; the writer writes both."""
import json, os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
REPO = os.path.join(ROOT, 'training', 'owner_review', 'retired.json')


def load(review):
    out, seen = [], set()
    for p in (os.path.join(review, 'retired.json'), REPO):
        for e in (json.load(open(p)) if os.path.exists(p) else []):
            k = (str(e['t']), e['p'], e['s'], e['k'])
            if k not in seen:
                seen.add(k); out.append({'t': k[0], 'p': k[1], 's': k[2], 'k': k[3]})
    return out


def save(review, entries):
    seen, out = set(), []
    for e in entries:
        k = (str(e['t']), e['p'], e['s'], e['k'])
        if k not in seen:
            seen.add(k); out.append({'t': k[0], 'p': k[1], 's': k[2], 'k': k[3]})
    json.dump(out, open(os.path.join(review, 'retired.json'), 'w'), separators=(',', ':'))
    with open(REPO, 'w') as o:
        o.write('[\n' + ',\n'.join(json.dumps(e, separators=(',', ':')) for e in sorted(out, key=lambda e: (e['t'], e['p'], e['s']))) + '\n]\n')
    return out
