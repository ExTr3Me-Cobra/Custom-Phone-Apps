#!/usr/bin/env python3
"""Made-Up Hard Label Exam: two runs compared copy by copy.

  python3 -I tools/hard_exam_compare.py <shipped hard-exam.csv> <candidate hard-exam.csv>

Both runs must hold the same copies (same HardLabels.kt, same photos). Classes R (recoverable) and C (a strip of
bars left) are compared on right answers, with two photos of one package counted as one unit; class X (information
gone) only on honesty. A new wrong answer at >= 90% anywhere = the candidate loses (keep-or-drop rule 1).
"""
import csv, sys

def load(p):
    out = {}
    for r in csv.DictReader(open(p, newline="")):
        k = (r["photo"], r["kind"], r["tier"]); n = 1
        while k + (str(n),) in out: n += 1          # a photo can get the same kind and tier twice (different seeds)
        out[k + (str(n),)] = r
    return out

def main():
    if len(sys.argv) != 3: sys.exit(__doc__)
    a, b = load(sys.argv[1]), load(sys.argv[2])
    if set(a) != set(b): sys.exit(f"not the same copies: {len(set(a) ^ set(b))} differ (same HardLabels.kt and photos needed)")
    for k in a:
        if (a[k]["class"], a[k]["hurt"], a[k]["gone"]) != (b[k]["class"], b[k]["hurt"], b[k]["gone"]): sys.exit(f"copy {k} was damaged differently in the two runs")
    right = lambda r: r["rank"] == "1"
    sure_wrong = lambda r: not right(r) and int(r["top_conf"]) >= 90
    fixed, broke, new_cw = [], [], []
    for k in sorted(a):
        if sure_wrong(b[k]) and not sure_wrong(a[k]): new_cw.append(k)
        if a[k]["class"] == "X": continue
        if right(b[k]) and not right(a[k]): fixed.append(k)
        if right(a[k]) and not right(b[k]): broke.append(k)
    pk = lambda ks: sorted({a[k]["truth"] for k in ks})
    rc = [k for k in a if a[k]["class"] != "X"]
    print(f"copies {len(a)} (R + C: {len(rc)}, X: {len(a) - len(rc)})")
    print(f"R + C right: shipped {sum(right(a[k]) for k in rc)}, candidate {sum(right(b[k]) for k in rc)}")
    print(f"fixed {len(fixed)} copies on {len(pk(fixed))} packages; broke {len(broke)} copies on {len(pk(broke))} packages")
    for name, ks in (("fixed", fixed), ("broke", broke)):
        for k in ks: print(f"  {name}: {'-'.join(k)} (hurt {a[k]['hurt']}, gone {a[k]['gone']})")
    print(f"new wrong at >= 90%: {len(new_cw)}" + "".join(f"\n  {'-'.join(k)}: {b[k]['top']} {b[k]['top_conf']}%" for k in new_cw))
    # Fair test for a Digit Reader (fair-test audit, Dec 23): a copy that ends on a whole barcode / Data Matrix read in
    # either run never asked the printed digits, so the two readers cannot differ on it; they are counted apart.
    dec = lambda r: r["how"].startswith("decode")
    dg = [k for k in rc if not dec(a[k]) and not dec(b[k])]
    print(f"copies read from the printed digits in both runs (R + C): {len(dg)}; right: shipped {sum(right(a[k]) for k in dg)}, candidate {sum(right(b[k]) for k in dg)}"
          f"; fixed {sum(k in dg for k in fixed)}, broke {sum(k in dg for k in broke)} (the other {len(rc) - len(dg)} ended on a code read)")
    net = len(pk(fixed)) - len(pk(broke))
    print("verdict: " + ("CANDIDATE LOSES (new confident-wrong)" if new_cw else f"packages net {net:+d} (a difference of 1-2 packages is noise; this exam ranks below real hard labels)"))

if __name__ == "__main__": main()
