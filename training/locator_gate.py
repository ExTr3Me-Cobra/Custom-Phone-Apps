"""Digit Locator gate: the Layout Tool's score with the new model against the shipped one (training/train_all.sh, TEACH locator).

  python3 locator_gate.py <before layout.txt> <after layout.txt> [<score file>]

Reads the summary lines the Layout Tool writes at the end of layout.txt. The score is the "exam packages (unseen)" line
(training packages were seen by the new model). Passes (exit 0) when the new model hits at least as many exam-package digits
and has no more "off" boxes there; otherwise exit 1 and the job returns no model. The whole comparison goes to the score
file (the runner returns it with the result text). A pass here is only the entry ticket: the keep-or-drop Report Card decides.
"""
import re
import sys


def read(path):
    out = {}
    for l in open(path, encoding="utf-8", errors="replace"):
        m = re.match(r"# (intact|damaged|exam packages \(unseen\)|training packages \(seen in tuning\)): (\d+) labels, (\d+) digits: hit (\d+) \(([\d.]+)%\), off (\d+), missing (\d+)", l)
        if m:
            out[m.group(1)] = dict(labels=int(m.group(2)), digits=int(m.group(3)), hit=int(m.group(4)), off=int(m.group(6)), missing=int(m.group(7)))
        elif l.startswith("# hand truth used") or l.startswith("# NOT GRADED"):
            out[l[2:].split(":")[0].split(" on ")[0]] = l[2:].strip()
    return out


def pick(paths):
    """Best seed by the TRAINING packages (hit minus off; never by the exam packages): prints its 1-based place."""
    k = "training packages (seen in tuning)"
    score = []
    for p in paths:
        r = read(p)
        score.append(r[k]["hit"] - r[k]["off"] if k in r else -1)
    sys.stderr.write("Digit Locator seeds, training packages hit minus off: %s\n" % " / ".join(map(str, score)))
    print(score.index(max(score)) + 1)


def main():
    if sys.argv[1] == "--pick":
        return pick(sys.argv[2:])
    b, a = read(sys.argv[1]), read(sys.argv[2])
    lines = ["Digit Locator: Layout Tool score, shipped model -> new model"]
    for k in ("exam packages (unseen)", "training packages (seen in tuning)", "intact", "damaged"):
        if k in b and k in a:
            lines.append("%s: %d labels; hit %d -> %d of %d / %d digits, off %d -> %d, missing %d -> %d" % (
                k, a[k]["labels"], b[k]["hit"], a[k]["hit"], b[k]["digits"], a[k]["digits"], b[k]["off"], a[k]["off"], b[k]["missing"], a[k]["missing"]))
    for k, v in a.items():
        if isinstance(v, str):
            lines.append("new run: " + v[:300])
    k = "exam packages (unseen)"
    if k not in b or k not in a:
        verdict, rc = "GATE FAILED: no exam-packages line in the Layout Tool's output", 1
    elif a[k]["labels"] != b[k]["labels"] or a[k]["digits"] != b[k]["digits"]:
        verdict, rc = "GATE FAILED: the two runs graded a different number of exam labels or digits", 1
    elif a[k]["hit"] < b[k]["hit"] or a[k]["off"] > b[k]["off"]:
        verdict, rc = "GATE FAILED: the new model is worse on the exam packages; no model returned", 1
    else:
        verdict, rc = "GATE PASSED (exam packages no worse); the Report Card decides", 0
    lines.append(verdict)
    text = "\n".join(lines) + "\n"
    print(text)
    if len(sys.argv) > 3:
        open(sys.argv[3], "w").write(text)
    sys.exit(rc)


if __name__ == "__main__":
    main()
