"""Research-checked 'muscles worked' for exercise families where the old numbers were doubtful (Nov 2026).
Listed muscles are set to these values (busiest = 1.0); muscles not listed keep their old (smaller) values.
Run: python3 tools/muscle_research_2026_11.py && python3 tools/muscle_check.py"""
import json, os
LB, GM = 'lower back (erector spinae)', 'glutes (maximus)'
VL, VM, RF = 'quadriceps (vastus lateralis)', 'quadriceps (vastus medialis)', 'quadriceps (rectus femoris)'
BF, SEMI = 'hamstrings (biceps femoris)', 'hamstrings (semitendinosus & semimembranosus)'
TU, TM, TL, RHO, LAT, TMJ = 'traps (upper)', 'traps (middle)', 'traps (lower)', 'middle back (rhomboids)', 'lats', 'teres major'
FD, SD, RD = 'shoulders (front delt)', 'shoulders (side delt)', 'shoulders (rear delt)'
BL, BS, BR, BRR = 'biceps (long head)', 'biceps (short head)', 'brachialis', 'forearms (brachioradialis)'
TLO, TLA, TME = 'triceps (long head)', 'triceps (lateral head)', 'triceps (medial head)'
IL, UA, LA = 'hip flexors (iliopsoas)', 'abs (upper)', 'abs (lower)'

DL = (['Martin-Fuentes 2020', 'Escamilla 2002', 'Andersen 2018'])
CONV = {LB: 1, GM: .85, VL: .8, VM: .75, SEMI: .7, BF: .65, TU: .5, RF: .4}
ROW = {LAT: 1, TM: .95, RHO: .95, RD: .8, BL: .55, BS: .5, TMJ: .6}
CLEAN = {VL: 1, VM: .95, GM: .9, LB: .85, TU: .8, BF: .6, SEMI: .55}
SNATCH = {VL: 1, VM: .95, GM: .9, TU: .85, LB: .85, SD: .5, BF: .55}
HAMMER = {BR: 1, BRR: .9, BL: .7, BS: .6, FD: .2}
SET = {}
for n in ['Barbell Deadlift', 'Deadlift with Bands', 'Axle Deadlift', 'Cable Deadlifts', 'Leverage Deadlift', 'Clean Deadlift', 'Snatch Deadlift']:
    SET[n] = (CONV, DL)
SET['Deficit Deadlift'] = ({**CONV, VL: .85, VM: .8}, DL)
for n in ['Sumo Deadlift', 'Sumo Deadlift with Bands']:
    SET[n] = ({VM: 1, VL: .95, GM: .9, LB: .85, SEMI: .6, BF: .55, 'adductors (magnus)': .6}, DL)
SET['Trap Bar Deadlift'] = ({VL: 1, VM: .95, GM: .85, LB: .8, SEMI: .6, BF: .55, TU: .5}, DL)
for n in ['Rack Pulls', 'Rack Pull with Bands']:
    SET[n] = ({LB: 1, TU: .8, GM: .8, SEMI: .55, BF: .55, VL: .3, VM: .3}, DL)
ROWREF = ['Lehman 2004', 'Fenwick 2009']
for n, lb in [('Bent Over Barbell Row', .7), ('Bent Over Two-Dumbbell Row', .7), ('Bent Over Two-Dumbbell Row With Palms In', .7),
              ('Smith Machine Bent Over Row', .7), ('T-Bar Row with Handle', .7), ('Reverse Grip Bent-Over Rows', .7),
              ('Two-Arm Kettlebell Row', .7), ('Alternating Kettlebell Row', .7),
              ('Seated Cable Rows', .5), ('Seated One-arm Cable Pulley Rows', .5),
              ('Lying T-Bar Row', .2), ('Dumbbell Incline Row', .2), ('Incline Bench Pull', .2)]:
    SET[n] = ({**ROW, LB: lb}, ROWREF)
for n in ['Inverted Row', 'Bodyweight Mid Row', 'Suspended Row']:
    SET[n] = ({LAT: 1, RD: .95, BL: .9, BS: .85, TL: .9, TM: .75, RHO: .75}, ['Youdas 2016', 'Fenwick 2009'])
for n in ['One-Arm Dumbbell Row', 'One-Arm Kettlebell Row', 'One-Arm Long Bar Row']:
    SET[n] = ({LAT: 1, TM: .85, RHO: .85, RD: .75, TMJ: .6, BL: .55, BS: .5}, ['Fenwick 2009', 'Lehman 2004'])
for n in ['Power Clean', 'Hang Clean', 'Hang Clean - Below the Knees', 'Clean', 'Power Clean from Blocks', 'Clean from Blocks', 'Dumbbell Clean', 'Alternating Hang Clean']:
    SET[n] = (CLEAN, ['Geisler 2023'])
for n in ['Power Snatch', 'Hang Snatch', 'Hang Snatch - Below Knees', 'Power Snatch from Blocks', 'Muscle Snatch']:
    SET[n] = (SNATCH, ['Geisler 2023'])
for n in ['Hammer Curls', 'Alternate Hammer Curl', 'Cross Body Hammer Curl', 'Cable Hammer Curls - Rope Attachment', 'Incline Hammer Curls', 'Preacher Hammer Dumbbell Curl']:
    SET[n] = (HAMMER, ['Coratella 2023', 'Kleiber 2015', 'Boland 2008'])
SET['JM Press'] = ({TLA: 1, TME: .95, TLO: .8, FD: .45}, ['Kholinne 2018'])
SET['Flutter Kicks'] = ({IL: 1, LA: .85, RF: .75, UA: .55, GM: 0, BF: 0, SEMI: 0, LB: 0}, ['Andersson 1997', 'Neumann 2017'])
SET['Reverse Machine Flyes'] = ({RD: 1, TM: .75, RHO: .7, TL: .5, SD: .45, FD: .1, TU: .3}, ['Botton 2013'])

