#!/usr/bin/env python3
"""Report Card on/off verdicts (keep-or-drop rule, CLAUDE.md).

usage: python3 -I tools/report_card.py [--unrecoverable <list>] [--members <csv,csv,csv>] [--judging <Tool,Tool>] <all-on csv> <tool csv> [<tool csv> ...]
--judging: tool names the change under test is (e.g. DigitReader for a retrain, whose csv is named like any other
card): the list's lines for those tools apply whatever the csv is called.
--unrecoverable: lines "<photo id> [tool ...]" (# comments; tools/unrecoverable.list): unreadable by eye for the
named tools (matched against the csv name, e.g. Flattened), or for every tool when none is named;
they count as "unrecoverable", not right/wrong, but are still checked for new confident-wrong answers.
Each csv is a ReportCard*Test table (photo,truth,seed,how,rank,top,top_conf,seconds) from one job
batch of the same commit. Prints, per tool: fixed / broke (right <-> not right), new confident-wrong
(>= 90%), right counts per seed, the seed-to-seed difference of the all-on run, mean time change and
the rule's verdict for the change the class made (switching a tool OFF, or a switched-off one ON).
"""
import csv
import sys

UNREC = {}  # photo -> set of tool names it is unreadable for (empty = unreadable for every tool)
UN = set()  # the set in force for the tool being judged


def unrec_for(name):
    # csv names are hyphenated ("report-card-digit-cropper-slip-fix"), the list's tool names are not ("DigitCropper"):
    # compare letters and digits only (test audit, Dec 19: before, a tool name never matched).
    norm = lambda v: "".join(c for c in v.lower() if c.isalnum())
    return {p for p, t in UNREC.items() if not t or any(norm(x) in norm(name) for x in t)}


MEMBERS = []


def load(path):
    """A UPS-stop row that carries the USPS number judged behind it (Dec 15: same frames, UPS stop off) is judged
    as that USPS scan (how "behind-ups:<how>"); the time stays the app scan's."""
    with open(path, newline="", encoding="ascii") as f:
        rows = {(r["photo"], r["seed"]): r for r in csv.DictReader(f)}
    for r in rows.values():
        if r["how"].startswith("ups-stop") and r.get("behind_rank"):
            r.update(how="behind-ups:" + r["behind_how"], rank=r["behind_rank"], top=r["behind_top"], top_conf=r["behind_conf"])
    return rows


def right(r):
    return r["rank"] == "1"


def sure_wrong(r):
    return r["rank"] != "1" and not r["how"].startswith("ups-stop") and int(r["top_conf"]) >= 90


def top3(r):
    return 1 <= int(r["rank"]) <= 3


def ups(r):
    return r["how"].startswith("ups-stop")


def usps(r):
    """UPS Report Card only: the scan ended on a USPS barcode or the proven USPS number (dual-number package),
    so its 1Z isn't judged (csvs before Dec 15; since then those scans finish their UPS reading: how "ups-full")."""
    return r["how"] in ("usps-decode", "usps-answer")


def classes(rows):
    """Right / in the list (2-3, 4+) / not listed / UPS stop counts, and the rank score (mean of 1/rank over
    USPS scans; 0 when the true number is not listed). Settles top-answer ties (owner's OK, Dec 7)."""
    c = {"right": 0, "2-3": 0, "4+": 0, "not listed": 0, "UPS stop": 0, "USPS behind UPS stop": 0, "USPS answer": 0, "unrecoverable": 0, "hung (cut off)": 0}
    score = []; 
    for r in rows:
        k = int(r["rank"])
        # A scan cut off at the per-scan limit (Dec 15): rank 0, so it counts as not listed (a failure); counted here too.
        if r["how"] == "hung": c["hung (cut off)"] += 1
        if ups(r): c["UPS stop"] += 1; continue
        if usps(r): c["USPS answer"] += 1; continue
        if r["photo"] in UN: c["unrecoverable"] += 1; continue
        if r["how"].startswith("behind-ups"): c["USPS behind UPS stop"] += 1
        c["right" if k == 1 else "2-3" if 2 <= k <= 3 else "4+" if k > 3 else "not listed"] += 1
        score.append(1.0 / k if k >= 1 else 0.0)
    return c, (sum(score) / len(score) if score else 0.0)


# Time differences this small are timing noise between runs (scans run side by side): same speed.
SAME_SPEED = 0.05


