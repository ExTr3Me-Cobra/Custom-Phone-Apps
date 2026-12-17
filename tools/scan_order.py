#!/usr/bin/env python3
"""Scan Order Lab reader: what ended each scan, when, and what the scan did before that.

Input: the folder ScanOrderLabTest wrote (order-lab-<tag>.csv + logs-<tag>/<photo>-s<seed>.log).
Output: one line per scan that did not end on a clean barcode in Phase 1, then the totals per ending.

  python3 -I tools/scan_order.py <lab folder> [tag] [--compare othertag]
  python3 -I tools/scan_order.py --phone <export folder>     (intake: the phone's own scan logs, answer pass only)

Columns: end = how the scan ended; total = its seconds; p1 = Phase 1 end; quick = Quick Read end; s1 = stage 1 end;
proof = first moment the proof was on the table (a barcode read of the final number while the printed number already
agreed, or the reader's own decode); wait = total - proof (seconds spent after the answer could have been taken).
"""
import csv, os, re, sys, collections

T = re.compile(r"^\[\s*([\d.]+)s\] (.*)$")


def parse(path):
    return parse_lines(open(path, errors="replace"))


def parse_lines(lines):
    ev = dict(p1=None, quick=None, quick_ok=False, s1=None, s1_top=None, s1_conf=0, once={}, full=None, full_by=None,
              audit_end=None, rescue_ms=0, rescue_n=0, settled=None, limit=None, warp=None, stage={}, end=None, frames_text=0, refused=None)
    for line in lines:
        m = T.match(line.rstrip("\n"))
        if not m:
            continue
        t, s = float(m.group(1)), m.group(2)
        if s.startswith("decode frame") and '"1Z' in s:
            ev["ups_read"] = True
        elif s.startswith("scan planner:"):
            ev.setdefault("plan", []).append((t, s[14:]))
            mm = re.search(r"Barcode Peek (\d+) ms", s)
            if mm:
                ev["peek_ms"] = int(mm.group(1))
            mm = re.search(r"2D Code Order found nothing valid in (\d+) ms", s)
            if mm:
                ev["twod_ms"] = int(mm.group(1))
            if "-> 2D Code Order" in s:
                ev["route"] = "2D Code Order"
            elif "-> Printed Number Order" in s:
                ev["route"] = "Printed Number Order"
            elif "Barcode Peek read the barcode" in s:
                ev["route"] = "Barcode Order"
        elif s.startswith("phase 1 reader times"):
            ev["p1"] = t
        elif s.startswith("quick read:"):
            ev["quick"] = t
            ev["quick_ok"] = "read clearly" in s or "done" in s
            if "reading everything" in s or "doesn't confirm" in s:
                ev["refused"] = s[12:90]
        elif s.startswith("stage 1 (printed number"):
            ev["s1"] = t
            mm = re.search(r"(\d+) frames.*: (\S+) (\d+)%", s)
            if mm:
                ev["frames_text"], ev["s1_top"], ev["s1_conf"] = int(mm.group(1)), mm.group(2), int(mm.group(3))
        elif s.startswith("barcode read ") and "once so far" in s:
            ev["once"].setdefault(s.split()[2], t)
        elif s.startswith("FULL DECODE"):
            ev["full"] = t
            mm = re.search(r"by (.*?) \(check digit", s)
            ev["full_by"] = mm.group(1) if mm else "?"
            mm = re.search(r"-> tracking (\S+)", s)
            ev["full_num"] = mm.group(1) if mm else None
        elif s.startswith("adaptive: audit frame"):
            ev["audit_end"] = t
        elif "DataMatrix rescue: nothing valid" in s:
            mm = re.search(r"\((\d+) ms", s)
            ev["rescue_ms"] += int(mm.group(1)) if mm else 0
            ev["rescue_n"] += 1
        elif s.startswith("settled after"):
            ev["settled"] = t
        elif s.startswith("time limit"):
            ev["limit"] = t
        elif s.startswith("label warp:") and ev["warp"] is None:
            ev["warp"] = t
        elif s.startswith("time by stage"):
            for name, sec in re.findall(r"([A-Za-z0-9 ]+?) ([\d.]+) s(?:,|$)", s.split("): ", 1)[1]):
                ev["stage"][name.strip()] = float(sec)
        elif s.startswith("ORDER LAB"):
            ev["end"] = t
    return ev


