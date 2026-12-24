#!/usr/bin/env python3
"""Which package does each UPS Character Crop belong to? (Dec 24)

  python3 -I tools/ups_packages.py <private repo>     writes training/ups_crops/packages.csv (1Z, USPS number it was photographed with)
  python3 -I tools/ups_packages.py --check            every label-cut 1Z of training/ups_crops/labels.csv has a line (prepush)

The tests are split by the package's USPS number; a UPS Character Crop is named by its 1Z. Without this list the trainer
cannot tell that a 1Z belongs to a test package (training/exam_split.py ups_held). Run it after every tools/add_ups_crops.py.
A sticker whose label was never photographed has no line: its package holds no test material that is known of.
"""
import csv, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUT = os.path.join(ROOT, "training", "ups_crops", "packages.csv")
LABELS = os.path.join(ROOT, "training", "ups_crops", "labels.csv")


def rows():
    return list(csv.DictReader(open(LABELS)))


def have():
    out = {}
    if os.path.exists(OUT):
        for r in csv.DictReader(open(OUT)):
            out.setdefault(r["tracking"], set()).add(r["usps"])
    return out


def check():
    h = have()
    miss = sorted({r["tracking"] for r in rows() if r["source"] == "label" and r["tracking"] not in h})
    if miss:
        sys.exit("UPS Character Crops cut from a label without a package line (run tools/ups_packages.py <private repo>): " + ", ".join(miss))
    print("ups packages: OK (%d 1Z numbers with a package)" % len(h))


def build(repo):
    stem = lambda p: os.path.basename(p).rsplit(".", 1)[0]
    photo = {}
    for line in open(os.path.join(repo, "photos.list")):
        a = line.strip().split("|")
        if len(a) >= 2:
            photo[stem(a[0])] = a[1].strip().upper()
    by_z = {}
    for line in open(os.path.join(repo, "ups.list")):
        a = line.strip().split("|")
        if len(a) >= 2 and stem(a[0]) in photo:
            by_z.setdefault(a[1].strip().upper(), set()).add(photo[stem(a[0])])
    out = {}
    for r in rows():
        z = r["tracking"]; s = out.setdefault(z, set())
        parts = r["file"].split("_")
        if r["source"] == "label" and len(parts) > 1 and parts[1] in photo:
            s.add(photo[parts[1]])
        s |= by_z.get(z, set())
    lines = []
    for z in sorted(out):
        us = sorted(u for u in out[z] if not u.startswith("1Z"))
        if not us and any(r["tracking"] == z and r["source"] == "label" for r in rows()):
            us = ["none"]
        lines += ["%s,%s" % (z, u) for u in us]
    with open(OUT, "w") as f:
        f.write("tracking,usps\n" + "\n".join(lines) + "\n")
    print("%d lines for %d of %d 1Z numbers -> %s" % (len(lines), len({l.split(',')[0] for l in lines}), len(out), OUT))


if __name__ == "__main__":
    if sys.argv[1:] == ["--check"]: check()
    elif len(sys.argv) == 2: build(sys.argv[1]); check()
    else: sys.exit(__doc__)