def verdict(base, new, name):
    keys = sorted(set(base) & set(new))
    if not keys:
        return f"{name}: no scans in common with the all-on run"
    seeds = sorted({k[1] for k in keys})
    acc = [k for k in keys if k[0] not in UN and not usps(base[k]) and not usps(new[k])]
    fixed = [k for k in acc if right(new[k]) and not right(base[k])]
    broke = [k for k in acc if right(base[k]) and not right(new[k])]
    # Retrain rule (owner, Dec 23): a lost scan on which the candidate's own training seeds disagree is seed luck, not a loss
    # (--members: one card csv per member, same commit). Rule 1 (new confident-wrong) is untouched by this.
    luck = [k for k in broke if MEMBERS and all(k in m for m in MEMBERS) and len({right(m[k]) for m in MEMBERS}) > 1]
    broke_all = broke; broke = [k for k in broke if k not in luck]
    sure_new = [k for k in keys if sure_wrong(new[k]) and not sure_wrong(base[k])]
    per_seed = {s: (sum(right(base[k]) for k in acc if k[1] == s), sum(right(new[k]) for k in acc if k[1] == s)) for s in seeds}
    noise = max(per_seed[s][0] for s in seeds) - min(per_seed[s][0] for s in seeds)
    tb = sum(float(base[k]["seconds"]) for k in keys); tn = sum(float(new[k]["seconds"]) for k in keys)
    speed = (tb - tn) / tb if tb else 0.0          # > 0: the changed run is faster
    # Fair-test audit (Dec 23): two job batches do not run at the same PC speed (same code measured 5.0 and 5.4 s). Scans that
    # ended on a whole barcode read with the same answer do the same work in both runs: their time ratio is the PC, not the change.
    ref = [k for k in keys if base[k]["how"].startswith("decode") and new[k]["how"] == base[k]["how"] and base[k]["top"] == new[k]["top"]]
    rb = sum(float(base[k]["seconds"]) for k in ref); rn = sum(float(new[k]["seconds"]) for k in ref)
    pc = (f"\n  PC speed check: {len(ref)} scans that ended on the same whole barcode read took {(rn / rb - 1) * 100:+.0f}% in the changed run"
          f" (the time line carries that much PC difference; with it taken out: {((tn / tb) / (rn / rb) - 1) * 100:+.0f}% = what the rules use)") if len(ref) >= 20 and rb else ""
    raw_speed = speed
    if pc: speed = 1 - (tn / tb) / (rn / rb)
    net = len(fixed) - len(broke)
    lost_kept_top3 = all(top3(new[k]) for k in broke)
    n_labels = len({k[0] for k in keys})
    # Keep-or-drop on the CHANGED run (CLAUDE.md): 1 no new confident-wrong; 2 a difference within the
    # seed-to-seed noise is a tie; 3 a clear gain wins (up to ~20% slower); 4 tie -> faster wins;
    # 5 may lose 1 label net (2% on a bigger exam) only if >= 25% faster and every lost one stays in the top 3.
    per_seed_net = net / len(seeds)
    # A label that changes on EVERY seed is not seed noise (Dec 6: Data Matrix Repair off lost label
    # 0032 on both seeds and was called a tie). Steady changes decide when the per-seed net is a tie.
    labels = sorted({k[0] for k in keys})
    on_all = lambda ks: {p for p in labels if all((p, s) in ks for s in seeds)}
    steady = len(on_all(set(fixed))) - len(on_all(set(broke)))
    if abs(per_seed_net) <= noise and steady:
        per_seed_net = float(steady); noise = 0
    rs = lambda run, ks: classes([run[k] for k in ks])[1]
    rank_gain = rs(new, keys) - rs(base, keys)
    by_seed = [rs(base, [k for k in keys if k[1] == sd]) for sd in seeds]
    rank_noise = max(by_seed) - min(by_seed)
    if sure_new:
        v = "CHANGE LOSES (rule 1: new confident-wrong)"
    elif per_seed_net > noise and speed >= -0.20:
        v = "CHANGE WINS (rule 3: clear accuracy gain)"
    elif abs(per_seed_net) <= noise and abs(rank_gain) > rank_noise and (rank_gain < 0 or speed >= -0.20):
        # Owner's OK (Dec 7): a top-answer tie is settled by the rank score when its change is larger than
        # the all-on run's seed-to-seed difference in it (a gain counts only if not > 20% slower).
        v = f"TIE on top answers -> CHANGE {'WINS' if rank_gain > 0 else 'LOSES'} (rank score {rank_gain:+.3f}, seed noise {rank_noise:.3f})"
    elif abs(per_seed_net) <= noise:
        v = "TIE -> " + ("CHANGE WINS (rule 4: faster)" if speed > SAME_SPEED else "CHANGE LOSES (rule 4: not faster)" if speed < -SAME_SPEED else "NO DIFFERENCE (keep current)")
    elif per_seed_net < 0 and -per_seed_net <= max(1, 0.02 * n_labels) and speed >= 0.25 and lost_kept_top3:
        v = "CHANGE WINS (rule 5: small loss, >= 25% faster, lost ones in top 3)"
    else:
        v = "CHANGE LOSES (fewer right)" if per_seed_net < 0 else "CHANGE LOSES (gain but > 20% slower)"
    def cl(run):
        c, sc = classes([run[k] for k in keys])
        return ", ".join(f"{n} {v}" for n, v in c.items()) + f", rank score {sc:.3f}"
    f = lambda ks: ", ".join(f"{p}/s{s}" for p, s in ks) or "none"
    # Fair-test audit findings 6 and 7 (Dec 23): two photos of one package are one piece of evidence, and a USPS number
    # judged behind a UPS stop is a state the app never shows: both are said beside the counts.
    pk = lambda ks: len({base[k]["truth"] for k in ks})
    bu = lambda ks: sum(1 for k in ks if new[k]["how"].startswith("behind-ups") or base[k]["how"].startswith("behind-ups"))
    more = lambda ks: f" ({pk(ks)} package(s); {bu(ks)} behind a UPS stop)" if ks else ""
    # Fair-test audit (Dec 23): on how many scans did the switch change anything at all? 0 = this card cannot see the
    # tool (its own-job check carries the verdict); a tie on 0 changed scans is "not tested", not "no difference".
    ch_ans = [k for k in keys if (base[k]["rank"], base[k]["top"]) != (new[k]["rank"], new[k]["top"])]
    ch_any = [k for k in keys if (base[k]["rank"], base[k]["top"], base[k]["top_conf"], base[k]["how"]) != (new[k]["rank"], new[k]["top"], new[k]["top_conf"], new[k]["how"])]
    seen = (f"\n  the switch changed something (answer, sureness or ending) on {len(ch_any)} of {len(keys)} scans, the top answer or its rank on {len(ch_ans)}"
            + ("  -> NOT TESTED BY THIS CARD (only possible harm is ruled out)" if not ch_any else ""))
    return (f"{name}\n  right per seed (all-on -> changed): " + "; ".join(f"seed {s} {a} -> {b}" for s, (a, b) in per_seed.items()) +
            f"\n  seed-to-seed difference (all-on): {noise}\n  fixed {len(fixed)}: {f(fixed)}{more(fixed)}\n  broke {len(broke)}: {f(broke)}{more(broke)}" +
            (f"\n  lost but the candidate's own seeds disagree = seed luck, not counted: {f(luck)}" if MEMBERS else "") +
            f"\n  where the true number ended up (all-on | changed): {cl(base)} | {cl(new)}" +
            seen + f"\n  new confident-wrong: {f(sure_new)}\n  time: {tn / len(keys):.1f} s vs {tb / len(keys):.1f} s per scan ({-raw_speed * 100:+.0f}%)" + pc + f"\n  verdict: {v}")


def main():
    args = sys.argv[1:]
    if args[:1] == ["--unrecoverable"]:
        with open(args[1], encoding="ascii") as f:
            for l in f:
                w = l.split("#")[0].split()
                if w: UNREC[w[0]] = set(w[1:])
        args = args[2:]
    judging = ""
    if args[:1] == ["--members"]:
        MEMBERS.extend(load(x) for x in args[1].split(",")); args = args[2:]
    if args[:1] == ["--judging"]:   # fair-test audit, Dec 23: a retrain's csv is named all-on, so the list never matched it
        judging, args = args[1], args[2:]
    if len(args) < 2:
        sys.exit(__doc__)
    base = load(args[0])
    for p in args[1:]:
        UN.clear(); UN.update(unrec_for(p.rsplit("/", 1)[-1] + " " + judging))
        print(verdict(base, load(p), p.rsplit("/", 1)[-1].removesuffix(".csv")))
        print()


if __name__ == "__main__":
    main()