def kind(how):
    if how.startswith("decode:"):
        w = how[7:]
        if "DataMatrix; damaged" in w or "DataMatrix, damaged" in w:
            return "Data Matrix Repair"
        if "straightened" in w:
            return "Bar Straightener"
        if "crop" in w:
            return "2D code read"
        if re.search(r"\(frame \d+\)$", w):
            return "clean barcode"
        return "barcode on a variant"
    return {"quick": "Quick Read", "ups-stop": "UPS stop", "recovered": "ranked answer"}.get(how, how)


def load(base, tag):
    rows = []
    for r in csv.DictReader(open(os.path.join(base, f"order-lab-{tag}.csv"))):
        ev = parse(os.path.join(base, f"logs-{tag}", f"{r['photo']}-s{r['seed']}.log"))
        r["ev"] = ev; r["secs"] = float(r["seconds"]); r["kind"] = kind(r["how"])
        # The proof moment: a barcode read of the final number once the printed number already said the same.
        proof = None
        top = r["top"]
        if r["how"].startswith("decode") and top in ev["once"]:
            proof = ev["once"][top]
            if ev["s1"] is not None and ev["s1_top"] == top:
                proof = max(proof, ev["s1"])
            elif ev["s1"] is None or ev["s1_top"] != top:
                proof = None
        r["proof"] = proof
        rows.append(r)
    return rows


def phone(folder):
    """The phone's scan logs of one export: the answer pass of every scan (up to the Training Pass), how it ended, and
    where its seconds went. Flags for the intake's order check are printed under the table."""
    files = []
    for sub in ("scan_logs", "logs"):
        d = os.path.join(folder, sub)
        if os.path.isdir(d):
            files += [os.path.join(d, f) for f in sorted(os.listdir(d)) if f.endswith(".txt") and not f.startswith("problem_scan")]
    f = lambda v: "   -  " if v is None else f"{v:6.1f}"
    print(f"{'scan':17s} {'end':21s} {'route':20s}  total     p1  quick     s1  audit  proof   wait  rescue   peek    2D")
    by = collections.defaultdict(list); flags = []; st = collections.Counter()
    for path in files:
        seg = []; started = False; t0 = None; tend = None
        for line in open(path, errors="replace"):
            m = T.match(line.rstrip("\n"))
            if not m:
                if started and line.startswith(("stage times", "time by stage")):
                    pass
                continue
            if "===== Training pass" in m.group(2) or (started and "===== Recovery =====" in m.group(2)):
                break
            if "===== Recovery =====" in m.group(2):
                started = True; t0 = float(m.group(1)); continue
            if not started:
                continue
            if "===== Damaged-barcode layouts" in m.group(2) or "===== Per-position evidence" in m.group(2) or "===== Candidates" in m.group(2):
                tend = tend or float(m.group(1))
            if tend is None:
                seg.append(line)
        if t0 is None:
            continue
        ev = parse_lines(seg)
        last = max([float(T.match(l.rstrip("\n")).group(1)) for l in seg] or [t0])
        total = (tend or last) - t0
        rel = lambda v: None if v is None else v - t0
        if ev["full"] is not None:
            k = kind("decode:" + (ev["full_by"] or "")); total = ev["full"] - t0
        elif ev["quick_ok"]:
            k = "Quick Read"
        elif ev.get("ups_read") and ev["s1"] is None:
            k = "UPS stop"
        else:
            k = "ranked answer"
        proof = None; num = ev.get("full_num")
        if num and num in ev["once"] and ev["s1"] is not None and ev["s1_top"] == num:
            proof = max(ev["once"][num], ev["s1"]) - t0
        wait = None if proof is None else total - proof
        name = re.sub(r"^(developer_)?scan-", "", os.path.basename(path))[:-4]
        by[k].append(total)
        for kk, v in ev["stage"].items():
            st[kk] += v
        print(f"{name:17s} {k:21s} {ev.get('route', '-'):20s} {total:6.1f} {f(rel(ev['p1']))} {f(rel(ev['quick']))} {f(rel(ev['s1']))} {f(rel(ev['audit_end']))} {f(proof)} {f(wait)} "
              f"{ev['rescue_ms'] / 1000:6.1f} {f(ev['peek_ms'] / 1000 if 'peek_ms' in ev else None)} {f(ev['twod_ms'] / 1000 if 'twod_ms' in ev else None)}")
        if wait is not None and wait > 2:
            flags.append(f"{name}: kept working {wait:.1f} s after its proof was on the table")
        if ev["rescue_ms"] > 0.3 * total * 1000 and "Data Matrix" not in k:
            flags.append(f"{name}: Data Matrix Repair took {ev['rescue_ms'] / 1000:.1f} of {total:.1f} s and did not end the scan")
        if ev.get("peek_ms", 0) > 1500:
            flags.append(f"{name}: Barcode Peek took {ev['peek_ms'] / 1000:.1f} s")
        if ev["audit_end"] is not None and ev["s1"] is not None and ev["audit_end"] - ev["s1"] > 15 and k == "ranked answer":
            flags.append(f"{name}: the first photo's barcode step took {ev['audit_end'] - ev['s1']:.1f} s and the scan ended on the ranked answer")
        if ev["limit"] is not None:
            flags.append(f"{name}: reached the time limit")
    tot = sum(sum(v) for v in by.values())
    print(f"\n{sum(len(v) for v in by.values())} scans, {tot:.0f} s in all")
    for k, v in sorted(by.items(), key=lambda kv: -sum(kv[1])):
        print(f"  {k:21s} {len(v):4d} scans  {sum(v):7.0f} s ({100 * sum(v) / max(tot, 1e-9):4.1f}%)  mean {sum(v) / len(v):5.1f} s")
    if st:
        print("  time by stage, all scans (summed over workers): " + ", ".join(f"{k} {v:.0f} s" for k, v in st.most_common()))
    print("\norder check flags: " + ("none" if not flags else "".join("\n  " + x for x in flags)))


