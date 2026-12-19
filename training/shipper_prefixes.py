"""Repeated number starts (the shipper's postage account follows the first two digits).

  python3 -I training/shipper_prefixes.py [extra numbers files...]

Reads every tracking number in training/real_crops/labels.csv, the private photos repo's
photos.list (/home/user/labelrescue-photos, if cloned) and any confirmed_numbers.csv given.
Counts TRAINING packages only (held-out test packages left out). Prints starts shared by 3+ packages at lengths 10, 12 and 14. Claude then decides by eye, from the
photos, which shipper each start belongs to and updates PostageCues.PREFIXES (counts per start).
"""
import collections, csv, os, sys

nums = set()
def add(n):
    n = n.strip()
    if n.isdigit() and len(n) in (22, 26): nums.add(n)

here = os.path.dirname(os.path.abspath(__file__))
for r in csv.DictReader(open(os.path.join(here, "real_crops", "labels.csv"))): add(r.get("tracking", ""))
pl = "/home/user/labelrescue-photos/photos.list"
if os.path.exists(pl):
    for l in open(pl): add(l.strip().split("|")[-1])
for f in sys.argv[1:]:
    for l in open(f): add(l.split(",")[0])
# Training packages only (owner's rule: tables of prior knowledge never count held-out test packages; test audit Dec 19).
sys.path.insert(0, here)
from exam_split import is_exam
dmg = {r["tracking"] for r in csv.DictReader(open(os.path.join(here, "real_damaged_test", "labels.csv")))}
allp = len(nums)
nums = {n for n in nums if not is_exam(n) and n not in dmg}
print(f"{len(nums)} training packages ({allp - len(nums)} held-out test packages left out)")
for k in (10, 12, 14):
    c = collections.Counter(n[:k] for n in nums)
    print(f"--- first {k} digits")
    for p, v in c.most_common():
        if v < 3: break
        print(f"  {p}  {v}")
