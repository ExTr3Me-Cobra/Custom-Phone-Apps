#!/usr/bin/env python3
"""Ground Saver table for core/usps/GroundSaver.kt, from the private repo's lists, TRAINING packages only
(the exam packages must stay unseen: the Report Card judges the table on them).

  python3 -I tools/ground_saver_table.py <private repo>      prints the two Kotlin blocks + how the exam packages fare

A UPS Ground Saver USPS number is 9261 29 + shipper block: digits 1-17 are the same for every package of one shipper
(Mailer ID + three more digits), and one UPS shipper number (1Z characters 3-8) always goes with one such start.
"""
import collections, os, sys, zlib

# Final-exam packages are held out of every table (training/final_exam.txt), like exam packages.
_F = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'training', 'final_exam.txt')
FINAL = {l.strip() for l in open(_F) if l.strip() and not l.startswith('#')} if os.path.exists(_F) else set()


def exam(t):
    return t in FINAL or zlib.crc32(('exam:' + t).encode()) % 100 < 28


def main():
    root = sys.argv[1]
    ups = {}
    for l in open(root + '/ups.list'):
        p = l.strip().split('|')
        if len(p) >= 2:
            ups[p[0]] = p[1]
    photos = [l.strip().split('|')[:2] for l in open(root + '/photos.list') if '|' in l]
    gs = sorted({b for _, b in photos if b.startswith('926129') and len(b) == 26})
    pairs = sorted({(ups[a], b) for a, b in photos if a in ups and b.startswith('926129') and len(b) == 26})
    starts = collections.Counter(x[:17] for x in gs if not exam(x))
    ship = collections.defaultdict(collections.Counter)
    for a, b in pairs:
        if not exam(b):
            ship[a[2:8]][b[:17]] += 1
    clash = {k: dict(v) for k, v in ship.items() if len(v) > 1}
    print('// %d training numbers, %d starts; %d training pairs, %d shippers%s' % (
        sum(starts.values()), len(starts), sum(sum(v.values()) for v in ship.values()), len(ship), '; CLASH %s' % clash if clash else ''))
    print('    val STARTS = setOf(')
    for i in range(0, len(starts), 5):
        print('        ' + ' '.join('"%s",' % s for s in sorted(starts)[i:i + 5]))
    print('    )')
    print('    val SHIPPERS = mapOf(')
    items = sorted((k, v.most_common(1)[0][0]) for k, v in ship.items() if len(v) == 1)
    for i in range(0, len(items), 3):
        print('        ' + ' '.join('"%s" to "%s",' % kv for kv in items[i:i + 3]))
    print('    )')
    ex = [x for x in gs if exam(x)]
    print('// exam: %d numbers, %d with a known start; digit 15 = 5 on %d, digit 16 in 4578 on %d, digit 17 = 1 on %d' % (
        len(ex), sum(x[:17] in starts for x in ex), sum(x[14] == '5' for x in ex), sum(x[15] in '4578' for x in ex), sum(x[16] == '1' for x in ex)))
    known = {k: v for k, v in items}
    ep = [(a, b) for a, b in pairs if exam(b)]
    print('// exam pairs: %d; shipper known %d, of those the right start %d' % (
        len(ep), sum(a[2:8] in known for a, b in ep), sum(known.get(a[2:8]) == b[:17] for a, b in ep)))


if __name__ == '__main__':
    main()