G = {'abs': 'abdominals', 'obliques': 'abdominals', 'brachialis': 'biceps', 'teres major': 'lats'}
def group(m): b = m.split(' (')[0]; return G.get(b, b)

def apply(ex, table, reset_main):
    by = {e['n']: e for e in ex}
    for n, vals in table.items():
        e = by[n]
        for m, v in vals.items(): e['m'][m] = v
        top = max(e['m'].values()); e['m'] = {m: round(v / top, 2) for m, v in e['m'].items()}
        if reset_main and len(vals) > 2:
            strong = [group(m) for m, v in sorted(e['m'].items(), key=lambda x: -x[1]) if v >= .85]
            e['p'] = list(dict.fromkeys([group(max(e['m'], key=e['m'].get))] + strong))
            sec = {}
            for m, v in e['m'].items():
                g = group(m)
                if g not in e['p']: sec[g] = max(sec.get(g, 0), v)
            e['s'] = [g for g, _ in sorted(sec.items(), key=lambda x: -x[1])]; e['w'] = [round(sec[g], 2) for g in e['s']]

# ---- Movers before stabilisers (Dec 2026): a muscle that only holds a position (bracing, gripping) is listed below
# the muscles that move the joints. Deadlifts are hip-dominant (Swinton 2011, Escamilla 2002); trap bar shifts to the knee.
AMG = 'adductors (magnus)'; FF = 'forearms (finger flexors)'; GAS = 'calves (gastrocnemius)'
CONV2 = {GM: 1, BF: .85, SEMI: .8, AMG: .75, VL: .7, VM: .65, LB: .7, TU: .45, RF: .35}
MOVERS = {}
for n in ['Barbell Deadlift', 'Deadlift with Bands', 'Axle Deadlift', 'Cable Deadlifts', 'Leverage Deadlift', 'Clean Deadlift', 'Snatch Deadlift']:
    MOVERS[n] = dict(CONV2)
MOVERS['Axle Deadlift'][FF] = .6
MOVERS['Deficit Deadlift'] = {**CONV2, VL: .75, VM: .7}
for n in ['Sumo Deadlift', 'Sumo Deadlift with Bands']:
    MOVERS[n] = {GM: 1, AMG: .9, VM: .85, VL: .85, SEMI: .65, BF: .6, LB: .6, RF: .35}
MOVERS['Trap Bar Deadlift'] = {VL: 1, VM: .95, GM: .95, SEMI: .55, BF: .5, LB: .6, TU: .45}
for n in ['Rack Pulls', 'Rack Pull with Bands']:
    MOVERS[n] = {GM: 1, BF: .7, SEMI: .7, LB: .8, TU: .7, AMG: .5, VL: .3, VM: .3}
for n in ['Power Clean', 'Hang Clean', 'Hang Clean - Below the Knees', 'Clean', 'Power Clean from Blocks', 'Clean from Blocks', 'Dumbbell Clean', 'Alternating Hang Clean',
          'Power Snatch', 'Hang Snatch', 'Hang Snatch - Below Knees', 'Power Snatch from Blocks', 'Muscle Snatch']:
    MOVERS[n] = {VL: 1, VM: .95, GM: .95, TU: .8, BF: .7, SEMI: .65, LB: .6, GAS: .5}
for n in ['Bent Over Barbell Row', 'Bent Over Two-Dumbbell Row', 'Bent Over Two-Dumbbell Row With Palms In', 'Smith Machine Bent Over Row',
          'T-Bar Row with Handle', 'Reverse Grip Bent-Over Rows', 'Two-Arm Kettlebell Row', 'Alternating Kettlebell Row']:
    MOVERS[n] = {LB: .45}
for n in ['Sandbag Load', 'Tire Flip']: MOVERS[n] = {LB: .55}
for n in ['Two-Arm Kettlebell Clean', 'Vertical Swing']: MOVERS[n] = {LB: .45}
for n in ['One Arm Chin-Up', 'Scapular Pull-Up']: MOVERS[n] = {FF: .45}


if __name__ == '__main__':
    P = os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'assets', 'exercises.json')
    ex = json.load(open(P)); by = {e['n']: e for e in ex}
    missing = [n for n in SET if n not in by]
    for n, (vals, refs) in SET.items():
        if n not in by: continue
        e = by[n]
        for m, v in vals.items():
            if v == 0: e['m'].pop(m, None)
            else: e['m'][m] = v
        top = max(e['m'].values())
        e['m'] = {m: round(v / top, 2) for m, v in e['m'].items()}  # keep busiest = 1.0
        # Main groups: the new #1's group first, then the ones it already had (so it still ranks the same muscles),
        # then any other muscle now working at 95%+.
        strong = [group(m) for m, v in sorted(e['m'].items(), key=lambda x: -x[1]) if v >= .95]
        e['p'] = list(dict.fromkeys([group(max(e['m'], key=e['m'].get))] + [g for g in e['p'] if any(group(m) == g for m in e['m'])] + strong))
        sec = {}
        for m, v in e['m'].items():
            g = group(m)
            if g not in e['p']: sec[g] = max(sec.get(g, 0), v)
        e['s'] = [g for g, _ in sorted(sec.items(), key=lambda x: -x[1])]; e['w'] = [round(sec[g], 2) for g in e['s']]
        e['r'] = sorted(set(refs))
    apply(ex, MOVERS, True)
    json.dump(ex, open(P, 'w'), separators=(',', ':'), ensure_ascii=False)
    print('updated', len(SET) - len(missing), 'missing', missing)
