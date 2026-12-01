"""Check how often the app's text reader finds each postage sign, per first two digits.

The counts the app uses (core/.../usps/PostageCues.kt) come from looking at every photo by eye
(training/postage_eye_notes.txt); this script only shows what the reader picks up, to spot signs it
misses or misreads.

Input: survey.tsv from LabelSurveyTest (DIR=photos OUT=survey.tsv) and survey_truth.json from
postage_truth.py (true number per photo: barcode decode, check-digit-valid printed number, or a
confirmed number). Output: the table for core/.../usps/PostageCues.kt. The regexes here and in
PostageCues.kt must match.
"""
import re, json, collections, sys

CUES = {
    "eVS": r"(?<![a-z])e\s?[-–]?\s?vs(?![a-z])|tracking\s*(?:#|number)?\s*[-–]?\s*v\s*s(?![a-z])",
    "ePostage": r"(?<![a-z])e\s?[-–]?\s?p[o0]stage(?![a-z])",
    "Click-N-Ship": r"click\s*[-–]?\s*n\s*[-–]?\s*ship",
    "Stamps.com": r"stamps\s*[.,]\s*c[o0]m",
    "EasyPost": r"easy\s*p[o0]st",
    "Pitney Bowes": r"pitney\s*b[o0]wes",
    "Endicia": r"endicia",
    "PayPal": r"pay\s*pal",
    "eBay": r"(?<![a-z])ebay(?![a-z])",
    "Pirate Ship": r"pirate\s*ship",
    "Shippo": r"shippo",
    "Amazon": r"amaz[o0]n",
    "Ground Saver": r"gr[o0]und\s*saver",
    "IMI": r"(?<![a-z])imi(?![a-z])",
    "Commercial": r"commercial",
    "Vinted": r"vinted",
}

def main(tsv="survey.tsv", truth_json="survey_truth.json"):
    truth = json.load(open(truth_json))
    text = collections.defaultdict(str)
    for l in open(tsv, errors="ignore"):
        p = l.rstrip("\n").split("\t")
        if len(p) >= 5 and p[1] != "bar":
            text[p[0]] += "\n" + p[4]
    pk = {}
    for f, (t, _) in truth.items():
        if t:
            pk[t] = pk.get(t, "") + text[f]
    print(f"{len(pk)} packages:", dict(collections.Counter(t[:2] for t in pk)))
    for name, r in CUES.items():
        c = collections.Counter(t[:2] for t, tx in pk.items() if re.search(r, tx.lower()))
        print(f"{name:14s} {dict(sorted(c.items()))}")
    c = collections.Counter(t[:2] for t in pk if len(t) == 26)
    print(f"{'26 digits':14s} {dict(sorted(c.items()))}")

if __name__ == "__main__":
    main(*sys.argv[1:])
