"""Checks / fixes exercises.json muscle numbers: the top muscle must be at least 1 percentage point (of the
'Muscles worked' shares) above the second, and an exercise's first main group is the top muscle's group."""
import json, sys
G = {'abs': 'abdominals', 'obliques': 'abdominals', 'brachialis': 'biceps', 'lats': 'lats', 'teres major': 'lats', 'neck': 'neck'}
def group(m): b = m.split(' (')[0]; return G.get(b, b)
def shares(vals):
    t = sum(vals); raw = [v / t * 100 for v in vals]; out = [int(r) for r in raw]
    for i in sorted(range(len(raw)), key=lambda i: -(raw[i] - out[i]))[:100 - sum(out)]: out[i] += 1
    return out
def order(e): return sorted(e['m'].items(), key=lambda x: -x[1])
def gap_ok(e):
    it = order(e); s = shares([v for _, v in it]); return len(s) < 2 or s[0] - s[1] >= 1

# Which muscle groups each source actually measured (to check an exercise only cites studies about its muscles).
TOPIC = {
 'Andersen 2014': 'lats biceps middle back', 'Andersson 1997': 'abdominals hip flexors', 'Barnett 1995': 'chest shoulders triceps',
 'Boland 2008': 'forearms biceps', 'Boren 2011': 'glutes abductors', 'Botton 2013': 'shoulders', 'Bourne 2017': 'hamstrings',
 'Broome 1971': 'lats', 'Calatayud 2015': 'chest shoulders triceps', 'Campos 2020': 'shoulders', 'Caterisano 2002': 'quadriceps glutes hamstrings',
 'Contreras 2015': 'glutes hamstrings quadriceps', 'Coratella 2020': 'shoulders traps', 'Decker 1999': 'serratus chest shoulders',
 'Decker 2003': 'rotator cuff', 'Distefano 2009': 'glutes abductors', 'Ekstrom 2003': 'traps serratus', 'Ema 2013': 'quadriceps',
 'Escamilla 1998': 'quadriceps hamstrings calves', 'Escamilla 2001': 'quadriceps hamstrings glutes calves adductors', 'Escamilla 2002': 'quadriceps hamstrings glutes lower back adductors calves traps',
 'Escamilla 2006': 'abdominals hip flexors lower back', 'Fenwick 2009': 'lats lower back abdominals middle back', 'Glass 1997': 'chest',
 'Hamlyn 2007': 'abdominals lower back', 'Hebert-Losier 2012': 'calves', 'Juker 1998': 'abdominals hip flexors', 'Kelly 1996': 'rotator cuff',
 'Kholinne 2018': 'triceps', 'Kleiber 2015': 'biceps forearms', 'Kubo 2019': 'quadriceps glutes adductors hamstrings', 'Lauver 2016': 'chest shoulders triceps',
 'Lehman 2001': 'abdominals', 'Ludewig 2004': 'serratus traps', 'Lusk 2010': 'lats biceps middle back traps', 'Maeo 2021': 'hamstrings', 'Maeo 2023': 'triceps',
 'Marchetti 2011': 'chest lats triceps', 'McAllister 2013': 'shoulders traps biceps', 'McAllister 2014': 'hamstrings', 'McGill 2009': 'abdominals lower back glutes forearms traps',
 'Mogk 2003': 'forearms', 'Neumann 2017': '*', 'Oliveira 2009': 'biceps', 'Ono 2011': 'hamstrings glutes', 'Reinold 2004': 'rotator cuff shoulders',
 'Reinold 2009': 'rotator cuff shoulders serratus traps', 'Rodriguez-Ridao 2020': 'chest shoulders triceps', 'Saeterbakken 2013': 'shoulders triceps chest',
 'Sarti 1996': 'abdominals', 'Selkowitz 2013': 'glutes abductors', 'Serner 2014': 'adductors', 'Stastny 2017': 'chest shoulders triceps', 'Trebs 2010': 'chest shoulders triceps',
 'Youdas 2010': 'lats biceps middle back traps abdominals', 'Estimate': '*',
}

MULTI = {'middle back', 'lower back', 'rotator cuff', 'hip flexors'}
def topics(t):
    out, rest = set(), t
    for m in MULTI:
        if m in rest: out.add(m); rest = rest.replace(m, '')
    return out | set(rest.split())

TLA, TME, BF, SEMI = 'triceps (lateral head)', 'triceps (medial head)', 'hamstrings (biceps femoris)', 'hamstrings (semitendinosus & semimembranosus)'
RF, VL, VM = 'quadriceps (rectus femoris)', 'quadriceps (vastus lateralis)', 'quadriceps (vastus medialis)'
# Who is #1 when two muscles tie (EMG where it exists: Kholinne 2018 lateral head in pressing/pushdowns; rectus femoris
# highest in open-chain knee extension, Escamilla 1998; medial hamstrings in knee-flexion slides, Bourne 2017).
WINNER = {
    'Heel Slide': SEMI, 'Leg Extensions': RF, 'Single-Leg Leg Extension': RF, 'Weighted Sissy Squat': VL,
    'Kettlebell Halo with Overhead Extension': 'shoulders (front delt)', 'Kettlebell Thruster': VL,
    'Mountain Climbers': 'abs (lower)', 'Full Can Scaption': 'rotator cuff (supraspinatus)', 'Shoulder Pendulum': 'rotator cuff (supraspinatus)',
    'Bear Crawl': 'serratus (serratus anterior)', 'Towel Pull-Up': 'lats', 'Rice Bucket Grip Training': 'forearms (finger flexors)',
    'Fire Hydrant': 'abductors (glute medius)',
}
def winner(e, tied):
    if e['n'] in WINNER and WINNER[e['n']] in tied: return WINNER[e['n']]
    for w in (TLA, BF, VL):
        if w in tied: return w
    return tied[0]

def fix(e):
    """Makes #1 at least 1 percentage point above #2, puts its group first, and drops citations of studies that measured
    none of the exercise's muscles. Returns a list of what changed."""
    changes = []
    for _ in range(40):
        it = order(e); s = shares([v for _, v in it])
        if len(s) < 2 or s[0] - s[1] >= 1: break
        tied = [m for (m, _), sh in zip(it, s) if s[0] - sh < 1]
        w = winner(e, tied)
        top = max(e['m'][m] for m in tied)
        e['m'][w] = top
        for m in tied:
            if m != w: e['m'][m] = round(min(e['m'][m], top) * 0.95, 2)
        changes.append(f'#1 {w}')
    g = group(order(e)[0][0])
    if e['p'][0] != g:
        e['p'] = [g] + [x for x in e['p'] if x != g]; changes.append(f'main group {g} first')
    gs = {group(m) for m in e['m']}
    keep = [r for r in e.get('r', []) if TOPIC.get(r, '*') == '*' or topics(TOPIC[r]) & gs]
    if keep != e.get('r', []):
        changes.append('dropped ' + ', '.join(sorted(set(e['r']) - set(keep))))
        e['r'] = keep or ['Neumann 2017']
    return changes

if __name__ == '__main__':
    import os
    P = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'assets', 'exercises.json')
    ex = json.load(open(P)); log = []
    for e in ex:
        c = fix(e)
        if c: log.append(f"{e['n']}: " + '; '.join(dict.fromkeys(c)))
    assert all(gap_ok(e) for e in ex)
    json.dump(ex, open(P, 'w'), separators=(',', ':'), ensure_ascii=False)
    print(len(log), 'exercises changed'); print('\n'.join(log))