def main():
    if "--phone" in sys.argv:
        return phone(sys.argv[sys.argv.index("--phone") + 1])
    a = [x for x in sys.argv[1:] if not x.startswith("--")]
    base = a[0]; tag = a[1] if len(a) > 1 else "standard"
    rows = load(base, tag)
    other = None
    if "--compare" in sys.argv:
        other = {(r["photo"], r["seed"]): r for r in load(base, sys.argv[sys.argv.index("--compare") + 1])}
    f = lambda v: "   -  " if v is None else f"{v:6.1f}"
    print(f"{'photo':17s} sd {'end':21s} rank  total     p1  quick     s1  audit  proof   wait  rescue" + ("   other  diff" if other else ""))
    by = collections.defaultdict(list)
    for r in rows:
        ev = r["ev"]; by[r["kind"]].append(r)
        if r["kind"] in ("clean barcode", "UPS stop") and r["secs"] < 1.5 and not other:
            continue
        wait = None if r["proof"] is None else r["secs"] - r["proof"]
        o = other.get((r["photo"], r["seed"])) if other else None
        print(f"{r['photo']:17s} {r['seed']:>2s} {r['kind']:21s} {r['rank']:>4s} {r['secs']:6.1f} {f(ev['p1'])} {f(ev['quick'])} {f(ev['s1'])} {f(ev['audit_end'])} {f(r['proof'])} {f(wait)} "
              f"{ev['rescue_ms'] / 1000:6.1f}" + (f"  {o['secs']:6.1f} {o['secs'] - r['secs']:+6.1f}{'' if o['top'] == r['top'] and o['rank'] == r['rank'] else '  ANSWER CHANGED: ' + o['kind'] + ' rank ' + o['rank']}" if o else ""))
    tot = sum(r["secs"] for r in rows)
    print(f"\n{len(rows)} scans, {tot:.0f} s in all" + (f"; other {sum(o['secs'] for o in other.values()):.0f} s" if other else ""))
    for k, v in sorted(by.items(), key=lambda kv: -sum(r["secs"] for r in kv[1])):
        s = sum(r["secs"] for r in v)
        line = f"  {k:21s} {len(v):4d} scans  {s:7.0f} s ({100 * s / tot:4.1f}%)  mean {s / len(v):5.1f} s  right {sum(r['rank'] == '1' for r in v)}"
        if other:
            so = sum(other[(r['photo'], r['seed'])]["secs"] for r in v if (r['photo'], r['seed']) in other)
            line += f"  -> other {so:7.0f} s ({100 * (so - s) / max(s, 1e-9):+.0f}%)"
        print(line)
    st = collections.Counter()
    for r in rows:
        for k, v in r["ev"]["stage"].items():
            st[k] += v
    if st:
        print("  time by stage, all scans (summed over workers): " + ", ".join(f"{k} {v:.0f} s" for k, v in st.most_common()))
    if other:
        ch = [r for r in rows if (r['photo'], r['seed']) in other and (other[(r['photo'], r['seed'])]["top"] != r["top"] or other[(r['photo'], r['seed'])]["rank"] != r["rank"])]
        print(f"  answers changed: {len(ch)}" + "".join(f"\n    {r['photo']} s{r['seed']}: rank {r['rank']} {r['top_conf']}% -> rank {other[(r['photo'], r['seed'])]['rank']} {other[(r['photo'], r['seed'])]['top_conf']}%" for r in ch))


if __name__ == "__main__":
    main()
